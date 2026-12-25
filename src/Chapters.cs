using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Text;
using System.Text.RegularExpressions;

namespace LowTube {
    public sealed class ChapterEntry {
        public string Title = "";
        public double Start;
        public double End;
    }

    public static class Chapters {
        public const int MaxCount = 100;
        public const int MaxTitleLength = 100;
        public const string FilePrefix = "chapters-";
        public const string FileExtension = ".ffmeta";

        static readonly Regex LeadingTimestamp = new Regex(
            @"^\s*(?:[-•–*·]\s*)?\(?((?:\d{1,2}:)?\d{1,2}:\d{2})\)?\s*(?:[-–—:|]\s*|\s+)(.+?)\s*$",
            RegexOptions.Compiled);

        static readonly Regex TrailingTimestamp = new Regex(
            @"^\s*(?:[-•–*·]\s*)?(.+?)\s*(?:[-–—:|]\s+|\s+)\(?((?:\d{1,2}:)?\d{1,2}:\d{2})\)?\s*$",
            RegexOptions.Compiled);

        static readonly Regex SafeSessionPattern = new Regex(
            @"^[A-Za-z0-9]{1,64}$",
            RegexOptions.Compiled);

        public static List<ChapterEntry> FromYtDlp(object rawChapters, double duration) {
            var parsed = new List<ChapterEntry>();
            if (rawChapters == null) return parsed;
            var arr = rawChapters as object[];
            var list = rawChapters as System.Collections.IEnumerable;
            if (arr != null) list = arr;
            if (list == null || rawChapters is string || rawChapters is IDictionary<string, object>) return parsed;
            foreach (var item in list) {
                var map = item as Dictionary<string, object>;
                if (map == null) continue;
                double start;
                if (!TryReadFiniteNumber(map, "start_time", out start) || start < 0) continue;
                double end = 0;
                double rawEnd;
                if (TryReadFiniteNumber(map, "end_time", out rawEnd) && rawEnd > start) end = rawEnd;
                string title = Json.Str(map, "title");
                parsed.Add(new ChapterEntry { Title = title, Start = start, End = end });
            }
            return Sanitize(parsed, duration);
        }

        public static List<ChapterEntry> FromDescription(string description, double duration) {
            var empty = new List<ChapterEntry>();
            if (String.IsNullOrWhiteSpace(description)) return empty;
            if (Double.IsNaN(duration) || Double.IsInfinity(duration) || duration <= 0) return empty;

            var lines = description.Split(new[] { "\r\n", "\n", "\r" }, StringSplitOptions.None);
            var parsed = new List<ChapterEntry>();
            double previousStart = -1;

            foreach (var line in lines) {
                if (String.IsNullOrWhiteSpace(line)) continue;
                string rawTime = null;
                string rawTitle = null;

                var m = LeadingTimestamp.Match(line);
                if (m.Success) {
                    rawTime = m.Groups[1].Value;
                    rawTitle = m.Groups[2].Value;
                } else {
                    m = TrailingTimestamp.Match(line);
                    if (m.Success) {
                        rawTitle = m.Groups[1].Value;
                        rawTime = m.Groups[2].Value;
                    }
                }
                if (rawTime == null) continue;

                double seconds;
                if (!TryParseTimestamp(rawTime, out seconds)) continue;
                if (seconds < 0 || seconds >= duration) return empty;
                if (parsed.Count > 0 && seconds <= previousStart) return empty;
                previousStart = seconds;
                parsed.Add(new ChapterEntry { Title = rawTitle ?? "", Start = seconds, End = 0 });
                if (parsed.Count > MaxCount) break;
            }

            if (parsed.Count < 2) return empty;
            if (parsed[0].Start != 0) return empty;
            return Sanitize(parsed, duration);
        }

        static bool TryParseTimestamp(string value, out double seconds) {
            seconds = 0;
            if (String.IsNullOrEmpty(value)) return false;
            var parts = value.Split(':');
            if (parts.Length == 2) {
                int mm, ss;
                if (!Int32.TryParse(parts[0], NumberStyles.None, CultureInfo.InvariantCulture, out mm)) return false;
                if (!Int32.TryParse(parts[1], NumberStyles.None, CultureInfo.InvariantCulture, out ss)) return false;
                if (mm < 0 || ss < 0 || ss >= 60) return false;
                seconds = mm * 60 + ss;
                return true;
            }
            if (parts.Length == 3) {
                int hh, mm, ss;
                if (!Int32.TryParse(parts[0], NumberStyles.None, CultureInfo.InvariantCulture, out hh)) return false;
                if (!Int32.TryParse(parts[1], NumberStyles.None, CultureInfo.InvariantCulture, out mm)) return false;
                if (!Int32.TryParse(parts[2], NumberStyles.None, CultureInfo.InvariantCulture, out ss)) return false;
                if (hh < 0 || mm < 0 || mm >= 60 || ss < 0 || ss >= 60) return false;
                seconds = hh * 3600 + mm * 60 + ss;
                return true;
            }
            return false;
        }

