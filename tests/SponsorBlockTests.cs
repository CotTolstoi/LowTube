using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

static class SponsorBlockTests {
    static int passed;

    static void Check(bool condition, string label) {
        if (!condition) throw new Exception("FAIL: " + label);
        passed++;
        Console.WriteLine("PASS: " + label);
    }

    static string ExpectedSha256Prefix(string videoId) {
        using (var sha = SHA256.Create()) {
            byte[] hash = sha.ComputeHash(Encoding.UTF8.GetBytes(videoId));
            return (hash[0].ToString("x2", CultureInfo.InvariantCulture) + hash[1].ToString("x2", CultureInfo.InvariantCulture));
        }
    }

    static void TestHashAndUrl() {
        const string vid = "dQw4w9WgXcQ";
        string prefix = SponsorBlock.HashPrefix(vid);
        Check(prefix.Length == 4 && prefix == ExpectedSha256Prefix(vid) && prefix == prefix.ToLowerInvariant(),
            "HashPrefix returns lowercase 4-char SHA-256 prefix");
        Check(SponsorBlock.HashPrefix("short") == "" && SponsorBlock.HashPrefix("bad!id12345") == "" && SponsorBlock.HashPrefix(null) == "",
            "HashPrefix rejects invalid video IDs");

        Check(SponsorBlock.ExtractVideoId(vid, "https://www.youtube.com/watch?v=aaaaaaaaaaa") == vid,
            "ExtractVideoId prefers valid mediaId");
        Check(SponsorBlock.ExtractVideoId("", "https://youtu.be/" + vid) == vid,
            "ExtractVideoId falls back to URL");
        Check(SponsorBlock.ExtractVideoId("bad", "https://example.com/not-youtube") == "",
            "ExtractVideoId rejects invalid id and URL");

        string norm = SponsorBlock.NormalizeCategories(" OUTRO, invalid, Sponsor, sponsor, INTRO ");
        Check(norm == "sponsor,intro,outro", "NormalizeCategories canonicalizes, deduplicates, and filters whitelist");
        Check(SponsorBlock.NormalizeCategories("") == "sponsor" && SponsorBlock.NormalizeCategories("unknown,foo") == "sponsor",
            "NormalizeCategories falls back to sponsor when empty or unknown");

        string url = SponsorBlock.BuildUrl(vid, "outro,sponsor");
        Check(url.StartsWith("https://sponsor.ajay.app/api/skipSegments/" + prefix + "?", StringComparison.Ordinal),
            "BuildUrl uses k-anonymity 4-char prefix endpoint");
        Check(url.Contains("categories=%5B%22sponsor%22%2C%22outro%22%5D") && url.Contains("actionTypes=%5B%22skip%22%5D"),
            "BuildUrl properly URL-encodes categories and actionTypes JSON arrays");
        Check(!url.Contains(vid), "BuildUrl never leaks full videoId");
    }

