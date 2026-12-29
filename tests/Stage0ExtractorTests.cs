using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using LowTube;

public static class Stage0ExtractorTests {
    static int count;
    static readonly Assembly Asm = typeof(Backend).Assembly;
    static readonly Type ExtractorType = Asm.GetType("LowTube.Stage0Extractor");
    static readonly Type RequestType = Asm.GetType("LowTube.Stage0Request");
    static readonly Type ResponseType = Asm.GetType("LowTube.Stage0Response");
    static readonly Type ResultType = Asm.GetType("LowTube.Stage0Result");
    static readonly Type FailureEnum = Asm.GetType("LowTube.Stage0Failure");
    static readonly Type BackendType = typeof(Backend);

    static readonly MethodInfo BuildRequestMethod = ExtractorType.GetMethod("BuildRequest", BindingFlags.Static | BindingFlags.NonPublic, null, new[] { typeof(string) }, null);
    static readonly MethodInfo IsValidVisitorMethod = ExtractorType.GetMethod("IsValidVisitorData", BindingFlags.Static | BindingFlags.NonPublic);
    static readonly MethodInfo GetCachedVisitorMethod = ExtractorType.GetMethod("GetCachedVisitorData", BindingFlags.Static | BindingFlags.NonPublic);
    static readonly MethodInfo ClearVisitorMethod = ExtractorType.GetMethod("ClearVisitorData", BindingFlags.Static | BindingFlags.NonPublic);
    static readonly MethodInfo ExtractAsyncMethod = ExtractorType.GetMethod("ExtractAsync", BindingFlags.Static | BindingFlags.NonPublic);
    static readonly MethodInfo ResolvePlaybackMethod = BackendType.GetMethod("ResolvePlayback", BindingFlags.Instance | BindingFlags.NonPublic);
    static readonly MethodInfo IsStage0Method = BackendType.GetMethod("IsStage0", BindingFlags.Static | BindingFlags.NonPublic);
    static readonly MethodInfo IsGuestFastMethod = BackendType.GetMethod("IsGuestFast", BindingFlags.Static | BindingFlags.NonPublic);
    static readonly MethodInfo IsBreakerOpenMethod = BackendType.GetMethod("IsStage0BreakerOpen", BindingFlags.Static | BindingFlags.NonPublic);
    static readonly MethodInfo RecordOpenMethod = BackendType.GetMethod("RecordStreamOpenResult", BindingFlags.Static | BindingFlags.NonPublic);
    static readonly MethodInfo CacheKeyMethod = BackendType.GetMethod("CacheKey", BindingFlags.Instance | BindingFlags.NonPublic);
    static readonly FieldInfo MetadataField = BackendType.GetField("metadata", BindingFlags.Static | BindingFlags.NonPublic);
    static readonly FieldInfo Stage0ClockField = BackendType.GetField("Stage0Clock", BindingFlags.Static | BindingFlags.NonPublic);
    static readonly FieldInfo GuestFastFailuresField = BackendType.GetField("guestFastOpenFailures", BindingFlags.Static | BindingFlags.NonPublic);