        static bool TryReadFiniteNumber(Dictionary<string, object> map, string key, out double value) {
            value = 0;
            object raw;
            if (!map.TryGetValue(key, out raw) || raw == null) return false;
            if (raw is bool) return false;
            if (raw is double) {
                double d = (double)raw;
                if (Double.IsNaN(d) || Double.IsInfinity(d)) return false;
                value = d;
                return true;
            }
            if (raw is float) {
                double d = (float)raw;
                if (Double.IsNaN(d) || Double.IsInfinity(d)) return false;
                value = d;
                return true;
            }
            if (raw is int || raw is long || raw is decimal || raw is short || raw is byte) {
                value = Convert.ToDouble(raw, CultureInfo.InvariantCulture);
                return !Double.IsNaN(value) && !Double.IsInfinity(value);
            }
            string s = raw as string;
            if (s != null) {
                double d;
                if (Double.TryParse(s.Trim(), NumberStyles.Float, CultureInfo.InvariantCulture, out d) && !Double.IsNaN(d) && !Double.IsInfinity(d)) {
                    value = d;
                    return true;
                }
            }
            return false;
        }

        public static double ReadDuration(Dictionary<string, object> root) {
            if (root == null) return 0;
            double d;
            return TryReadFiniteNumber(root, "duration", out d) && d > 0 ? d : 0;
        }

        public static List<ChapterEntry> Sanitize(IEnumerable<ChapterEntry> entries, double duration) {
            var result = new List<ChapterEntry>();
            if (entries == null) return result;
            bool hasDuration = !Double.IsNaN(duration) && !Double.IsInfinity(duration) && duration > 0;

            var valid = new List<KeyValuePair<int, ChapterEntry>>();
            int order = 0;
            foreach (var entry in entries) {
                if (entry == null) continue;
                if (Double.IsNaN(entry.Start) || Double.IsInfinity(entry.Start) || entry.Start < 0) continue;
                if (hasDuration && entry.Start >= duration) continue;
                double end = (!Double.IsNaN(entry.End) && !Double.IsInfinity(entry.End) && entry.End > entry.Start) ? entry.End : 0;
                if (hasDuration && end > duration) end = duration;
                valid.Add(new KeyValuePair<int, ChapterEntry>(order++, new ChapterEntry { Title = entry.Title ?? "", Start = entry.Start, End = end }));
            }
            if (valid.Count == 0) return result;

            valid.Sort(delegate(KeyValuePair<int, ChapterEntry> a, KeyValuePair<int, ChapterEntry> b) {
                int cmp = a.Value.Start.CompareTo(b.Value.Start);
                return cmp != 0 ? cmp : a.Key.CompareTo(b.Key);
            });

            var deduped = new List<ChapterEntry>();
            foreach (var pair in valid) {
                var entry = pair.Value;
                if (deduped.Count > 0 && entry.Start <= deduped[deduped.Count - 1].Start) continue;
                deduped.Add(entry);
                if (deduped.Count >= MaxCount) break;
            }
            if (deduped.Count == 0) return result;

            for (int i = 0; i < deduped.Count; i++) {
                var current = deduped[i];
                double nextStart = (i + 1 < deduped.Count) ? deduped[i + 1].Start : 0;
                double end = current.End;
                if (i + 1 < deduped.Count) {
                    if (end <= current.Start || end > nextStart) end = nextStart;
                } else {
                    if (end <= current.Start) end = hasDuration ? duration : current.Start + 1;
                    else if (hasDuration && end > duration) end = duration;
                }
                result.Add(new ChapterEntry {
                    Title = SanitizeTitle(current.Title, i + 1),
                    Start = current.Start,
                    End = end
                });
            }
            return result;
        }