    static void TestParsingAndSanitization() {
        const string vid = "dQw4w9WgXcQ";
        const string collision = "abcdefghijk";
        string json = "[" +
            "{\"videoID\":\"" + collision + "\",\"segments\":[{\"segment\":[0,99],\"UUID\":\"col\",\"category\":\"sponsor\",\"actionType\":\"skip\"}]}," +
            "{\"videoID\":\"" + vid + "\",\"segments\":[" +
                "{\"segment\":[50,60],\"UUID\":\"u2\",\"category\":\"intro\",\"actionType\":\"skip\"}," +
                "{\"segment\":[10,20],\"UUID\":\"u1\",\"category\":\"sponsor\",\"actionType\":\"skip\"}," +
                "{\"segment\":[20.2,25],\"UUID\":\"u1b\",\"category\":\"sponsor\",\"actionType\":\"skip\"}," +
                "{\"segment\":[15,18],\"UUID\":\"u1c\",\"category\":\"selfpromo\",\"actionType\":\"skip\"}," +
                "{\"segment\":[30,30.4],\"UUID\":\"tiny\",\"category\":\"sponsor\",\"actionType\":\"skip\"}," +
                "{\"segment\":[-5,10],\"UUID\":\"neg\",\"category\":\"sponsor\",\"actionType\":\"skip\"}," +
                "{\"segment\":[40,35],\"UUID\":\"rev\",\"category\":\"sponsor\",\"actionType\":\"skip\"}," +
                "{\"segment\":[100,864001],\"UUID\":\"huge\",\"category\":\"sponsor\",\"actionType\":\"skip\"}," +
                "{\"segment\":[70,80],\"UUID\":\"muted\",\"category\":\"sponsor\",\"actionType\":\"mute\"}," +
                "{\"segment\":[90,100],\"UUID\":\"unknowncat\",\"category\":\"music_offtopic\",\"actionType\":\"skip\"}" +
            "]}]";

        List<SponsorSegment> segs;
        var allowed = new HashSet<string>(SponsorBlock.AllowedCategories, StringComparer.Ordinal);
        bool ok = SponsorBlock.TryParseResponse(vid, json, allowed, out segs);
        Check(ok, "TryParseResponse accepts valid k-anonymity array");
        Check(segs.Count == 2, "TryParseResponse filters prefix collision, invalid bounds, <0.5s, non-skip, unknown category, and merges overlaps/gaps");
        Check(segs[0].Start == 10 && segs[0].End == 25 && segs[0].Category == "sponsor",
            "Overlapping and gap<=0.25s segments merge cleanly preserving earliest bounds and category");
        Check(segs[1].Start == 50 && segs[1].End == 60 && segs[1].Category == "intro",
            "Non-adjacent valid segment remains sorted");

        // Gap > 0.25s must NOT merge
        var separate = SponsorBlock.SanitizeSegments(new[] {
            new SponsorSegment { Start = 1, End = 5, Category = "sponsor" },
            new SponsorSegment { Start = 5.26, End = 10, Category = "sponsor" }
        });
        Check(separate.Count == 2, "Segments with gap > 0.25s stay separate");

        // NaN / Infinity rejected
        var nonFinite = SponsorBlock.SanitizeSegments(new[] {
            new SponsorSegment { Start = Double.NaN, End = 5, Category = "sponsor" },
            new SponsorSegment { Start = 1, End = Double.PositiveInfinity, Category = "sponsor" },
            new SponsorSegment { Start = Double.NegativeInfinity, End = 5, Category = "sponsor" }
        });
        Check(nonFinite.Count == 0, "SanitizeSegments rejects NaN and Infinity");

        // 64-segment cap
        var many = new List<SponsorSegment>();
        for (int i = 0; i < 80; i++) {
            many.Add(new SponsorSegment { Start = i * 10, End = i * 10 + 5, Category = "sponsor" });
        }
        var capped = SponsorBlock.SanitizeSegments(many);
        Check(capped.Count == 64 && capped[0].Start == 0 && capped[63].Start == 630,
            "SanitizeSegments caps result at 64 segments after sorting/merging");

        // Malformed JSON / non-array rejected
        List<SponsorSegment> bad;
        Check(!SponsorBlock.TryParseResponse(vid, "{not json", allowed, out bad), "Malformed JSON returns false");
        Check(!SponsorBlock.TryParseResponse(vid, "{\"videoID\":\"" + vid + "\"}", allowed, out bad), "Non-array JSON root returns false");
        Check(!SponsorBlock.TryParseResponse(vid, new string(' ', SponsorBlock.MaxResponseBytes + 1), allowed, out bad),
            "Oversized (>512 KiB) payload rejected");

        // Compact invariant serialization
        var savedCulture = Thread.CurrentThread.CurrentCulture;
        try {
            Thread.CurrentThread.CurrentCulture = CultureInfo.GetCultureInfo("uk-UA");
            string payload = SponsorBlock.SerializeForPlayer(new[] {
                new SponsorSegment { Start = 12.3456, End = 45.5, Category = "sponsor" },
                new SponsorSegment { Start = 50, End = 60, Category = "bad\"cat" }
            });
            Check(payload == "[{\"s\":12.346,\"e\":45.5,\"c\":\"sponsor\"}]",
                "SerializeForPlayer emits compact invariant JSON and drops invalid categories");
            Check(SponsorBlock.SerializeForPlayer(null) == "[]", "SerializeForPlayer returns [] for null");
        } finally {
            Thread.CurrentThread.CurrentCulture = savedCulture;
        }
    }

