using System;
using System.Collections.Generic;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using LowTube;

public static class FastInnerTubeTests {
    static int checks;
    const string Id = "CdEpmU9pRaE";
    const string Id2 = "aaaaaaaaaaa";
    const string Id3 = "bbbbbbbbbbb";
    const string Id4 = "ccccccccccc";
    const string Channel = "UCabcdefghijklmnopqrstuv";

    static void Check(bool ok, string label) {
        if (!ok) throw new Exception("FAIL: " + label);
        checks++;
        Console.WriteLine("PASS: " + label);
    }

    static void RejectSync(Action action, string label) {
        bool rejected = false;
        try { action(); }
        catch (ArgumentException) { rejected = true; }
        Check(rejected, label);
    }

    static async Task RejectAsync<T>(Func<Task> action, string label) where T : Exception {
        bool rejected = false;
        try { await action().ConfigureAwait(false); }
        catch (T) { rejected = true; }
        Check(rejected, label);
    }

    static Dictionary<string, object> Obj(params object[] pairs) {
        var result = new Dictionary<string, object>();
        for (int i = 0; i < pairs.Length; i += 2) result[(string)pairs[i]] = pairs[i + 1];
        return result;
    }

    static string Encode(object value) { return Json.Serializer().Serialize(value); }

    static object Video(string id, string title = "Title") {
        return Obj("videoRenderer", Obj(
            "videoId", id,
            "title", Obj("runs", new[] { Obj("text", title) }),
            "lengthText", Obj("simpleText", "2:30"),
            "ownerText", Obj("runs", new[] { Obj("text", "Channel", "navigationEndpoint", Obj("browseEndpoint", Obj("browseId", Channel))) }),
            "publishedTimeText", Obj("simpleText", "2 days ago")));
    }

    static object Token(string token) {
        return Obj("continuationItemRenderer", Obj("continuationEndpoint", Obj("continuationCommand", Obj("token", token))));
    }

    static string Search(params object[] rows) {
        return Encode(Obj("contents", Obj("twoColumnSearchResultsRenderer", Obj("primaryContents", Obj("sectionListRenderer", Obj("contents", rows))))));
    }

    static string Next(params object[] rows) {
        return Encode(Obj("onResponseReceivedActions", new[] { Obj("appendContinuationItemsAction", Obj("continuationItems", rows)) }));
    }

    static string Config(bool login = false) {
        return "<script>ytcfg.set(" + Encode(Obj("INNERTUBE_CLIENT_VERSION", "2.fixture.00.00", "VISITOR_DATA", "VISITOR_FIXTURE", "LOGGED_IN", login)) + ");</script>";
    }

    public static int Main() {
        try {
            Run().GetAwaiter().GetResult();
            Console.WriteLine("TOTAL: " + checks + " fast InnerTube checks passed");
            return 0;
        } catch (Exception e) {
            Console.Error.WriteLine(e);
            return 1;
        }
    }

    static async Task Run() {
        L.Set("en");
        TestJsonCodecStrings();
        TestJsonCodecSkipping();
        TestLegacyVideoBadgesAndRenderers();
        await TestConfigTtlAndWarmup();
        await TestResolveChannelKeepsHeader();
        await TestProgressivePartialCallbacks();
        await TestVideoGridConcurrency();
    }

