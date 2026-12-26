using System;
using System.Collections.Generic;
using System.IO;
using System.Reflection;
using System.Runtime.Serialization;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using LowTube;

// Offline: extraction and Stage 0 are stubs, and the form is never constructed or shown.
static class PrefetchJoinRegressionTests {
    const BindingFlags Hidden = BindingFlags.Instance | BindingFlags.Static | BindingFlags.NonPublic;
    const string Url = "https://www.youtube.com/watch?v=AAAAAAAAAAA";
    const string OtherUrl = "https://www.youtube.com/watch?v=BBBBBBBBBBB";
    const string Formats = "{\"id\":\"AAAAAAAAAAA\",\"title\":\"T\",\"availability\":\"public\",\"formats\":[{\"format_id\":\"137\",\"vcodec\":\"avc1.640028\",\"acodec\":\"none\",\"width\":1920,\"height\":1080,\"fps\":30,\"protocol\":\"https\",\"url\":\"https://example.invalid/v\"},{\"format_id\":\"140\",\"vcodec\":\"none\",\"acodec\":\"mp4a.40.2\",\"ext\":\"m4a\",\"protocol\":\"https\",\"url\":\"https://example.invalid/a\"}]}";

    static void Check(bool condition, string label) {
        if (!condition) throw new Exception("FAIL: " + label);
        Console.WriteLine("PASS: " + label);
    }
    static void Settle(Task task, string label) {
        if (!task.Wait(10000)) throw new TimeoutException(label + " did not settle");
    }

    sealed class RawBridge<TUse> {
        readonly Func<CancellationToken, Task<RunResult>> run;
        public RawBridge(Func<CancellationToken, Task<RunResult>> run) { this.run = run; }
        public Task<RunResult> Invoke(string url, bool embedded, bool noJs, List<string> args, TUse use, CancellationToken ct) { return run(ct); }
    }
    sealed class SkipBridge<TResult> {
        readonly Task gate;
        public SkipBridge(Task gate) { this.gate = gate; }
        public async Task<TResult> Invoke(string url, CancellationToken ct) {
            await gate;
            return (TResult)typeof(TResult).GetMethod("Skip", BindingFlags.Public | BindingFlags.Static).Invoke(null, null);
        }
    }
    static void Override(Backend backend, string field, Type bridge, Type argument, object value) {
        var target = typeof(Backend).GetField(field, Hidden);
        var closed = bridge.MakeGenericType(argument);
        target.SetValue(backend, Delegate.CreateDelegate(target.FieldType, Activator.CreateInstance(closed, value), closed.GetMethod("Invoke")));
    }
    static Backend CreateBackend(Func<CancellationToken, Task<RunResult>> raw, Task stage0) {
        var backend = new Backend(new Settings { Height = 1080 });
        typeof(Backend).GetField("HasSavedSessionOverride", Hidden).SetValue(backend, (Func<bool>)(() => false));
        typeof(Backend).GetField("SavedSessionStampOverride", Hidden).SetValue(backend, (Func<string>)(() => "none"));
        var assembly = typeof(Backend).Assembly;
        Override(backend, "RawExtractorOverride", typeof(RawBridge<>), assembly.GetType("LowTube.GuestExtractor").GetNestedType("Use", BindingFlags.NonPublic), raw);
        Override(backend, "Stage0Override", typeof(SkipBridge<>), assembly.GetType("LowTube.Stage0Result"), stage0);
        return backend;
    }

    static MainForm form;
    static FieldInfo Preload(string name) { return typeof(MainForm).GetField(name, Hidden); }
    static CancellationTokenSource Select(string id) {
        var own = new CancellationTokenSource();
        Preload("selectionPreload").SetValue(form, own);
        Preload("selectionPreloadId").SetValue(form, id);
        return own;
    }
    static Task Release(string url, bool audio, Task resolution) {
        return (Task)typeof(MainForm).GetMethod("ReleaseSelectedPreload", Hidden).Invoke(form, new object[] { url, audio, resolution });
    }

