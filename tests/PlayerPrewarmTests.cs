using System;
using System.Collections.Generic;
using System.IO;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using LowTube;

static class PlayerPrewarmTests {
    static int count;

    static void Check(bool condition, string label) {
        if (!condition) throw new Exception("FAIL: " + label);
        count++;
        Console.WriteLine("PASS: " + label);
    }

    static FieldInfo PlayerField(string name) {
        var f = typeof(Player).GetField(name, BindingFlags.Instance | BindingFlags.NonPublic);
        if (f == null) throw new Exception("Missing Player field: " + name);
        return f;
    }

    static MethodInfo PlayerMethod(string name, bool isStatic = false) {
        var flags = BindingFlags.NonPublic | (isStatic ? BindingFlags.Static : BindingFlags.Instance);
        var m = typeof(Player).GetMethod(name, flags);
        if (m == null) throw new Exception("Missing Player method: " + name);
        return m;
    }

    static T Get<T>(Player p, string name) {
        return (T)PlayerField(name).GetValue(p);
    }

    static void Set(Player p, string name, object value) {
        PlayerField(name).SetValue(p, value);
    }

    static bool Maintain(Player p, Settings s) {
        return (bool)PlayerMethod("Maintain").Invoke(p, new object[] { s, new Action<string>(delegate { }) });
    }

    static void RecordFailure(Player p, string reason) {
        PlayerMethod("RecordPrewarmFailure").Invoke(p, new object[] { reason });
    }

    static int FailureCount(Player p) {
        return Get<Queue<DateTime>>(p, "prewarmFailures").Count;
    }

    static void WaitWarm(Player p) {
        var t = Get<Task>(p, "warmTask");
        if (t != null && !t.Wait(4000)) throw new TimeoutException("warmTask did not finish in time");
    }

    static void WaitUntil(Func<bool> predicate, string label) {
        var deadline = DateTime.UtcNow.AddSeconds(4);
        while (DateTime.UtcNow < deadline) {
            if (predicate()) return;
            Thread.Sleep(10);
        }
        throw new TimeoutException("Timed out waiting for: " + label);
    }

    static void TestNormalStartAndDedup() {
        using (var p = new Player()) {
            bool alive = false;
            int prepares = 0;
            var gate = new ManualResetEventSlim(false);
            Set(p, "prewarmCanPrepare", new Func<bool>(() => true));
            Set(p, "prewarmIsAlive", new Func<bool>(() => alive));
            Set(p, "prewarmPrepare", new Func<Settings, Action<string>, CancellationToken, Task>(async (cfg, log, ct) => {
                Interlocked.Increment(ref prepares);
                await Task.Run(() => gate.Wait(ct), ct);
                Set(p, "activeRenderer", PlayerTuning.ProcessKey(cfg));
                alive = true;
            }));

            var s = new Settings();
            Check(Maintain(p, s), "initial Maintain starts pre-warm");
            Check(!Maintain(p, s), "Maintain skips while pre-warm is in flight");
            gate.Set();
            WaitWarm(p);
            Check(prepares == 1 && alive, "single pre-warm completes and marks activeRenderer");
            Check(!Maintain(p, s), "Maintain is no-op while warm idle process matches ProcessKey");
            Check(prepares == 1, "no duplicate pre-warm spawned");
        }
    }