    static void TestJsonCodecStrings() {
        var codec = new JsonCodec();
        var plain = codec.Deserialize<Dictionary<string, object>>("{\"empty\":\"\",\"ascii\":\"plain text 123\",\"uni\":\"Привіт Світ\"}");
        Check((string)plain["empty"] == "", "JsonCodec fast-path handles empty string");
        Check((string)plain["ascii"] == "plain text 123", "JsonCodec fast-path handles plain ASCII string");
        Check((string)plain["uni"] == "Привіт Світ", "JsonCodec fast-path handles plain Unicode string");

        var escaped = codec.Deserialize<Dictionary<string, object>>("{\"s\":\"prefix\\\"\\\\\\/\\b\\f\\n\\r\\t\\u0410\\ud83d\\ude00\"}");
        Check((string)escaped["s"] == "prefix\"\\/\b\f\n\r\tА😀", "JsonCodec string parser handles escapes, unicode and surrogate pair after plain prefix");

        RejectSync(delegate { codec.Deserialize<object>("\"unterminated"); }, "JsonCodec rejects unterminated plain string");
        RejectSync(delegate { codec.Deserialize<object>("\"bad\nchar\""); }, "JsonCodec fast-path rejects raw LF control character");
        RejectSync(delegate { codec.Deserialize<object>("\"bad\tchar\""); }, "JsonCodec fast-path rejects raw TAB control character");
        RejectSync(delegate { codec.Deserialize<object>("\"bad\x01char\""); }, "JsonCodec fast-path rejects raw 0x01 control character");
        RejectSync(delegate { codec.Deserialize<object>("\"ok\\nraw\x02\""); }, "JsonCodec slow-path rejects raw control character after escape");
        RejectSync(delegate { codec.Deserialize<object>("\"\\q\""); }, "JsonCodec rejects unknown escape sequence");
        RejectSync(delegate { codec.Deserialize<object>("\"\\u12\""); }, "JsonCodec rejects truncated unicode escape");
        RejectSync(delegate { codec.Deserialize<object>("\"\\u123g\""); }, "JsonCodec rejects non-hex unicode escape");
        RejectSync(delegate { codec.Deserialize<object>("\"\\u 123\""); }, "JsonCodec rejects whitespace inside unicode escape");
    }

    static HashSet<string> GetListSkipKeys() {
        return (HashSet<string>)typeof(InnerTubeClient).GetField("ListSkipKeys", BindingFlags.Static | BindingFlags.NonPublic).GetValue(null);
    }

    static TimeSpan GetConfigTtl() {
        return (TimeSpan)typeof(InnerTubeClient).GetField("ConfigTtl", BindingFlags.Static | BindingFlags.NonPublic).GetValue(null);
    }

    static void SetClientClock(InnerTubeClient client, Func<DateTime> clock) {
        typeof(InnerTubeClient).GetField("Clock", BindingFlags.Instance | BindingFlags.NonPublic).SetValue(client, clock);
    }

    static bool ShouldWarmAuthenticated(Settings s) {
        return (bool)typeof(Backend).GetMethod("ShouldWarmAuthenticated", BindingFlags.Static | BindingFlags.NonPublic).Invoke(null, new object[] { s });
    }