    static void TestCacheAndCircuitBreaker() {
        DateTime now = new DateTime(2026, 1, 1, 0, 0, 0, DateTimeKind.Utc);
        int calls = 0;
        Func<SponsorBlockRequest, CancellationToken, Task<SponsorBlockResponse>> handler = null;
        var client = new SponsorBlockClient(
            delegate(SponsorBlockRequest req, CancellationToken ct) {
                calls++;
                return handler(req, ct);
            },
            delegate { return now; });

        // 404 cached as empty without tripping circuit breaker
        handler = delegate { return Task.FromResult(new SponsorBlockResponse { StatusCode = 404, Body = "" }); };
        var r1 = client.FetchAsync("dQw4w9WgXcQ", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        var r2 = client.FetchAsync("dQw4w9WgXcQ", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(r1.Count == 0 && r2.Count == 0 && calls == 1 && client.ConsecutiveFailures == 0 && !client.IsCircuitOpen,
            "HTTP 404 caches empty result for TTL and does not trip circuit breaker");

        // TTL expiry re-fetches after 30 minutes
        now = now.AddMinutes(31);
        handler = delegate { return Task.FromResult(new SponsorBlockResponse { StatusCode = 200, Body = "[]" }); };
        client.FetchAsync("dQw4w9WgXcQ", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(calls == 2, "Cache entry expires after 30 minutes TTL");

        // 3 consecutive transient failures trip 5-minute cooldown
        int beforeFail = calls;
        handler = delegate { return Task.FromResult(new SponsorBlockResponse { StatusCode = 500, Body = "" }); };
        client.FetchAsync("aaaaaaaaaaa", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        client.FetchAsync("bbbbbbbbbbb", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(!client.IsCircuitOpen && client.ConsecutiveFailures == 2, "2 transient failures do not open circuit breaker");
        handler = delegate { throw new TimeoutException("simulated timeout"); };
        client.FetchAsync("ccccccccccc", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(client.IsCircuitOpen && client.ConsecutiveFailures == 3 && calls == beforeFail + 3,
            "3rd transient failure opens 5-minute circuit breaker cooldown");

        // During cooldown, transport is NOT called
        int duringCooldown = calls;
        client.FetchAsync("ddddddddddd", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(calls == duringCooldown, "Open circuit breaker skips transport calls during cooldown");

        // Already-cached entry still served during cooldown
        var cachedHit = client.FetchAsync("dQw4w9WgXcQ", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(cachedHit.Count == 0 && calls == duringCooldown, "Cached entry remains accessible during circuit breaker cooldown");

        // Recovery after 5-minute cooldown resets failure counter
        now = now.AddMinutes(5);
        Check(!client.IsCircuitOpen, "Circuit breaker closes after 5-minute cooldown");
        handler = delegate {
            return Task.FromResult(new SponsorBlockResponse {
                StatusCode = 200,
                Body = "[{\"videoID\":\"eeeeeeeeeee\",\"segments\":[{\"segment\":[5,15],\"UUID\":\"ok\",\"category\":\"sponsor\",\"actionType\":\"skip\"}]}]"
            });
        };
        var recovered = client.FetchAsync("eeeeeeeeeee", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(recovered.Count == 1 && client.ConsecutiveFailures == 0 && !client.IsCircuitOpen,
            "Successful fetch after cooldown resets circuit breaker");

        // Invalid JSON counts as transient failure
        handler = delegate { return Task.FromResult(new SponsorBlockResponse { StatusCode = 200, Body = "not-json" }); };
        client.FetchAsync("fffffffffff", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(client.ConsecutiveFailures == 1, "Invalid JSON counts as transient failure");

        // 404 resets failure count
        handler = delegate { return Task.FromResult(new SponsorBlockResponse { StatusCode = 404, Body = "" }); };
        client.FetchAsync("ggggggggggg", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(client.ConsecutiveFailures == 0, "HTTP 404 resets transient failure count");

        // Caller cancellation rethrows without tripping breaker
        bool cancelled = false;
        using (var cts = new CancellationTokenSource()) {
            handler = delegate(SponsorBlockRequest req, CancellationToken ct) {
                cts.Cancel();
                ct.ThrowIfCancellationRequested();
                return Task.FromResult(new SponsorBlockResponse { StatusCode = 200, Body = "[]" });
            };
            try {
                client.FetchAsync("hhhhhhhhhhh", "sponsor", cts.Token).GetAwaiter().GetResult();
            } catch (OperationCanceledException) {
                cancelled = true;
            }
        }
        Check(cancelled && client.ConsecutiveFailures == 0, "Caller cancellation rethrows and does not trip breaker");

        // LRU eviction at 128 entries
        client.Clear();
        handler = delegate { return Task.FromResult(new SponsorBlockResponse { StatusCode = 200, Body = "[]" }); };
        string oldestId = "id000000000";
        for (int i = 0; i < 128; i++) {
            string id = "id" + i.ToString("000000000", CultureInfo.InvariantCulture);
            client.FetchAsync(id, "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        }
        Check(client.CacheCount == 128, "LRU cache fills to exactly 128 entries");
        // Promote oldestId so id000000001 becomes LRU victim
        int beforePromote = calls;
        client.FetchAsync(oldestId, "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(calls == beforePromote, "LRU Get hit promotes entry without calling transport");
        client.FetchAsync("id000000128", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(client.CacheCount == 128, "LRU cache stays capped at 128 after eviction");
        int beforeCheckOldest = calls;
        client.FetchAsync(oldestId, "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(calls == beforeCheckOldest, "Promoted oldest entry survives LRU eviction");
        client.FetchAsync("id000000001", "sponsor", CancellationToken.None).GetAwaiter().GetResult();
        Check(calls == beforeCheckOldest + 1, "Least-recently-used entry was evicted");
    }

    static void ClickButton(IButtonControl button) {
        var onClick = typeof(Button).GetMethod("OnClick", BindingFlags.Instance | BindingFlags.NonPublic);
        onClick.Invoke((Button)button, new object[] { EventArgs.Empty });
    }

    static void TestSettingsAndForm() {
        var defaults = new Settings();
        Check(defaults.SponsorBlock == false && defaults.SponsorBlockCategories == "sponsor",
            "Settings defaults disable SponsorBlock with sponsor category");

        // Round-trip through JsonCodec
        string serialized = Json.Serializer().Serialize(new Settings { SponsorBlock = true, SponsorBlockCategories = "sponsor,intro,outro" });
        var loaded = Json.Serializer().Deserialize<Settings>(serialized);
        Check(loaded.SponsorBlock && loaded.SponsorBlockCategories == "sponsor,intro,outro",
            "Settings SponsorBlock fields round-trip via JsonCodec");

        // Legacy settings.json without SponsorBlock fields keeps defaults
        var legacy = Json.Serializer().Deserialize<Settings>("{\"Height\":720}");
        Check(!legacy.SponsorBlock && legacy.SponsorBlockCategories == "sponsor",
            "Legacy settings JSON defaults SponsorBlock to disabled/sponsor");

        // Headless VideoSettingsForm category enablement & fallback to "sponsor"
        using (var form = new VideoSettingsForm(new Settings { SponsorBlock = false, SponsorBlockCategories = "sponsor,intro" }, 1.0)) {
            Check(!form.IsHandleCreated, "VideoSettingsForm stays headless without handle");
            var master = (CheckBox)form.Controls.Find("SponsorBlockEnabled", true).Single();
            var sponsor = (CheckBox)form.Controls.Find("SponsorBlockCat_sponsor", true).Single();
            var selfpromo = (CheckBox)form.Controls.Find("SponsorBlockCat_selfpromo", true).Single();
            var interaction = (CheckBox)form.Controls.Find("SponsorBlockCat_interaction", true).Single();
            var intro = (CheckBox)form.Controls.Find("SponsorBlockCat_intro", true).Single();
            var outro = (CheckBox)form.Controls.Find("SponsorBlockCat_outro", true).Single();

            Check(!master.Checked && !sponsor.Enabled && !selfpromo.Enabled && !interaction.Enabled && !intro.Enabled && !outro.Enabled,
                "Category checkboxes are disabled when SponsorBlock is unchecked");
            Check(sponsor.Checked && intro.Checked && !selfpromo.Checked && !interaction.Checked && !outro.Checked,
                "Category checkboxes initialize from SponsorBlockCategories CSV");

            master.Checked = true;
            Check(sponsor.Enabled && selfpromo.Enabled && interaction.Enabled && intro.Enabled && outro.Enabled,
                "Enabling SponsorBlock enables all 5 category checkboxes");

            // Uncheck all categories -> Apply must fall back cleanly to "sponsor"
            sponsor.Checked = false;
            intro.Checked = false;
            ClickButton(form.AcceptButton);
            Check(form.Selection != null && form.Selection.SponsorBlock && form.Selection.SponsorBlockCategories == "sponsor",
                "VideoSettingsForm Apply falls back to sponsor when enabled with zero categories checked");
        }

        using (var form2 = new VideoSettingsForm(new Settings { SponsorBlock = true, SponsorBlockCategories = "outro,selfpromo" }, 1.0)) {
            var intro = (CheckBox)form2.Controls.Find("SponsorBlockCat_intro", true).Single();
            intro.Checked = true;
            ClickButton(form2.AcceptButton);
            Check(form2.Selection != null && form2.Selection.SponsorBlock && form2.Selection.SponsorBlockCategories == "selfpromo,intro,outro",
                "VideoSettingsForm Apply saves canonical SponsorBlockCategories CSV");
        }
    }

    [STAThread]
    static void Main() {
        TestHashAndUrl();
        TestParsingAndSanitization();
        TestCacheAndCircuitBreaker();
        TestSettingsAndForm();
        Console.WriteLine("TOTAL: " + passed + " SponsorBlock checks passed");
    }
}
