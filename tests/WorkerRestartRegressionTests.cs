using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using LowTube;

// Runs the real GuestExtractor from a disposable folder. A copy of this program stands in
// for the bundled python.exe, so tools/ and the network are never needed.
static class WorkerRestartRegressionTests {
    const BindingFlags Any = BindingFlags.Instance | BindingFlags.Static | BindingFlags.NonPublic | BindingFlags.Public;

    const string JoinId = "AAAAAAAAAAA";
    const string Formats = "{\"id\":\"AAAAAAAAAAA\",\"title\":\"T\",\"availability\":\"public\",\"formats\":[{\"format_id\":\"137\",\"vcodec\":\"avc1.640028\",\"acodec\":\"none\",\"width\":1920,\"height\":1080,\"fps\":30,\"protocol\":\"https\",\"url\":\"https://example.invalid/v\"},{\"format_id\":\"140\",\"vcodec\":\"none\",\"acodec\":\"mp4a.40.2\",\"ext\":\"m4a\",\"protocol\":\"https\",\"url\":\"https://example.invalid/a\"}]}";

    static void Check(bool condition, string label) {
        if (!condition) throw new Exception("FAIL: " + label);
        Console.WriteLine("PASS: " + label);
    }

    static int StubWorker() {
        // Keeps a below-normal stub level with other programs, or two busy CPUs starve it. The process class stays as set.
        Thread.CurrentThread.Priority = ThreadPriority.Highest;
        Console.ReadLine();
        if (File.Exists("slow-start")) Thread.Sleep(6000);
        Console.WriteLine("ready 1");
        string request = Console.ReadLine();
        if (request == null) return 0;
        if (request.Contains("crash")) return 3;
        if (request.Contains(JoinId)) {
            // Like the warm Node.js process, this child inherits the worker's current priority.
            using (var node = Process.Start(new ProcessStartInfo(Assembly.GetExecutingAssembly().Location, "--node") { UseShellExecute = false }))
                File.WriteAllText("node.pid", node.Id.ToString());
            while (!File.Exists("answer")) Thread.Sleep(50);
            Console.WriteLine("{\"id\":" + Regex.Match(request, "\"id\":(\\d+)").Groups[1].Value + ",\"code\":0,\"error\":\"\",\"output\":\"" + Formats.Replace("\"", "\\\"") + "\"}");
        }
        Thread.Sleep(15000);
        return 0;
    }

    static int Main(string[] args) {
        if (args.Length > 0 && args[0] == "-I") return StubWorker();
        if (args.Length == 1 && args[0] == "--node") { Thread.Sleep(30000); return 0; }
        if (args.Length == 1 && args[0] == "--run") { Run(); return 0; }
        string dir = Path.Combine(Path.GetTempPath(), "LowTube restart test " + Guid.NewGuid().ToString("N"));
        string self = Assembly.GetExecutingAssembly().Location;
        try {
            Directory.CreateDirectory(Path.Combine(dir, "tools", "yt-dlp", "python"));
            Directory.CreateDirectory(Path.Combine(dir, "tools", "yt-dlp", "packages", "yt_dlp"));
            Directory.CreateDirectory(Path.Combine(dir, "tools", "js", "node22"));
            string runner = Path.Combine(dir, Path.GetFileName(self));
            File.Copy(self, runner);
            File.Copy(self, Path.Combine(dir, "tools", "yt-dlp", "python", "python.exe"));
            File.Copy(Path.Combine(Path.GetDirectoryName(self), "LowTube.exe"), Path.Combine(dir, "LowTube.exe"));
            File.WriteAllText(Path.Combine(dir, "yt-dlp-worker.py"), "");
            File.WriteAllText(Path.Combine(dir, "tools", "yt-dlp", "packages", "yt_dlp", "__main__.py"), "");
            File.WriteAllText(Path.Combine(dir, "tools", "js", "node22", "node.exe"), "");
            File.WriteAllText(Path.Combine(dir, "tools", "ffmpeg.exe"), "");
            using (var child = Process.Start(new ProcessStartInfo(runner, "--run") { UseShellExecute = false, WorkingDirectory = dir })) {
                if (!child.WaitForExit(140000)) { child.Kill(); child.WaitForExit(); throw new TimeoutException("restart scenarios hung"); }
                return child.ExitCode;
            }
        } finally {
            for (int i = 0; ; i++) {
                try { Directory.Delete(dir, true); break; }
                catch (Exception e) {
                    if (!(e is IOException) && !(e is UnauthorizedAccessException) || i == 20) throw;
                    Thread.Sleep(100);
                }
            }
        }
    }