    static void TestJsonCodecSkipping() {
        var skip = GetListSkipKeys();
        string raw = "{\"keep\":1,\"menu\":{\"nested\":[1,true,false,null,-2.5e3,\"escaped\\\"text\\u0410\"]},\"trackingParams\":\"AAAA\",\"after\":\"ok\"}";
        var parsed = Json.Object(raw, skip);
        Check(parsed.ContainsKey("keep") && parsed.ContainsKey("after") && !parsed.ContainsKey("menu") && !parsed.ContainsKey("trackingParams"),
            "Json.Object(json, skipKeys) omits skipped keys and keeps siblings");
        Check(Json.Str(parsed, "after") == "ok" && Json.Str(parsed, "keep") == "1", "Json.Object(json, skipKeys) preserves sibling values");

        // Malformed JSON inside skipped subtrees must still be rejected.
        string[] badSkipped = {
            "{\"menu\":[1,]}",
            "{\"menu\":01}",
            "{\"menu\":\"raw\nchar\"}",
            "{\"menu\":\"\\q\"}",
            "{\"menu\":\"\\u 123\"}",
            "{\"menu\":1e9999}",
            "{\"menu\":" + new string('[', 152) + new string(']', 152) + "}"
        };
        foreach (string bad in badSkipped) {
            RejectSync(delegate { Json.Object(bad, skip); }, "skip mode rejects malformed skipped subtree: " + (bad.Length > 28 ? bad.Substring(0, 28) + "..." : bad));
        }

        // Full equivalence vs InnerTubeJson.Parse across all 12 skip keys.
        var richVideo = Obj("videoRenderer", Obj(
            "videoId", Id,
            "title", Obj("runs", new[] { Obj("text", "Rich Video") }),
            "lengthText", Obj("simpleText", "4:12"),
            "ownerText", Obj("runs", new[] { Obj("text", "Owner", "navigationEndpoint", Obj("browseEndpoint", Obj("browseId", Channel, "canonicalBaseUrl", "/@owner"))) }),
            "publishedTimeText", Obj("simpleText", "1 day ago"),
            "menu", Obj("menuRenderer", Obj("items", new[] { Obj("videoRenderer", Obj("videoId", Id2)) })),
            "trackingParams", "TP_ITEM",
            "loggingDirectives", Obj("trackingParams", "LD_ITEM")));
        var lockup = Obj("lockupViewModel", Obj(
            "contentId", Id2,
            "contentType", "LOCKUP_CONTENT_TYPE_VIDEO",
            "metadata", Obj("lockupMetadataViewModel", Obj("title", Obj("content", "Lockup Video"), "metadata", Obj("contentMetadataViewModel", Obj("metadataRows", new[] { Obj("metadataParts", new[] { Obj("text", Obj("content", "Lockup Ch")) }) })))),
            "contentImage", Obj("thumbnailViewModel", Obj("overlays", new[] { Obj("thumbnailBadgeViewModel", Obj("text", "9:01")) })),
            "trackingParams", "TP_LOCKUP"));
        var shorts = Obj("shortsLockupViewModel", Obj(
            "onTap", Obj("innertubeCommand", Obj("reelWatchEndpoint", Obj("videoId", Id3))),
            "overlayMetadata", Obj("primaryText", Obj("content", "Short Title"))));
        var playlist = Obj("playlistRenderer", Obj(
            "playlistId", "PLfixture123",
            "title", Obj("simpleText", "List Title"),
            "shortBylineText", Obj("runs", new[] { Obj("text", "List Owner", "navigationEndpoint", Obj("browseEndpoint", Obj("browseId", Channel))) })));
        var rootObj = Obj(
            "responseContext", Obj("mainAppWebResponseContext", Obj("loggedOut", false), "visitorData", "VD_TEST", "serviceTrackingParams", new[] { Obj("service", "GFEEDBACK") }),
            "topbar", Obj("desktopTopbarRenderer", Obj("videoRenderer", Obj("videoId", Id4))),
            "header", Obj("c4TabbedHeaderRenderer", Obj("title", "Ignored Header")),
            "sidebar", Obj("continuationItemRenderer", Obj("continuationEndpoint", Obj("continuationCommand", Obj("token", "WRONG_TOKEN")))),
            "engagementPanels", new[] { Obj("engagementPanelSectionListRenderer", Obj("videoRenderer", Obj("videoId", Id4))) },
            "frameworkUpdates", Obj("entityBatchUpdate", Obj("mutations", new object[0])),
            "alerts", new[] { Obj("alertRenderer", Obj("type", "INFO")) },
            "contents", Obj("twoColumnBrowseResultsRenderer", Obj("tabs", new[] {
                Obj("tabRenderer", Obj("selected", true, "content", Obj("richGridRenderer", Obj("contents", new object[] {
                    richVideo,
                    lockup,
                    shorts,
                    playlist,
                    Obj("adSlotRenderer", Video(Id4, "Ad")),
                    Obj("promotedSparklesWebRenderer", Video(Id4, "Promoted")),
                    Token("REAL_NEXT")
                }))))
            }), "secondaryContents", Obj("videoRenderer", Obj("videoId", Id4))));

        string fullJson = Encode(rootObj);
        var fullRoot = Json.Object(fullJson);
        var skippedRoot = Json.Object(fullJson, skip);
        var fullPage = InnerTubeJson.Parse(fullRoot);
        var skippedPage = InnerTubeJson.Parse(skippedRoot);

        Check(fullPage.Recognized == skippedPage.Recognized && fullPage.Continuation == skippedPage.Continuation && skippedPage.Continuation == "REAL_NEXT",
            "skip-key parse matches full parse recognition and continuation");
        Check(fullPage.Items.Count == skippedPage.Items.Count && skippedPage.Items.Count == 4,
            "skip-key parse matches full parse item count (ads and promoted excluded)");
        for (int i = 0; i < fullPage.Items.Count; i++) {
            var a = fullPage.Items[i];
            var b = skippedPage.Items[i];
            Check(a.Id == b.Id && a.Title == b.Title && a.Kind == b.Kind && a.Channel == b.Channel && a.ChannelId == b.ChannelId && a.Duration == b.Duration,
                "skip-key item " + i + " matches full parse exactly");
        }
        Check(InnerTubeJson.StringAt(skippedRoot, "responseContext", "visitorData") == "VD_TEST"
            && InnerTubeJson.StringAt(skippedRoot, "responseContext", "mainAppWebResponseContext", "loggedOut").Equals("false", StringComparison.OrdinalIgnoreCase)
            && Json.Items(skippedRoot, "alerts").Count() == 1
            && InnerTubeJson.At(skippedRoot, "responseContext", "serviceTrackingParams") == null,
            "skip-key parse preserves responseContext/alerts while dropping serviceTrackingParams");

        var errorRoot = Json.Object("{\"error\":{\"code\":429,\"message\":\"limited\"},\"header\":{\"x\":1}}", skip);
        Check(InnerTubeJson.StringAt(errorRoot, "error", "code") == "429", "skip-key parse preserves error payload");
    }

