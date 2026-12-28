using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;

namespace LowTube {
    public sealed class SubtitleTrack {
        public string Language = "";
        public string Key = ""; // the name yt-dlp uses, such as en-GB
        public string Label = "";
        public string Url = "";
        public bool IsAuto;
    }

    public sealed class AudioTrackOption {
        public string Language = "";
        public string Label = "";
        public bool IsDefault;
    }

    public static class TrackSelection {
        public const string Off = "off";
        public const string Auto = "auto";
        // Above YouTube's translation-language count (about 156), which yt-dlp lists in full.
        public const int MaxSubtitleTracks = 256;
        public const int MaxAudioTracks = 60;
        public const int MaxLabelLength = 60;
        public const int MaxUrlLength = 4096;
        public const int MaxLanguageLength = 32;

        static readonly Regex LanguageTagPattern = new Regex(
            @"^[a-z]{2,3}(?:-[a-z0-9]{1,8}){0,3}$",
            RegexOptions.Compiled);

        // yt-dlp appends YouTube's 11-character track ID to the language of a named subtitle track.
        static readonly Regex NamedTrackPattern = new Regex(@"^(.+)-[A-Za-z0-9_-]{11}$", RegexOptions.Compiled);

        static bool IsInvisibleOrBidi(char c) {
            int code = (int)c;
            if (code == 0x200E || code == 0x200F) return true;
            if (code == 0x2028 || code == 0x2029) return true;
            if (code >= 0x202A && code <= 0x202E) return true;
            if (code >= 0x2066 && code <= 0x2069) return true;
            return false;
        }

        public static string NormalizeLanguageTag(string raw) {
            if (String.IsNullOrWhiteSpace(raw)) return "";
            string clean = raw.Trim().ToLowerInvariant();
            if (clean.Length > MaxLanguageLength) return "";
            if (clean == "live_chat" || clean == "und" || clean == "none" || clean == Off || clean == Auto) return "";
            return LanguageTagPattern.IsMatch(clean) ? clean : "";
        }

        public static string NormalizeSubtitleLanguage(string raw) {
            if (String.IsNullOrWhiteSpace(raw)) return Off;
            string trimmed = raw.Trim().ToLowerInvariant();
            if (trimmed == Off) return Off;
            string tag = NormalizeLanguageTag(trimmed);
            return tag.Length > 0 ? tag : Off;
        }

        public static string NormalizeAudioLanguage(string raw) {
            if (String.IsNullOrWhiteSpace(raw)) return Auto;
            string trimmed = raw.Trim().ToLowerInvariant();
            if (trimmed == Auto) return Auto;
            string tag = NormalizeLanguageTag(trimmed);
            return tag.Length > 0 ? tag : Auto;
        }

        public static bool IsValidSubtitleSetting(string raw) {
            if (String.IsNullOrWhiteSpace(raw)) return false;
            string trimmed = raw.Trim().ToLowerInvariant();
            return trimmed == Off || NormalizeLanguageTag(trimmed).Length > 0;
        }

        public static bool IsValidAudioSetting(string raw) {
            if (String.IsNullOrWhiteSpace(raw)) return false;
            string trimmed = raw.Trim().ToLowerInvariant();
            return trimmed == Auto || NormalizeLanguageTag(trimmed).Length > 0;
        }

        public static string SafeLangTag(string raw) {
            if (String.IsNullOrWhiteSpace(raw)) return Off;
            string trimmed = raw.Trim().ToLowerInvariant();
            if (trimmed == Off) return Off;
            if (trimmed == Auto) return Auto;
            string tag = NormalizeLanguageTag(trimmed);
            return tag.Length > 0 ? tag : "invalid";
        }

        public static string BaseLanguage(string normalizedTag) {
            if (String.IsNullOrEmpty(normalizedTag)) return "";
            int dash = normalizedTag.IndexOf('-');
            return dash > 0 ? normalizedTag.Substring(0, dash) : normalizedTag;
        }