    sealed class Extractor {
        static readonly Type Kind = typeof(Backend).Assembly.GetType("LowTube.GuestExtractor", true);
        static readonly Type Use = Kind.GetNestedType("Use", Any);
        readonly object target;
        public Extractor() { target = Activator.CreateInstance(Kind, true); }
        public Extractor(object target) { this.target = target; }
        public static Extractor Shared { get { return new Extractor(Kind.GetField("Shared", Any).GetValue(null)); } }
        object Field(string name) { return Kind.GetField(name, Any).GetValue(target); }
        public bool HasWorker { get { return Field("current") != null; } }
        public int Failures { get { return ((Queue<DateTime>)Field("failures")).Count; } }
        public DateTime RetryAt { get { return (DateTime)Field("retryAt"); } }
        public void Maintain() { Kind.GetMethod("Maintain", Any).Invoke(target, new object[] { new Settings() }); }
        public void PromoteJoined() { Kind.GetMethod("PromoteJoined", Any).Invoke(target, null); }
        public void Shutdown() { Kind.GetMethod("Shutdown", Any).Invoke(target, null); }
        // Skips the restart pause itself; only its length matters here. A busy machine can miss
        // the product's 4 s startup limit, so such a warm-up is repeated and not counted.
        public void Start() {
            var counted = (Queue<DateTime>)Field("failures");
            var before = counted.ToArray();
            for (int attempt = 0; attempt < 6; attempt++) {
                Kind.GetField("retryAt", Any).SetValue(target, DateTime.MinValue);
                Maintain();
                object worker = Field("current");
                // Warm up at normal priority, or other programs on a busy machine starve the stub.
                worker.GetType().GetMethod("Foreground", Any).Invoke(worker, null);
                var ready = (Task<bool>)worker.GetType().GetField("Ready", Any).GetValue(worker);
                if (!ready.Wait(15000)) throw new Exception("stub worker start hung");
                if (ready.Result) return;
                counted.Clear();
                foreach (var time in before) counted.Enqueue(time);
            }
            throw new Exception("stub worker never became ready");
        }
        public bool WaitReady(int ms) {
            object worker = Field("current");
            var ready = (Task<bool>)worker.GetType().GetField("Ready", Any).GetValue(worker);
            return ready.Wait(ms) && ready.Result;
        }
        public Process OpenWorker() {
            object worker = Field("current");
            return Process.GetProcessById(((Process)worker.GetType().GetField("process", Any).GetValue(worker)).Id);
        }
        // The state of a worker that has served no foreground request yet.
        public void MakeIdle(Process process) {
            object worker = Field("current");
            worker.GetType().GetField("foregroundRequested", Any).SetValue(worker, false);
            process.PriorityClass = ProcessPriorityClass.BelowNormal;
        }
        public Task<RunResult> Extract(string use, string mode, bool node, int seconds, CancellationToken ct) {
            var args = new List<string>();
            if (node) args.Add("--js-runtimes");
            args.AddRange(new[] { "--", "https://example.invalid/" + mode });
            return (Task<RunResult>)Kind.GetMethod("TryExtract", Any).Invoke(target, new object[] { args, Enum.Parse(Use, use), ct, seconds, null });
        }
    }

