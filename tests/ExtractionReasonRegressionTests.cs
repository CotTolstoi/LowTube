using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using LowTube;

// Offline: extraction and Stage 0 are stubs returning what yt-dlp or its worker printed.
public static class ExtractionReasonRegressionTests {
    const BindingFlags Hidden = BindingFlags.Instance | BindingFlags.Static | BindingFlags.NonPublic;
    const string Id = "aaaaaaaaaaa", Url = "https://www.youtube.com/watch?v=" + Id;
    static int count, extractions;

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }

    sealed class RawBridge<TUse> {
        readonly RunResult result;
        public RawBridge(RunResult result) { this.result = result; }
        public Task<RunResult> Invoke(string url, bool embedded, bool noJs, List<string> args, TUse use, CancellationToken ct) { extractions++; return Task.FromResult(result); }
    }
    sealed class SkipBridge<TResult> {
        public SkipBridge(RunResult unused) { }
        public Task<TResult> Invoke(string url, CancellationToken ct) {
            return Task.FromResult((TResult)typeof(TResult).GetMethod("Skip", BindingFlags.Public | BindingFlags.Static).Invoke(null, null));
        }
    }
    static void Override(Backend backend, string field, Type bridge, Type argument, RunResult result) {
        var target = typeof(Backend).GetField(field, Hidden);
        var closed = bridge.MakeGenericType(argument);
        target.SetValue(backend, Delegate.CreateDelegate(target.FieldType, Activator.CreateInstance(closed, result), closed.GetMethod("Invoke")));
    }

    // The error text the user reads, or "" when the request succeeds.
    static string Failure(string action, int code, string output, params string[] stderr) {
        Backend.ClearMetadataCache();
        extractions = 0;
        var backend = new Backend(new Settings());
        var result = new RunResult { Code = code, Output = output, Error = String.Join("\n", stderr) };
        var assembly = typeof(Backend).Assembly;
        Override(backend, "RawExtractorOverride", typeof(RawBridge<>), assembly.GetType("LowTube.GuestExtractor").GetNestedType("Use", BindingFlags.NonPublic), result);
        Override(backend, "Stage0Override", typeof(SkipBridge<>), assembly.GetType("LowTube.Stage0Result"), result);
        try {
            if (action == "download") backend.Resolve(Url, false, CancellationToken.None, null, true).GetAwaiter().GetResult();
            else ((Task<Dictionary<string, object>>)typeof(Backend).GetMethod("ResolvePlayback", Hidden).Invoke(backend,
                new object[] { Url, action == "audio", CancellationToken.None, null, false, true, false })).GetAwaiter().GetResult();
            return "";
        } catch (InvalidOperationException e) { return e.Message; }
    }

    static void VerboseFailuresNameTheReason() {
        const string error = "ERROR: [youtube] aaaaaaaaaaa: Unable to download API page: connection refused";
        var dump = new[] { "[debug] Command-line config: ['--ignore-config', '--verbose']", "[debug] Encodings: locale cp1251", "WARNING: [youtube] Retrying (1/2)...",
            error, "Traceback (most recent call last):", "  File \"common.py\", line 1, in extract", "yt_dlp.utils.TransportError: connection refused", "" };
        foreach (string action in new[] { "play", "audio", "download" })
            Check(Failure(action, 1, "", dump) == error, "a failed verbose extraction shows only its error line (" + action + ")");
        Check(Failure("audio", 1, "", "ERROR: first", "[debug] x", "ERROR: second", "ERROR: first") == "ERROR: first" + Environment.NewLine + "ERROR: second", "every distinct error line is kept");
        Check(Failure("audio", 1, "", dump.Where(x => x != error).ToArray()) == "yt_dlp.utils.TransportError: connection refused", "without an error line the end of the traceback is shown");
        Check(Failure("audio", 2, "", "[debug] only", "  indented") == "yt-dlp exited with code 2", "debug output alone falls back to the exit code");
        Check(Failure("audio", 2, "") == "yt-dlp exited with code 2", "an empty failure still shows the exit code");
    }

    sealed class ToolStubs : IDisposable {
        readonly List<string> files = new List<string>(), folders = new List<string>();
        public ToolStubs() {
            if (Paths.FindTool("ffmpeg") == null) Create(Path.Combine(Paths.Root, "tools", "ffmpeg", "ffmpeg.exe"));
            if (!File.Exists(JavaScriptRuntime.Executable)) Create(JavaScriptRuntime.Executable);
        }
        void Create(string path) {
            var missing = new Stack<string>();
            for (string folder = Path.GetDirectoryName(path); !Directory.Exists(folder); folder = Path.GetDirectoryName(folder)) missing.Push(folder);
            foreach (string folder in missing) { Directory.CreateDirectory(folder); folders.Add(folder); }
            File.WriteAllBytes(path, new byte[0]);
            files.Add(path);
        }
        public void Dispose() {
            foreach (string file in files) File.Delete(file);
            for (int i = folders.Count - 1; i >= 0; i--) if (Directory.GetFileSystemEntries(folders[i]).Length == 0) Directory.Delete(folders[i]);
        }
    }

    public static int Main() {
        using (new ToolStubs()) {
            try {
                L.Set("en");
                VerboseFailuresNameTheReason();
                Console.WriteLine("TOTAL: " + count + " extraction reason checks passed");
                return 0;
            } catch (Exception e) {
                Console.Error.WriteLine(e);
                return 1;
            } finally { Backend.ClearMetadataCache(); }
        }
    }
}