        public static string SanitizeLabel(string raw, string fallback) {
            if (!String.IsNullOrEmpty(raw)) {
                var sb = new StringBuilder(Math.Min(raw.Length, MaxLabelLength + 16));
                bool lastWasSpace = true;
                for (int i = 0; i < raw.Length; i++) {
                    char c = raw[i];
                    if (IsInvisibleOrBidi(c)) continue;
                    if (c < 0x20 || c == 0x7F || c == '{' || c == '}' || c == '\\' || Char.IsWhiteSpace(c)) {
                        if (!lastWasSpace) {
                            sb.Append(' ');
                            lastWasSpace = true;
                        }
                        continue;
                    }
                    sb.Append(c);
                    lastWasSpace = false;
                }
                string cleaned = sb.ToString().Trim();
                if (cleaned.Length > MaxLabelLength) {
                    int cut = MaxLabelLength;
                    if (cut > 0 && Char.IsHighSurrogate(cleaned[cut - 1])) cut--;
                    cleaned = cleaned.Substring(0, cut).TrimEnd();
                }
                if (cleaned.Length > 0) return cleaned;
            }
            return String.IsNullOrEmpty(fallback) ? "" : fallback;
        }

        public static string ValidateSubtitleUrl(string raw, bool requireTimedTextPath = false, bool ensureVttFormat = false) {
            if (String.IsNullOrEmpty(raw) || raw.Length > MaxUrlLength) return "";
            for (int i = 0; i < raw.Length; i++) {
                char c = raw[i];
                if (c <= 0x20 || c == 0x7F) return "";
            }
            Uri uri;
            if (!Uri.TryCreate(raw, UriKind.Absolute, out uri)) return "";
            if (!uri.Scheme.Equals("https", StringComparison.OrdinalIgnoreCase)) return "";
            if (!uri.IsDefaultPort) return "";
            if (!String.IsNullOrEmpty(uri.UserInfo)) return "";
            string host = uri.DnsSafeHost.ToLowerInvariant();
            if (host != "youtube.com" && !host.EndsWith(".youtube.com", StringComparison.Ordinal)) return "";
            if (requireTimedTextPath) {
                string path = uri.AbsolutePath;
                if (!path.Equals("/api/timedtext", StringComparison.Ordinal) &&
                    !path.StartsWith("/api/timedtext/", StringComparison.Ordinal))
                    return "";
            }

            string clean = raw;
            int hash = clean.IndexOf('#');
            if (hash >= 0) clean = clean.Substring(0, hash);

            if (ensureVttFormat) {
                clean = SetQueryParamPreserveOrder(clean, "fmt", "vtt");
                if (clean.Length > MaxUrlLength) return "";
            }
            return clean;
        }

        static string SetQueryParamPreserveOrder(string url, string key, string value) {
            int qIndex = url.IndexOf('?');
            if (qIndex < 0) return url + "?" + key + "=" + value;
            string prefix = url.Substring(0, qIndex + 1);
            string query = url.Substring(qIndex + 1);
            if (query.Length == 0) return prefix + key + "=" + value;
            string[] parts = query.Split('&');
            bool replaced = false;
            for (int i = 0; i < parts.Length; i++) {
                string part = parts[i];
                if (part.Equals(key, StringComparison.OrdinalIgnoreCase) ||
                    part.StartsWith(key + "=", StringComparison.OrdinalIgnoreCase)) {
                    parts[i] = key + "=" + value;
                    replaced = true;
                }
            }
            string rebuilt = prefix + String.Join("&", parts);
            if (!replaced) rebuilt += "&" + key + "=" + value;
            return rebuilt;
        }

        public static void FromRoot(Dictionary<string, object> root, out List<SubtitleTrack> subtitles, out List<AudioTrackOption> audioTracks) {
            subtitles = ExtractSubtitles(root);
            audioTracks = ExtractAudioTracks(root);
        }