    // A terminated process stays until its debugger continues the exit event. This reproduces a worker that
    // takes long to exit, whose second termination Windows refuses with "Access is denied".
    sealed class SlowExit : IDisposable {
        [DllImport("kernel32.dll", SetLastError = true)] static extern bool DebugActiveProcess(int id);
        [DllImport("kernel32.dll")] static extern bool DebugActiveProcessStop(int id);
        [DllImport("kernel32.dll")] static extern bool WaitForDebugEvent(int[] data, uint timeout);
        [DllImport("kernel32.dll")] static extern bool ContinueDebugEvent(int process, int thread, uint status);
        readonly ManualResetEventSlim attached = new ManualResetEventSlim(), release = new ManualResetEventSlim();
        readonly Thread debugger;
        readonly Process process;
        int error;
        volatile bool exiting;
        public SlowExit(Process process) {
            this.process = process;
            int id = process.Id;
            debugger = new Thread(delegate() {
                if (!DebugActiveProcess(id)) error = Marshal.GetLastWin32Error();
                attached.Set();
                var data = new int[64]; // DEBUG_EVENT: code, process, thread, details
                while (error == 0 && !release.IsSet) {
                    if (!WaitForDebugEvent(data, 20)) continue;
                    if (data[0] == 5) { exiting = true; release.Wait(); } // EXIT_PROCESS_DEBUG_EVENT
                    ContinueDebugEvent(data[1], data[2], 0x00010002);
                }
                DebugActiveProcessStop(id);
            }) { IsBackground = true };
            debugger.Start();
            attached.Wait();
            if (error != 0) { Dispose(); throw new System.ComponentModel.Win32Exception(error); }
        }
        public bool Exiting { get { return exiting && !process.WaitForExit(0); } }
        public void Dispose() { release.Set(); debugger.Join(); process.WaitForExit(5000); process.Dispose(); }
    }

    static Exception Settle(Task task) {
        try { if (!task.Wait(10000)) throw new Exception("worker request hung"); return null; }
        catch (AggregateException e) { return e.GetBaseException(); }
        finally { Thread.Sleep(250); } // let a late Exited callback land before counting
    }

    static void SlowExitIsNotACrash() {
        var slow = new Extractor();
        try {
            for (int i = 1; i <= 3; i++) {
                slow.Start();
                using (var exit = new SlowExit(slow.OpenWorker()))
                using (var ct = new CancellationTokenSource()) {
                    var prefetch = slow.Extract("Prefetch", "stall", false, 12, ct.Token);
                    Thread.Sleep(100);
                    ct.Cancel();
                    var error = Settle(prefetch);
                    Check(exit.Exiting && error is OperationCanceledException && slow.Failures == 0 && !slow.HasWorker,
                        "cancelled prefetch " + i + " is not counted when its worker is slow to exit");
                }
            }
            slow.Start();
            using (var exit = new SlowExit(slow.OpenWorker())) {
                var prefetch = slow.Extract("Prefetch", "stall", true, 12, CancellationToken.None);
                Thread.Sleep(100);
                var play = slow.Extract("Foreground", "stall", false, 12, CancellationToken.None);
                Check(Settle(play) == null && exit.Exiting && play.Result == null && slow.Failures == 0, "Play falls back to the CLI when the superseded worker is slow to exit");
                Settle(prefetch);
            }
        } finally { slow.Shutdown(); }
    }