    static void TestLegacyVideoBadgesAndRenderers() {
        // 1. BADGE_STYLE_TYPE_LIVE_NOW in badges
        var liveBadge = Video(Id, "Live Badge");
        InnerTubeJson.Map(InnerTubeJson.At(liveBadge, "videoRenderer"))["badges"] = new[] { Obj("metadataBadgeRenderer", Obj("style", "BADGE_STYLE_TYPE_LIVE_NOW")) };
        var p = InnerTubeJson.Parse(Json.Object(Search(liveBadge)));
        Check(p.Items.Count == 1 && p.Items[0].LiveStatus == "is_live" && p.Items[0].Kind == "live", "LegacyVideo detects BADGE_STYLE_TYPE_LIVE_NOW in badges");

        // 2. {"style":"LIVE"} in thumbnailOverlays
        var liveOverlay = Video(Id2, "Live Overlay");
        InnerTubeJson.Map(InnerTubeJson.At(liveOverlay, "videoRenderer"))["thumbnailOverlays"] = new[] { Obj("thumbnailOverlayTimeStatusRenderer", Obj("style", "LIVE", "text", Obj("simpleText", "LIVE"))) };
        p = InnerTubeJson.Parse(Json.Object(Search(liveOverlay)));
        Check(p.Items.Count == 1 && p.Items[0].LiveStatus == "is_live" && p.Items[0].Kind == "live", "LegacyVideo detects style=LIVE in thumbnailOverlays");

        // 3. Negative cases: LIVE_PLACEHOLDER and text=LIVE without style=LIVE
        var notLive = Video(Id3, "Not Live");
        InnerTubeJson.Map(InnerTubeJson.At(notLive, "videoRenderer"))["thumbnailOverlays"] = new[] {
            Obj("thumbnailOverlayTimeStatusRenderer", Obj("style", "LIVE_PLACEHOLDER", "text", Obj("simpleText", "LIVE"))),
            Obj("thumbnailOverlayTimeStatusRenderer", Obj("style", "DEFAULT", "text", Obj("simpleText", "LIVE")))
        };
        p = InnerTubeJson.Parse(Json.Object(Search(notLive)));
        Check(p.Items.Count == 1 && p.Items[0].LiveStatus == "" && p.Items[0].Kind == "video", "LegacyVideo does not falsely classify LIVE_PLACEHOLDER or text=LIVE as live");

        // 4. upcomingEventData precedence over live badge
        var upcoming = Video(Id4, "Upcoming");
        var uMap = InnerTubeJson.Map(InnerTubeJson.At(upcoming, "videoRenderer"));
        uMap["upcomingEventData"] = Obj("startTime", "1893456000");
        uMap["badges"] = new[] { Obj("metadataBadgeRenderer", Obj("style", "BADGE_STYLE_TYPE_LIVE_NOW")) };
        p = InnerTubeJson.Parse(Json.Object(Search(upcoming)));
        Check(p.Items.Count == 1 && p.Items[0].LiveStatus == "is_upcoming" && p.Items[0].Kind == "live", "LegacyVideo gives upcomingEventData precedence over live badge");

        // 5. Streamed -> was_live
        var streamed = Video(Id, "Streamed");
        InnerTubeJson.Map(InnerTubeJson.At(streamed, "videoRenderer"))["publishedTimeText"] = Obj("simpleText", "Streamed 2 hours ago");
        p = InnerTubeJson.Parse(Json.Object(Search(streamed)));
        Check(p.Items.Count == 1 && p.Items[0].LiveStatus == "was_live" && p.Items[0].Kind == "live", "LegacyVideo classifies streamed publishedTimeText as was_live");

        // 6. All 5 legacy renderer keys recognized via HashSet
        string[] renderers = { "videoRenderer", "gridVideoRenderer", "playlistVideoRenderer", "playlistPanelVideoRenderer", "reelItemRenderer" };
        foreach (string r in renderers) {
            var entry = Obj(r, Obj("videoId", Id, "title", Obj("simpleText", r)));
            p = InnerTubeJson.Parse(Json.Object(Search(entry)));
            Check(p.Recognized && p.Items.Count == 1 && p.Items[0].Id == Id, "Legacy renderer recognized via HashSet: " + r);
        }
    }