        public static string SanitizeTitle(string raw, int indexOneBased) {
            if (!String.IsNullOrEmpty(raw)) {
                var sb = new StringBuilder(Math.Min(raw.Length, MaxTitleLength + 16));
                bool lastWasSpace = true;
                for (int i = 0; i < raw.Length; i++) {
                    char c = raw[i];
                    if (IsInvisibleOrBidi(c)) continue;
                    if (c < 0x20 || c == 0x7F || Char.IsWhiteSpace(c)) {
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
                if (cleaned.Length > MaxTitleLength) {
                    int cut = MaxTitleLength;
                    if (cut > 0 && Char.IsHighSurrogate(cleaned[cut - 1])) cut--;
                    cleaned = cleaned.Substring(0, cut).TrimEnd();
                }
                if (cleaned.Length > 0) return cleaned;
            }
            return "Chapter " + (indexOneBased > 0 ? indexOneBased : 1);
        }

        static bool IsInvisibleOrBidi(char c) {
            int code = (int)c;
            if (code == 0x2028 || code == 0x2029) return true;
            if (code == 0x200E || code == 0x200F) return true;
            if (code >= 0x202A && code <= 0x202E) return true;
            if (code >= 0x2066 && code <= 0x2069) return true;
            return false;
        }

        public static string EscapeFfMetadataValue(string value) {
            if (String.IsNullOrEmpty(value)) return "";
            var sb = new StringBuilder(value.Length + 8);
            for (int i = 0; i < value.Length; i++) {
                char c = value[i];
                if (c == '\r' || c == '\n') continue;
                if (c == '\\' || c == '=' || c == ';' || c == '#') sb.Append('\\');
                sb.Append(c);
            }
            return sb.ToString();
        }

        public static string ToFfMetadata(IEnumerable<ChapterEntry> entries, double duration = 0) {
            var clean = Sanitize(entries, duration);
            if (clean.Count == 0) return "";
            var sb = new StringBuilder();
            sb.Append(";FFMETADATA1\n");
            for (int i = 0; i < clean.Count; i++) {
                var c = clean[i];
                long startMs = (long)Math.Round(c.Start * 1000.0, MidpointRounding.AwayFromZero);
                long endMs = (long)Math.Round(c.End * 1000.0, MidpointRounding.AwayFromZero);
                if (endMs <= startMs) endMs = startMs + 1;
                sb.Append("[CHAPTER]\n");
                sb.Append("TIMEBASE=1/1000\n");
                sb.Append("START=").Append(startMs.ToString(CultureInfo.InvariantCulture)).Append('\n');
                sb.Append("END=").Append(endMs.ToString(CultureInfo.InvariantCulture)).Append('\n');
                sb.Append("title=").Append(EscapeFfMetadataValue(c.Title)).Append('\n');
            }
            return sb.ToString();
        }

        public static object[] ToJsonList(IEnumerable<ChapterEntry> entries) {
            var list = new List<object>();
            if (entries == null) return list.ToArray();
            foreach (var c in entries) {
                if (c == null) continue;
                list.Add(new Dictionary<string, object> {
                    { "title", c.Title },
                    { "start_time", c.Start },
                    { "end_time", c.End }
                });
            }
            return list.ToArray();
        }

        static readonly object ownGate = new object();
        static string ownDirectory;
        static FileStream ownMarker;

        // Every process that plays video has its own folder with an exclusively held
        // marker, so cleanup at startup cannot remove chapters another one has staged.
        public static string TempDirectory() {
            lock (ownGate) {
                if (ownDirectory != null) return ownDirectory;
                string root = Path.Combine(Path.GetTempPath(), "LowTube");
                string own = Path.Combine(root, FilePrefix + Guid.NewGuid().ToString("N"));
                try {
                    CleanupAbandoned(root);
                    Directory.CreateDirectory(own);
                    ownMarker = new FileStream(Path.Combine(own, "active.lock"), FileMode.CreateNew, FileAccess.ReadWrite, FileShare.None);
                } catch (IOException) {
                } catch (UnauthorizedAccessException) {
                }
                return ownDirectory = own;
            }
        }

        static void CleanupAbandoned(string root) {
            if (!Directory.Exists(root)) return;
            DateTime old = DateTime.UtcNow.AddDays(-1);
            // Files directly in the root come from versions that shared one folder.
            foreach (string file in Directory.GetFiles(root, FilePrefix + "*" + FileExtension)) {
                if (File.GetLastWriteTimeUtc(file) < old) CleanupFile(file);
            }
            foreach (string folder in Directory.GetDirectories(root, FilePrefix + "*")) {
                try {
                    string marker = Path.Combine(folder, "active.lock");
                    if (File.Exists(marker)) {
                        using (new FileStream(marker, FileMode.Open, FileAccess.ReadWrite, FileShare.None)) { }
                    } else if (Directory.GetLastWriteTimeUtc(folder) >= old) continue;
                    Directory.Delete(folder, true);
                } catch (IOException) {
                } catch (UnauthorizedAccessException) {
                }
            }
        }

        public static string WriteTempFile(string directory, string sessionId, IEnumerable<ChapterEntry> entries, double duration = 0) {
            string metadata = ToFfMetadata(entries, duration);
            if (metadata.Length == 0) return "";
            if (String.IsNullOrEmpty(directory)) directory = TempDirectory();
            string safeId = (!String.IsNullOrEmpty(sessionId) && SafeSessionPattern.IsMatch(sessionId))
                ? sessionId
                : Guid.NewGuid().ToString("N");
            Directory.CreateDirectory(directory);
            string path = Path.Combine(directory, FilePrefix + safeId + FileExtension);
            File.WriteAllText(path, metadata, new UTF8Encoding(false));
            return path;
        }

        public static void CleanupFile(string path) {
            if (String.IsNullOrEmpty(path)) return;
            try {
                if (File.Exists(path)) File.Delete(path);
            } catch (IOException) {
            } catch (UnauthorizedAccessException) {
            }
        }

        public static void CleanupDirectory(string directory) {
            if (String.IsNullOrEmpty(directory)) return;
            try {
                if (!Directory.Exists(directory)) return;
                foreach (string file in Directory.GetFiles(directory, FilePrefix + "*" + FileExtension)) {
                    CleanupFile(file);
                }
            } catch (IOException) {
            } catch (UnauthorizedAccessException) {
            }
        }
    }
}
