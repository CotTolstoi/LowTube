using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Reflection;
using LowTube;

public static class AudioTrackRankRegressionTests {
    const string Vid = "rMW2sfAWIJU";
    static int count;

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }

    static string Track(string lang, string name, bool isDefault, int bitrate) {
        return "{\"itag\":140,\"url\":\"https://rr1.googlevideo.com/videoplayback?itag=140&lang=" + lang + "\",\"mimeType\":\"audio/mp4; codecs=\\\"mp4a.40.2\\\"\",\"bitrate\":" +
            bitrate.ToString(CultureInfo.InvariantCulture) + ",\"audioTrack\":{\"id\":\"" + lang + ".1\",\"displayName\":\"" + name + "\",\"audioIsDefault\":" + (isDefault ? "true" : "false") + "}}";
    }

    static string Plain(int itag, string mime, string codec, int bitrate, bool drc) {
        return "{\"itag\":" + itag + ",\"url\":\"https://rr1.googlevideo.com/videoplayback?itag=" + itag + (drc ? "&xtags=drc%3D1" : "") + "\",\"mimeType\":\"audio/" + mime + "; codecs=\\\"" + codec +
            "\\\"\",\"bitrate\":" + bitrate.ToString(CultureInfo.InvariantCulture) + ",\"audioQuality\":\"AUDIO_QUALITY_MEDIUM\"" + (drc ? ",\"isDrc\":true" : "") + "}";
    }

    static string PickedUrl(Dictionary<string, object> root, bool audioOnly) {
        return Json.Str(Json.Items(FormatPicker.Select(root, new Settings { Height = 720 }, audioOnly), "requested_formats").Last(), "url");
    }

    static Dictionary<string, object> Stage0Root(params string[] tracks) {
        string json = "{\"playabilityStatus\":{\"status\":\"OK\"},\"videoDetails\":{\"videoId\":\"" + Vid + "\",\"title\":\"Multi\",\"author\":\"Chan\",\"lengthSeconds\":\"120\"}," +
            "\"streamingData\":{\"adaptiveFormats\":[" +
            "{\"itag\":136,\"url\":\"https://rr1.googlevideo.com/videoplayback?itag=136\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.4d401f\\\"\",\"width\":1280,\"height\":720,\"fps\":30,\"bitrate\":2000000}," +
            String.Join(",", tracks) + "]}}";
        var map = typeof(Backend).Assembly.GetType("LowTube.Stage0Extractor").GetMethods(BindingFlags.Static | BindingFlags.NonPublic)
            .First(m => m.Name == "MapPlayerResponse" && m.GetParameters().Length == 2);
        var result = map.Invoke(null, new object[] { Vid, json });
        var root = (Dictionary<string, object>)result.GetType().GetField("Root").GetValue(result);
        if (root == null) throw new Exception("FAIL: Stage 0 fixture was not mapped");
        return root;
    }

    static string Picked(Dictionary<string, object> root, string language, bool audioOnly) {
        var selected = FormatPicker.Select(root, new Settings { Height = 720, AudioLanguage = language }, audioOnly);
        return Json.Str(Json.Items(selected, "requested_formats").Last(), "language");
    }

    static Dictionary<string, object> Audio(string id, string lang, string note, int preference, string ext) {
        return new Dictionary<string, object> {
            { "format_id", id }, { "vcodec", "none" }, { "acodec", ext == "m4a" ? "mp4a.40.2" : "opus" }, { "ext", ext }, { "protocol", "https" },
            { "language", lang }, { "format_note", note }, { "language_preference", preference }, { "url", "https://example.invalid/" + id }
        };
    }

    public static int Main() {
        try {
            L.Set("en");
            Run();
            Console.WriteLine("TOTAL: " + count + " audio track rank checks passed");
            return 0;
        } catch (Exception e) {
            Console.Error.WriteLine(e);
            return 1;
        }
    }

    static void Run() {
        foreach (int dub in new[] { 129000, 131000 }) {
            string at = " (dub at " + dub + " bps)";
            var root = Stage0Root(Track("uk", "Ukrainian original", false, 130000), Track("en-US", "English (US)", true, dub), Track("de", "German", false, 140000));
            Check(Picked(root, "auto", false) == "uk", "Stage 0 auto plays the original instead of the default dub" + at);
            Check(Picked(root, "auto", true) == "uk", "Stage 0 audio-only auto plays the original" + at);
            Check(Picked(root, "fr", false) == "uk", "Stage 0 falls back to the original when the language is missing" + at);
            Check(Picked(root, "en", false) == "en-us", "Stage 0 explicit language still selects the dub" + at);
            Check(Picked(root, "de", false) == "de", "Stage 0 explicit language still selects an unflagged dub" + at);
        }

        var onlyDefault = Stage0Root(Track("en", "English", true, 128000), Track("de", "German", false, 131000));
        Check(Picked(onlyDefault, "auto", false) == "en", "Stage 0 auto keeps the default track when none is marked original");

        var described = Stage0Root(Track("en", "English original descriptive", false, 131000), Track("en", "English", false, 128000));
        var sound = Json.Items(FormatPicker.Select(described, new Settings { Height = 720 }, true), "requested_formats").Last();
        Check(Json.Str(sound, "audio_track_name") == "English", "Stage 0 auto never prefers an audio description track");
        sound = Json.Items(FormatPicker.Select(described, new Settings { Height = 720, AudioLanguage = "en" }, true), "requested_formats").Last();
        Check(Json.Str(sound, "audio_track_name") == "English", "Stage 0 explicit language never prefers an audio description track");

        // YouTube lists its "stable volume" copy under the same itag, with an equal or slightly different bitrate.
        foreach (int extra in new[] { -10, 0, 10 }) {
            string normal = Plain(140, "mp4", "mp4a.40.2", 131462, false), drc = Plain(140, "mp4", "mp4a.40.2", 131462 + extra, true);
            foreach (var order in new[] { new[] { normal, drc }, new[] { drc, normal } }) {
                var root = Stage0Root(order);
                Check(!PickedUrl(root, false).Contains("drc") && !PickedUrl(root, true).Contains("drc"), "Stage 0 plays the normal track, not its DRC copy (bitrate " + extra.ToString("+0;-0;0", CultureInfo.InvariantCulture) + ", listed " + (order[0] == drc ? "first" : "last") + ")");
            }
        }
        var onlyDrc = Stage0Root(Plain(140, "mp4", "mp4a.40.2", 131462, true));
        Check(PickedUrl(onlyDrc, false).Contains("drc") && PickedUrl(onlyDrc, true).Contains("drc"), "Stage 0 still plays a DRC track when it is the only one");

        var candidates = TrackSelection.MatchAudioCandidates(new List<Dictionary<string, object>> {
            Audio("140-0", "de", "German (default)", 5, "m4a"), Audio("251-1", "en", "English (original)", 10, "webm")
        }, "auto");
        Check(candidates.Count == 1 && Json.Str(candidates[0], "format_id") == "251-1", "auto candidates rank the original above a default dub");
        var plain = new List<Dictionary<string, object>> { Audio("139", "", "low", -1, "m4a"), Audio("140", "", "medium", -1, "m4a") };
        plain[0].Remove("language_preference");
        Check(TrackSelection.MatchAudioCandidates(plain, "auto").Count == 2, "a missing preference ranks like an ordinary track");
    }
}
