using System;
using System.Collections.Generic;
using System.Linq;
using System.Reflection;
using System.Windows.Forms;
using LowTube;

public static class DownloadAudioDefaultRegressionTests {
    static int count;

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }

    static Dictionary<string, object> Audio(string id, string lang, string note, int preference, double abr, bool opus = false) {
        var format = new Dictionary<string, object> {
            { "format_id", id }, { "vcodec", "none" }, { "acodec", opus ? "opus" : "mp4a.40.2" }, { "ext", opus ? "webm" : "m4a" },
            { "abr", abr }, { "tbr", abr }, { "format_note", note }, { "url", "https://example.invalid/" + id }
        };
        if (lang != null) { format["language"] = lang; format["language_preference"] = preference; }
        return format;
    }

    static Dictionary<string, object> Info(params Dictionary<string, object>[] audio) {
        var video = new Dictionary<string, object> {
            { "format_id", "136" }, { "vcodec", "avc1.4d401f" }, { "acodec", "none" }, { "ext", "mp4" }, { "width", 1280 }, { "height", 720 },
            { "fps", 30 }, { "url", "https://example.invalid/136" }
        };
        return new Dictionary<string, object> { { "title", "Multi" }, { "formats", new object[] { video }.Concat(audio).ToArray() } };
    }

    static ComboBox Combo(DownloadForm form, string field) {
        return (ComboBox)typeof(DownloadForm).GetField(field, BindingFlags.Instance | BindingFlags.NonPublic).GetValue(form);
    }

    static string Selected(DownloadForm form) {
        object item = Combo(form, "quality").SelectedItem;
        return item == null ? "" : Json.Str((Dictionary<string, object>)item.GetType().GetField("Data").GetValue(item), "format_id");
    }

    static string Default(Dictionary<string, object> info, string kind, string language) {
        using (var form = new DownloadForm(new Settings { AudioDownloadFormat = kind, AudioLanguage = language }, info)) {
            Combo(form, "mode").SelectedIndex = 1;
            if (form.IsHandleCreated) throw new Exception("FAIL: the dialog must stay headless");
            return Selected(form);
        }
    }

    [STAThread]
    public static int Main() {
        try {
            L.Set("en");
            Run();
            Console.WriteLine("TOTAL: " + count + " download audio default checks passed");
            return 0;
        } catch (Exception e) {
            Console.Error.WriteLine(e);
            return 1;
        }
    }

    static void Run() {
        // Same-itag tracks differ slightly in average bitrate; 10 = original, 5 = default, -1 = other (yt-dlp).
        var dubbed = Info(Audio("140-0", "de", "German, medium", -1, 129.61), Audio("140-1", "en", "English (original), medium", 10, 129.47),
            Audio("251-0", "de", "German, medium", -1, 125.1, true), Audio("251-1", "en", "English (original), medium", 10, 124.9, true));
        Check(Default(dubbed, "M4A", "auto") == "140-1", "M4A download preselects the original track over a higher-bitrate dub");
        Check(Default(dubbed, "MP3", "auto") == "140-1", "MP3 download preselects the original track over a higher-bitrate dub");
        Check(Default(dubbed, "Opus", "auto") == "251-1", "Opus download preselects the original track over a higher-bitrate dub");
        Check(Default(dubbed, "M4A", "de") == "140-0", "download preselects the configured audio language");
        Check(Default(dubbed, "M4A", "ja") == "140-1", "download falls back to the original when the configured language is missing");

        var flagged = Info(Audio("139-1", "en", "English (original), low", 10, 48.8), Audio("140-1", "en", "English (original), medium", 10, 129.47),
            Audio("140-0", "de", "German (default), medium", 5, 129.61));
        Check(Default(flagged, "M4A", "auto") == "140-1", "download ranks the original above a default dub and keeps its best bitrate");
        Check(Default(flagged, "MP3", "de") == "140-0", "configured language still selects a default dub");

        var plain = Info(Audio("139", null, "low", 0, 48.8), Audio("140", null, "medium", 0, 129.5));
        Check(Default(plain, "M4A", "auto") == "140", "single-language video keeps the highest bitrate default");

        var drc = Info(Audio("139-drc", null, "low, DRC", 0, 49), Audio("251-drc", null, "medium, DRC", 0, 111.17, true), Audio("251", null, "medium", 0, 110.66, true));
        Check(Default(drc, "Opus", "auto") == "251", "Opus download preselects the normal track over its higher-bitrate DRC copy");
        Check(Default(drc, "M4A", "auto") == "139-drc", "a DRC track stays available when it is the only one");

        using (var form = new DownloadForm(new Settings { AudioDownloadFormat = "M4A" }, flagged)) {
            Check(Selected(form) == "136", "video mode default is unchanged");
            Combo(form, "mode").SelectedIndex = 1;
            var quality = Combo(form, "quality");
            Check(quality.Items.Count == 3, "every audio track stays available for manual choice");
            quality.SelectedIndex = 2;
            Check(Selected(form) == "140-0", "a dub can be chosen manually");
            Combo(form, "container").SelectedItem = "MP3";
            Check(Selected(form) == "140-0", "a manual track choice survives a container change");
        }
    }
}