    static void TestBackoffAndRestartCap() {
        using (var p = new Player()) {
            DateTime now = new DateTime(2026, 12, 21, 0, 0, 0, DateTimeKind.Utc);
            int attempts = 0;
            Set(p, "prewarmClock", new Func<DateTime>(() => now));
            Set(p, "prewarmCanPrepare", new Func<bool>(() => true));
            Set(p, "prewarmIsAlive", new Func<bool>(() => false));
            Set(p, "prewarmPrepare", new Func<Settings, Action<string>, CancellationToken, Task>((cfg, log, ct) => {
                Interlocked.Increment(ref attempts);
                throw new InvalidOperationException("simulated mpv crash");
            }));

            var s = new Settings();
            Check(Maintain(p, s), "attempt 1 starts");
            WaitWarm(p);
            Check(attempts == 1 && FailureCount(p) == 1, "failure 1 recorded once (no double count)");
            now = now.AddSeconds(1.9);
            Check(!Maintain(p, s), "backoff blocks retry before 2s");
            now = now.AddSeconds(0.2);
            Check(Maintain(p, s), "attempt 2 allowed after 2s backoff");
            WaitWarm(p);
            Check(attempts == 2 && FailureCount(p) == 2, "failure 2 recorded once");
            now = now.AddSeconds(3.9);
            Check(!Maintain(p, s), "backoff blocks retry before 4s");
            now = now.AddSeconds(0.2);
            Check(Maintain(p, s), "attempt 3 allowed after 4s backoff");
            WaitWarm(p);
            Check(attempts == 3 && FailureCount(p) == 3, "failure 3 hits restart cap");

            now = new DateTime(2026, 12, 21, 0, 4, 59, DateTimeKind.Utc);
            Check(!Maintain(p, s), "restart cap blocks retry before 5-minute window expires");
            // Reset clock right at oldest failure + 5 minutes.
            now = new DateTime(2026, 12, 21, 0, 5, 0, DateTimeKind.Utc);
            Check(Maintain(p, s), "restart allowed after 5-minute sliding window expires");
            WaitWarm(p);
            Check(attempts == 4 && FailureCount(p) == 3, "sliding window evicted oldest failure and kept cap bounded");
        }
    }

    static void TestPrepareSingleFailureCount() {
        using (var p = new Player()) {
            DateTime now = new DateTime(2026, 12, 21, 1, 0, 0, DateTimeKind.Utc);
            Set(p, "prewarmClock", new Func<DateTime>(() => now));
            Set(p, "prewarmCanPrepare", new Func<bool>(() => true));
            Set(p, "prewarmIsAlive", new Func<bool>(() => false));
            Set(p, "prewarmPrepare", new Func<Settings, Action<string>, CancellationToken, Task>((cfg, log, ct) => {
                throw new InvalidOperationException("startup prepare failure");
            }));

            bool threw = false;
            try { p.Prepare(new Settings(), delegate { }).GetAwaiter().GetResult(); }
            catch (InvalidOperationException) { threw = true; }
            Check(threw && FailureCount(p) == 1, "Prepare failure enqueues exactly 1 failure");
            Check(!Maintain(p, new Settings()), "Maintain respects backoff immediately after startup Prepare failure");
        }
    }