    const string VideoId = "rMW2sfAWIJU";
    const string VideoUrl = "https://www.youtube.com/watch?v=" + VideoId;

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }

    static async Task<Exception> Error(Func<Task> action) {
        try { await action(); } catch (Exception e) { return e; }
        throw new Exception("Expected failure");
    }

    static bool IsStage0(Dictionary<string, object> info) { return (bool)IsStage0Method.Invoke(null, new object[] { info }); }
    static bool IsGuestFast(Dictionary<string, object> info) { return (bool)IsGuestFastMethod.Invoke(null, new object[] { info }); }
    static bool IsBreakerOpen() { return (bool)IsBreakerOpenMethod.Invoke(null, null); }
    static void RecordOpen(Dictionary<string, object> info, bool ok) { RecordOpenMethod.Invoke(null, new object[] { info, ok }); }
    static int GuestFastFailures() { return (int)GuestFastFailuresField.GetValue(null); }
    static FormatCache Cache() { return (FormatCache)MetadataField.GetValue(null); }
    static string GetFailure(object result) { return Convert.ToString(ResultType.GetField("Failure").GetValue(result)); }
    static bool GetOk(object result) { return (bool)ResultType.GetProperty("Ok").GetValue(result, null); }
    static Dictionary<string, object> GetRoot(object result) { return (Dictionary<string, object>)ResultType.GetField("Root").GetValue(result); }
    static object FailResult(string failureName, string authReason = "") {
        object val = Enum.Parse(FailureEnum, failureName);
        return ResultType.GetMethod("Fail", BindingFlags.Public | BindingFlags.Static).Invoke(null, new object[] { val, authReason });
    }
    static object SuccessResult(Dictionary<string, object> root, int bytes) {
        return ResultType.GetMethod("Success", BindingFlags.Public | BindingFlags.Static).Invoke(null, new object[] { root, bytes });
    }

    static MethodInfo FindMapPlayer() {
        foreach (var m in ExtractorType.GetMethods(BindingFlags.Static | BindingFlags.NonPublic)) {
            if (m.Name == "MapPlayerResponse" && m.GetParameters().Length == 2) return m;
        }
        throw new MissingMethodException("MapPlayerResponse(string,string)");
    }

    static object MapPlayer(string id, string json) {
        return FindMapPlayer().Invoke(null, new object[] { id, json });
    }

    static string MakeValidPlayerJson(bool includeHls = true, bool include1080 = true, bool includeCipher = false, bool isLiveContent = false, bool isLive = false, bool isUpcoming = false) {
        string adaptive1080 = include1080
            ? ",{\"itag\":137,\"url\":\"https://rr1.googlevideo.com/videoplayback?expire=2000000000&itag=137\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.640028\\\"\",\"width\":1920,\"height\":1080,\"fps\":30,\"bitrate\":4000000,\"qualityLabel\":\"1080p\",\"contentLength\":\"50000000\"}"
            : "";
        string cipherFmt = includeCipher
            ? ",{\"itag\":137,\"signatureCipher\":\"s=ABC&sp=sig&url=https://rr1.googlevideo.com/videoplayback\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.640028\\\"\",\"width\":1920,\"height\":1080,\"fps\":30,\"bitrate\":4000000,\"qualityLabel\":\"1080p\"}"
            : "";
        string hls = includeHls ? ",\"hlsManifestUrl\":\"https://manifest.googlevideo.com/api/manifest/hls_variant/test.m3u8\"" : "";
        return "{"
            + "\"playabilityStatus\":{\"status\":\"OK\"},"
            + "\"videoDetails\":{"
            + "\"videoId\":\"" + VideoId + "\","
            + "\"title\":\"Stage 0 VOD\","
            + "\"author\":\"Test Channel\","
            + "\"channelId\":\"UC1234567890123456789012\","
            + "\"lengthSeconds\":\"185\","
            + "\"isLive\":" + (isLive ? "true" : "false") + ","
            + "\"isLiveContent\":" + (isLiveContent ? "true" : "false") + ","
            + "\"isUpcoming\":" + (isUpcoming ? "true" : "false")
            + "},"
            + "\"streamingData\":{"
            + "\"formats\":["
            + "{\"itag\":18,\"url\":\"https://rr1.googlevideo.com/videoplayback?expire=2000000000&itag=18\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.42001E, mp4a.40.2\\\"\",\"width\":640,\"height\":360,\"fps\":30,\"bitrate\":500000,\"qualityLabel\":\"360p\"}"
            + "],"
            + "\"adaptiveFormats\":["
            + "{\"itag\":140,\"url\":\"https://rr1.googlevideo.com/videoplayback?expire=2000000000&itag=140\",\"mimeType\":\"audio/mp4; codecs=\\\"mp4a.40.2\\\"\",\"bitrate\":128000,\"audioQuality\":\"AUDIO_QUALITY_MEDIUM\",\"contentLength\":\"3000000\"},"
            + "{\"itag\":139,\"url\":\"https://rr1.googlevideo.com/videoplayback?expire=2000000000&itag=139\",\"mimeType\":\"audio/mp4; codecs=\\\"mp4a.40.2\\\"\",\"bitrate\":48000,\"audioQuality\":\"AUDIO_QUALITY_LOW\",\"contentLength\":\"1000000\"},"
            + "{\"itag\":251,\"url\":\"https://rr1.googlevideo.com/videoplayback?expire=2000000000&itag=251\",\"mimeType\":\"audio/webm; codecs=\\\"opus\\\"\",\"bitrate\":160000,\"audioQuality\":\"AUDIO_QUALITY_MEDIUM\"}"
            + adaptive1080 + cipherFmt
            + "]" + hls
            + "}}";
    }

    static string MakeCipherOnlyPlayerJson() {
        return "{"
            + "\"playabilityStatus\":{\"status\":\"OK\"},"
            + "\"videoDetails\":{\"videoId\":\"" + VideoId + "\",\"title\":\"Cipher\",\"isLive\":false,\"isLiveContent\":false},"
            + "\"streamingData\":{\"adaptiveFormats\":["
            + "{\"itag\":137,\"signatureCipher\":\"s=SECRET&url=https://rr1.googlevideo.com/videoplayback\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.640028\\\"\",\"width\":1920,\"height\":1080,\"fps\":30},"
            + "{\"itag\":140,\"cipher\":\"s=SECRET2&url=https://rr1.googlevideo.com/videoplayback\",\"mimeType\":\"audio/mp4; codecs=\\\"mp4a.40.2\\\"\",\"bitrate\":128000}"
            + "]}}";
    }

    static Backend CreateBackend(
        Settings cfg,
        bool hasSaved,
        string stamp,
        Func<string, CancellationToken, Task<object>> stage0Handler,
        Func<bool, bool, List<string>, string, RunResult> workerHandler,
        StartupTrace.Attempt trace = null) {
        var b = new Backend(cfg, trace);
        BackendType.GetField("HasSavedSessionOverride", BindingFlags.Instance | BindingFlags.NonPublic).SetValue(b, (Func<bool>)(() => hasSaved));
        BackendType.GetField("SavedSessionStampOverride", BindingFlags.Instance | BindingFlags.NonPublic).SetValue(b, (Func<string>)(() => stamp));

        var rawField = BackendType.GetField("RawExtractorOverride", BindingFlags.Instance | BindingFlags.NonPublic);
        var useType = Asm.GetType("LowTube.GuestExtractor").GetNestedType("Use", BindingFlags.NonPublic);
        var workerHelper = typeof(WorkerBridge<>).MakeGenericType(useType);
        var workerBridge = Activator.CreateInstance(workerHelper, workerHandler);
        rawField.SetValue(b, Delegate.CreateDelegate(rawField.FieldType, workerBridge, workerHelper.GetMethod("Invoke")));

        var stage0Field = BackendType.GetField("Stage0Override", BindingFlags.Instance | BindingFlags.NonPublic);
        var stage0Helper = typeof(Stage0Bridge<>).MakeGenericType(ResultType);
        var stage0Bridge = Activator.CreateInstance(stage0Helper, stage0Handler);
        stage0Field.SetValue(b, Delegate.CreateDelegate(stage0Field.FieldType, stage0Bridge, stage0Helper.GetMethod("Invoke")));
        return b;
    }

    static Func<string, CancellationToken, Task<object>> MakeTransport(Func<object, CancellationToken, Task<object>> send) {
        var helperType = typeof(TransportBridge<,>).MakeGenericType(RequestType, ResponseType);
        var bridge = Activator.CreateInstance(helperType, send);
        var delegateType = typeof(Func<,,>).MakeGenericType(RequestType, typeof(CancellationToken), typeof(Task<>).MakeGenericType(ResponseType));
        var del = Delegate.CreateDelegate(delegateType, bridge, helperType.GetMethod("Invoke"));
        return (url, ct) => {
            var task = (Task)ExtractAsyncMethod.Invoke(null, new object[] { url, ct, del });
            return UnwrapTask(task);
        };
    }

    static async Task<object> UnwrapTask(Task task) {
        await task;
        return task.GetType().GetProperty("Result").GetValue(task, null);
    }

    static object MakeResponse(int statusCode, string body) {
        var r = Activator.CreateInstance(ResponseType);
        ResponseType.GetField("StatusCode").SetValue(r, statusCode);
        ResponseType.GetField("Body").SetValue(r, body);
        return r;
    }

    static async Task<Dictionary<string, object>> CallResolvePlayback(Backend b, string url, bool audio = false, bool fresh = false, bool allowGuestFast = true, bool knownLive = false) {
        return await (Task<Dictionary<string, object>>)ResolvePlaybackMethod.Invoke(b, new object[] { url, audio, CancellationToken.None, null, fresh, allowGuestFast, knownLive });
    }

    sealed class WorkerBridge<TUse> {
        readonly Func<bool, bool, List<string>, string, RunResult> fn;
        public WorkerBridge(Func<bool, bool, List<string>, string, RunResult> fn) { this.fn = fn; }
        public Task<RunResult> Invoke(string url, bool embedded, bool noJs, List<string> args, TUse use, CancellationToken ct) {
            return Task.FromResult(fn(embedded, noJs, args, Convert.ToString(use)));
        }
    }

    sealed class Stage0Bridge<TResult> {
        readonly Func<string, CancellationToken, Task<object>> fn;
        public Stage0Bridge(Func<string, CancellationToken, Task<object>> fn) { this.fn = fn; }
        public async Task<TResult> Invoke(string url, CancellationToken ct) {
            object res = await fn(url, ct);
            return (TResult)res;
        }
    }

    sealed class TransportBridge<TReq, TResp> {
        readonly Func<object, CancellationToken, Task<object>> fn;
        public TransportBridge(Func<object, CancellationToken, Task<object>> fn) { this.fn = fn; }
        public async Task<TResp> Invoke(TReq req, CancellationToken ct) {
            object resp = await fn(req, ct);
            return (TResp)resp;
        }
    }

    sealed class ToolStubs : IDisposable {
        readonly List<string> createdFiles = new List<string>();
        readonly List<string> createdDirs = new List<string>();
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
            if (Paths.FindTool("ffmpeg") == null) EnsureStub(Path.Combine(Paths.Root, "tools", "ffmpeg", "ffmpeg.exe"));
            if (!File.Exists(JavaScriptRuntime.Executable)) EnsureStub(JavaScriptRuntime.Executable);
        }
        void EnsureStub(string path) {
            if (File.Exists(path)) return;
            var missingDirs = new List<string>();
            string dir = Path.GetDirectoryName(path);
            while (!String.IsNullOrEmpty(dir) && !Directory.Exists(dir)) {
                missingDirs.Add(dir);
                dir = Path.GetDirectoryName(dir);
            }
            for (int i = missingDirs.Count - 1; i >= 0; i--) {
                Directory.CreateDirectory(missingDirs[i]);
                createdDirs.Add(missingDirs[i]);
            }
            File.WriteAllBytes(path, new byte[0]);
            createdFiles.Add(path);
        }
        public void Dispose() {
            for (int i = createdFiles.Count - 1; i >= 0; i--) {
                try { if (File.Exists(createdFiles[i])) File.Delete(createdFiles[i]); } catch { }
            }
            for (int i = createdDirs.Count - 1; i >= 0; i--) {
                try { if (Directory.Exists(createdDirs[i]) && Directory.GetFileSystemEntries(createdDirs[i]).Length == 0) Directory.Delete(createdDirs[i]); } catch { }
            }
            turn.Dispose();
        }
    }

    public static int Main() {
        using (new ToolStubs()) {
            try {
                Run().GetAwaiter().GetResult();
                Console.WriteLine("TOTAL: " + count + " stage0 checks passed");
                return 0;
            } catch (Exception e) {
                Console.Error.WriteLine(e);
                return 1;
            } finally {
                Stage0ClockField.SetValue(null, (Func<DateTime>)(() => DateTime.UtcNow));
                Backend.ClearMetadataCache();
            }
        }
    }

    static async Task Run() {
        L.Set("en");

        // 1. Binary compatibility: exact 5-arg CLR signature of Backend.Resolve
        var resolve5 = BackendType.GetMethod("Resolve", new[] { typeof(string), typeof(bool), typeof(CancellationToken), typeof(Action<string>), typeof(bool) });
        Check(resolve5 != null && resolve5.ReturnType == typeof(Task<Dictionary<string, object>>), "Backend.Resolve 5-argument CLR signature preserved");

        // 2. Request payload & headers contract (VISIONOS, zero cookies/auth, timeout <= 2500ms, cap <= 4 MiB)
        var req = BuildRequestMethod.Invoke(null, new object[] { VideoId });
        string reqUrl = (string)RequestType.GetField("Url").GetValue(req);
        string reqBody = (string)RequestType.GetField("Body").GetValue(req);
        var reqHeaders = (Dictionary<string, string>)RequestType.GetField("Headers").GetValue(req);
        int reqTimeout = (int)RequestType.GetField("TimeoutMs").GetValue(req);
        int reqCap = (int)RequestType.GetField("MaxResponseBytes").GetValue(req);
        var parsedBody = Json.Object(reqBody);
        var clientObj = InnerTubeJson.Map(InnerTubeJson.At(parsedBody, "context", "client"));
        Check(reqUrl == "https://www.youtube.com/youtubei/v1/player?prettyPrint=false", "Stage 0 targets HTTPS /youtubei/v1/player endpoint");
        Check(Json.Str(parsedBody, "videoId") == VideoId && Json.Str(parsedBody, "contentCheckOk") == "True" && Json.Str(parsedBody, "racyCheckOk") == "True", "Stage 0 request includes videoId and checkOk flags");
        Check(Json.Str(clientObj, "clientName") == "VISIONOS" && Json.Str(clientObj, "clientVersion") == "1.02", "Stage 0 request uses VISIONOS 1.02 client payload");
        Check(reqHeaders["X-YouTube-Client-Name"] == "101" && !reqHeaders.ContainsKey("Cookie") && !reqHeaders.ContainsKey("Authorization"), "Stage 0 headers set client ID 101 with zero cookies/auth");
        Check(reqTimeout > 0 && reqTimeout <= 2500 && reqCap > 0 && reqCap <= 4 * 1024 * 1024, "Stage 0 enforces timeout <= 2500 ms and response cap <= 4 MiB");

        // 3. Valid adaptive + muxed + hlsManifestUrl mapping, explicit acodec/vcodec="none", audio bitrate order, FormatPicker selection
        var validMapped = MapPlayer(VideoId, MakeValidPlayerJson(true, true, true));
        Check(GetOk(validMapped), "Stage 0 maps valid player response with mixed direct + ciphered formats");
        var root = GetRoot(validMapped);
        var formats = Json.Items(root, "formats").ToList();
        var v137 = formats.First(f => Json.Str(f, "format_id") == "137");
        var a140 = formats.First(f => Json.Str(f, "format_id") == "140");
        var a139 = formats.First(f => Json.Str(f, "format_id") == "139");
        var m18 = formats.First(f => Json.Str(f, "format_id") == "18");
        Check(Json.Str(v137, "acodec") == "none" && Json.Str(v137, "vcodec") == "avc1.640028", "adaptive video-only format explicitly sets acodec=\"none\"");
        Check(Json.Str(a140, "vcodec") == "none" && Json.Str(a140, "ext") == "m4a" && Json.Str(a140, "acodec") == "mp4a.40.2", "adaptive audio-only format explicitly sets vcodec=\"none\" and ext=\"m4a\"");
        Check(Json.Str(m18, "vcodec") == "avc1.42001E" && Json.Str(m18, "acodec") == "mp4a.40.2", "muxed format preserves both video and audio codecs");
        Check(formats.IndexOf(a139) < formats.IndexOf(a140), "audio formats sorted ascending by bitrate so FormatPicker selects 140 over 139");
        var isHlsMethod = typeof(FormatPicker).GetMethod("IsHls", BindingFlags.Static | BindingFlags.NonPublic);
        var selectMethod = typeof(FormatPicker).GetMethod("Select", BindingFlags.Static | BindingFlags.NonPublic);
        var satisfiesMethod = typeof(FormatPicker).GetMethod("GuestFastSatisfiesTarget", BindingFlags.Static | BindingFlags.NonPublic);
        Check(Json.Str(root, "hls_manifest_url").StartsWith("https://manifest.googlevideo.com/", StringComparison.Ordinal) && !formats.Any(f => (bool)isHlsMethod.Invoke(null, new object[] { f })), "hlsManifestUrl kept as metadata without inventing HLS formats");

        var cfg1080 = new Settings { Height = 1080, H264 = true, Fps30 = true, AutoRecover = true, Auth = "saved", AuthMedia = false };
        var selected = (Dictionary<string, object>)selectMethod.Invoke(null, new object[] { root, cfg1080, false, false, false, false });
        Check(Json.Str(selected, "format_id") == "137+140", "FormatPicker selects 137+140 from mapped Stage 0 metadata");
        Check((bool)satisfiesMethod.Invoke(null, new object[] { root, Json.Items(selected, "requested_formats").FirstOrDefault(), cfg1080 }), "GuestFastSatisfiesTarget accepts mapped Stage 0 1080p stream");

        // 4. Rejections: cipher-only, live, isLiveContent, upcoming, malformed JSON, wrong videoId, DRM
        Check(GetFailure(MapPlayer(VideoId, MakeCipherOnlyPlayerJson())) == "CipherOnly", "cipher-only formats rejected with CipherOnly");
        Check(GetFailure(MapPlayer(VideoId, MakeValidPlayerJson(true, true, false, false, true, false))) == "Live", "isLive=true rejected with Live");
        Check(GetFailure(MapPlayer(VideoId, MakeValidPlayerJson(true, true, false, true, false, false))) == "Live", "isLiveContent=true rejected with Live");
        Check(GetFailure(MapPlayer(VideoId, MakeValidPlayerJson(true, true, false, false, false, true))) == "Live", "isUpcoming=true rejected with Live");
        Check(GetFailure(MapPlayer(VideoId, "{broken json")) == "InvalidResponse", "malformed JSON rejected with InvalidResponse");
        Check(GetFailure(MapPlayer("OTHERVIDEO1", MakeValidPlayerJson())) == "InvalidResponse", "mismatched videoId rejected with InvalidResponse");
        Check(GetFailure(MapPlayer(VideoId, "{\"playabilityStatus\":{\"status\":\"UNPLAYABLE\",\"reason\":\"Made for kids\"}}")) == "Unplayable", "non-OK UNPLAYABLE status rejected with Unplayable");
        Check(GetFailure(MapPlayer(VideoId, "{\"playabilityStatus\":{\"status\":\"LOGIN_REQUIRED\",\"reason\":\"Sign in to confirm you\u2019re not a bot\"}}")) == "LoginRequired", "bot challenge LOGIN_REQUIRED classified as LoginRequired (not AccountOnly)");
        Check(GetFailure(MapPlayer(VideoId, "{\"playabilityStatus\":{\"status\":\"LOGIN_REQUIRED\",\"reason\":\"Sign in to confirm your age\"}}")) == "AccountOnly", "age-restricted LOGIN_REQUIRED classified as AccountOnly");

        string drmJson = "{\"playabilityStatus\":{\"status\":\"OK\"},\"videoDetails\":{\"videoId\":\"" + VideoId + "\",\"isLive\":false,\"isLiveContent\":false},\"streamingData\":{\"adaptiveFormats\":[{\"itag\":137,\"url\":\"https://rr1.googlevideo.com/v\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.640028\\\"\",\"width\":1920,\"height\":1080,\"fps\":30,\"drmFamilies\":[\"WIDEVINE\"]},{\"itag\":140,\"url\":\"https://rr1.googlevideo.com/a\",\"mimeType\":\"audio/mp4; codecs=\\\"mp4a.40.2\\\"\",\"bitrate\":128000}]}}";
        var drmMapped = MapPlayer(VideoId, drmJson);
        Check(GetOk(drmMapped) && Json.Str(Json.Items(GetRoot(drmMapped), "formats").First(f => Json.Str(f, "format_id") == "137"), "has_drm") == "True", "drmFamilies mapped to has_drm=true so FormatPicker excludes DRM stream");

        // 5. Transport error classification (HTTP 403, 429, 500, timeout, oversized body, user cancel)
        var t403 = MakeTransport((r, c) => Task.FromResult(MakeResponse(403, "")));
        Check(GetFailure(await t403(VideoUrl, CancellationToken.None)) == "Http403", "HTTP 403 classified as Http403");
        var t429 = MakeTransport((r, c) => Task.FromResult(MakeResponse(429, "")));
        Check(GetFailure(await t429(VideoUrl, CancellationToken.None)) == "Http429", "HTTP 429 classified as Http429");
        var t500 = MakeTransport((r, c) => Task.FromResult(MakeResponse(500, "")));
        Check(GetFailure(await t500(VideoUrl, CancellationToken.None)) == "HttpError", "HTTP 500 classified as HttpError");
        var tTimeout = MakeTransport((r, c) => { throw new TimeoutException("timed out"); });
        Check(GetFailure(await tTimeout(VideoUrl, CancellationToken.None)) == "Timeout", "TimeoutException classified as Timeout");
        var tBig = MakeTransport((r, c) => Task.FromResult(MakeResponse(200, new string('x', 4 * 1024 * 1024 + 1))));
        Check(GetFailure(await tBig(VideoUrl, CancellationToken.None)) == "InvalidResponse", "oversized response rejected with InvalidResponse");
        using (var cancel = new CancellationTokenSource()) {
            cancel.Cancel();
            var cancelErr = await Error(() => t403(VideoUrl, cancel.Token));
            Check(cancelErr is OperationCanceledException, "pre-cancelled token propagates OperationCanceledException");
        }

        // 6. Full ResolvePlayback fast-path hit (0 worker calls) + cache hit + StreamOpenException eviction
        Backend.ClearMetadataCache();
        int stage0Calls = 0, noJsCalls = 0, nodeCalls = 0, cookieCalls = 0;
        string workerOkJson = "{\"id\":\"" + VideoId + "\",\"title\":\"Worker\",\"availability\":\"public\",\"formats\":[{\"format_id\":\"137\",\"vcodec\":\"avc1.640028\",\"acodec\":\"none\",\"width\":1920,\"height\":1080,\"fps\":30,\"protocol\":\"https\",\"url\":\"https://example.invalid/v1080\"},{\"format_id\":\"140\",\"vcodec\":\"none\",\"acodec\":\"mp4a.40.2\",\"ext\":\"m4a\",\"protocol\":\"https\",\"url\":\"https://example.invalid/a140\"}]}";
        var trace = StartupTrace.StartAttempt("stage0-test", cfg1080, false);
        var bHit = CreateBackend(
            cfg1080, true, "stamp1",
            MakeTransport((r, c) => { stage0Calls++; return Task.FromResult(MakeResponse(200, MakeValidPlayerJson())); }),
            (emb, noJs, args, use) => { if (args.Contains("--cookies")) cookieCalls++; else if (noJs) noJsCalls++; else nodeCalls++; return new RunResult { Code = 0, Output = workerOkJson, Error = "" }; },
            trace);
        var hitRes = await CallResolvePlayback(bHit, VideoUrl);
        Check(Json.Str(hitRes, "format_id") == "137+140" && stage0Calls == 1 && noJsCalls == 0 && nodeCalls == 0 && cookieCalls == 0 && IsStage0(hitRes) && IsGuestFast(hitRes), "Stage 0 hit resolves 1080p VOD with 0 worker/node calls and sets both markers");

        var hitCached = await CallResolvePlayback(bHit, VideoUrl);
        Check(Json.Str(hitCached, "format_id") == "137+140" && stage0Calls == 1 && noJsCalls == 0 && IsStage0(hitCached), "Stage 0 cache hit avoids second HTTP request");

        string stage0CacheKey = ((string)CacheKeyMethod.Invoke(bHit, new object[] { VideoUrl })) + "\nstage0-nojs";
        Check(Cache().Get(stage0CacheKey) != null, "Stage 0 stores metadata under dedicated \\nstage0-nojs cache key");
        bHit.InvalidateStreamCache(VideoUrl);
        Check(Cache().Get(stage0CacheKey) == null, "InvalidateStreamCache evicts \\nstage0-nojs cache key");

        // 7. Sanitized StartupTrace check (no URLs/tokens/cookies/raw reasons)
        string traceReport = StartupTrace.Report();
        Check(traceReport.Contains("stage0: hit") && !traceReport.Contains("googlevideo.com") && !traceReport.Contains("videoplayback") && !traceReport.Contains("expire="), "StartupTrace records Stage 0 stage/latency without leaking stream URLs");

        // 8. Transparent fallback: cipher-only / target-not-met (360p for 1080p) -> worker; no-js
        Backend.ClearMetadataCache();
        stage0Calls = 0; noJsCalls = 0; nodeCalls = 0;
        var bTargetMiss = CreateBackend(
            cfg1080, true, "stamp2",
            MakeTransport((r, c) => { stage0Calls++; return Task.FromResult(MakeResponse(200, MakeValidPlayerJson(true, false, false))); }),
            (emb, noJs, args, use) => { if (noJs) noJsCalls++; else nodeCalls++; return new RunResult { Code = 0, Output = workerOkJson, Error = "" }; });
        var targetMissRes = await CallResolvePlayback(bTargetMiss, VideoUrl);
        Check(Json.Str(targetMissRes, "format_id") == "137+140" && stage0Calls == 1 && noJsCalls == 1 && nodeCalls == 0 && !IsStage0(targetMissRes) && !IsBreakerOpen(), "360p Stage 0 result for 1080p request falls back to worker; no-js without tripping breaker");
        Check(Cache().Get(stage0CacheKey) == null, "target_not_met Stage 0 result is not cached in 4-slot LRU");

        // 9. AccountOnly + CanFallbackToSaved=true -> skips worker; no-js & worker; node, escalates once to saved
        Backend.ClearMetadataCache();
        stage0Calls = 0; noJsCalls = 0; nodeCalls = 0; cookieCalls = 0;
        string secretReason = "Sign in to confirm your age. https://secret.example.invalid/TOKEN123";
        var traceAuth = StartupTrace.StartAttempt("stage0-auth", cfg1080, false);
        var bAge = CreateBackend(
            cfg1080, true, "stamp3",
            (u, c) => { stage0Calls++; return Task.FromResult(FailResult("AccountOnly", Rules.Redact(secretReason))); },
            (emb, noJs, args, use) => { if (args.Contains("--cookies")) cookieCalls++; else if (noJs) noJsCalls++; else nodeCalls++; return new RunResult { Code = 0, Output = workerOkJson, Error = "" }; },
            traceAuth);
        var ageRes = await CallResolvePlayback(bAge, VideoUrl);
        Check(Json.Str(ageRes, "format_id") == "137+140" && stage0Calls == 1 && noJsCalls == 0 && nodeCalls == 0 && cookieCalls == 1 && !IsBreakerOpen(), "Stage 0 AccountOnly with CanFallbackToSaved skips guest workers and escalates once to saved");
        Check(!StartupTrace.Report().Contains("TOKEN123") && !StartupTrace.Report().Contains("secret.example.invalid"), "StartupTrace never logs raw AccountOnly reason or URL");

        // 10. AccountOnly + CanFallbackToSaved=false -> does not swallow; falls back to worker; no-js
        Backend.ClearMetadataCache();
        stage0Calls = 0; noJsCalls = 0; nodeCalls = 0; cookieCalls = 0;
        var pureGuest = new Settings { Height = 1080, H264 = true, Fps30 = true, AutoRecover = true, Auth = "none", AuthMedia = false };
        var bAgeGuest = CreateBackend(
            pureGuest, false, "",
            (u, c) => { stage0Calls++; return Task.FromResult(FailResult("AccountOnly", "Sign in to confirm your age.")); },
            (emb, noJs, args, use) => { if (args.Contains("--cookies")) cookieCalls++; else if (noJs) noJsCalls++; else nodeCalls++; return new RunResult { Code = 0, Output = "{\"id\":\"" + VideoId + "\",\"availability\":\"needs_auth\",\"formats\":[]}", Error = "ERROR: [youtube] " + VideoId + ": Sign in to confirm your age." }; });
        var guestAgeErr = await Error(() => CallResolvePlayback(bAgeGuest, VideoUrl));
        Check(stage0Calls == 1 && noJsCalls == 1 && nodeCalls == 1 && cookieCalls == 0 && guestAgeErr.Message == "Connect a browser session in Account first.", "Stage 0 AccountOnly without saved session falls back cleanly to worker; no-js then worker; node");

        // 11. Stage 0 circuit breaker: threshold, non-blocking worker; no-js, cooldown, half-open probe guard, lease expiry, reset
        DateTime fakeNow = new DateTime(2026, 12, 20, 12, 0, 0, DateTimeKind.Utc);
        Stage0ClockField.SetValue(null, (Func<DateTime>)(() => fakeNow));
        Backend.ClearMetadataCache();
        stage0Calls = 0; noJsCalls = 0; nodeCalls = 0;
        var bBreaker = CreateBackend(
            cfg1080, true, "stamp4",
            (u, c) => { stage0Calls++; return Task.FromResult(FailResult("Http403")); },
            (emb, noJs, args, use) => { if (noJs) noJsCalls++; else nodeCalls++; return new RunResult { Code = 0, Output = workerOkJson, Error = "" }; });
        await CallResolvePlayback(bBreaker, VideoUrl);
        Check(!IsBreakerOpen() && stage0Calls == 1 && noJsCalls == 1, "1st Stage 0 HTTP 403 keeps circuit closed and falls back to worker; no-js");
        Cache().Clear();
        await CallResolvePlayback(bBreaker, VideoUrl);
        Check(IsBreakerOpen() && stage0Calls == 2 && noJsCalls == 2 && GuestFastFailures() == 0, "2nd consecutive Stage 0 HTTP 403 trips Stage 0 breaker without affecting worker; no-js counter");
        Cache().Clear();
        await CallResolvePlayback(bBreaker, VideoUrl);
        Check(stage0Calls == 2 && noJsCalls == 3, "open Stage 0 circuit skips Stage 0 and routes directly to worker; no-js");

        // Half-open probe guard: concurrent caller is blocked while 1 probe is in flight, and probe releases on fallback
        Cache().Clear();
        fakeNow = fakeNow.AddMinutes(2).AddSeconds(1);
        var probeEntered = new TaskCompletionSource<bool>();
        var probeRelease = new TaskCompletionSource<object>();
        int probeCalls = 0; noJsCalls = 0;
        var bProbe = CreateBackend(
            cfg1080, true, "stamp5",
            async (u, c) => {
                Interlocked.Increment(ref probeCalls);
                probeEntered.TrySetResult(true);
                return await probeRelease.Task;
            },
            (emb, noJs, args, use) => { Interlocked.Increment(ref noJsCalls); return new RunResult { Code = 0, Output = workerOkJson, Error = "" }; });
        var firstProbe = CallResolvePlayback(bProbe, VideoUrl);
        await probeEntered.Task;
        var secondCaller = await CallResolvePlayback(bProbe, VideoUrl);
        Check(probeCalls == 1 && Json.Str(secondCaller, "format_id") == "137+140" && !IsStage0(secondCaller), "half-open guard allows at most 1 concurrent probe");
        probeRelease.SetResult(FailResult("Timeout"));
        await firstProbe;
        Check(IsBreakerOpen(), "failed half-open probe immediately re-opens cooldown");

        // Doubled cooldown (4 min) after second trip: still open at +3m, ready at +4m1s
        fakeNow = fakeNow.AddMinutes(3);
        int afterTripCalls = probeCalls;
        Cache().Clear();
        await CallResolvePlayback(bProbe, VideoUrl);
        Check(probeCalls == afterTripCalls && IsBreakerOpen(), "doubled cooldown remains open at +3 min");

        // Lease expiry prevents permanent wedging if RecordStreamOpenResult is never called
        Cache().Clear();
        fakeNow = fakeNow.AddMinutes(2);
        int leaseTestCalls = 0;
        var bLease = CreateBackend(
            cfg1080, true, "stamp6",
            (u, c) => { leaseTestCalls++; return Task.FromResult(SuccessResult(GetRoot(validMapped), 1000)); },
            (emb, noJs, args, use) => new RunResult { Code = 0, Output = workerOkJson, Error = "" });
        var leaseHit1 = await CallResolvePlayback(bLease, VideoUrl);
        Check(IsStage0(leaseHit1) && leaseTestCalls == 1, "half-open probe succeeds and returns Stage 0 selection");
        Cache().Clear();
        var blockedDuringLease = await CallResolvePlayback(bLease, VideoUrl);
        Check(!IsStage0(blockedDuringLease) && leaseTestCalls == 1, "active half-open lease blocks second concurrent probe before RecordStreamOpenResult");
        fakeNow = fakeNow.AddSeconds(31);
        Cache().Clear();
        var afterLease = await CallResolvePlayback(bLease, VideoUrl);
        Check(IsStage0(afterLease) && leaseTestCalls == 2, "expired 30s probe lease auto-releases so Stage 0 cannot wedge");

        // Healthy RecordStreamOpenResult resets breaker completely
        RecordOpen(afterLease, true);
        Check(!IsBreakerOpen(), "healthy RecordStreamOpenResult resets Stage 0 circuit breaker");

        // 12. A refused Stage 0 stream is asked for once more as a new visitor, and only then through worker; node
        Backend.ClearMetadataCache();
        stage0Calls = 0; noJsCalls = 0; nodeCalls = 0;
        var bOpenFail = CreateBackend(
            cfg1080, true, "stamp7",
            (u, c) => { stage0Calls++; return Task.FromResult(SuccessResult(GetRoot(validMapped), 1000)); },
            (emb, noJs, args, use) => { if (noJs) noJsCalls++; else nodeCalls++; return new RunResult { Code = 0, Output = workerOkJson, Error = "" }; });
        var initStage0 = await CallResolvePlayback(bOpenFail, VideoUrl);
        var openInternal = typeof(StreamOpenRecovery).GetMethods(BindingFlags.Static | BindingFlags.NonPublic).First(m => m.Name == "Open" && m.GetParameters().Length == 10);
        var refMethod = BackendType.GetMethod("RefreshPlayback", BindingFlags.Instance | BindingFlags.NonPublic);
        int opens = 0, refusals = 1;
        Func<Backend, Dictionary<string, object>, Task<Dictionary<string, object>>> openWith = (b, first) => (Task<Dictionary<string, object>>)openInternal.Invoke(null, new object[] {
            first, true, null,
            (Func<Dictionary<string, object>, Task<Dictionary<string, object>>>)(cur => (Task<Dictionary<string, object>>)refMethod.Invoke(b, new object[] { VideoUrl, false, cur, CancellationToken.None, null })),
            (Func<Dictionary<string, object>, Task>)(cur => { opens++; if (opens <= refusals) throw new StreamOpenException("loading failed"); return Task.FromResult(0); }),
            (Action)(() => b.InvalidateStreamCache(VideoUrl)),
            CancellationToken.None, null,
            (Func<Dictionary<string, object>, bool>)IsGuestFast,
            (Action<Dictionary<string, object>, bool>)RecordOpen
        });
        // Links of other videos came from the same refused visitor; what the worker found did not.
        Cache().Put("other\nstage0-nojs", GetRoot(validMapped), 1000);
        Cache().Put("other\nguest-nojs", GetRoot(validMapped), 1000);
        var recovered = await openWith(bOpenFail, initStage0);
        Check(IsStage0(recovered) && opens == 2 && stage0Calls == 2 && nodeCalls == 0 && noJsCalls == 0 && !IsBreakerOpen(),
            "a refused Stage 0 stream is asked for again as a new visitor without yt-dlp");
        Check(Cache().Get("other\nstage0-nojs") == null && Cache().Get("other\nguest-nojs") != null,
            "a refused visitor loses its links of every video, and only its own");

        Backend.ClearMetadataCache();
        stage0Calls = 0; noJsCalls = 0; nodeCalls = 0; opens = 0; refusals = 2;
        var bRefusedTwice = CreateBackend(
            cfg1080, true, "stamp7b",
            (u, c) => { stage0Calls++; return Task.FromResult(SuccessResult(GetRoot(validMapped), 1000)); },
            (emb, noJs, args, use) => { if (noJs) noJsCalls++; else nodeCalls++; return new RunResult { Code = 0, Output = workerOkJson, Error = "" }; });
        recovered = await openWith(bRefusedTwice, await CallResolvePlayback(bRefusedTwice, VideoUrl));
        Check(Json.Str(recovered, "format_id") == "137+140" && !IsStage0(recovered) && opens == 3 && stage0Calls == 2 && nodeCalls == 1 && noJsCalls == 0 && Cache().Get(stage0CacheKey) == null,
            "two refused Stage 0 visitors lead to worker; node");
        Check(IsBreakerOpen() && GuestFastFailures() == 0, "2 consecutive Stage 0 StreamOpenExceptions trip Stage 0 breaker without blocking worker; no-js");

        // 13. Cancellation never increments Stage 0 breaker or wedges probe
        Backend.ClearMetadataCache();
        using (var cts = new CancellationTokenSource()) {
            var bCancel = CreateBackend(
                cfg1080, true, "stamp8",
                (u, c) => { cts.Cancel(); throw new OperationCanceledException(cts.Token); },
                (emb, noJs, args, use) => new RunResult { Code = 0, Output = workerOkJson, Error = "" });
            var cancelErr = await Error(() => (Task<Dictionary<string, object>>)ResolvePlaybackMethod.Invoke(bCancel, new object[] { VideoUrl, false, cts.Token, null, false, true, false }));
            Check(cancelErr is OperationCanceledException && !IsBreakerOpen(), "cancelled Stage 0 request never trips circuit breaker");
        }

        // 14. Anonymous in-memory visitorData: validation, cold bootstrap, warm 1-RTT, invalidation, TTL, ClearMetadataCache, single-retry cap
        DateTime vdNow = new DateTime(2026, 12, 20, 14, 0, 0, DateTimeKind.Utc);
        Stage0ClockField.SetValue(null, (Func<DateTime>)(() => vdNow));
        Backend.ClearMetadataCache();

        Check((bool)IsValidVisitorMethod.Invoke(null, new object[] { "CgtTEST_123-abc==" }), "IsValidVisitorData accepts printable ASCII token");
        Check(!(bool)IsValidVisitorMethod.Invoke(null, new object[] { "" }), "IsValidVisitorData rejects empty string");
        Check(!(bool)IsValidVisitorMethod.Invoke(null, new object[] { "bad\r\ninjection" }), "IsValidVisitorData rejects CRLF injection");
        Check(!(bool)IsValidVisitorMethod.Invoke(null, new object[] { "bad\x01ctrl" }), "IsValidVisitorData rejects control characters");
        Check(!(bool)IsValidVisitorMethod.Invoke(null, new object[] { "bad space" }), "IsValidVisitorData rejects whitespace");
        Check(!(bool)IsValidVisitorMethod.Invoke(null, new object[] { "nonascii_\u0407" }), "IsValidVisitorData rejects non-ASCII characters");
        Check(!(bool)IsValidVisitorMethod.Invoke(null, new object[] { new string('A', 1025) }), "IsValidVisitorData rejects >1024 char token");

        string loginWithVisitor = "{\"responseContext\":{\"visitorData\":\"ANON_VD_001\"},\"playabilityStatus\":{\"status\":\"LOGIN_REQUIRED\",\"reason\":\"Sign in to confirm you\u2019re not a bot\"}}";
        string loginNoVisitor = "{\"playabilityStatus\":{\"status\":\"LOGIN_REQUIRED\",\"reason\":\"Sign in to confirm you\u2019re not a bot\"}}";
        string loginBadVisitor = "{\"responseContext\":{\"visitorData\":\"BAD\\r\\nVD\"},\"playabilityStatus\":{\"status\":\"LOGIN_REQUIRED\",\"reason\":\"Sign in to confirm you\u2019re not a bot\"}}";

        // 14a. Cold bootstrap: attempt #1 gets LOGIN_REQUIRED + visitorData -> retry #1 sends body+header -> OK
        int vdCalls = 0;
        var sentVisitorsInBody = new List<string>();
        var sentVisitorsInHeader = new List<string>();
        var tBootstrap = MakeTransport((r, c) => {
            vdCalls++;
            var bodyMap = Json.Object((string)RequestType.GetField("Body").GetValue(r));
            var clientMap = InnerTubeJson.Map(InnerTubeJson.At(bodyMap, "context", "client"));
            var hdrs = (Dictionary<string, string>)RequestType.GetField("Headers").GetValue(r);
            sentVisitorsInBody.Add(Json.Str(clientMap, "visitorData"));
            string hv; hdrs.TryGetValue("X-Goog-Visitor-Id", out hv);
            sentVisitorsInHeader.Add(hv ?? "");
            int tm = (int)RequestType.GetField("TimeoutMs").GetValue(r);
            if (tm <= 0 || tm > 2500) throw new Exception("Timeout budget exceeded: " + tm);
            return Task.FromResult(MakeResponse(200, vdCalls == 1 ? loginWithVisitor : MakeValidPlayerJson()));
        });
        var bootRes = await tBootstrap(VideoUrl, CancellationToken.None);
        Check(GetOk(bootRes) && vdCalls == 2 && sentVisitorsInBody[0] == "" && sentVisitorsInHeader[0] == ""
            && sentVisitorsInBody[1] == "ANON_VD_001" && sentVisitorsInHeader[1] == "ANON_VD_001"
            && (string)GetCachedVisitorMethod.Invoke(null, null) == "ANON_VD_001",
            "cold visitorData bootstrap retries once with body+header and caches token");
        RecordOpen(initStage0, false);
        Check((string)GetCachedVisitorMethod.Invoke(null, null) == "", "a refused stream forgets the anonymous visitor");
        vdCalls = 0; sentVisitorsInBody.Clear(); sentVisitorsInHeader.Clear();
        await tBootstrap(VideoUrl, CancellationToken.None);
        Check(vdCalls == 2 && sentVisitorsInBody[0] == "" && (string)GetCachedVisitorMethod.Invoke(null, null) == "ANON_VD_001", "the next request starts without the refused visitor");
        RecordOpen(initStage0, true);

        // 14b. Warm 1-RTT hit: second call sends cached visitorData in 1 transport call
        vdCalls = 0; sentVisitorsInBody.Clear(); sentVisitorsInHeader.Clear();
        var tWarm = MakeTransport((r, c) => {
            vdCalls++;
            var bodyMap = Json.Object((string)RequestType.GetField("Body").GetValue(r));
            var clientMap = InnerTubeJson.Map(InnerTubeJson.At(bodyMap, "context", "client"));
            var hdrs = (Dictionary<string, string>)RequestType.GetField("Headers").GetValue(r);
            sentVisitorsInBody.Add(Json.Str(clientMap, "visitorData"));
            string hv; hdrs.TryGetValue("X-Goog-Visitor-Id", out hv);
            sentVisitorsInHeader.Add(hv ?? "");
            return Task.FromResult(MakeResponse(200, MakeValidPlayerJson()));
        });
        var warmRes = await tWarm(VideoUrl, CancellationToken.None);
        Check(GetOk(warmRes) && vdCalls == 1 && sentVisitorsInBody[0] == "ANON_VD_001" && sentVisitorsInHeader[0] == "ANON_VD_001",
            "warm Stage 0 call reuses cached visitorData in 1 RTT");

        // 14c. Stale visitorData invalidation when LOGIN_REQUIRED arrives without a new valid visitorData
        int staleCalls = 0;
        var tStale = MakeTransport((r, c) => { staleCalls++; return Task.FromResult(MakeResponse(200, loginNoVisitor)); });
        var staleRes = await tStale(VideoUrl, CancellationToken.None);
        Check(GetFailure(staleRes) == "LoginRequired" && staleCalls == 1 && (string)GetCachedVisitorMethod.Invoke(null, null) == "",
            "stale visitorData is invalidated when LOGIN_REQUIRED has no new valid visitorData");

        // 14d. Malformed CRLF visitorData is never cached or retried
        int badVdCalls = 0;
        var tBadVd = MakeTransport((r, c) => { badVdCalls++; return Task.FromResult(MakeResponse(200, loginBadVisitor)); });
        var badVdRes = await tBadVd(VideoUrl, CancellationToken.None);
        Check(GetFailure(badVdRes) == "LoginRequired" && badVdCalls == 1 && (string)GetCachedVisitorMethod.Invoke(null, null) == "",
            "malformed CRLF visitorData is rejected without retry or caching");

        // 14e. Single-retry cap: never loops if retry also returns LOGIN_REQUIRED with yet another visitorData
        int capCalls = 0;
        var tCap = MakeTransport((r, c) => {
            capCalls++;
            string vd = capCalls == 1 ? "CAP_VD_1" : "CAP_VD_2";
            return Task.FromResult(MakeResponse(200, "{\"responseContext\":{\"visitorData\":\"" + vd + "\"},\"playabilityStatus\":{\"status\":\"LOGIN_REQUIRED\",\"reason\":\"Sign in to confirm you\u2019re not a bot\"}}"));
        });
        var capRes = await tCap(VideoUrl, CancellationToken.None);
        Check(GetFailure(capRes) == "LoginRequired" && capCalls == 2,
            "visitorData bootstrap caps at exactly 1 retry even when retry returns another visitorData");

        // 14f. TTL expiry (30 min) and ClearMetadataCache reset
        Check((string)GetCachedVisitorMethod.Invoke(null, null) == "CAP_VD_2", "visitorData remains cached before 30 min TTL");
        vdNow = vdNow.AddMinutes(30);
        Check((string)GetCachedVisitorMethod.Invoke(null, null) == "", "visitorData expires automatically at 30 min TTL");

        // Re-populate and verify ClearMetadataCache clears it
        ClearVisitorMethod.Invoke(null, null);
        int bootAgainCalls = 0;
        var bootAgain = MakeTransport((r, c) => Task.FromResult(MakeResponse(200, ++bootAgainCalls == 1 ? loginWithVisitor : MakeValidPlayerJson())));
        await bootAgain(VideoUrl, CancellationToken.None);
        Check((string)GetCachedVisitorMethod.Invoke(null, null) == "ANON_VD_001", "visitorData re-cached before ClearMetadataCache test");
        Backend.ClearMetadataCache();
        Check((string)GetCachedVisitorMethod.Invoke(null, null) == "", "Backend.ClearMetadataCache clears cached visitorData");
        Check(!StartupTrace.Report().Contains("ANON_VD_001") && !StartupTrace.Report().Contains("CAP_VD_"), "StartupTrace never logs visitorData tokens");
    }
}