    static async Task TestConfigTtlAndWarmup() {
        var now = new DateTime(2026, 12, 21, 10, 0, 0, DateTimeKind.Utc);
        int bootstraps = 0;
        var client = new InnerTubeClient(new Settings(), false, "en", (req, ct) => {
            if (req.Body == null) { bootstraps++; return Task.FromResult(Config()); }
            return Task.FromResult(Search(Video(Id)));
        });
        SetClientClock(client, delegate { return now; });
        await client.BrowsePage("ytsearch:a", 0, 1, false, CancellationToken.None, null, true);
        Check(bootstraps == 1, "initial request bootstraps InnerTube config once");
        now = now.AddMinutes(59);
        await client.BrowsePage("ytsearch:b", 0, 1, false, CancellationToken.None, null, true);
        Check(bootstraps == 1, "InnerTube config reused within 60-minute TTL (+59 min)");
        now = now.AddMinutes(2);
        await client.BrowsePage("ytsearch:c", 0, 1, false, CancellationToken.None, null, true);
        Check(bootstraps == 2, "InnerTube config refreshes after 60-minute TTL (+61 min)");

        Check(GetConfigTtl() == TimeSpan.FromMinutes(60), "InnerTubeClient.ConfigTtl is 60 minutes");
        Check(ShouldWarmAuthenticated(new Settings { Auth = "saved", AuthMedia = false }), "WarmCatalogue uses authenticated client for saved auth even when AuthMedia=false");
        Check(ShouldWarmAuthenticated(new Settings { Auth = "file", AuthMedia = false }), "WarmCatalogue uses authenticated client for file auth even when AuthMedia=false");
        Check(!ShouldWarmAuthenticated(new Settings { Auth = "none", AuthMedia = true }), "WarmCatalogue uses guest client when Auth=none");
    }

    static async Task TestResolveChannelKeepsHeader() {
        var client = new InnerTubeClient(new Settings(), false, "en", (req, ct) => {
            if (req.Body == null) return Task.FromResult(Config());
            if (req.Path.Contains("resolve_url")) return Task.FromResult(Encode(Obj("endpoint", Obj("browseEndpoint", Obj("browseId", Channel)))));
            return Task.FromResult(Encode(Obj("header", Obj("c4TabbedHeaderRenderer", Obj("title", "Header Fallback Title")))));
        });
        var ch = await client.ResolveChannel("@headeronly", CancellationToken.None, null);
        Check(ch.Id == Channel && ch.Title == "Header Fallback Title", "ResolveChannel preserves header.c4TabbedHeaderRenderer.title");
    }

