using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace LowTube {
    public sealed class SponsorSegment {
        public double Start;
        public double End;
        public string Category = "";
        public string Uuid = "";
    }

    public sealed class SponsorBlockRequest {
        public string Url = "";
        public int TimeoutMs = SponsorBlock.TimeoutMs;
        public int MaxResponseBytes = SponsorBlock.MaxResponseBytes;
        public string UserAgent = SponsorBlock.DefaultUserAgent;
    }

    public sealed class SponsorBlockResponse {
        public int StatusCode;
        public string Body = "";
    }

    public static class SponsorBlock {
        public const string ApiBaseUrl = "https://sponsor.ajay.app/api/skipSegments/";
        public const string DefaultCategories = "sponsor";
        public const int TimeoutMs = 2500;
        public const int MaxResponseBytes = 512 * 1024;
        public const int MaxSegments = 64;
        public const double MinDurationSeconds = 0.5;
        public const double MaxEndSeconds = 864000.0;
        public const double MergeGapSeconds = 0.25;
        public const int MaxUuidLength = 128;

        public static readonly string[] AllowedCategories = {
            "sponsor",
            "selfpromo",
            "interaction",
            "intro",
            "outro"
        };

        static readonly HashSet<string> AllowedCategorySet = new HashSet<string>(AllowedCategories, StringComparer.Ordinal);
        static readonly Regex VideoIdPattern = new Regex(@"^[A-Za-z0-9_-]{11}$", RegexOptions.Compiled);

        public static string DefaultUserAgent {
            get { return "LowTube/" + AppVersion.Current; }
        }

        public static bool IsValidVideoId(string videoId) {
            return !String.IsNullOrEmpty(videoId) && VideoIdPattern.IsMatch(videoId);
        }

        public static string ExtractVideoId(string mediaId, string url) {
            string candidate = (mediaId ?? "").Trim();
            if (IsValidVideoId(candidate)) return candidate;
            string fromUrl = ResumeRules.Key(url);
            return IsValidVideoId(fromUrl) ? fromUrl : "";
        }

        public static bool IsAllowedCategory(string category) {
            if (String.IsNullOrWhiteSpace(category)) return false;
            return AllowedCategorySet.Contains(category.Trim().ToLowerInvariant());
        }

        public static string[] ParseCategories(string csv) {
            var present = new HashSet<string>(StringComparer.Ordinal);
            if (!String.IsNullOrWhiteSpace(csv)) {
                string[] parts = csv.Split(',');
                for (int i = 0; i < parts.Length; i++) {
                    string token = parts[i].Trim().ToLowerInvariant();
                    if (token.Length > 0 && AllowedCategorySet.Contains(token)) {
                        present.Add(token);
                    }
                }
            }
            if (present.Count == 0) {
                return new[] { DefaultCategories };
            }
            var ordered = new List<string>(present.Count);
            for (int i = 0; i < AllowedCategories.Length; i++) {
                if (present.Contains(AllowedCategories[i])) {
                    ordered.Add(AllowedCategories[i]);
                }
            }
            return ordered.ToArray();
        }

        public static string NormalizeCategories(string csv) {
            return String.Join(",", ParseCategories(csv));
        }

        public static string CategoriesJson(string csv) {
            return Json.Serializer().Serialize(ParseCategories(csv));
        }

        public static string HashPrefix(string videoId) {
            if (!IsValidVideoId(videoId)) return "";
            using (var sha = SHA256.Create()) {
                byte[] hash = sha.ComputeHash(Encoding.UTF8.GetBytes(videoId));
                return hash[0].ToString("x2", CultureInfo.InvariantCulture) +
                       hash[1].ToString("x2", CultureInfo.InvariantCulture);
            }
        }

        public static string BuildUrl(string videoId, string categoriesCsv) {
            string prefix = HashPrefix(videoId);
            if (prefix.Length != 4) {
                throw new ArgumentException("Invalid YouTube video ID.", "videoId");
            }
            string categoriesParam = Uri.EscapeDataString(CategoriesJson(categoriesCsv));
            string actionTypesParam = Uri.EscapeDataString("[\"skip\"]");
            return ApiBaseUrl + prefix + "?categories=" + categoriesParam + "&actionTypes=" + actionTypesParam;
        }

        public static List<SponsorSegment> SanitizeSegments(IEnumerable<SponsorSegment> raw, HashSet<string> allowedCategories = null) {
            var filtered = new List<SponsorSegment>();
            if (raw == null) return filtered;

            foreach (var seg in raw) {
                if (seg == null) continue;
                if (Double.IsNaN(seg.Start) || Double.IsInfinity(seg.Start)) continue;
                if (Double.IsNaN(seg.End) || Double.IsInfinity(seg.End)) continue;
                if (seg.Start < 0 || seg.End <= seg.Start) continue;
                if (seg.End - seg.Start < MinDurationSeconds) continue;
                if (seg.End > MaxEndSeconds) continue;

                string cat = (seg.Category ?? "").Trim().ToLowerInvariant();
                if (!AllowedCategorySet.Contains(cat)) continue;
                if (allowedCategories != null && !allowedCategories.Contains(cat)) continue;

                string uuid = SanitizeUuid(seg.Uuid);
                filtered.Add(new SponsorSegment {
                    Start = seg.Start,
                    End = seg.End,
                    Category = cat,
                    Uuid = uuid
                });
            }

            if (filtered.Count == 0) return filtered;

            filtered.Sort(delegate(SponsorSegment a, SponsorSegment b) {
                int byStart = a.Start.CompareTo(b.Start);
                return byStart != 0 ? byStart : a.End.CompareTo(b.End);
            });

            var merged = new List<SponsorSegment>(Math.Min(filtered.Count, MaxSegments));
            SponsorSegment current = filtered[0];
            for (int i = 1; i < filtered.Count; i++) {
                SponsorSegment next = filtered[i];
                if (next.Start - current.End <= MergeGapSeconds) {
                    if (next.End > current.End) current.End = next.End;
                } else {
                    merged.Add(current);
                    if (merged.Count >= MaxSegments) return merged;
                    current = next;
                }
            }
            if (merged.Count < MaxSegments) {
                merged.Add(current);
            }
            return merged;
        }

        public static bool TryParseResponse(string videoId, string json, HashSet<string> allowedCategories, out List<SponsorSegment> segments) {
            segments = new List<SponsorSegment>();
            if (!IsValidVideoId(videoId) || String.IsNullOrWhiteSpace(json)) return false;
            if (Encoding.UTF8.GetByteCount(json) > MaxResponseBytes) return false;

            object parsed;
            try {
                parsed = Json.Serializer().Deserialize<object>(json);
            } catch (ArgumentException) {
                return false;
            } catch (InvalidOperationException) {
                return false;
            }

            var rootArray = parsed as object[];
            if (rootArray == null) return false;

            var collected = new List<SponsorSegment>();
            for (int i = 0; i < rootArray.Length; i++) {
                var videoEntry = rootArray[i] as Dictionary<string, object>;
                if (videoEntry == null) continue;

                object rawVideoId;
                if (!videoEntry.TryGetValue("videoID", out rawVideoId)) continue;
                string entryVideoId = rawVideoId as string;
                if (!String.Equals(entryVideoId, videoId, StringComparison.Ordinal)) continue;

                object rawSegments;
                if (!videoEntry.TryGetValue("segments", out rawSegments)) continue;
                var segArray = rawSegments as object[];
                if (segArray == null) continue;

                for (int j = 0; j < segArray.Length; j++) {
                    var segObj = segArray[j] as Dictionary<string, object>;
                    if (segObj == null) continue;

                    object rawAction;
                    if (segObj.TryGetValue("actionType", out rawAction) && rawAction != null) {
                        string action = rawAction as string;
                        if (action == null || (action.Length > 0 && !action.Equals("skip", StringComparison.OrdinalIgnoreCase))) {
                            continue;
                        }
                    }

                    object rawPair;
                    if (!segObj.TryGetValue("segment", out rawPair)) continue;
                    var pair = rawPair as object[];
                    if (pair == null || pair.Length < 2) continue;

                    double start, end;
                    if (!TryReadFiniteDouble(pair[0], out start) || !TryReadFiniteDouble(pair[1], out end)) continue;

                    object rawCategory;
                    string category = segObj.TryGetValue("category", out rawCategory) ? rawCategory as string : "";

                    object rawUuid;
                    string uuid = segObj.TryGetValue("UUID", out rawUuid) ? rawUuid as string : "";

                    collected.Add(new SponsorSegment {
                        Start = start,
                        End = end,
                        Category = category ?? "",
                        Uuid = uuid ?? ""
                    });
                }
            }

            segments = SanitizeSegments(collected, allowedCategories);
            return true;
        }

        public static string SerializeForPlayer(IEnumerable<SponsorSegment> segments) {
            if (segments == null) return "[]";
            var b = new StringBuilder("[");
            int count = 0;
            foreach (var seg in segments) {
                if (seg == null) continue;
                if (Double.IsNaN(seg.Start) || Double.IsInfinity(seg.Start)) continue;
                if (Double.IsNaN(seg.End) || Double.IsInfinity(seg.End)) continue;
                if (seg.Start < 0 || seg.End <= seg.Start || seg.End > MaxEndSeconds) continue;
                string cat = (seg.Category ?? "").Trim().ToLowerInvariant();
                if (!AllowedCategorySet.Contains(cat)) continue;
                if (count > 0) b.Append(',');
                b.Append("{\"s\":");
                b.Append(Math.Round(seg.Start, 3).ToString("0.###", CultureInfo.InvariantCulture));
                b.Append(",\"e\":");
                b.Append(Math.Round(seg.End, 3).ToString("0.###", CultureInfo.InvariantCulture));
                b.Append(",\"c\":\"");
                b.Append(cat);
                b.Append("\"}");
                count++;
                if (count >= MaxSegments) break;
            }
            b.Append(']');
            return b.ToString();
        }

        static bool TryReadFiniteDouble(object value, out double result) {
            result = 0;
            if (value == null || value is bool || value is string) return false;
            try {
                if (value is double) result = (double)value;
                else if (value is float) result = (float)value;
                else if (value is long) result = (long)value;
                else if (value is int) result = (int)value;
                else if (value is decimal) result = (double)(decimal)value;
                else return false;
            } catch (OverflowException) {
                return false;
            }
            return !Double.IsNaN(result) && !Double.IsInfinity(result);
        }

        static string SanitizeUuid(string value) {
            if (String.IsNullOrEmpty(value)) return "";
            string trimmed = value.Trim();
            if (trimmed.Length > MaxUuidLength) trimmed = trimmed.Substring(0, MaxUuidLength);
            return trimmed;
        }
    }

    public sealed class SponsorBlockClient {
        public const int CacheCapacity = 128;
        public static readonly TimeSpan CacheTtl = TimeSpan.FromMinutes(30);
        public const int FailureThreshold = 3;
        public static readonly TimeSpan CooldownDuration = TimeSpan.FromMinutes(5);

        public static readonly SponsorBlockClient Shared = new SponsorBlockClient();

        sealed class CacheEntry {
            public string Key = "";
            public List<SponsorSegment> Segments = new List<SponsorSegment>();
            public DateTime ExpiresAt;
        }

        readonly Func<SponsorBlockRequest, CancellationToken, Task<SponsorBlockResponse>> transport;
        readonly Func<DateTime> clock;
        readonly object gate = new object();
        readonly Dictionary<string, LinkedListNode<CacheEntry>> cacheMap = new Dictionary<string, LinkedListNode<CacheEntry>>(StringComparer.Ordinal);
        readonly LinkedList<CacheEntry> lru = new LinkedList<CacheEntry>();
        int consecutiveFailures;
        DateTime cooldownUntil = DateTime.MinValue;

        public SponsorBlockClient(
            Func<SponsorBlockRequest, CancellationToken, Task<SponsorBlockResponse>> transport = null,
            Func<DateTime> clock = null) {
            this.transport = transport ?? DefaultHttpTransport;
            this.clock = clock ?? delegate { return DateTime.UtcNow; };
        }

        public int CacheCount {
            get { lock (gate) { return cacheMap.Count; } }
        }

        public int ConsecutiveFailures {
            get { lock (gate) { return consecutiveFailures; } }
        }

        public bool IsCircuitOpen {
            get { lock (gate) { return clock() < cooldownUntil; } }
        }

        public void Clear() {
            lock (gate) {
                cacheMap.Clear();
                lru.Clear();
                consecutiveFailures = 0;
                cooldownUntil = DateTime.MinValue;
            }
        }

        public async Task<List<SponsorSegment>> FetchAsync(string videoId, string categoriesCsv, CancellationToken ct) {
            ct.ThrowIfCancellationRequested();
            if (!SponsorBlock.IsValidVideoId(videoId)) return new List<SponsorSegment>();

            string[] parsedCategories = SponsorBlock.ParseCategories(categoriesCsv);
            string normalizedCategories = String.Join(",", parsedCategories);
            string cacheKey = videoId + "|" + normalizedCategories;

            List<SponsorSegment> cached;
            if (TryGetCached(cacheKey, out cached)) return cached;

            if (IsCircuitOpen) return new List<SponsorSegment>();

            var request = new SponsorBlockRequest {
                Url = SponsorBlock.BuildUrl(videoId, normalizedCategories),
                TimeoutMs = SponsorBlock.TimeoutMs,
                MaxResponseBytes = SponsorBlock.MaxResponseBytes,
                UserAgent = SponsorBlock.DefaultUserAgent
            };

            SponsorBlockResponse response;
            try {
                response = await transport(request, ct).ConfigureAwait(false);
            } catch (OperationCanceledException) {
                ct.ThrowIfCancellationRequested();
                RecordFailure();
                return new List<SponsorSegment>();
            } catch (TimeoutException) {
                ct.ThrowIfCancellationRequested();
                RecordFailure();
                return new List<SponsorSegment>();
            } catch (InvalidDataException) {
                ct.ThrowIfCancellationRequested();
                RecordFailure();
                return new List<SponsorSegment>();
            } catch (WebException ex) {
                ct.ThrowIfCancellationRequested();
                var webResp = ex.Response as HttpWebResponse;
                if (webResp != null) {
                    int code = (int)webResp.StatusCode;
                    webResp.Dispose();
                    if (code == 404) {
                        var emptyNotFound = new List<SponsorSegment>();
                        StoreCache(cacheKey, emptyNotFound);
                        RecordSuccess();
                        return emptyNotFound;
                    }
                }
                RecordFailure();
                return new List<SponsorSegment>();
            } catch (IOException) {
                ct.ThrowIfCancellationRequested();
                RecordFailure();
                return new List<SponsorSegment>();
            }

            ct.ThrowIfCancellationRequested();
            if (response == null) {
                RecordFailure();
                return new List<SponsorSegment>();
            }

            if (response.StatusCode == 404) {
                var empty = new List<SponsorSegment>();
                StoreCache(cacheKey, empty);
                RecordSuccess();
                return empty;
            }

            if (response.StatusCode != 200) {
                RecordFailure();
                return new List<SponsorSegment>();
            }

            var allowedSet = new HashSet<string>(parsedCategories, StringComparer.Ordinal);
            List<SponsorSegment> segments;
            if (!SponsorBlock.TryParseResponse(videoId, response.Body, allowedSet, out segments)) {
                RecordFailure();
                return new List<SponsorSegment>();
            }

            StoreCache(cacheKey, segments);
            RecordSuccess();
            return CloneSegments(segments);
        }

        bool TryGetCached(string key, out List<SponsorSegment> result) {
            lock (gate) {
                DateTime now = clock();
                LinkedListNode<CacheEntry> node;
                if (!cacheMap.TryGetValue(key, out node)) {
                    result = null;
                    return false;
                }
                if (now >= node.Value.ExpiresAt) {
                    lru.Remove(node);
                    cacheMap.Remove(key);
                    result = null;
                    return false;
                }
                lru.Remove(node);
                lru.AddFirst(node);
                result = CloneSegments(node.Value.Segments);
                return true;
            }
        }

        void StoreCache(string key, List<SponsorSegment> segments) {
            lock (gate) {
                DateTime now = clock();
                LinkedListNode<CacheEntry> existing;
                if (cacheMap.TryGetValue(key, out existing)) {
                    existing.Value.Segments = CloneSegments(segments);
                    existing.Value.ExpiresAt = now.Add(CacheTtl);
                    lru.Remove(existing);
                    lru.AddFirst(existing);
                    return;
                }
                while (cacheMap.Count >= CacheCapacity && lru.Last != null) {
                    var victim = lru.Last;
                    lru.RemoveLast();
                    cacheMap.Remove(victim.Value.Key);
                }
                var entry = new CacheEntry {
                    Key = key,
                    Segments = CloneSegments(segments),
                    ExpiresAt = now.Add(CacheTtl)
                };
                var node = new LinkedListNode<CacheEntry>(entry);
                lru.AddFirst(node);
                cacheMap[key] = node;
            }
        }

        void RecordSuccess() {
            lock (gate) {
                consecutiveFailures = 0;
                cooldownUntil = DateTime.MinValue;
            }
        }

        void RecordFailure() {
            lock (gate) {
                DateTime now = clock();
                consecutiveFailures++;
                if (consecutiveFailures >= FailureThreshold) {
                    cooldownUntil = now.Add(CooldownDuration);
                }
            }
        }

        static List<SponsorSegment> CloneSegments(List<SponsorSegment> source) {
            var copy = new List<SponsorSegment>(source.Count);
            for (int i = 0; i < source.Count; i++) {
                var s = source[i];
                copy.Add(new SponsorSegment {
                    Start = s.Start,
                    End = s.End,
                    Category = s.Category,
                    Uuid = s.Uuid
                });
            }
            return copy;
        }

        static async Task<SponsorBlockResponse> DefaultHttpTransport(SponsorBlockRequest input, CancellationToken ct) {
            int timeoutMs = input.TimeoutMs > 0 && input.TimeoutMs <= SponsorBlock.TimeoutMs ? input.TimeoutMs : SponsorBlock.TimeoutMs;
            int maxBytes = input.MaxResponseBytes > 0 && input.MaxResponseBytes <= SponsorBlock.MaxResponseBytes ? input.MaxResponseBytes : SponsorBlock.MaxResponseBytes;
            var request = (HttpWebRequest)WebRequest.Create(input.Url);
            request.Method = "GET";
            request.CookieContainer = null;
            request.AllowAutoRedirect = false;
            request.AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate;
            request.ServicePoint.UseNagleAlgorithm = false;
            request.KeepAlive = true;
            request.Accept = "application/json";
            request.UserAgent = String.IsNullOrEmpty(input.UserAgent) ? SponsorBlock.DefaultUserAgent : input.UserAgent;
            request.Timeout = timeoutMs;
            request.ReadWriteTimeout = timeoutMs;

            using (var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct)) {
                timeout.CancelAfter(timeoutMs);
                // HttpWebRequest.Timeout/ReadWriteTimeout do not reliably cancel async calls on .NET 4.8.
                using (timeout.Token.Register(delegate { try { request.Abort(); } catch { } })) {
                    try {
                        using (var response = (HttpWebResponse)await request.GetResponseAsync().ConfigureAwait(false)) {
                            int status = (int)response.StatusCode;
                            if (status != 200) return new SponsorBlockResponse { StatusCode = status, Body = "" };
                            if (response.ContentLength > maxBytes) throw new InvalidDataException("SponsorBlock response exceeds limit.");
                            using (var stream = response.GetResponseStream())
                            using (var buffer = new MemoryStream()) {
                                if (stream == null) return new SponsorBlockResponse { StatusCode = status, Body = "" };
                                byte[] chunk = new byte[8192];
                                int read;
                                while ((read = await stream.ReadAsync(chunk, 0, chunk.Length, timeout.Token).ConfigureAwait(false)) > 0) {
                                    if (buffer.Length + read > maxBytes) throw new InvalidDataException("SponsorBlock response exceeds limit.");
                                    buffer.Write(chunk, 0, read);
                                }
                                return new SponsorBlockResponse {
                                    StatusCode = status,
                                    Body = Encoding.UTF8.GetString(buffer.ToArray())
                                };
                            }
                        }
                    } catch (WebException ex) {
                        ct.ThrowIfCancellationRequested();
                        if (timeout.IsCancellationRequested) throw new TimeoutException("SponsorBlock request timed out.");
                        var webResp = ex.Response as HttpWebResponse;
                        if (webResp != null) {
                            int status = (int)webResp.StatusCode;
                            webResp.Dispose();
                            return new SponsorBlockResponse { StatusCode = status, Body = "" };
                        }
                        throw;
                    } catch (OperationCanceledException) {
                        ct.ThrowIfCancellationRequested();
                        throw new TimeoutException("SponsorBlock request timed out.");
                    } catch (ObjectDisposedException) {
                        ct.ThrowIfCancellationRequested();
                        if (timeout.IsCancellationRequested) throw new TimeoutException("SponsorBlock request timed out.");
                        throw new IOException("SponsorBlock connection closed.");
                    } catch (IOException) {
                        ct.ThrowIfCancellationRequested();
                        if (timeout.IsCancellationRequested) throw new TimeoutException("SponsorBlock request timed out.");
                        throw;
                    }
                }
            }
        }
    }
}