        public static List<SubtitleTrack> ExtractSubtitles(Dictionary<string, object> root) {
            var result = new List<SubtitleTrack>();
            if (root == null) return result;
            var seen = new HashSet<string>(StringComparer.Ordinal);
            ReadSubtitleBucket(root, "subtitles", false, seen, result);
            ReadSubtitleBucket(root, "automatic_captions", true, seen, result);
            SeparateAutomaticTracks(result);
            return result;
        }

        // "en" must select a human en-GB track, not the automatic "en" one. The latter stays selectable under yt-dlp's name, en-orig.
        static void SeparateAutomaticTracks(List<SubtitleTrack> tracks) {
            var human = new HashSet<string>(tracks.Where(t => !t.IsAuto).Select(t => BaseLanguage(t.Language)), StringComparer.Ordinal);
            foreach (var track in tracks.Where(t => t.IsAuto && human.Contains(t.Language)).ToList()) {
                string original = track.Language + "-orig";
                if (tracks.Any(t => t.Language == original)) tracks.Remove(track);
                else track.Language = original;
            }
        }

        internal static string HumanSubtitleLanguage(string key) {
            string lang = NormalizeLanguageTag(key);
            return lang.Length > 0 ? lang : NormalizeLanguageTag(NamedTrackPattern.Replace(key ?? "", "$1"));
        }

        static void ReadSubtitleBucket(Dictionary<string, object> root, string bucketKey, bool isAuto, HashSet<string> seen, List<SubtitleTrack> target) {
            if (target.Count >= MaxSubtitleTracks) return;
            object rawBucket;
            if (!root.TryGetValue(bucketKey, out rawBucket)) return;
            var bucket = rawBucket as Dictionary<string, object>;
            if (bucket == null) return;

            // Named tracks come last, so they never replace the plain track of the same language.
            foreach (var pair in bucket.OrderBy(p => NormalizeLanguageTag(p.Key).Length > 0 ? 0 : 1)) {
                if (target.Count >= MaxSubtitleTracks) break;
                string lang = isAuto ? NormalizeLanguageTag(pair.Key) : HumanSubtitleLanguage(pair.Key);
                if (lang.Length == 0 || seen.Contains(lang)) continue;
                var items = pair.Value as System.Collections.IEnumerable;
                if (items == null || pair.Value is string || pair.Value is IDictionary<string, object>) continue;

                string vttUrl = "", vttLabel = "";
                string srtUrl = "", srtLabel = "";
                foreach (var obj in items) {
                    var entry = obj as Dictionary<string, object>;
                    if (entry == null) continue;
                    string ext = Json.Str(entry, "ext").Trim().ToLowerInvariant();
                    if (ext != "vtt" && ext != "srt") continue;
                    string safeUrl = ValidateSubtitleUrl(Json.Str(entry, "url"), false, false);
                    if (safeUrl.Length == 0) continue;
                    string name = Json.Str(entry, "name");
                    if (ext == "vtt" && vttUrl.Length == 0) {
                        vttUrl = safeUrl;
                        vttLabel = name;
                        break;
                    }
                    if (ext == "srt" && srtUrl.Length == 0) {
                        srtUrl = safeUrl;
                        srtLabel = name;
                    }
                }

                string chosenUrl = vttUrl.Length > 0 ? vttUrl : srtUrl;
                if (chosenUrl.Length == 0) continue;
                string chosenLabel = vttUrl.Length > 0 ? vttLabel : srtLabel;
                string label = SanitizeLabel(chosenLabel, lang);
                seen.Add(lang);
                target.Add(new SubtitleTrack {
                    Language = lang,
                    Key = pair.Key,
                    Label = label,
                    Url = chosenUrl,
                    IsAuto = isAuto
                });
            }
        }

        public static string AudioTrackLanguage(Dictionary<string, object> format) {
            if (format == null) return "";
            return NormalizeLanguageTag(Json.Str(format, "language"));
        }

        // yt-dlp scale: original 10, default 5, other or unknown -1, audio description -10.
        static double LanguagePreference(Dictionary<string, object> format) {
            return Json.Str(format, "language_preference").Length > 0 ? Rules.Number(format, "language_preference") : -1;
        }

