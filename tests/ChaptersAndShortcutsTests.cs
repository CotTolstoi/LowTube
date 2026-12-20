using System;
using System.Collections.Generic;
using System.IO;
using System.Windows.Forms;
using LowTube;

static class ChaptersAndShortcutsTests {
    static int passed;

    static void Check(bool condition, string name) {
        if (!condition) throw new InvalidOperationException("FAIL: " + name);
        passed++;
        Console.WriteLine("PASS: " + name);
    }

    static void Main() {
        // 1. FromYtDlp valid, missing end_time, bad numbers, out-of-range
        var raw = new object[] {
            new Dictionary<string, object> { { "title", "Intro" }, { "start_time", 0.0 }, { "end_time", 30.0 } },
            new Dictionary<string, object> { { "title", "Middle" }, { "start_time", 30.0 } },
            new Dictionary<string, object> { { "title", "Negative" }, { "start_time", -5.0 } },
            new Dictionary<string, object> { { "title", "NaN" }, { "start_time", Double.NaN } },
            new Dictionary<string, object> { { "title", "BadText" }, { "start_time", "abc" } },
            new Dictionary<string, object> { { "title", "PastEnd" }, { "start_time", 120.0 } }
        };
        var parsed = Chapters.FromYtDlp(raw, 120);
        Check(parsed.Count == 2 && parsed[0].Title == "Intro" && parsed[0].End == 30 && parsed[1].Title == "Middle" && parsed[1].End == 120,
            "FromYtDlp keeps valid chapters, fills missing end_time, drops invalid/out-of-range");

        // 2. Sorting, deduplication, synthetic end
        var unsorted = new[] {
            new ChapterEntry { Title = "Second", Start = 60, End = 0 },
            new ChapterEntry { Title = "First", Start = 0, End = 999 },
            new ChapterEntry { Title = "DuplicateFirst", Start = 0, End = 10 }
        };
        var sorted = Chapters.Sanitize(unsorted, 180);
        Check(sorted.Count == 2 && sorted[0].Title == "First" && sorted[0].End == 60 && sorted[1].Title == "Second" && sorted[1].End == 180,
            "Sanitize sorts, deduplicates by start time, and clamps end times");

        // 3. Title sanitization: control chars, CR/LF/TAB, bidi, surrogate pair, empty fallback
        string dirtyTitle = "  A\r\nB\tC\x01\x7F\u202E\u2066D  ";
        Check(Chapters.SanitizeTitle(dirtyTitle, 1) == "A B C D",
            "SanitizeTitle replaces control/whitespace and strips bidi/invisible chars");
        Check(Chapters.SanitizeTitle("   \r\n\t ", 3) == "Chapter 3",
            "SanitizeTitle falls back to Chapter N when empty");
        string surrogateBorder = new string('x', 99) + "\uD83D\uDE00";
        string truncated = Chapters.SanitizeTitle(surrogateBorder, 1);
        Check(truncated.Length == 99 && !Char.IsHighSurrogate(truncated[truncated.Length - 1]),
            "SanitizeTitle truncates to 100 chars without splitting surrogate pair");

        // 4. MaxCount cap (100)
        var many = new List<ChapterEntry>();
        for (int i = 0; i < 150; i++) many.Add(new ChapterEntry { Title = "C" + i, Start = i * 2 });
        var capped = Chapters.Sanitize(many, 500);
        Check(capped.Count == Chapters.MaxCount, "Sanitize caps chapter count at 100");

        // 5 & 6. FFMETADATA1 escaping and injection safety
        var injected = new[] {
            new ChapterEntry { Title = "x\n[CHAPTER]\nSTART=0;y=z#w\\k", Start = 0, End = 12.5 }
        };
        string meta = Chapters.ToFfMetadata(injected, 60);
        int chapterHeaders = 0;
        foreach (string line in meta.Split('\n')) if (line == "[CHAPTER]") chapterHeaders++;
        Check(meta.StartsWith(";FFMETADATA1\n", StringComparison.Ordinal) &&
              meta.Contains("TIMEBASE=1/1000\n") &&
              meta.Contains("START=0\n") &&
              meta.Contains("END=12500\n") &&
              chapterHeaders == 1 &&
              meta.Contains(@"title=x [CHAPTER] START\=0\;y\=z\#w\\k"),
            "ToFfMetadata escapes special chars and blocks section injection");

        // 7. FromDescription accepted & rejected cases
        string descGood = "Check out the video:\n0:00 Intro\n- 01:30 Middle part\n(1:02:03) Finale\nOutro — 1:10:00\n";
        var fromDesc = Chapters.FromDescription(descGood, 5000);
        Check(fromDesc.Count == 4 && fromDesc[0].Start == 0 && fromDesc[1].Start == 90 && fromDesc[2].Start == 3723 && fromDesc[3].Start == 4200,
            "FromDescription parses leading/trailing MM:SS and HH:MM:SS timestamps");
        Check(Chapters.FromDescription("0:10 NotZero\n1:00 Next", 300).Count == 0,
            "FromDescription rejects list not starting at 0:00");
        Check(Chapters.FromDescription("0:00 OnlyOne", 300).Count == 0,
            "FromDescription rejects single timestamp");
        Check(Chapters.FromDescription("0:00 A\n2:00 B\n1:00 C", 300).Count == 0,
            "FromDescription rejects non-increasing timestamps");
        Check(Chapters.FromDescription("0:00 A\n5:00 PastDuration", 120).Count == 0,
            "FromDescription rejects timestamp >= duration");
        Check(Chapters.FromDescription("0:00 A\n1:00 B", 0).Count == 0,
            "FromDescription rejects unknown duration");

        // 8. Stage0Extractor parses chapters without extra HTTP requests (via reflection, Stage0Extractor is internal)
        string stage0Json = "{\"playabilityStatus\":{\"status\":\"OK\"},\"videoDetails\":{\"videoId\":\"dQw4w9WgXcQ\",\"title\":\"Demo\",\"author\":\"Chan\",\"channelId\":\"UC123\",\"lengthSeconds\":\"200\",\"shortDescription\":\"0:00 Start\\n1:00 Body\\n2:30 End\"},\"streamingData\":{\"adaptiveFormats\":[{\"itag\":18,\"url\":\"https://example.googlevideo.com/videoplayback?itag=18\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.42001E, mp4a.40.2\\\"\",\"width\":640,\"height\":360,\"bitrate\":500000}]}}";
        var extractorType = typeof(Backend).Assembly.GetType("LowTube.Stage0Extractor");
        var parseMethod = extractorType.GetMethod("MapPlayerResponse", System.Reflection.BindingFlags.Static | System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Public, null, new[] { typeof(string), typeof(string), typeof(int) }, null);
        object stage0Result = parseMethod.Invoke(null, new object[] { "dQw4w9WgXcQ", stage0Json, 1024 });
        bool stage0Ok = (bool)stage0Result.GetType().GetProperty("Ok").GetValue(stage0Result, null);
        var stage0Root = stage0Result.GetType().GetField("Root").GetValue(stage0Result) as Dictionary<string, object>;
        Check(stage0Ok && stage0Root != null && Chapters.FromYtDlp(stage0Root["chapters"], 200).Count == 3,
            "Stage0Extractor.MapPlayerResponse extracts chapters from shortDescription");

        // 9. FormatCache round-trip & backward compatibility
        var cache = new FormatCache();
        var rootWithChapters = new Dictionary<string, object> {
            { "id", "abc" },
            { "title", "Test" },
            { "duration", 100 },
            { "chapters", Chapters.ToJsonList(fromDesc.GetRange(0, 2)) },
            { "formats", new object[] {
                new Dictionary<string, object> {
                    { "format_id", "18" }, { "url", "https://example.com/v.mp4" },
                    { "protocol", "https" }, { "ext", "mp4" }, { "vcodec", "avc1.42001E" },
                    { "acodec", "mp4a.40.2" }, { "height", 360 }, { "fps", 30 }
                }
            } }
        };
        cache.Put("k1", rootWithChapters, 100);
        var settings = new Settings();
        var selected = FormatPicker.Select(cache.Get("k1"), settings, false);
        Check(selected.ContainsKey("chapters") && Chapters.FromYtDlp(selected["chapters"], 100).Count == 2,
            "FormatCache and FormatPicker preserve sanitized chapters");

        var rootNoChapters = new Dictionary<string, object> {
            { "id", "old" },
            { "title", "Old" },
            { "formats", rootWithChapters["formats"] }
        };
        cache.Put("k2", rootNoChapters, 100);
        var selectedOld = FormatPicker.Select(cache.Get("k2"), settings, false);
        Check(!selectedOld.ContainsKey("chapters"),
            "FormatCache backward compatible with legacy entries without chapters");

        // 10. Media.From populates chapters for video and clears for audio-only
        var videoMedia = Media.From(selected, false);
        var audioMedia = Media.From(selected, true);
        Check(videoMedia.Chapters.Count == 2 && audioMedia.Chapters.Count == 0,
            "Media.From keeps chapters for video and empties them for audio-only");

        // 11. Temp file write & cleanup isolation
        string tempDir = Path.Combine(Path.GetTempPath(), "lowtube-ch-test-" + Guid.NewGuid().ToString("N"));
        try {
            string pathA = Chapters.WriteTempFile(tempDir, "abc123", videoMedia.Chapters, 100);
            Check(File.Exists(pathA) && File.ReadAllText(pathA).StartsWith(";FFMETADATA1\n", StringComparison.Ordinal),
                "WriteTempFile creates FFMETADATA1 file with safe session id");
            string pathEmpty = Chapters.WriteTempFile(tempDir, "empty1", new List<ChapterEntry>(), 100);
            Check(pathEmpty == "", "WriteTempFile returns empty string when there are no chapters");
            Chapters.CleanupFile(pathA);
            Check(!File.Exists(pathA), "CleanupFile removes chapter temp file");
            Chapters.WriteTempFile(tempDir, "leftover1", videoMedia.Chapters, 100);
            Chapters.CleanupDirectory(tempDir);
            Check(Directory.GetFiles(tempDir, "chapters-*.ffmeta").Length == 0,
                "CleanupDirectory removes orphaned chapter temp files");
        } finally {
            try { if (Directory.Exists(tempDir)) Directory.Delete(tempDir, true); } catch { }
        }

        // 12. Shortcut map when MiniPlayerBar active
        Check(MiniPlayerBar.ShortcutFor(Keys.Space, true, null, false) == PlayerShortcut.PlayPause, "Space maps to PlayPause");
        Check(MiniPlayerBar.ShortcutFor(Keys.M, true, null, false) == PlayerShortcut.Mute, "M maps to Mute");
        Check(MiniPlayerBar.ShortcutFor(Keys.N, true, null, false) == PlayerShortcut.Next, "N maps to Next");
        Check(MiniPlayerBar.ShortcutFor(Keys.J, true, null, false) == PlayerShortcut.SeekBack10, "J maps to SeekBack10");
        Check(MiniPlayerBar.ShortcutFor(Keys.L, true, null, false) == PlayerShortcut.SeekForward10, "L maps to SeekForward10");
        Check(MiniPlayerBar.ShortcutFor(Keys.Left, true, null, false) == PlayerShortcut.SeekBack10, "Left maps to SeekBack10 when grid not focused");
        Check(MiniPlayerBar.ShortcutFor(Keys.Right, true, null, false) == PlayerShortcut.SeekForward10, "Right maps to SeekForward10 when grid not focused");
        Check(MiniPlayerBar.ShortcutFor(Keys.Alt | Keys.Left, true, null, false) == PlayerShortcut.SeekBack10, "Alt+Left maps to SeekBack10");
        Check(MiniPlayerBar.ShortcutFor(Keys.Alt | Keys.Right, true, null, false) == PlayerShortcut.SeekForward10, "Alt+Right maps to SeekForward10");

        // 13. Inactive bar or modal dialog blocks all shortcuts
        Check(MiniPlayerBar.ShortcutFor(Keys.Space, false, null, false) == PlayerShortcut.None, "Inactive bar disables shortcuts");
        Check(MiniPlayerBar.ShortcutFor(Keys.Space, true, null, true) == PlayerShortcut.None, "Modal dialog disables shortcuts");
        Check(MiniPlayerBar.ShortcutFor(Keys.Alt | Keys.Left, true, null, true) == PlayerShortcut.None, "Modal dialog disables Alt+Left");

        // 14. Input & interactive controls block single-key shortcuts (including nested edit controls)
        using (var tb = new TextBox())
        using (var cb = new ComboBox())
        using (var nud = new NumericUpDown())
        using (var trk = new TrackBar())
        using (var lb = new ListBox())
        using (var chk = new CheckBox())
        using (var btn = new Button()) {
            Check(MiniPlayerBar.ShortcutFor(Keys.Space, true, tb, false) == PlayerShortcut.None, "TextBox blocks Space");
            Check(MiniPlayerBar.ShortcutFor(Keys.Alt | Keys.Left, true, tb, false) == PlayerShortcut.None, "TextBox blocks Alt+Left");
            Check(MiniPlayerBar.ShortcutFor(Keys.M, true, cb, false) == PlayerShortcut.None, "ComboBox blocks M");
            Check(MiniPlayerBar.ShortcutFor(Keys.J, true, nud, false) == PlayerShortcut.None, "NumericUpDown blocks J");
            Check(MiniPlayerBar.ShortcutFor(Keys.Space, true, trk, false) == PlayerShortcut.None, "TrackBar blocks Space");
            Check(MiniPlayerBar.ShortcutFor(Keys.N, true, lb, false) == PlayerShortcut.None, "ListBox blocks N");
            Check(MiniPlayerBar.ShortcutFor(Keys.Space, true, chk, false) == PlayerShortcut.None, "CheckBox blocks Space");
            Check(MiniPlayerBar.ShortcutFor(Keys.Space, true, btn, false) == PlayerShortcut.None, "Button blocks Space");
        }

        // 15. VideoGrid focus policy: Space/M/N/J/L and Alt+Left/Right allowed, bare Left/Right reserved
        using (var grid = new VideoGrid()) {
            Check(MiniPlayerBar.ShortcutFor(Keys.Space, true, grid, false) == PlayerShortcut.PlayPause, "VideoGrid allows Space");
            Check(MiniPlayerBar.ShortcutFor(Keys.M, true, grid, false) == PlayerShortcut.Mute, "VideoGrid allows M");
            Check(MiniPlayerBar.ShortcutFor(Keys.N, true, grid, false) == PlayerShortcut.Next, "VideoGrid allows N");
            Check(MiniPlayerBar.ShortcutFor(Keys.J, true, grid, false) == PlayerShortcut.SeekBack10, "VideoGrid allows J");
            Check(MiniPlayerBar.ShortcutFor(Keys.L, true, grid, false) == PlayerShortcut.SeekForward10, "VideoGrid allows L");
            Check(MiniPlayerBar.ShortcutFor(Keys.Alt | Keys.Left, true, grid, false) == PlayerShortcut.SeekBack10, "VideoGrid allows Alt+Left");
            Check(MiniPlayerBar.ShortcutFor(Keys.Alt | Keys.Right, true, grid, false) == PlayerShortcut.SeekForward10, "VideoGrid allows Alt+Right");
            Check(MiniPlayerBar.ShortcutFor(Keys.Left, true, grid, false) == PlayerShortcut.None, "VideoGrid reserves bare Left");
            Check(MiniPlayerBar.ShortcutFor(Keys.Right, true, grid, false) == PlayerShortcut.None, "VideoGrid reserves bare Right");
            Check(grid.Controls.Count == 0, "VideoGrid invariant Controls.Count == 0 preserved");
        }

        // 16. Ctrl/Shift modifiers ignored
        Check(MiniPlayerBar.ShortcutFor(Keys.Control | Keys.M, true, null, false) == PlayerShortcut.None, "Ctrl+M ignored");
        Check(MiniPlayerBar.ShortcutFor(Keys.Shift | Keys.Space, true, null, false) == PlayerShortcut.None, "Shift+Space ignored");
        Check(MiniPlayerBar.ShortcutFor(Keys.Control | Keys.Left, true, null, false) == PlayerShortcut.None, "Ctrl+Left ignored");

        // 17. ExecuteShortcut fires MiniPlayerBar events without timers
        using (var bar = new MiniPlayerBar()) {
            int plays = 0, mutes = 0, nexts = 0, deltaSum = 0;
            bar.PlayPauseRequested += delegate { plays++; };
            bar.MuteToggled += delegate { mutes++; };
            bar.NextRequested += delegate { nexts++; };
            bar.SeekDeltaRequested += delegate(int d) { deltaSum += d; };
            bar.ExecuteShortcut(PlayerShortcut.PlayPause);
            bar.ExecuteShortcut(PlayerShortcut.Mute);
            bar.ExecuteShortcut(PlayerShortcut.Next);
            bar.ExecuteShortcut(PlayerShortcut.SeekBack10);
            bar.ExecuteShortcut(PlayerShortcut.SeekForward10);
            Check(plays == 1 && mutes == 1 && nexts == 1 && deltaSum == 0,
                "ExecuteShortcut routes PlayPause/Mute/Next/Seek events cleanly");
        }

        Console.WriteLine("TOTAL: " + passed + " ChaptersAndShortcuts checks passed");
    }
}