    static void PlayJoinsPrefetchAfterStage0Miss() {
        Backend.ClearMetadataCache();
        int extractions = 0, cancelled = 0;
        var entered = new ManualResetEventSlim();
        var extraction = new TaskCompletionSource<RunResult>();
        var stage0 = new TaskCompletionSource<bool>();
        Func<CancellationToken, Task<RunResult>> raw = async ct => {
            Interlocked.Increment(ref extractions);
            entered.Set();
            var stopped = new TaskCompletionSource<RunResult>();
            using (ct.Register(delegate { Interlocked.Increment(ref cancelled); stopped.TrySetCanceled(); }))
                return await await Task.WhenAny(extraction.Task, stopped.Task);
        };
        var backend = CreateBackend(raw, stage0.Task);
        var own = Select("AAAAAAAAAAA");
        var prefetch = (Task)typeof(Backend).GetMethod("PrimePlayback", Hidden).Invoke(CreateBackend(raw, stage0.Task), new object[] { Url, own.Token, false });
        if (!entered.Wait(5000)) throw new TimeoutException("prefetch did not start");

        var resolution = (Task<Dictionary<string, object>>)typeof(Backend).GetMethod("ResolvePlayback", Hidden).Invoke(backend, new object[] { Url, false, CancellationToken.None, null, false, true, false });
        var release = Release(Url, false, resolution);
        Check(cancelled == 0 && !own.IsCancellationRequested, "Play keeps the same video's prefetch running while Stage 0 is pending");
        stage0.SetResult(true);
        Thread.Sleep(100);
        extraction.SetResult(new RunResult { Code = 0, Output = Formats, Error = "" });
        Settle(resolution, "resolution");
        Settle(release, "release");
        Check(extractions == 1 && cancelled == 0 && Json.Str(resolution.Result, "format_id") == "137+140", "Play joins the prefetch after a Stage 0 miss instead of extracting twice");
        Check(own.IsCancellationRequested && Preload("selectionPreload").GetValue(form) == null && Preload("selectionPreloadId").GetValue(form) == null, "prefetch waiter is released once resolution settles");
        try { prefetch.Wait(5000); } catch (AggregateException) { }
    }

    static void PrefetchIsReleasedOtherwise() {
        var pending = new TaskCompletionSource<bool>();
        var own = Select("AAAAAAAAAAA");
        Check(Release(OtherUrl, false, pending.Task).IsCompleted && own.IsCancellationRequested, "playing another video cancels the prefetch at once");
        own = Select("AAAAAAAAAAA");
        Check(Release(Url, true, pending.Task).IsCompleted && own.IsCancellationRequested, "audio playback cancels the video prefetch at once");

        own = Select("AAAAAAAAAAA");
        var release = Release(Url, false, pending.Task);
        bool held = !own.IsCancellationRequested;
        pending.SetException(new InvalidOperationException("stub"));
        Settle(release, "release after failure");
        Check(held && own.IsCancellationRequested, "failed resolution releases the prefetch without adding an error");

        pending = new TaskCompletionSource<bool>();
        own = Select("AAAAAAAAAAA");
        release = Release(Url, false, pending.Task);
        pending.SetCanceled();
        Settle(release, "release after cancellation");
        Check(own.IsCancellationRequested, "cancelled Play releases the prefetch");

        pending = new TaskCompletionSource<bool>();
        Select("AAAAAAAAAAA");
        release = Release(Url, false, pending.Task);
        var newer = Select("BBBBBBBBBBB");
        pending.SetResult(true);
        Settle(release, "release after replacement");
        Check(!newer.IsCancellationRequested && Preload("selectionPreload").GetValue(form) == newer, "a newer prefetch is not cancelled by an older Play");
    }

    static void PlayUsesRelease() {
        string source = File.ReadAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "src", "MainForm.cs"), Encoding.UTF8);
        int play = source.IndexOf("async Task Play(", StringComparison.Ordinal), end = source.IndexOf("string PlaybackDetails(", play, StringComparison.Ordinal);
        string body = source.Substring(play, end - play);
        Check(body.Contains("ReleaseSelectedPreload(url,audio,resolution)") && !body.Contains("CancelSelectedPreload("), "Play releases the prefetch through the joining helper only");
    }

    static void Main() {
        string data = Path.Combine(Path.GetTempPath(), "LowTube prefetch test " + Guid.NewGuid().ToString("N"));
        typeof(Paths).GetField("Data").SetValue(null, data);
        typeof(Paths).GetField("Root").SetValue(null, data);
        if (Paths.Data != data || Paths.Root != data) throw new Exception("test requires a disposable profile");
        form = (MainForm)FormatterServices.GetUninitializedObject(typeof(MainForm));
        GC.SuppressFinalize(form);
        try {
            // Building the extractor arguments needs these files to exist; a fresh checkout has no tools/.
            foreach (string tool in new[] { Path.Combine(data, "tools", "ffmpeg.exe"), JavaScriptRuntime.Executable }) {
                Directory.CreateDirectory(Path.GetDirectoryName(tool));
                File.WriteAllText(tool, "");
            }
            PlayJoinsPrefetchAfterStage0Miss();
            PrefetchIsReleasedOtherwise();
            PlayUsesRelease();
        } finally { if (Directory.Exists(data)) Directory.Delete(data, true); }
    }
}