    // The caller's 12 s deadline looks like any other cancellation by the time it reaches the worker.
    static void PrefetchDeadlineIsCounted() {
        var fast = new Extractor();
        var node = new Extractor();
        var joined = new Extractor();
        try {
            fast.Start();
            node.Start();
            joined.Start();
            using (var ct = new CancellationTokenSource()) {
                ct.CancelAfter((int)typeof(Backend).Assembly.GetType("LowTube.GuestExtractor").GetField("PrefetchDeadlineMs", Any).GetValue(null));
                var requests = new[] { fast.Extract("Prefetch", "stall", false, 240, ct.Token), node.Extract("Prefetch", "stall", true, 240, ct.Token), joined.Extract("Prefetch", "stall", true, 240, ct.Token) };
                joined.PromoteJoined();
                Task.WhenAny(Task.WhenAll(requests), Task.Delay(20000)).Wait();
                Check(Settle(requests[0]) is OperationCanceledException && fast.Failures == 1, "no-JS prefetch that hangs until its deadline is counted once");
                Check(Settle(requests[1]) is OperationCanceledException && node.Failures == 1, "Node prefetch that hangs until its deadline is counted once");
                Check(Settle(requests[2]) is OperationCanceledException && joined.Failures == 0, "slow request that Play joined and the user then cancelled is not counted");
            }
        } finally { fast.Shutdown(); node.Shutdown(); joined.Shutdown(); }
    }

    // On a slow or busy PC the worker starts for longer than Play waits. It used to be stopped each time and never became ready.
    static void SlowStartIsKept() {
        var slow = new Extractor();
        File.WriteAllText("slow-start", "");
        try {
            slow.Maintain();
            var clock = Stopwatch.StartNew();
            var play = slow.Extract("Foreground", "stall", false, 12, CancellationToken.None);
            Check(Settle(play) == null && play.Result == null && clock.ElapsedMilliseconds >= 3500, "Play uses the CLI when the worker is still starting after four seconds");
            Check(slow.HasWorker && slow.Failures == 0, "a worker that starts slowly is kept and not counted as a crash");
            using (var worker = slow.OpenWorker()) {
                Check(worker.PriorityClass == ProcessPriorityClass.BelowNormal, "it goes on starting below normal priority");
                Check(slow.WaitReady(20000), "it is ready for the next video");
            }
        } finally { File.Delete("slow-start"); slow.Shutdown(); }
    }

    static Process OpenNode() {
        for (int i = 0; i < 100; i++) {
            try { return Process.GetProcessById(int.Parse(File.ReadAllText("node.pid"))); }
            catch (IOException) { }
            catch (FormatException) { } // created, but not written yet
            Thread.Sleep(50);
        }
        throw new TimeoutException("stub worker did not start its child");
    }

    static void PlayRaisesJoinedPrefetch() {
        const string url = "https://www.youtube.com/watch?v=" + JoinId;
        var settings = new Settings { Height = 1080 };
        // An open Stage 0 breaker gives the same miss as a failed attempt, without the network.
        typeof(Backend).GetField("stage0Failures", Any).SetValue(null, 2);
        typeof(Backend).GetField("stage0CooldownUntil", Any).SetValue(null, DateTime.MaxValue);
        var shared = Extractor.Shared;
        try {
            shared.Start();
            using (var worker = shared.OpenWorker()) {
                shared.MakeIdle(worker);
                var prefetch = (Task)typeof(Backend).GetMethod("PrimePlayback", Any).Invoke(new Backend(settings), new object[] { url, CancellationToken.None, false });
                var node = OpenNode();
                Thread.Sleep(300);
                worker.Refresh();
                Check(worker.PriorityClass == ProcessPriorityClass.BelowNormal, "prefetch runs below normal priority while nobody waits for it");
                Check(node.PriorityClass == ProcessPriorityClass.BelowNormal, "Node started by a prefetch runs below normal priority too");
                var trace = typeof(Backend).Assembly.GetType("LowTube.StartupTrace").GetMethod("StartAttempt", Any).Invoke(null, new object[] { "play", settings, false });
                var backend = Activator.CreateInstance(typeof(Backend), Any, null, new[] { settings, trace }, null);
                var play = (Task<Dictionary<string, object>>)typeof(Backend).GetMethod("ResolvePlayback", Any).Invoke(backend, new object[] { url, false, CancellationToken.None, null, false, true, false });
                bool raised = false;
                for (int i = 0; i < 100 && !raised; i++) {
                    Thread.Sleep(50);
                    worker.Refresh();
                    raised = worker.PriorityClass == ProcessPriorityClass.Normal;
                }
                Check(raised && !play.IsCompleted, "Play raises a ready worker to normal priority when it joins the running prefetch");
                // The worker is raised just before its children.
                raised = false;
                for (int i = 0; i < 40 && !raised; i++) {
                    Thread.Sleep(50);
                    node.Refresh();
                    raised = node.PriorityClass == ProcessPriorityClass.Normal;
                }
                Check(raised, "Play also raises the Node process that the prefetch already started");
                File.WriteAllText("answer", "");
                Check(Settle(play) == null && Json.Str(play.Result, "format_id") == "137+140" && !worker.HasExited, "Play gets the joined worker result");
                Settle(prefetch);
            }
        } finally { shared.Shutdown(); }
    }

