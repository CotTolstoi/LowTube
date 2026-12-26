using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using LowTube;

// Real Player, shipped lowtube.lua and bundled mpv with null outputs; media is a silent WAV, on disk or on loopback.
public static class PlaybackEndRegressionTests {
    static int count;

    sealed class TestContext : SynchronizationContext {
        readonly BlockingCollection<Action> callbacks = new BlockingCollection<Action>();
        public override void Post(SendOrPostCallback callback, object state) { callbacks.Add(() => callback(state)); }
        public void Pump(Task task) {
            while (!task.IsCompleted) { Action next; if (callbacks.TryTake(out next, 100)) next(); }
            task.GetAwaiter().GetResult();
        }
    }

    sealed class End { public bool Raised; public double Position = -1, Duration; public string Ending = ""; }

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }

    static void Set(Player player, string name, object value) {
        typeof(Player).GetField(name, BindingFlags.Instance | BindingFlags.NonPublic).SetValue(player, value);
    }

    static double Number(Dictionary<string, object> sample, string key) {
        double value;
        return Double.TryParse(Json.Str(sample, key), NumberStyles.Any, CultureInfo.InvariantCulture, out value) ? value : -1;
    }

    static async Task Within(Task task) {
        if (await Task.WhenAny(task, Task.Delay(8000)) != task) throw new TimeoutException("Fixture operation timed out");
        await task;
    }

    static async Task Drain(StreamReader reader) {
        char[] buffer = new char[2048];
        while (await reader.ReadAsync(buffer, 0, buffer.Length) > 0) { }
    }

    const int Rate = 8000, Seconds = 120, BreakAt = 70;

    static byte[] Wave() {
        var data = new byte[44 + Rate * Seconds];
        for (int i = 44; i < data.Length; i++) data[i] = 0x80;
        using (var output = new BinaryWriter(new MemoryStream(data))) {
            output.Write(Encoding.ASCII.GetBytes("RIFF")); output.Write(data.Length - 8); output.Write(Encoding.ASCII.GetBytes("WAVEfmt "));
            output.Write(16); output.Write((short)1); output.Write((short)1); output.Write(Rate); output.Write(Rate); output.Write((short)1); output.Write((short)8);
            output.Write(Encoding.ASCII.GetBytes("data")); output.Write(data.Length - 44);
        }
        return data;
    }

    // Loopback server that announces the whole file but never delivers anything after BreakAt seconds.
    static async void ServeBroken(TcpListener listener, byte[] data) {
        try {
            while (true) {
                var client = await listener.AcceptTcpClientAsync().ConfigureAwait(false);
                var ignored = Task.Run(() => {
                    try {
                        using (client)
                        using (var reader = new StreamReader(client.GetStream(), Encoding.ASCII)) {
                            int from = 0; string line;
                            while (!String.IsNullOrEmpty(line = reader.ReadLine()))
                                if (line.StartsWith("Range: bytes=", StringComparison.OrdinalIgnoreCase)) from = Int32.Parse(line.Substring(13).Split('-')[0], CultureInfo.InvariantCulture);
                            var head = Encoding.ASCII.GetBytes("HTTP/1.1 206 Partial Content\r\nContent-Type: audio/wav\r\nAccept-Ranges: bytes\r\nConnection: close\r\nContent-Length: " + (data.Length - from) +
                                "\r\nContent-Range: bytes " + from + "-" + (data.Length - 1) + "/" + data.Length + "\r\n\r\n");
                            client.GetStream().Write(head, 0, head.Length);
                            int available = 44 + Rate * BreakAt - from;
                            if (available > 0) client.GetStream().Write(data, from, available);
                            client.Client.Shutdown(SocketShutdown.Send);
                        }
                    } catch (IOException) { } catch (SocketException) { }
                });
            }
        } catch (ObjectDisposedException) { } catch (SocketException) { }
    }

    // Reads the newest sample at the moment PlaybackEnded fires, exactly as MainForm.OnEnded sees it.
    static async Task<End> PlayToEnd(Player player, string path, double start, Func<Task> act) {
        var latest = new Dictionary<string, object>();
        var result = new End();
        var ended = new TaskCompletionSource<bool>();
        Action<Dictionary<string, object>> progress = sample => { if (Json.Str(sample, "session") == player.Session) latest = sample; };
        Action<string, bool> finish = (session, prepared) => {
            if (session != player.Session) return;
            result.Raised = true;
            result.Position = Number(latest, "time-pos");
            result.Duration = Number(latest, "duration");
            result.Ending = Json.Str(latest, "ending");
            ended.TrySetResult(true);
        };
        player.Progress += progress; player.PlaybackEnded += finish;
        try {
            await Within(player.Start(new Settings(), new Media { VideoUrl = path }, true, delegate { }, start, true));
            await player.Command("set_property", "pause", false);
            await Task.Delay(300);
            await act();
            await Within(ended.Task);
        } finally { player.Progress -= progress; player.PlaybackEnded -= finish; }
        return result;
    }

    static bool Early(End end) { return RecoveryBudget.Premature(end.Position, end.Duration, false); }

    static async Task Run(string dir) {
        var wave = Wave();
        string full = Path.Combine(dir, "full.wav");
        File.WriteAllBytes(full, wave);
        var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start(); ServeBroken(listener, wave);
        string broken = "http://127.0.0.1:" + ((IPEndPoint)listener.LocalEndpoint).Port + "/broken.wav";
        string pipe = "lowtube-end-" + Guid.NewGuid().ToString("N");
        var args = new[] { "--no-config", "--load-scripts=no", "--ytdl=no", "--idle=yes", "--force-window=no", "--terminal=no", "--vo=null", "--ao=null", "--hwdec=no",
            "--input-ipc-server=" + @"\\.\pipe\" + pipe, "--script=" + Path.Combine(Paths.Root, "player", "lowtube.lua") };
        var info = new ProcessStartInfo(Paths.Tool("mpv"), Rules.Arguments(args)) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, RedirectStandardError = true, WorkingDirectory = Paths.Root };
        using (var process = new Process { StartInfo = info })
        using (var job = new ProcessJob())
        using (var timeout = new CancellationTokenSource(60000))
        using (var player = new Player()) {
            process.Start(); job.Attach(process);
            var stdout = Drain(process.StandardOutput); var stderr = Drain(process.StandardError);
            using (timeout.Token.Register(() => job.Kill())) {
                var ready = new TaskCompletionSource<bool>();
                Set(player, "process", process); Set(player, "pipe", pipe); Set(player, "activeRenderer", PlayerTuning.ProcessKey(new Settings())); Set(player, "ready", ready);
                typeof(Player).GetMethod("Listen", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(player, new object[] { pipe, process, Stopwatch.StartNew(), new Action<string>(delegate { }) });
                await Within(ready.Task);

                var end = await PlayToEnd(player, full, 50, () => player.Command("seek", 60, "relative").ContinueWith(t => player.Command("seek", 60, "relative")).Unwrap());
                Check(end.Raised && end.Position > 115 && !Early(end), "skipping past the end is a normal end, not an early EOF");
                Check(end.Ending == "True", "the last sample before the end is marked as final");
                end = await PlayToEnd(player, full, 50, () => player.Command("seek", 100, "absolute-percent+exact"));
                Check(end.Position > 115 && !Early(end), "dragging the seek bar to the end is a normal end");
                end = await PlayToEnd(player, full, 50, () => player.ApplySponsorSegments(player.Session, new[] { new SponsorSegment { Start = 50, End = 120, Category = "outro" } }));
                Check(end.Position > 115 && !Early(end), "a SponsorBlock outro that runs to the end is a normal end");
                end = await PlayToEnd(player, broken, 69, () => Task.FromResult(0));
                Check(end.Duration > 119 && end.Position > 69 && end.Position < 72 && Early(end), "a stream that breaks off is still recovered from where it stopped");
                end = await PlayToEnd(player, broken, 40, () => player.Command("seek", 90, "absolute"));
                Check(Early(end), "a seek beyond the break still counts as an early EOF");

                await Within(player.Start(new Settings(), new Media { VideoUrl = full, Title = Title }, true, delegate { }, 0, true));
                string caption = Convert.ToString(await player.Command("expand-text", Convert.ToString(await player.Command("get_property", "title"))));
                Check(caption == "LowTube — " + Title, "mpv shows the video title in the window caption literally");

                int next = 0, stopped = 0; bool finished = false;
                player.NextRequested += () => next++; player.Stopped += () => stopped++; player.PlaybackEnded += (session, prepared) => finished = true;
                var chapters = new List<ChapterEntry> { new ChapterEntry { Start = 0, End = 60, Title = "One" }, new ChapterEntry { Start = 60, End = 120, Title = "Two" } };
                await Within(player.Start(new Settings(), new Media { VideoUrl = full, Chapters = chapters }, false, delegate { }, 20, true));
                string owner = player.Session;
                await player.Command("keypress", "PGUP"); await Task.Delay(300);
                Check(Convert.ToInt32(await player.Command("get_property", "chapter")) == 1 && next == 0, "next chapter still moves to the following chapter");
                await player.Command("keypress", "PGUP"); await Task.Delay(300);
                await player.Command("script-message", "lowtube-next-chapter"); await Task.Delay(300);
                Check(player.Running && player.Session == owner && !finished && stopped == 0 && Object.Equals(await player.Command("get_property", "idle-active"), false),
                    "next chapter in the last chapter keeps the video playing");
                Check(next == 2, "next chapter in the last chapter asks the queue for the next video");
                listener.Stop(); player.Dispose(); job.Kill(); await stdout; await stderr;
            }
        }
    }

    const string Title = "Bash ${HOME} $$$ ${path}";

    static int Main() {
        string dir = Path.Combine(Path.GetTempPath(), "lowtube-end-fixture-" + Guid.NewGuid().ToString("N"));
        typeof(Paths).GetField("Data").SetValue(null, dir);
        Directory.CreateDirectory(dir);
        Environment.SetEnvironmentVariable("TEMP", dir); Environment.SetEnvironmentVariable("TMP", dir);
        try {
            var launch = Player.BuildArgs(new Settings(), new Media { VideoUrl = "https://example.invalid/", Title = Title }, false, "pipe");
            Check(launch.Contains("--force-media-title=" + Title) && !launch.Any(x => x.StartsWith("--title=") && x.Contains("Bash")), "video titles never become an mpv property template");
            if (Paths.FindTool("mpv") == null) { Console.WriteLine("INFO: bundled mpv not found; playback end checks not run"); return 0; }
            var context = new TestContext();
            SynchronizationContext.SetSynchronizationContext(context);
            context.Pump(Run(dir));
            Console.WriteLine("TOTAL: " + count + " playback end checks passed");
            return 0;
        } catch (Exception e) { Console.Error.WriteLine(e); return 1; }
        finally {
            SynchronizationContext.SetSynchronizationContext(null);
            // The chapter folder marker stays locked until this process exits.
            try { Directory.Delete(dir, true); } catch (IOException) { } catch (UnauthorizedAccessException) { }
        }
    }
}