    static async Task TestProgressivePartialCallbacks() {
        // 1. Search page 0: 2 + 2 -> onPartial fires once before continuation #2 completes.
        int calls = 0;
        var partials = new List<PlaylistBatch>();
        bool sawContinuation = false;
        var searchClient = new InnerTubeClient(new Settings(), false, "en", async (req, ct) => {
            if (req.Body == null) return Config();
            calls++;
            if (calls == 1) return Search(Video(Id, "One"), Video(Id2, "Two"), Token("T1"));
            await Task.Delay(25, ct);
            sawContinuation = true;
            return Next(Video(Id3, "Three"), Video(Id4, "Four"));
        });
        bool partialBeforeContinuation = false;
        var result = await searchClient.BrowsePage("ytsearch:prog", 0, 4, false, CancellationToken.None, null, true, delegate(PlaylistBatch batch) {
            partialBeforeContinuation = !sawContinuation;
            partials.Add(batch);
            batch.Items[0].Title = "MUTATED_BY_UI";
        });
        Check(partials.Count == 1 && partialBeforeContinuation && partials[0].Items.Count == 2 && partials[0].HasMore,
            "BrowsePage fires onPartial once with first batch before continuation finishes");
        Check(result.Items.Count == 4 && !result.HasMore && result.Items[0].Title == "One",
            "BrowsePage final result returns full page isolated from partial mutations");

        // 2. Does not fire when HTTP #1 already satisfies size, when Ended, or when page > 0.
        int unexpected = 0;
        var fullFirst = new InnerTubeClient(new Settings(), false, "en", (req, ct) =>
            Task.FromResult(req.Body == null ? Config() : Search(Video(Id), Video(Id2), Token("MORE"))));
        await fullFirst.BrowsePage("ytsearch:full", 0, 2, false, CancellationToken.None, null, true, delegate { unexpected++; });
        Check(unexpected == 0, "onPartial does not fire when first response already satisfies PageSize");

        var endedFirst = new InnerTubeClient(new Settings(), false, "en", (req, ct) =>
            Task.FromResult(req.Body == null ? Config() : Search(Video(Id))));
        await endedFirst.BrowsePage("ytsearch:ended", 0, 4, false, CancellationToken.None, null, true, delegate { unexpected++; });
        Check(unexpected == 0, "onPartial does not fire when first response has no continuation");

        int pageCalls = 0;
        var pageTwo = new InnerTubeClient(new Settings(), false, "en", (req, ct) => {
            if (req.Body == null) return Task.FromResult(Config());
            pageCalls++;
            return Task.FromResult(pageCalls == 1 ? Search(Video(Id), Token("P1")) : Next(Video(Id2), Token("P2")));
        });
        await pageTwo.BrowsePage("ytsearch:p2", 1, 1, false, CancellationToken.None, null, false, delegate { unexpected++; });
        Check(unexpected == 0, "onPartial does not fire for page > 0");

        // 3. Filtered BrowseVisiblePage: HTTP #1 has only shorts (0 videos) -> wait for HTTP #2 (1 video) -> finish on HTTP #3 (2 videos).
        var shorts = Obj("shortsLockupViewModel", Obj("onTap", Obj("innertubeCommand", Obj("reelWatchEndpoint", Obj("videoId", Id))), "overlayMetadata", Obj("primaryText", Obj("content", "Short"))));
        int visCalls = 0;
        var visPartials = new List<PlaylistBatch>();
        var visClient = new InnerTubeClient(new Settings(), false, "en", (req, ct) => {
            if (req.Body == null) return Task.FromResult(Config());
            visCalls++;
            if (visCalls == 1) return Task.FromResult(Search(shorts, Token("V1")));
            if (visCalls == 2) return Task.FromResult(Next(Video(Id2, "V2"), shorts, Token("V2")));
            return Task.FromResult(Next(Video(Id3, "V3")));
        });
        var visResult = await visClient.BrowseVisiblePage("ytsearch:vis", 0, 2, false, "video", CancellationToken.None, null, true, delegate(PlaylistBatch batch) {
            visPartials.Add(batch);
        });
        Check(visPartials.Count == 1 && visPartials[0].Items.Count == 1 && visPartials[0].Items[0].Id == Id2 && visResult.Items.Count == 2,
            "filtered BrowseVisiblePage emits onPartial on first non-empty matching batch only");

        // 4. Cancellation during continuation #2 after onPartial keeps gate usable and preserves page #1.
        int cHeads = 0, cNext = 0, cPartials = 0;
        using (var cts = new CancellationTokenSource()) {
            var cancelClient = new InnerTubeClient(new Settings(), false, "en", (req, ct) => {
                if (req.Body == null) return Task.FromResult(Config());
                if (!Json.Object(req.Body).ContainsKey("continuation")) { cHeads++; return Task.FromResult(Search(Video(Id), Token("C1"))); }
                if (++cNext == 1) { cts.Cancel(); ct.ThrowIfCancellationRequested(); }
                return Task.FromResult(Next(Video(Id2)));
            });
            await RejectAsync<OperationCanceledException>(
                () => cancelClient.BrowsePage("ytsearch:cancel-prog", 0, 2, false, cts.Token, null, true, delegate { cPartials++; }),
                "cancellation during continuation after onPartial propagates OperationCanceledException");
            Check(cPartials == 1, "onPartial fired before continuation cancellation");
            var retried = await cancelClient.BrowsePage("ytsearch:cancel-prog", 0, 2, false, CancellationToken.None, null, true);
            Check(cHeads == 1 && cNext == 2 && retried.Items.Count == 2,
                "cancellation after onPartial releases gate and preserves validated page 1 for retry");
        }
    }

