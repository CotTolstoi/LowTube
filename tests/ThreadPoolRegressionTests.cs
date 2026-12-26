using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using LowTube;

static class ThreadPoolRegressionTests {
    static void Check(bool condition, string label) {
        if (!condition) throw new Exception("FAIL: " + label);
        Console.WriteLine("PASS: " + label);
    }

    static Process Reader() {
        return Process.Start(new ProcessStartInfo(Assembly.GetExecutingAssembly().Location, "--idle") {
            UseShellExecute = false, CreateNoWindow = true, RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true });
    }

    static int Main(string[] args) {
        if (args.Length == 1 && args[0] == "--idle") { Console.In.ReadToEnd(); return 0; }
        if (args.Length == 1 && args[0] == "--run") { Run(); return 0; }
        // The runtime sizes its pool from the affinity it starts with, and children inherit ours.
        using (var self = Process.GetCurrentProcess()) {
            long all = self.ProcessorAffinity.ToInt64(), first = all & -all, rest = all & ~first;
            self.ProcessorAffinity = new IntPtr(first | (rest & -rest));
        }
        using (var child = Process.Start(new ProcessStartInfo(Assembly.GetExecutingAssembly().Location, "--run") { UseShellExecute = false })) {
            if (!child.WaitForExit(60000)) { child.Kill(); throw new TimeoutException("thread pool scenario hung"); }
            return child.ExitCode;
        }
    }

    static void Run() {
        int workers, io;
        ThreadPool.GetMinThreads(out workers, out io);
        Check(workers <= 2, "scenario starts with the default pool of a 2-CPU PC");
        var reserve = typeof(Program).GetMethod("ReserveWorkerThreads", BindingFlags.Static | BindingFlags.NonPublic);
        if (reserve != null) reserve.Invoke(null, null);

        using (var player = Reader())
        using (var worker = Reader())
        using (var release = new ManualResetEventSlim()) {
            try {
                // Same shape as the idle mpv (two drains) and the warm extractor (one).
                var drains = new Task[] { player.StandardOutput.ReadLineAsync(), player.StandardError.ReadLineAsync() };
                worker.BeginErrorReadLine();
                // 4 thumbnail and 4 avatar requests block one worker each.
                for (int i = 0; i < 8; i++) Task.Run(() => release.Wait(20000));
                Thread.Sleep(50);
                var clock = Stopwatch.StartNew();
                bool ran = Task.Run(delegate { }).Wait(500);
                Check(ran && !drains[0].IsCompleted && !drains[1].IsCompleted,
                    "queued work starts promptly behind pipe readers and image requests (" + clock.ElapsedMilliseconds + " ms)");
            } finally {
                release.Set();
                player.StandardInput.Close();
                worker.StandardInput.Close();
                player.WaitForExit(5000);
                worker.WaitForExit(5000);
            }
        }

        int raised, ioAfter;
        ThreadPool.GetMinThreads(out raised, out ioAfter);
        Check(raised >= 16 && ioAfter == io, "worker minimum raised without touching I/O threads");
        ThreadPool.SetMinThreads(40, io);
        reserve.Invoke(null, null);
        ThreadPool.GetMinThreads(out raised, out ioAfter);
        Check(raised == 40, "a higher existing worker minimum is kept");

        string source = File.ReadAllText(Path.Combine(Paths.Root, "src", "MainForm.cs"), Encoding.UTF8);
        int main = source.IndexOf("public static void Main(string[] args)", StringComparison.Ordinal);
        int call = source.IndexOf("ReserveWorkerThreads();", main, StringComparison.Ordinal);
        Check(call > main && call < source.IndexOf("new MainForm()", main, StringComparison.Ordinal), "Main reserves worker threads before the window exists");
    }
}
