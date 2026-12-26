using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using LowTube;

public static class SubtitleCapRegressionTests {
    static int count;

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }

    static object[] Caption(string code) {
        return new object[] { new Dictionary<string, object> { { "ext", "vtt" }, { "url", "https://www.youtube.com/api/timedtext?lang=" + code + "&fmt=vtt" }, { "name", code } } };
    }

    public static int Main() {
        try {
            L.Set("en");
            // yt-dlp lists one automatic caption per translation language, in YouTube's order (about 156 entries, Ukrainian near the end).
            var captions = new Dictionary<string, object>();
            for (int i = 0; i < 156; i++) {
                string code = i == 142 ? "uk" : i == 155 ? "vi" : "q" + (char)('a' + i / 26) + (char)('a' + i % 26);
                captions[code] = Caption(code);
            }
            captions["uk-orig"] = Caption("uk-orig");
            var tracks = TrackSelection.ExtractSubtitles(new Dictionary<string, object> { { "automatic_captions", captions } });
            Check(tracks.Count == 157, "every translated caption language is kept: " + tracks.Count.ToString(CultureInfo.InvariantCulture));
            foreach (string code in new[] { "uk", "vi", "uk-orig" }) {
                var track = TrackSelection.SelectSubtitle(tracks, code);
                Check(track != null && track.Language == code, "late-listed caption language is selectable: " + code);
            }
            Check(TrackSelection.ToMenuSubtitleList(tracks, "off", "en").Cast<Dictionary<string, object>>().Any(t => Json.Str(t, "lang") == "uk"),
                "late-listed Ukrainian captions reach the menu");
            Console.WriteLine("TOTAL: " + count + " subtitle cap checks passed");
            return 0;
        } catch (Exception e) {
            Console.Error.WriteLine(e);
            return 1;
        }
    }
}