    static void Run() {
        string data = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "profile");
        typeof(Paths).GetField("Data").SetValue(null, data);
        if (Paths.Data != data) throw new Exception("test requires a disposable profile");
        // Worker pipe readers block pool threads; without the app's reserve, timers fire seconds late on 2 CPUs.
        typeof(Program).GetMethod("ReserveWorkerThreads", Any).Invoke(null, null);

        var browse = new Extractor();
        try {
            for (int i = 1; i <= 4; i++) {
                browse.Start();
                DateTime cancelled;
                using (var ct = new CancellationTokenSource()) {
                    var prefetch = browse.Extract("Prefetch", "stall", false, 12, ct.Token);
                    Thread.Sleep(100);
                    cancelled = DateTime.UtcNow;
                    ct.Cancel();
                    Check(Settle(prefetch) is OperationCanceledException && !browse.HasWorker, "cancelled prefetch " + i + " still releases its worker process");
                }
                Check(browse.Failures == 0, "cancelled prefetch " + i + " is not counted as a worker crash");
                Check(browse.RetryAt > cancelled.AddSeconds(1) && browse.RetryAt <= DateTime.UtcNow.AddSeconds(2), "cancelled prefetch " + i + " allows a restart after a short pause");
            }

            browse.Start();
            var slow = browse.Extract("Prefetch", "stall", false, 12, CancellationToken.None);
            Thread.Sleep(100);
            var play = browse.Extract("Foreground", "stall", false, 12, CancellationToken.None);
            Check(Settle(play) == null && play.Result == null && !browse.HasWorker && browse.Failures == 0, "Play preempting a slow prefetch is not counted as a worker crash");
            Settle(slow);
            browse.Start();
            slow = browse.Extract("Prefetch", "stall", true, 12, CancellationToken.None);
            Thread.Sleep(100);
            play = browse.Extract("Foreground", "stall", false, 12, CancellationToken.None);
            Check(Settle(play) == null && play.Result == null && !browse.HasWorker, "Play supersedes an active Node prefetch");
            Settle(slow);
            Check(browse.Failures == 0, "superseded request is not counted as a worker crash");
        } finally { browse.Shutdown(); }

        SlowStartIsKept();
        SlowExitIsNotACrash();
        PrefetchDeadlineIsCounted();
        PlayRaisesJoinedPrefetch();

        foreach (string mode in new[] { "crash", "stall" }) {
            var broken = new Extractor();
            try {
                for (int i = 1; i <= 3; i++) {
                    broken.Start();
                    var request = broken.Extract("Foreground", mode, false, 1, CancellationToken.None);
                    Check(Settle(request) == null && request.Result == null && broken.Failures == i,
                        (mode == "crash" ? "worker crash " : "worker request timeout ") + i + " is counted exactly once");
                }
                broken.Maintain();
                Check(broken.RetryAt > DateTime.UtcNow.AddSeconds(60) && !broken.HasWorker, "three " + (mode == "crash" ? "crashes" : "timeouts") + " still trip the restart cap");
            } finally { broken.Shutdown(); }
        }
    }
}