    static void TestMissingToolGuard() {
        string originalRoot = Paths.Root;
        string emptyDir = Path.Combine(Path.GetTempPath(), "lowtube-empty-root-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(emptyDir);
        var rootField = typeof(Paths).GetField("Root", BindingFlags.Public | BindingFlags.Static);
        try {
            if (rootField != null && !rootField.IsInitOnly) {
                rootField.SetValue(null, emptyDir);
                using (var p = new Player()) {
                    bool defaultCan = (bool)PlayerMethod("DefaultCanPrepare", true).Invoke(null, null);
                    Check(!defaultCan, "DefaultCanPrepare returns false when mpv.exe and lua scripts are missing");
                    Check(!Maintain(p, new Settings()), "Maintain returns false silently when tools are missing");
                    Check(FailureCount(p) == 0, "missing tools do not consume restart budget");
                }
            } else {
                // Paths.Root is readonly; verify missing scripts/tool via temp hook and DefaultCanPrepare contract.
                using (var p = new Player()) {
                    Set(p, "prewarmCanPrepare", new Func<bool>(() => false));
                    Check(!Maintain(p, new Settings()), "Maintain returns false silently when prewarmCanPrepare is false");
                    Check(FailureCount(p) == 0, "canPrepare=false does not consume restart budget");
                }
                bool defaultResult = (bool)PlayerMethod("DefaultCanPrepare", true).Invoke(null, null);
                bool expected = Paths.FindTool("mpv") != null &&
                    File.Exists(Path.Combine(Paths.Root, "player", "lowtube.lua")) &&
                    File.Exists(Path.Combine(Paths.Root, "player", "lowtube_osc.lua"));
                Check(defaultResult == expected, "DefaultCanPrepare matches actual tool and Lua script availability");
            }
        } finally {
            if (rootField != null && !rootField.IsInitOnly) rootField.SetValue(null, originalRoot);
            try { Directory.Delete(emptyDir, true); } catch { }
        }
    }

    static void TestUnexpectedExitVsIntentionalShutdown() {
        using (var p = new Player()) {
            DateTime now = new DateTime(2026, 12, 21, 2, 0, 0, DateTimeKind.Utc);
            bool alive = false;
            int prepares = 0;
            Set(p, "prewarmClock", new Func<DateTime>(() => now));
            Set(p, "prewarmCanPrepare", new Func<bool>(() => true));
            Set(p, "prewarmIsAlive", new Func<bool>(() => alive));
            Set(p, "prewarmPrepare", new Func<Settings, Action<string>, CancellationToken, Task>((cfg, log, ct) => {
                Interlocked.Increment(ref prepares);
                Set(p, "activeRenderer", PlayerTuning.ProcessKey(cfg));
                alive = true;
                return Task.FromResult(0);
            }));

            var s = new Settings();
            Check(Maintain(p, s), "initial warm starts");
            WaitWarm(p);
            Check(prepares == 1 && alive, "initial warm ready");

            // Intentional Shutdown clears pipe and does not record a failure.
            PlayerMethod("Shutdown").Invoke(p, null);
            alive = false;
            Check(FailureCount(p) == 0, "intentional Shutdown records zero failures");

            // Simulate unexpected exit reported by Listen when pipe == own.
            RecordFailure(p, "unexpected exit");
            Check(FailureCount(p) == 1, "unexpected exit records failure");
            Check(!Maintain(p, s), "unexpected exit triggers backoff");
            now = now.AddSeconds(2.1);
            Check(Maintain(p, s), "re-warm starts after unexpected exit backoff");
            WaitWarm(p);
            Check(prepares == 2 && alive, "re-warm succeeds after unexpected exit");
        }
    }

    static void TestStartReusesInflightSameKey() {
        using (var p = new Player()) {
            bool alive = false;
            int prepares = 0;
            var entered = new ManualResetEventSlim(false);
            var release = new ManualResetEventSlim(false);
            Set(p, "prewarmCanPrepare", new Func<bool>(() => true));
            Set(p, "prewarmIsAlive", new Func<bool>(() => alive));
            Set(p, "prewarmPrepare", new Func<Settings, Action<string>, CancellationToken, Task>(async (cfg, log, ct) => {
                string key = PlayerTuning.ProcessKey(cfg);
                if (alive && Get<string>(p, "activeRenderer") == key) return;
                Interlocked.Increment(ref prepares);
                entered.Set();
                await Task.Run(() => release.Wait(ct), ct);
                Set(p, "activeRenderer", key);
                alive = true;
            }));

            var s = new Settings { Decoder = "no", Renderer = "opengl" };
            Check(Maintain(p, s), "background pre-warm started for opengl");
            Check(entered.Wait(2000), "background pre-warm entered prepare");

            var startTask = p.Start(s, new Media { Title = "T", VideoUrl = "https://example.invalid/v" }, true, delegate { });
            Thread.Sleep(60);
            Check(!startTask.IsCompleted, "Start waits for in-flight same-key pre-warm instead of spawning duplicate");
            release.Set();
            try { startTask.GetAwaiter().GetResult(); }
            catch (InvalidOperationException) { /* Expected: no mock IPC pipe attached for lowtube-load. */ }
            WaitWarm(p);
            Check(prepares == 1 && Get<string>(p, "activeRenderer") == PlayerTuning.ProcessKey(s),
                "Start reused in-flight same-key pre-warm with exactly 1 prepare call");
        }
    }

    static void TestStartCancelsMismatchedWarmup() {
        using (var p = new Player()) {
            bool alive = false;
            var cancelled = new ManualResetEventSlim(false);
            var entered = new ManualResetEventSlim(false);
            int prepares = 0;
            Set(p, "prewarmCanPrepare", new Func<bool>(() => true));
            Set(p, "prewarmIsAlive", new Func<bool>(() => alive));
            Set(p, "prewarmPrepare", new Func<Settings, Action<string>, CancellationToken, Task>(async (cfg, log, ct) => {
                int n = Interlocked.Increment(ref prepares);
                if (n == 1) {
                    entered.Set();
                    try { await Task.Delay(Timeout.Infinite, ct); }
                    catch (OperationCanceledException) { cancelled.Set(); throw; }
                }
                Set(p, "activeRenderer", PlayerTuning.ProcessKey(cfg));
                alive = true;
            }));

            var first = new Settings { Decoder = "no", Renderer = "d3d11", D3D11Flip = false };
            var second = new Settings { Decoder = "no", Renderer = "opengl" };
            Check(Maintain(p, first), "mismatched pre-warm started");
            Check(entered.Wait(2000), "mismatched pre-warm entered prepare");

            var startTask = p.Start(second, new Media { Title = "T", VideoUrl = "https://example.invalid/v" }, true, delegate { });
            Check(cancelled.Wait(2000), "Start cancelled mismatched in-flight pre-warm immediately");
            try { startTask.GetAwaiter().GetResult(); }
            catch (InvalidOperationException) { /* Expected: no mock IPC pipe attached. */ }
            WaitWarm(p);
            Check(prepares == 2 && Get<string>(p, "activeRenderer") == PlayerTuning.ProcessKey(second),
                "Start proceeded with new ProcessKey after cancelling old pre-warm");
            Check(FailureCount(p) == 0, "mismatched pre-warm cancellation did not record failure");
        }
    }

    static void TestIdleProcessKeyRecycleAndCooldown() {
        using (var p = new Player()) {
            DateTime now = new DateTime(2026, 12, 21, 3, 0, 0, DateTimeKind.Utc);
            bool alive = false;
            var keys = new List<string>();
            Set(p, "prewarmClock", new Func<DateTime>(() => now));
            Set(p, "prewarmCanPrepare", new Func<bool>(() => true));
            Set(p, "prewarmIsAlive", new Func<bool>(() => alive));
            Set(p, "prewarmPrepare", new Func<Settings, Action<string>, CancellationToken, Task>((cfg, log, ct) => {
                string key = PlayerTuning.ProcessKey(cfg);
                lock (keys) keys.Add(key);
                Set(p, "activeRenderer", key);
                alive = true;
                return Task.FromResult(0);
            }));

            var s1 = new Settings { Decoder = "no", Renderer = "d3d11", D3D11Flip = false };
            var s2 = new Settings { Decoder = "no", Renderer = "d3d11", D3D11Flip = true };
            var s3 = new Settings { Decoder = "no", Renderer = "opengl" };

            Check(Maintain(p, s1), "initial warm for d3d11/flip=False");
            WaitWarm(p);
            Check(Maintain(p, s2), "idle D3D11Flip change recycles and re-warms");
            WaitWarm(p);
            Check(keys.Count == 2 && keys[1] == PlayerTuning.ProcessKey(s2) && FailureCount(p) == 0,
                "idle recycle switched ProcessKey without recording failure");

            // While in backoff cooldown, keep healthy alive idle process instead of killing it.
            RecordFailure(p, "transient");
            Check(!Maintain(p, s3), "cooldown prevents killing healthy idle mpv for key change");
            Check(Get<string>(p, "activeRenderer") == PlayerTuning.ProcessKey(s2) && alive,
                "existing idle mpv preserved during cooldown");
            now = now.AddSeconds(2.1);
            Check(Maintain(p, s3), "idle recycle proceeds after cooldown expires");
            WaitWarm(p);
            Check(Get<string>(p, "activeRenderer") == PlayerTuning.ProcessKey(s3),
                "idle recycle updated activeRenderer to opengl");
        }
    }

    static void TestBlockedDuringPlaybackAndDispose() {
        using (var p = new Player()) {
            bool alive = true;
            Set(p, "activeRenderer", "d3d11/flip=False");
            Set(p, "prewarmCanPrepare", new Func<bool>(() => true));
            Set(p, "prewarmIsAlive", new Func<bool>(() => alive));
            var other = new Settings { Decoder = "no", Renderer = "opengl" };

            Set(p, "playing", true);
            Check(!Maintain(p, other), "Maintain blocked while playing");
            Set(p, "playing", false);

            Set(p, "session", "s1");
            Check(!Maintain(p, other), "Maintain blocked while session active");
            Set(p, "session", null);

            Set(p, "replacingSession", "s0");
            Check(!Maintain(p, other), "Maintain blocked while replacingSession active");
            Set(p, "replacingSession", null);

            Set(p, "nextTicket", "n1");
            Check(!Maintain(p, other), "Maintain blocked while nextTicket staged");
            Set(p, "nextTicket", null);
        }

        var disposedPlayer = new Player();
        var cancelled = new ManualResetEventSlim(false);
        var entered = new ManualResetEventSlim(false);
        Set(disposedPlayer, "prewarmCanPrepare", new Func<bool>(() => true));
        Set(disposedPlayer, "prewarmIsAlive", new Func<bool>(() => false));
        Set(disposedPlayer, "prewarmPrepare", new Func<Settings, Action<string>, CancellationToken, Task>(async (cfg, log, ct) => {
            entered.Set();
            try { await Task.Delay(Timeout.Infinite, ct); }
            catch (OperationCanceledException) { cancelled.Set(); throw; }
        }));
        Check(Maintain(disposedPlayer, new Settings()), "pre-warm started before Dispose");
        Check(entered.Wait(2000), "pre-warm entered before Dispose");
        disposedPlayer.Dispose();
        Check(cancelled.Wait(2000), "Dispose cancelled active pre-warm");
        WaitUntil(() => Get<Task>(disposedPlayer, "warmTask") == null, "warmTask cleared after Dispose");
        Check(!Maintain(disposedPlayer, new Settings()), "Maintain is no-op after Dispose");
        Check(FailureCount(disposedPlayer) == 0, "Dispose cancellation did not record failure");
    }

    static void TestStaticInvariants() {
        string mainForm = File.ReadAllText(Path.Combine(Paths.Root, "src", "MainForm.cs"), Encoding.UTF8);
        string playerCs = File.ReadAllText(Path.Combine(Paths.Root, "src", "Player.cs"), Encoding.UTF8);

        Check(mainForm.Contains("player.Maintain(PlayerMaintenanceSettings(),Append);"),
            "MainForm hooks player.Maintain into existing extractorWarmup tick");
        Check(mainForm.Contains("StartupTrace.Mark(\"first window paint\");extractorWarmup.Start();"),
            "MainForm starts extractorWarmup unconditionally even when ExtractorRuntime.Embedded is false");
        Check(!mainForm.Contains("prewarmTimer") && !mainForm.Contains("mpvWarmup"),
            "MainForm adds zero new timers for mpv pre-warm");
        Check(playerCs.Contains("\"--idle=yes\",\"--force-window=no\",\"--terminal=no\",\"--audio-display=no\""),
            "Player keeps zero-window-flash idle mpv arguments");
        Check(!playerCs.Contains("System.Web.Extensions"),
            "Player has zero System.Web.Extensions dependency");
    }

    [STAThread]
    static int Main() {
        try {
            TestNormalStartAndDedup();
            TestBackoffAndRestartCap();
            TestPrepareSingleFailureCount();
            TestMissingToolGuard();
            TestUnexpectedExitVsIntentionalShutdown();
            TestStartReusesInflightSameKey();
            TestStartCancelsMismatchedWarmup();
            TestIdleProcessKeyRecycleAndCooldown();
            TestBlockedDuringPlaybackAndDispose();
            TestStaticInvariants();
            Console.WriteLine("TOTAL: " + count + " Player pre-warm tests passed");
            return 0;
        } catch (Exception e) {
            Console.Error.WriteLine(e.ToString());
            return 1;
        }
    }
}