        public static bool IsDefaultAudioFormat(Dictionary<string, object> format) {
            if (format == null) return false;
            double preference = LanguagePreference(format);
            if (preference > 0) return true;
            if (preference <= -10) return false;
            string note = (Json.Str(format, "format_note") + " " + Json.Str(format, "audio_track_name")).ToLowerInvariant();
            return note.Contains("original") || note.Contains("default");
        }

        public static List<AudioTrackOption> ExtractAudioTracks(Dictionary<string, object> root) {
            var result = new List<AudioTrackOption>();
            if (root == null) return result;
            var byLang = new Dictionary<string, AudioTrackOption>(StringComparer.Ordinal);
            foreach (var format in Json.Items(root, "formats")) {
                if (FormatPicker.Video(format) || !FormatPicker.Audio(format)) continue;
                string lang = AudioTrackLanguage(format);
                if (lang.Length == 0) continue;
                bool isDefault = IsDefaultAudioFormat(format);
                string rawName = Json.Str(format, "audio_track_name");
                if (rawName.Length == 0) rawName = Json.Str(format, "format_note");
                string label = SanitizeLabel(rawName, lang);

                AudioTrackOption existing;
                if (byLang.TryGetValue(lang, out existing)) {
                    if (isDefault) existing.IsDefault = true;
                    if (existing.Label == existing.Language && label != lang) existing.Label = label;
                    continue;
                }
                if (byLang.Count >= MaxAudioTracks) continue;
                var opt = new AudioTrackOption {
                    Language = lang,
                    Label = label,
                    IsDefault = isDefault
                };
                byLang.Add(lang, opt);
                result.Add(opt);
            }
            result.Sort(delegate(AudioTrackOption a, AudioTrackOption b) {
                if (a.IsDefault != b.IsDefault) return a.IsDefault ? -1 : 1;
                return String.CompareOrdinal(a.Language, b.Language);
            });
            return result;
        }

        public static SubtitleTrack SelectSubtitle(IEnumerable<SubtitleTrack> tracks, string preferredLanguage) {
            string pref = NormalizeSubtitleLanguage(preferredLanguage);
            if (pref == Off || tracks == null) return null;

            SubtitleTrack exactManual = null, exactAuto = null;
            SubtitleTrack baseManual = null, baseAuto = null;
            string prefBase = BaseLanguage(pref);

            foreach (var track in tracks) {
                if (track == null || String.IsNullOrEmpty(track.Url)) continue;
                string lang = NormalizeLanguageTag(track.Language);
                if (lang.Length == 0) continue;
                if (lang == pref) {
                    if (!track.IsAuto) {
                        if (exactManual == null) exactManual = track;
                    } else {
                        if (exactAuto == null) exactAuto = track;
                    }
                    continue;
                }
                if (BaseLanguage(lang) == prefBase) {
                    if (!track.IsAuto) {
                        if (baseManual == null || IsBetterBaseMatch(lang, baseManual.Language, prefBase)) baseManual = track;
                    } else {
                        if (baseAuto == null || IsBetterBaseMatch(lang, baseAuto.Language, prefBase)) baseAuto = track;
                    }
                }
            }
            return exactManual ?? exactAuto ?? baseManual ?? baseAuto;
        }

        static bool IsBetterBaseMatch(string candidate, string current, string prefBase) {
            bool candExact = candidate == prefBase;
            bool curExact = current == prefBase;
            if (candExact != curExact) return candExact;
            if (candidate.Length != current.Length) return candidate.Length < current.Length;
            return String.CompareOrdinal(candidate, current) < 0;
        }

        public static string ResolveSubtitleUrl(Media media, Settings settings) {
            if (media == null || settings == null) return "";
            string pref = NormalizeSubtitleLanguage(settings.SubtitleLanguage);
            if (pref == Off) return "";
            if (media.SubtitleTracks != null && media.SubtitleTracks.Count > 0) {
                var track = SelectSubtitle(media.SubtitleTracks, pref);
                return track != null ? track.Url : "";
            }
            return media.SubtitleUrl ?? "";
        }