    static async Task TestVideoGridConcurrency() {
        Check(VideoGrid.ThumbnailConcurrencyFor(new Settings { ResourceProfile = ResourceProfiles.Eco, FeedPreset = 0 }) == 2,
            "Eco profile uses 2 thumbnail slots");
        Check(VideoGrid.ThumbnailConcurrencyFor(new Settings { ResourceProfile = ResourceProfiles.Balanced }) == 4,
            "Balanced profile uses 4 thumbnail slots");
        Check(VideoGrid.ThumbnailConcurrencyFor(new Settings { ResourceProfile = ResourceProfiles.Performance }) == 4,
            "Performance profile uses 4 thumbnail slots");
        Check(VideoGrid.ThumbnailConcurrencyFor(new Settings { ResourceProfile = ResourceProfiles.Custom, FeedPreset = 0 }) == 2,
            "Custom profile with FeedPreset=0 uses 2 thumbnail slots");
        Check(VideoGrid.ThumbnailConcurrencyFor(new Settings { ResourceProfile = ResourceProfiles.Custom, FeedPreset = 1 }) == 4,
            "Custom profile with FeedPreset>=1 uses 4 thumbnail slots");

        using (var grid = new VideoGrid()) {
            Check(grid.Controls.Count == 0, "VideoGrid maintains zero child controls");
            grid.ThumbnailConcurrency = 0;
            Check(grid.ThumbnailConcurrency == 1, "VideoGrid.ThumbnailConcurrency clamps lower bound to 1");
            grid.ThumbnailConcurrency = 99;
            Check(grid.ThumbnailConcurrency == 8, "VideoGrid.ThumbnailConcurrency clamps upper bound to 8");

            grid.ThumbnailConcurrency = 2;
            var acquire = typeof(VideoGrid).GetMethod("AcquireThumbnailSlot", BindingFlags.Instance | BindingFlags.NonPublic);
            var release = typeof(VideoGrid).GetMethod("ReleaseThumbnailSlot", BindingFlags.Instance | BindingFlags.NonPublic);

            var t1 = (Task)acquire.Invoke(grid, new object[] { CancellationToken.None });
            var t2 = (Task)acquire.Invoke(grid, new object[] { CancellationToken.None });
            var t3 = (Task)acquire.Invoke(grid, new object[] { CancellationToken.None });
            var t4 = (Task)acquire.Invoke(grid, new object[] { CancellationToken.None });
            var t5 = (Task)acquire.Invoke(grid, new object[] { CancellationToken.None });
            Check(t1.IsCompleted && t2.IsCompleted && !t3.IsCompleted && !t4.IsCompleted && !t5.IsCompleted,
                "Eco limit of 2 holds extra thumbnail waiters queued");

            grid.ThumbnailConcurrency = 4;
            await Task.WhenAll(t3, t4).ConfigureAwait(false);
            Check(!t5.IsCompleted, "raising limit from 2 to 4 wakes 2 queued waiters immediately and keeps 5th queued");

            release.Invoke(grid, null);
            await t5.ConfigureAwait(false);
            Check(t5.IsCompleted, "releasing a slot wakes the next queued waiter");

            // Release all 4 active slots and confirm a cancelled waiter does not leak capacity.
            for (int i = 0; i < 4; i++) release.Invoke(grid, null);
            grid.ThumbnailConcurrency = 1;
            var hold = (Task)acquire.Invoke(grid, new object[] { CancellationToken.None });
            using (var cts = new CancellationTokenSource()) {
                var canceledWaiter = (Task)acquire.Invoke(grid, new object[] { cts.Token });
                var nextWaiter = (Task)acquire.Invoke(grid, new object[] { CancellationToken.None });
                cts.Cancel();
                await RejectAsync<TaskCanceledException>(() => canceledWaiter, "cancelled thumbnail waiter terminates cleanly").ConfigureAwait(false);
                release.Invoke(grid, null);
                await nextWaiter.ConfigureAwait(false);
                Check(hold.IsCompleted && nextWaiter.IsCompleted, "cancelled thumbnail waiter does not leak a slot");
                release.Invoke(grid, null);
            }
        }
    }
}
