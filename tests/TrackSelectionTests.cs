using System;
using System.Collections.Generic;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

public static class TrackSelectionTests {
    static int count;

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }

    static Dictionary<string, object> MakeAudio(string id, string lang, string note = "", int langPref = 0, double tbr = 128, string ext = "m4a", string protocol = "https") {
        var d = new Dictionary<string, object> {
            { "format_id", id },
            { "vcodec", "none" },
            { "acodec", "mp4a.40.2" },
            { "ext", ext },
            { "protocol", protocol },
            { "tbr", tbr },
            { "url", "https://example.invalid/audio/" + id }
        };
        if (lang != null) d["language"] = lang;
        if (note != null && note.Length > 0) d["format_note"] = note;
        if (langPref != 0) d["language_preference"] = langPref;
        return d;
    }

    static Dictionary<string, object> MakeVideo(string id, int height = 720, string protocol = "https") {
        return new Dictionary<string, object> {
            { "format_id", id },
            { "vcodec", "avc1.4D401F" },
            { "acodec", "none" },
            { "ext", "mp4" },
            { "protocol", protocol },
            { "width", 1280 },
            { "height", height },
            { "fps", 30 },
            { "url", "https://example.invalid/video/" + id }
        };
    }

    static object[] Caption(string query) {
        return new object[] { new Dictionary<string, object> { { "ext", "vtt" }, { "url", "https://www.youtube.com/api/timedtext?" + query }, { "name", query } } };
    }

    static MethodInfo FindMapPlayer() {
        var t = typeof(Backend).Assembly.GetType("LowTube.Stage0Extractor");
        foreach (var m in t.GetMethods(BindingFlags.Static | BindingFlags.NonPublic)) {
            if (m.Name == "MapPlayerResponse" && m.GetParameters().Length == 2) return m;
        }
        throw new MissingMethodException("MapPlayerResponse(string,string)");
    }

    public static int Main() {
        try {
            L.Set("en");
            Run();
            Console.WriteLine("TOTAL: " + count + " track selection checks passed");
            return 0;
        } catch (Exception e) {
            Console.Error.WriteLine(e);
            return 1;
        } finally {
            L.Set("en");
            Backend.ClearMetadataCache();
        }
    }

    static void Run() {
        // 1. Settings defaults & backward-compatible JSON round-trip
        var legacySettings = Json.Serializer().Deserialize<Settings>("{\"Height\":720}");
        Check(legacySettings.SubtitleLanguage == "off" && legacySettings.AudioLanguage == "auto",
            "legacy settings.json defaults SubtitleLanguage=off and AudioLanguage=auto");

        var savedSettings = new Settings { SubtitleLanguage = "uk", AudioLanguage = "en-us" };
        var roundTrip = Json.Serializer().Deserialize<Settings>(Json.Serializer().Serialize(savedSettings));
        Check(roundTrip.SubtitleLanguage == "uk" && roundTrip.AudioLanguage == "en-us",
            "Settings round-trips SubtitleLanguage and AudioLanguage");

        // 2. Language tag & setting validation / SafeLangTag
        Check(TrackSelection.NormalizeLanguageTag("UK-UA") == "uk-ua", "NormalizeLanguageTag trims and lowercases valid BCP-47 tag");
        Check(TrackSelection.NormalizeLanguageTag("live_chat") == "", "NormalizeLanguageTag rejects live_chat");
        Check(TrackSelection.NormalizeLanguageTag("und") == "", "NormalizeLanguageTag rejects und");
        Check(TrackSelection.NormalizeLanguageTag("en\r\n--bad") == "", "NormalizeLanguageTag rejects CRLF/injection");
        Check(TrackSelection.NormalizeLanguageTag("a b") == "", "NormalizeLanguageTag rejects spaces");
        Check(TrackSelection.NormalizeLanguageTag(new string('a', 33)) == "", "NormalizeLanguageTag rejects >32 chars");
        Check(TrackSelection.IsValidSubtitleSetting("off") && TrackSelection.IsValidSubtitleSetting("uk"), "IsValidSubtitleSetting accepts off and valid tags");
        Check(!TrackSelection.IsValidSubtitleSetting("auto") && !TrackSelection.IsValidSubtitleSetting("https://evil"), "IsValidSubtitleSetting rejects auto and URLs");
        Check(TrackSelection.IsValidAudioSetting("auto") && TrackSelection.IsValidAudioSetting("en-GB"), "IsValidAudioSetting accepts auto and valid tags");
        Check(!TrackSelection.IsValidAudioSetting("off") && !TrackSelection.IsValidAudioSetting("en;rm"), "IsValidAudioSetting rejects off and invalid chars");
        Check(TrackSelection.SafeLangTag("https://www.youtube.com/api/timedtext?sig=SECRET") == "invalid", "SafeLangTag never echoes URLs");
        Check(TrackSelection.SafeLangTag("off") == "off" && TrackSelection.SafeLangTag("auto") == "auto" && TrackSelection.SafeLangTag("uk") == "uk", "SafeLangTag returns normalized safe tokens");

        // 3. Label sanitization (bidi, control, ASS braces/backslash, surrogate boundary, fallback)
        string dirtyLabel = "  Eng\r\nlish\t{ASS}\\x\x01\x7F\u202E\u2066  ";
        string cleanedLabel = TrackSelection.SanitizeLabel(dirtyLabel, "en");
        Check(cleanedLabel == "Eng lish ASS x", "SanitizeLabel removes bidi/control/CR/LF and ASS braces/backslash");
        Check(TrackSelection.SanitizeLabel("  {}\\\n ", "uk") == "uk", "SanitizeLabel falls back to language code when emptied");
        string surrogateBorder = new string('x', 59) + "\uD83D\uDE00";
        string truncLabel = TrackSelection.SanitizeLabel(surrogateBorder, "en");
        Check(truncLabel.Length == 59 && !Char.IsHighSurrogate(truncLabel[truncLabel.Length - 1]),
            "SanitizeLabel truncates at 60 chars without splitting surrogate pairs");

        // 4. Subtitle URL validation & fmt=vtt normalization
        string validTt = "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&lang=en&signature=ABC";
        Check(TrackSelection.ValidateSubtitleUrl(validTt, true, true) == validTt + "&fmt=vtt",
            "ValidateSubtitleUrl appends fmt=vtt preserving existing query order");
        string validTtReplace = "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&fmt=srv3&lang=uk#frag";
        Check(TrackSelection.ValidateSubtitleUrl(validTtReplace, true, true) == "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ&fmt=vtt&lang=uk",
            "ValidateSubtitleUrl replaces existing fmt param and strips fragment");
        Check(TrackSelection.ValidateSubtitleUrl("http://www.youtube.com/api/timedtext?v=1", true, true) == "", "ValidateSubtitleUrl rejects http://");
        Check(TrackSelection.ValidateSubtitleUrl("file:///C:/sub.vtt", false, false) == "", "ValidateSubtitleUrl rejects file://");
        Check(TrackSelection.ValidateSubtitleUrl("lavf://https://www.youtube.com/api/timedtext?v=1", false, false) == "", "ValidateSubtitleUrl rejects lavf://");
        Check(TrackSelection.ValidateSubtitleUrl("https://user:pass@www.youtube.com/api/timedtext?v=1", true, true) == "", "ValidateSubtitleUrl rejects UserInfo");
        Check(TrackSelection.ValidateSubtitleUrl("https://evil.example/api/timedtext?v=1", true, true) == "", "ValidateSubtitleUrl rejects non-YouTube host");
        Check(TrackSelection.ValidateSubtitleUrl("https://www.youtube.com:8443/api/timedtext?v=1", true, true) == "", "ValidateSubtitleUrl rejects non-default port");
        Check(TrackSelection.ValidateSubtitleUrl("https://www.youtube.com/watch?v=1", true, true) == "", "ValidateSubtitleUrl enforces /api/timedtext path when required");
        Check(TrackSelection.ValidateSubtitleUrl("https://www.youtube.com/api/timedtext?v=1\r\nfoo", true, true) == "", "ValidateSubtitleUrl rejects CRLF");

        // 5. yt-dlp subtitles & automatic_captions extraction (vtt > srt, manual > auto, skip live_chat/json3, caps)
        var ytRoot = new Dictionary<string, object> {
            { "subtitles", new Dictionary<string, object> {
                { "live_chat", new object[] { new Dictionary<string, object> { { "ext", "json" }, { "url", "https://www.youtube.com/live_chat" } } } },
                { "en", new object[] {
                    new Dictionary<string, object> { { "ext", "json3" }, { "url", "https://www.youtube.com/api/timedtext?lang=en&fmt=json3" } },
                    new Dictionary<string, object> { { "ext", "srt" }, { "url", "https://www.youtube.com/api/timedtext?lang=en&fmt=srt" }, { "name", "English SRT" } },
                    new Dictionary<string, object> { { "ext", "vtt" }, { "url", "https://www.youtube.com/api/timedtext?lang=en&fmt=vtt" }, { "name", "English {VTT}" } }
                } },
                { "uk", new object[] {
                    new Dictionary<string, object> { { "ext", "srt" }, { "url", "https://www.youtube.com/api/timedtext?lang=uk&fmt=srt" }, { "name", "Ukrainian" } }
                } }
            } },
            { "automatic_captions", new Dictionary<string, object> {
                { "en", new object[] { new Dictionary<string, object> { { "ext", "vtt" }, { "url", "https://www.youtube.com/api/timedtext?lang=en&kind=asr&fmt=vtt" }, { "name", "English (auto)" } } } },
                { "de", new object[] { new Dictionary<string, object> { { "ext", "vtt" }, { "url", "https://www.youtube.com/api/timedtext?lang=de&kind=asr&fmt=vtt" }, { "name", "German" } } } },
                { "bad", new object[] { new Dictionary<string, object> { { "ext", "vtt" }, { "url", "https://evil.invalid/sub.vtt" }, { "name", "Bad" } } } }
            } }
        };
        var extractedSubs = TrackSelection.ExtractSubtitles(ytRoot);
        Check(extractedSubs.Count == 3, "ExtractSubtitles skips live_chat/json3/evil hosts and deduplicates manual over auto");
        var enSub = extractedSubs.First(s => s.Language == "en");
        var ukSub = extractedSubs.First(s => s.Language == "uk");
        var deSub = extractedSubs.First(s => s.Language == "de");
        Check(!enSub.IsAuto && enSub.Url.Contains("fmt=vtt") && enSub.Label == "English VTT", "ExtractSubtitles prefers vtt over srt and sanitizes label");
        Check(!ukSub.IsAuto && ukSub.Url.Contains("fmt=srt"), "ExtractSubtitles falls back to srt when vtt absent");
        Check(deSub.IsAuto, "ExtractSubtitles keeps automatic_captions when manual absent");

        // Cap check: 256 subtitles, 60 audio tracks
        var manySubDict = new Dictionary<string, object>();
        var manyAudioFormats = new List<object>();
        for (int i = 0; i < 300; i++) {
            string code = ((char)('a' + (i / 26))).ToString() + ((char)('a' + (i % 26))).ToString() + "-" + i;
            manySubDict[code] = new object[] { new Dictionary<string, object> { { "ext", "vtt" }, { "url", "https://www.youtube.com/api/timedtext?lang=" + code + "&fmt=vtt" } } };
            manyAudioFormats.Add(MakeAudio("a" + i, code));
        }
        var cappedRoot = new Dictionary<string, object> { { "subtitles", manySubDict }, { "formats", manyAudioFormats.ToArray() } };
        Check(TrackSelection.ExtractSubtitles(cappedRoot).Count == TrackSelection.MaxSubtitleTracks, "ExtractSubtitles caps at 256 tracks");
        Check(TrackSelection.ExtractAudioTracks(cappedRoot).Count == TrackSelection.MaxAudioTracks, "ExtractAudioTracks caps at 60 languages");

        // 6. Subtitle selection rules (off, exact, base fallback, no unrelated fallback)
        Check(TrackSelection.SelectSubtitle(extractedSubs, "off") == null, "SelectSubtitle returns null for off");
        Check(TrackSelection.SelectSubtitle(extractedSubs, "en") == enSub, "SelectSubtitle matches exact language");
        Check(TrackSelection.SelectSubtitle(extractedSubs, "uk-UA") == ukSub, "SelectSubtitle matches base language uk-UA -> uk");
        Check(TrackSelection.SelectSubtitle(extractedSubs, "fr") == null, "SelectSubtitle returns null for unavailable language");

        // 6a. yt-dlp keys a named human track by language plus YouTube's 11-character track ID
        var namedSubs = TrackSelection.ExtractSubtitles(new Dictionary<string, object> {
            { "subtitles", new Dictionary<string, object> {
                { "en-1JJtFDtHuZg", Caption("lang=en&name=Commentary") }, { "en", Caption("lang=en") }, { "uk-a_JtFDtHuZg", Caption("lang=uk&name=Named") },
                { "pt-BR-1JJtFDtHu_g", Caption("lang=pt-BR&name=Named") }, { "live_chat", Caption("live") }, { "en-tooLongForAnyKnownKey", Caption("lang=xx") }
            } },
            { "automatic_captions", new Dictionary<string, object> { { "uk", Caption("lang=uk&kind=asr") }, { "de-1JJtFDtHuZg", Caption("lang=de&kind=asr") } } }
        });
        Check(String.Join(",", namedSubs.Select(s => s.Language)) == "en,uk,pt-br" && namedSubs.All(s => !s.IsAuto), "ExtractSubtitles keeps named human tracks from yt-dlp");
        Check(TrackSelection.SelectSubtitle(namedSubs, "uk").Url.Contains("name=Named"), "a named human track wins over the automatic one");
        Check(!TrackSelection.SelectSubtitle(namedSubs, "en").Url.Contains("name="), "a named track does not replace the plain track of its language");

        // 6b. A human track with a region code wins over speech recognition of the same language
        foreach (bool ytDlp in new[] { false, true }) {
            string from = ytDlp ? " (yt-dlp)" : " (Stage 0)";
            var automatic = new Dictionary<string, object> { { "en", Caption("lang=en&kind=asr") }, { "de", Caption("lang=de&kind=asr") } };
            if (ytDlp) automatic["en-orig"] = Caption("lang=en&kind=asr&orig=1");
            var regional = TrackSelection.ExtractSubtitles(new Dictionary<string, object> {
                { "subtitles", new Dictionary<string, object> { { "en-GB", Caption("lang=en-GB") }, { "da", Caption("lang=da") } } }, { "automatic_captions", automatic }
            });
            Check(TrackSelection.SelectSubtitle(regional, "en").Language == "en-gb", "setting en selects the human en-GB track" + from);
            Check(TrackSelection.SelectSubtitle(regional, "de").IsAuto, "a language without a human track still gets the automatic one" + from);
            var menu = TrackSelection.ToMenuSubtitleList(regional, "en-gb", "en").Cast<Dictionary<string, object>>().ToList();
            Check(menu.Count == 4 && menu.Count(t => Json.Str(t, "lang").StartsWith("en")) == 2 &&
                menu.All(t => TrackSelection.SelectSubtitle(regional, Json.Str(t, "lang")).Label == Json.Str(t, "label")), "every subtitle menu entry selects its own track, the automatic one included" + from);
        }
        var automaticOnly = TrackSelection.ExtractSubtitles(new Dictionary<string, object> { { "automatic_captions", new Dictionary<string, object> { { "en", Caption("lang=en&kind=asr") } } } });
        Check(automaticOnly.Single().Language == "en" && TrackSelection.SelectSubtitle(automaticOnly, "en-orig") == automaticOnly[0], "a saved choice of automatic subtitles works for videos without human ones");

        // 7. Stage0Extractor.MapPlayerResponse extracts captionTracks + audioTrack metadata
        string vid = "rMW2sfAWIJU";
        string stage0Json = "{"
            + "\"playabilityStatus\":{\"status\":\"OK\"},"
            + "\"videoDetails\":{\"videoId\":\"" + vid + "\",\"title\":\"Multi\",\"author\":\"Chan\",\"channelId\":\"UC1234567890123456789012\",\"lengthSeconds\":\"120\",\"isLive\":false,\"isLiveContent\":false},"
            + "\"captions\":{\"playerCaptionsTracklistRenderer\":{\"captionTracks\":["
            + "{\"baseUrl\":\"https://www.youtube.com/api/timedtext?v=" + vid + "&lang=en\",\"name\":{\"simpleText\":\"English\"},\"languageCode\":\"en\"},"
            + "{\"baseUrl\":\"https://www.youtube.com/api/timedtext?v=" + vid + "&lang=uk&kind=asr\",\"name\":{\"runs\":[{\"text\":\"Ukrainian\"},{\"text\":\" (auto)\"}]},\"languageCode\":\"uk\",\"kind\":\"asr\"},"
            + "{\"baseUrl\":\"https://evil.invalid/api/timedtext?v=" + vid + "&lang=fr\",\"name\":{\"simpleText\":\"Evil\"},\"languageCode\":\"fr\"},"
            + "{\"baseUrl\":\"https://www.youtube.com/watch?v=" + vid + "\",\"name\":{\"simpleText\":\"WrongPath\"},\"languageCode\":\"es\"}"
            + "]}},"
            + "\"streamingData\":{\"adaptiveFormats\":["
            + "{\"itag\":137,\"url\":\"https://rr1.googlevideo.com/videoplayback?expire=2000000000&itag=137\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.640028\\\"\",\"width\":1920,\"height\":1080,\"fps\":30,\"bitrate\":4000000},"
            + "{\"itag\":140,\"url\":\"https://rr1.googlevideo.com/videoplayback?expire=2000000000&itag=140&lang=en\",\"mimeType\":\"audio/mp4; codecs=\\\"mp4a.40.2\\\"\",\"bitrate\":128000,\"audioTrack\":{\"id\":\"en-US.4\",\"displayName\":\"English (original)\",\"audioIsDefault\":true}},"
            + "{\"itag\":141,\"url\":\"https://rr1.googlevideo.com/videoplayback?expire=2000000000&itag=141&lang=uk\",\"mimeType\":\"audio/mp4; codecs=\\\"mp4a.40.2\\\"\",\"bitrate\":128000,\"audioTrack\":{\"id\":\"uk.10\",\"displayName\":\"Ukrainian\",\"audioIsDefault\":false}}"
            + "]}}";
        var s0Res = FindMapPlayer().Invoke(null, new object[] { vid, stage0Json });
        Check((bool)s0Res.GetType().GetProperty("Ok").GetValue(s0Res, null), "Stage0Extractor maps captionTracks and audioTrack metadata");
        var s0Root = (Dictionary<string, object>)s0Res.GetType().GetField("Root").GetValue(s0Res);
        List<SubtitleTrack> s0Subs;
        List<AudioTrackOption> s0Audio;
        TrackSelection.FromRoot(s0Root, out s0Subs, out s0Audio);
        Check(s0Subs.Count == 2 && s0Subs[0].Language == "en" && !s0Subs[0].IsAuto && s0Subs[0].Url.Contains("fmt=vtt") && s0Subs[1].Language == "uk" && s0Subs[1].IsAuto && s0Subs[1].Label == "Ukrainian (auto)",
            "Stage0Extractor filters invalid caption URLs, enforces fmt=vtt, and preserves simpleText/runs/asr");
        Check(s0Audio.Count == 2 && s0Audio[0].Language == "en-us" && s0Audio[0].IsDefault && s0Audio[1].Language == "uk" && !s0Audio[1].IsDefault,
            "Stage0Extractor preserves audioTrack language, displayName, and default flag");

        // 8. FormatPicker audio selection (auto, exact, base fallback, missing fallback, video + audio-only)
        var multiRoot = new Dictionary<string, object> {
            { "title", "MultiAudio" },
            { "formats", new object[] {
                MakeAudio("a-es", "es", "Spanish", 0),
                MakeAudio("a-en", "en-US", "English (original)", 10),
                MakeAudio("a-uk", "uk", "Ukrainian", 0),
                MakeVideo("v720", 720)
            } }
        };
        var pickAuto = FormatPicker.Select(multiRoot, new Settings { Height = 720, AudioLanguage = "auto" }, false);
        Check(Json.Str(pickAuto, "format_id") == "v720+a-en", "FormatPicker auto prefers default/original audio track");
        var pickUk = FormatPicker.Select(multiRoot, new Settings { Height = 720, AudioLanguage = "uk" }, false);
        Check(Json.Str(pickUk, "format_id") == "v720+a-uk", "FormatPicker selects exact matching audio language");
        var pickEnBase = FormatPicker.Select(multiRoot, new Settings { Height = 720, AudioLanguage = "en" }, false);
        Check(Json.Str(pickEnBase, "format_id") == "v720+a-en", "FormatPicker matches base audio language en -> en-US");
        var pickMissing = FormatPicker.Select(multiRoot, new Settings { Height = 720, AudioLanguage = "ja" }, false);
        Check(Json.Str(pickMissing, "format_id") == "v720+a-en", "FormatPicker gracefully falls back to default audio when requested language is unavailable");
        var pickAudioOnly = FormatPicker.Select(multiRoot, new Settings { Height = 720, AudioLanguage = "es" }, true);
        Check(Json.Str(Json.Items(pickAudioOnly, "requested_formats").First(), "format_id") == "a-es", "FormatPicker respects AudioLanguage in audio-only mode");

        // 9. Media.From with subtitles (no lavf:// wrapper, disabled when off or audio-only)
        var selectedWithSubs = FormatPicker.Select(s0Root, new Settings { Height = 1080, H264 = true, Fps30 = true, SubtitleLanguage = "uk" }, false);
        var mediaWithSub = Media.From(selectedWithSubs, false, new Settings { SubtitleLanguage = "uk" });
        Check(mediaWithSub.SubtitleLanguage == "uk" && mediaWithSub.SubtitleUrl.StartsWith("https://www.youtube.com/api/timedtext", StringComparison.Ordinal) && !mediaWithSub.SubtitleUrl.StartsWith("lavf://", StringComparison.Ordinal),
            "Media.From sets HTTPS subtitle URL without lavf:// wrapper");
        var mediaSubOff = Media.From(selectedWithSubs, false, new Settings { SubtitleLanguage = "off" });
        Check(mediaSubOff.SubtitleUrl == "", "Media.From leaves SubtitleUrl empty when SubtitleLanguage is off");
        var mediaAudioOnly = Media.From(selectedWithSubs, true, new Settings { SubtitleLanguage = "uk" });
        Check(mediaAudioOnly.SubtitleUrl == "", "Media.From leaves SubtitleUrl empty in audio-only mode");

        // 10. Menu payload excludes URLs & Backend.Resolve 5-arg signature + PlaybackSelection + GetCachedMediaTracks
        var menuSubs = TrackSelection.ToMenuSubtitleList(s0Subs, "uk", "en");
        var menuSubJson = Json.Serializer().Serialize(menuSubs);
        Check(!menuSubJson.Contains("http") && !menuSubJson.Contains("timedtext") && !menuSubJson.Contains("url"),
            "ToMenuSubtitleList omits subtitle URLs from IPC payload");

        var resolve5 = typeof(Backend).GetMethod("Resolve", new[] { typeof(string), typeof(bool), typeof(CancellationToken), typeof(Action<string>), typeof(bool) });
        Check(resolve5 != null && resolve5.ReturnType == typeof(Task<Dictionary<string, object>>),
            "Backend.Resolve exact 5-argument CLR signature preserved");

        var bEn = new Backend(new Settings { Height = 720, H264 = true, Fps30 = true, AudioLanguage = "en" });
        var bUk = new Backend(new Settings { Height = 720, H264 = true, Fps30 = true, AudioLanguage = "uk" });
        var playbackSel = typeof(Backend).GetMethod("PlaybackSelection", BindingFlags.Instance | BindingFlags.NonPublic);
        Check((string)playbackSel.Invoke(bEn, new object[] { false }) != (string)playbackSel.Invoke(bUk, new object[] { false }),
            "PlaybackSelection includes normalized AudioLanguage");

        // Populate FormatCache via reflection without network/tools
        var metadata = (FormatCache)typeof(Backend).GetField("metadata", BindingFlags.Static | BindingFlags.NonPublic).GetValue(null);
        var cacheKeyMethod = typeof(Backend).GetMethod("CacheKey", BindingFlags.Instance | BindingFlags.NonPublic);
        string videoUrl = "https://www.youtube.com/watch?v=" + vid;
        string s0Key = ((string)cacheKeyMethod.Invoke(bEn, new object[] { videoUrl })) + "\nstage0-nojs";
        metadata.Put(s0Key, s0Root, 1024);
        var getCachedTracks = typeof(Backend).GetMethod("GetCachedMediaTracks", BindingFlags.Instance | BindingFlags.NonPublic);
        object[] outArgs = new object[] { videoUrl, null, null };
        bool foundTracks = (bool)getCachedTracks.Invoke(bEn, outArgs);
        Check(foundTracks && ((List<SubtitleTrack>)outArgs[1]).Count == 2 && ((List<AudioTrackOption>)outArgs[2]).Count == 2,
            "Backend.GetCachedMediaTracks reads cached subtitle and audio tracks without network");

        // 11. Headless VideoSettingsForm quick selection & 3/5-arg constructors
        using (var form = new VideoSettingsForm(new Settings(), 1.0, "auto", s0Subs, s0Audio)) {
            Check(!form.IsHandleCreated, "5-arg VideoSettingsForm remains headless without handle");
            Check(form.SetQuickSelection(new Settings(), 1.0, "subtitle", "uk") && form.Selection.SubtitleLanguage == "uk",
                "SetQuickSelection accepts valid subtitle language");
            Check(form.SetQuickSelection(new Settings(), 1.0, "subtitle", "off") && form.Selection.SubtitleLanguage == "off",
                "SetQuickSelection accepts subtitle=off");
            Check(!form.SetQuickSelection(new Settings(), 1.0, "subtitle", "https://evil"),
                "SetQuickSelection rejects invalid subtitle URL/value");
            Check(form.SetQuickSelection(new Settings(), 1.0, "audio_lang", "en-US") && form.Selection.AudioLanguage == "en-us",
                "SetQuickSelection accepts valid audio_lang");
            Check(form.SetQuickSelection(new Settings(), 1.0, "audio_lang", "auto") && form.Selection.AudioLanguage == "auto",
                "SetQuickSelection accepts audio_lang=auto");
            Check(!form.SetQuickSelection(new Settings(), 1.0, "audio_lang", "bad\nval"),
                "SetQuickSelection rejects invalid audio_lang");
            var flow = form.Controls.OfType<FlowLayoutPanel>().First();
            foreach (Control c in flow.Controls) {
                Check(c.Width <= 626, "VideoSettingsForm control fits layout width: " + c.GetType().Name + "=" + c.Width);
            }
        }
    }
}