        public static List<Dictionary<string, object>> MatchAudioCandidates(List<Dictionary<string, object>> separate, string preferredLanguage) {
            if (separate == null || separate.Count == 0) return new List<Dictionary<string, object>>();
            // A default dub must not compete with the original on bitrate or container.
            var matches = MatchAudioLanguage(separate, preferredLanguage);
            double best = matches.Max(f => LanguagePreference(f));
            return matches.Where(f => LanguagePreference(f) == best).ToList();
        }

        static List<Dictionary<string, object>> MatchAudioLanguage(List<Dictionary<string, object>> separate, string preferredLanguage) {
            string pref = NormalizeAudioLanguage(preferredLanguage);
            var defaults = separate.Where(IsDefaultAudioFormat).ToList();
            if (pref == Auto) return defaults.Count > 0 ? defaults : separate;

            var exact = separate.Where(f => AudioTrackLanguage(f) == pref).ToList();
            if (exact.Count > 0) {
                var exactDef = exact.Where(IsDefaultAudioFormat).ToList();
                return exactDef.Count > 0 ? exactDef : exact;
            }

            string prefBase = BaseLanguage(pref);
            var baseMatches = separate.Where(f => {
                string lang = AudioTrackLanguage(f);
                return lang.Length > 0 && BaseLanguage(lang) == prefBase;
            }).ToList();
            if (baseMatches.Count > 0) {
                var baseDef = baseMatches.Where(IsDefaultAudioFormat).ToList();
                return baseDef.Count > 0 ? baseDef : baseMatches;
            }

            return defaults.Count > 0 ? defaults : separate;
        }

        public static List<SubtitleTrack> SortSubtitlesForMenu(IEnumerable<SubtitleTrack> tracks, string activeLang, string uiLang) {
            if (tracks == null) return new List<SubtitleTrack>();
            string normActive = NormalizeSubtitleLanguage(activeLang);
            string normUi = NormalizeLanguageTag(uiLang);
            string uiBase = BaseLanguage(normUi);
            return tracks.Where(t => t != null && NormalizeLanguageTag(t.Language).Length > 0)
                .OrderBy(t => SubtitleSortRank(t, normActive, normUi, uiBase))
                .ThenBy(t => t.IsAuto ? 1 : 0)
                .ThenBy(t => t.Language, StringComparer.Ordinal)
                .ThenBy(t => t.Label, StringComparer.OrdinalIgnoreCase)
                .ToList();
        }

        static int SubtitleSortRank(SubtitleTrack track, string activeLang, string uiLang, string uiBase) {
            string lang = NormalizeLanguageTag(track.Language);
            if (activeLang != Off && lang == activeLang) return 0;
            if (uiLang.Length > 0 && (lang == uiLang || BaseLanguage(lang) == uiBase)) return 1;
            string b = BaseLanguage(lang);
            if (b == "en" || b == "uk" || b == "ru") return 2;
            return 3;
        }

        public static object[] ToMenuSubtitleList(IEnumerable<SubtitleTrack> tracks, string activeLang, string uiLang) {
            var sorted = SortSubtitlesForMenu(tracks, activeLang, uiLang);
            var list = new List<object>(sorted.Count);
            foreach (var t in sorted) {
                list.Add(new Dictionary<string, object> {
                    { "lang", t.Language },
                    { "label", t.Label },
                    { "auto", t.IsAuto }
                });
            }
            return list.ToArray();
        }

        public static object[] ToMenuAudioList(IEnumerable<AudioTrackOption> tracks) {
            if (tracks == null) return new object[0];
            var list = new List<object>();
            foreach (var t in tracks) {
                if (t == null || NormalizeLanguageTag(t.Language).Length == 0) continue;
                list.Add(new Dictionary<string, object> {
                    { "lang", t.Language },
                    { "label", t.Label },
                    { "def", t.IsDefault }
                });
            }
            return list.ToArray();
        }
    }
}
