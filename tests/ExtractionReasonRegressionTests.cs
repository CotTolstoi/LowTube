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
            else if (action == "refresh") ((Task<Dictionary<string, object>>)typeof(Backend).GetMethod("RefreshPlayback", Hidden).Invoke(backend,
                new object[] { Url, false, new Dictionary<string, object> { { "availability", "public" } }, CancellationToken.None, null })).GetAwaiter().GetResult();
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

    static void UnavailableVideosNameTheReason() {
        const string empty = "{\"id\":\"aaaaaaaaaaa\",\"title\":\"youtube video #aaaaaaaaaaa\",\"formats\":[]}", none = "No video formats found!", requested = "Requested format is not available. Use --list-formats for a list of available formats";
        const string region = "Video unavailable. The uploader has not made this video available in your country";
        foreach (string action in new[] { "play", "audio", "download" }) {
            Check(Failure(action, 0, empty, "[debug] Command-line config: []", "[youtube] Extracting URL: " + Url, "[youtube] aaaaaaaaaaa: Downloading webpage", "WARNING: [youtube] This video is unavailable",
                "WARNING: " + none, "[debug] Sort order", "WARNING: " + requested) == "This video is unavailable", "a removed video names the reason from yt-dlp (" + action + ")");
            Check(extractions == (action == "play" ? 2 : 1), "a removed video is not extracted again without need (" + action + ")");
            Check(Failure(action, 0, empty, "[youtube] " + region, none, requested) == region, "a region-blocked video names the reason from the worker (" + action + ")");
        }
        Check(Failure("download", 0, empty, "WARNING: [youtube] No supported JavaScript runtime could be found.", "WARNING: [youtube] " + region, "WARNING: [youtube] aaaaaaaaaaa: Some web client https formats have been skipped",
            "WARNING: [youtube] Skipping unsupported client \"x\"", "WARNING: " + none, "WARNING: [youtube] Late note") == region, "notes about the extraction itself do not hide the reason");
        Check(Failure("download", 0, empty, "WARNING: [youtube] aaaaaaaaaaa: This video is DRM protected", "WARNING: " + none) == "This video is DRM protected.", "a DRM-protected video is named as such");
        Check(Failure("download", 0, empty, "WARNING: [youtube] aaaaaaaaaaa: Some web client https formats have been skipped", "WARNING: " + none) == "", "extraction notes alone are not shown as a reason");
        Check(Failure("play", 0, empty, "WARNING: " + none).StartsWith("yt-dlp returned no usable video stream"), "without a reason the general explanation stays");
        Check(Failure("download", 0, empty, "WARNING: [youtube] Sign in to confirm your age. This video may be inappropriate for some users", "WARNING: " + none) == "Connect a browser session in Account first.", "sign-in advice still comes first");
        Check(Failure("refresh", 0, empty, "WARNING: [youtube] Video unavailable. Playback on other websites has been disabled by the video owner", "WARNING: " + none).StartsWith("yt-dlp returned no usable video stream"),
            "the embedded retry after a failed stream does not blame the video owner");
        string audioOnly = empty.Replace("[]", "[{\"format_id\":\"140\",\"vcodec\":\"none\",\"acodec\":\"mp4a.40.2\",\"ext\":\"m4a\",\"protocol\":\"https\",\"url\":\"https://example.invalid/a\"}]");
        Check(Failure("download", 0, audioOnly, "WARNING: [youtube] This video is unavailable") == "" && Failure("audio", 0, audioOnly, "WARNING: [youtube] This video is unavailable") == "", "a video that has only sound can still be opened");
    }

    sealed class ToolStubs : IDisposable {
        readonly List<string> files = new List<string>(), folders = new List<string>();
        readonly FileStream turn;
        // Several suites run at once and share these files: one must not delete what another still uses.
        static FileStream Turn() {
            string file = Path.Combine(Path.GetTempPath(), "lowtube-tool-stubs-" + Paths.Root.ToLowerInvariant().GetHashCode().ToString("x8"));
            for (int wait = 0; ; wait++) {
                try { return new FileStream(file, FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None, 1, FileOptions.DeleteOnClose); }
                catch (IOException) { if (wait >= 2400) throw; } catch (UnauthorizedAccessException) { if (wait >= 2400) throw; }
                System.Threading.Thread.Sleep(50);
            }
        }
        public ToolStubs() {
            turn = Turn();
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
            turn.Dispose();
        }
    }

    public static int Main() {
        using (new ToolStubs()) {
            try {
                L.Set("en");
                VerboseFailuresNameTheReason();
                UnavailableVideosNameTheReason();
                Console.WriteLine("TOTAL: " + count + " extraction reason checks passed");
                return 0;
            } catch (Exception e) {
                Console.Error.WriteLine(e);
                return 1;
            } finally { Backend.ClearMetadataCache(); }
        }
    }
}
