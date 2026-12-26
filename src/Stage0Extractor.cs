using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace LowTube {
    internal enum Stage0Failure {
        None,
        Skipped,
        Http403,
        Http429,
        HttpError,
        NetworkError,
        Timeout,
        InvalidResponse,
        Live,
        AccountOnly,
        LoginRequired,
        Unplayable,
        CipherOnly,
        NoDirectFormats,
        TargetNotMet,
        FormatMismatch
    }

    internal sealed class Stage0Request {
        public string Url = "";
        public string Body = "";
        public readonly Dictionary<string,string> Headers = new Dictionary<string,string>(StringComparer.OrdinalIgnoreCase);
        public int TimeoutMs = Stage0Extractor.TimeoutMs;
        public int MaxResponseBytes = Stage0Extractor.MaxResponseBytes;
    }

    internal sealed class Stage0Response {
        public int StatusCode;
        public string Body = "";
    }

    internal sealed class Stage0Result {
        public readonly Dictionary<string,object> Root;
        public readonly int Bytes;
        public readonly Stage0Failure Failure;
        public readonly string AuthReason;
        public bool Ok { get { return Failure == Stage0Failure.None && Root != null; } }

        Stage0Result(Dictionary<string,object> root,int bytes,Stage0Failure failure,string authReason){
            Root=root;Bytes=bytes;Failure=failure;AuthReason=authReason??"";
        }
        public static Stage0Result Success(Dictionary<string,object> root,int bytes){
            return new Stage0Result(root,bytes,Stage0Failure.None,"");
        }
        public static Stage0Result Fail(Stage0Failure failure,string authReason=""){
            return new Stage0Result(null,0,failure,authReason);
        }
        public static Stage0Result Skip(){
            return new Stage0Result(null,0,Stage0Failure.Skipped,"");
        }
        public static string TraceLabel(Stage0Failure failure){
            switch(failure){
                case Stage0Failure.None: return "hit";
                case Stage0Failure.Skipped: return "skipped";
                case Stage0Failure.Http403: return "http_403";
                case Stage0Failure.Http429: return "http_429";
                case Stage0Failure.HttpError: return "http_error";
                case Stage0Failure.NetworkError: return "network_error";
                case Stage0Failure.Timeout: return "timeout";
                case Stage0Failure.InvalidResponse: return "invalid_response";
                case Stage0Failure.Live: return "live";
                case Stage0Failure.AccountOnly: return "account_only";
                case Stage0Failure.LoginRequired: return "login_required";
                case Stage0Failure.Unplayable: return "playability_non_ok";
                case Stage0Failure.CipherOnly: return "cipher_only";
                case Stage0Failure.NoDirectFormats: return "no_direct_formats";
                case Stage0Failure.TargetNotMet: return "target_not_met";
                case Stage0Failure.FormatMismatch: return "format_mismatch";
                default: return "unknown";
            }
        }
        public static bool TripsCircuitBreaker(Stage0Failure failure){
            switch(failure){
                case Stage0Failure.Http403:
                case Stage0Failure.Http429:
                case Stage0Failure.HttpError:
                case Stage0Failure.NetworkError:
                case Stage0Failure.Timeout:
                case Stage0Failure.InvalidResponse:
                case Stage0Failure.CipherOnly:
                case Stage0Failure.NoDirectFormats:
                    return true;
                default:
                    return false;
            }
        }
    }

    // Stateless, cookie-free HTTPS Stage 0 player extractor ahead of yt-dlp-worker.py.
    // Performs zero JS execution and zero signature/n-cipher deobfuscation.
    internal static class Stage0Extractor {
        internal const string Origin = "https://www.youtube.com";
        internal const string EndpointUrl = Origin + "/youtubei/v1/player?prettyPrint=false";
        internal const string ClientName = "VISIONOS";
        internal const string ClientId = "101";
        internal const string ClientVersion = "1.02";
        internal const string DeviceMake = "Apple";
        internal const string DeviceModel = "RealityDevice17,1";
        internal const string OsName = "visionOS";
        internal const string OsVersion = "26.5.23O471";
        internal const string UserAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15";
        internal const int TimeoutMs = 2500;
        internal const int MinRetryRemainingMs = 400;
        internal const int MaxResponseBytes = 4 * 1024 * 1024;
        internal const int MaxVisitorDataLength = 1024;
        static readonly TimeSpan VisitorDataTtl = TimeSpan.FromMinutes(30);

        static readonly object visitorGate = new object();
        static string cachedVisitorData = "";
        static DateTime visitorExpiresAt = DateTime.MinValue;

        static readonly Regex FormatIdPattern = new Regex(@"^[A-Za-z0-9_.-]+$",RegexOptions.Compiled);
        static readonly Regex CodecsPattern = new Regex("codecs\\s*=\\s*\"([^\"]+)\"",RegexOptions.IgnoreCase|RegexOptions.Compiled);

        internal static bool IsValidVisitorData(string value){
            if(String.IsNullOrEmpty(value) || value.Length>MaxVisitorDataLength)return false;
            foreach(char c in value){
                if(c<0x21 || c>0x7E)return false;
            }
            return true;
        }

        internal static void ClearVisitorData(){
            lock(visitorGate){
                cachedVisitorData="";
                visitorExpiresAt=DateTime.MinValue;
            }
        }

        internal static string GetCachedVisitorData(){
            lock(visitorGate){
                DateTime now=Backend.Stage0Clock();
                if(cachedVisitorData.Length==0 || now>=visitorExpiresAt || !IsValidVisitorData(cachedVisitorData)){
                    cachedVisitorData="";
                    visitorExpiresAt=DateTime.MinValue;
                    return "";
                }
                return cachedVisitorData;
            }
        }

        static void SetCachedVisitorData(string value){
            if(!IsValidVisitorData(value))return;
            lock(visitorGate){
                cachedVisitorData=value;
                visitorExpiresAt=Backend.Stage0Clock().Add(VisitorDataTtl);
            }
        }

        internal static Stage0Request BuildRequest(string videoId){
            return BuildRequest(videoId,"",TimeoutMs);
        }

        internal static Stage0Request BuildRequest(string videoId,string visitorData,int timeoutMs){
            int boundedTimeout=timeoutMs>0 && timeoutMs<=TimeoutMs?timeoutMs:TimeoutMs;
            string safeVisitor=IsValidVisitorData(visitorData)?visitorData:"";
            var client=new Dictionary<string,object>{
                {"clientName",ClientName},
                {"clientVersion",ClientVersion},
                {"deviceMake",DeviceMake},
                {"deviceModel",DeviceModel},
                {"osName",OsName},
                {"osVersion",OsVersion},
                {"hl","en"},
                {"gl","US"},
                {"timeZone","UTC"},
                {"utcOffsetMinutes",0}
            };
            if(safeVisitor.Length>0)client["visitorData"]=safeVisitor;
            var payload=new Dictionary<string,object>{
                {"videoId",videoId},
                {"context",new Dictionary<string,object>{{"client",client}}},
                {"contentCheckOk",true},
                {"racyCheckOk",true}
            };
            var request=new Stage0Request{
                Url=EndpointUrl,
                Body=Json.Serializer().Serialize(payload),
                TimeoutMs=boundedTimeout,
                MaxResponseBytes=MaxResponseBytes
            };
            request.Headers["Accept"]="*/*";
            request.Headers["Origin"]=Origin;
            request.Headers["X-YouTube-Client-Name"]=ClientId;
            request.Headers["X-YouTube-Client-Version"]=ClientVersion;
            request.Headers["User-Agent"]=UserAgent;
            if(safeVisitor.Length>0)request.Headers["X-Goog-Visitor-Id"]=safeVisitor;
            return request;
        }

        internal static async Task<Stage0Result> ExtractAsync(string url,CancellationToken ct,Func<Stage0Request,CancellationToken,Task<Stage0Response>> transport=null){
            ct.ThrowIfCancellationRequested();
            string videoId=ResumeRules.Key(url);
            if(videoId.Length!=11)return Stage0Result.Skip();
            var send=transport??DefaultHttpTransport;
            var budget=Stopwatch.StartNew();
            string sentVisitor=GetCachedVisitorData();

            for(int attempt=0;attempt<2;attempt++){
                int remainingMs=TimeoutMs-(int)budget.ElapsedMilliseconds;
                if(remainingMs<=0)return Stage0Result.Fail(Stage0Failure.Timeout);
                var request=BuildRequest(videoId,sentVisitor,remainingMs);
                Stage0Response response;
                try{
                    response=await send(request,ct).ConfigureAwait(false);
                }catch(OperationCanceledException){
                    ct.ThrowIfCancellationRequested();
                    return Stage0Result.Fail(Stage0Failure.Timeout);
                }catch(TimeoutException){
                    ct.ThrowIfCancellationRequested();
                    return Stage0Result.Fail(Stage0Failure.Timeout);
                }catch(InvalidDataException){
                    ct.ThrowIfCancellationRequested();
                    return Stage0Result.Fail(Stage0Failure.InvalidResponse);
                }catch(WebException ex){
                    ct.ThrowIfCancellationRequested();
                    var webResp=ex.Response as HttpWebResponse;
                    if(webResp!=null){
                        int code=(int)webResp.StatusCode;
                        webResp.Dispose();
                        return Stage0Result.Fail(ClassifyHttpStatus(code));
                    }
                    return Stage0Result.Fail(Stage0Failure.NetworkError);
                }catch(IOException){
                    ct.ThrowIfCancellationRequested();
                    return Stage0Result.Fail(Stage0Failure.NetworkError);
                }
                ct.ThrowIfCancellationRequested();
                if(response==null)return Stage0Result.Fail(Stage0Failure.InvalidResponse);
                if(response.StatusCode!=200)return Stage0Result.Fail(ClassifyHttpStatus(response.StatusCode));
                if(String.IsNullOrEmpty(response.Body))return Stage0Result.Fail(Stage0Failure.InvalidResponse);
                int byteCount=Encoding.UTF8.GetByteCount(response.Body);
                if(byteCount>MaxResponseBytes)return Stage0Result.Fail(Stage0Failure.InvalidResponse);

                string responseVisitor;
                var mapped=MapPlayerResponse(videoId,response.Body,byteCount,out responseVisitor);
                bool hasNewVisitor=IsValidVisitorData(responseVisitor) && !String.Equals(responseVisitor,sentVisitor,StringComparison.Ordinal);

                if(mapped.Ok){
                    if(sentVisitor.Length==0 && hasNewVisitor)SetCachedVisitorData(responseVisitor);
                    return mapped;
                }
                if(mapped.Failure==Stage0Failure.LoginRequired){
                    if(hasNewVisitor){
                        SetCachedVisitorData(responseVisitor);
                        int retryRemaining=TimeoutMs-(int)budget.ElapsedMilliseconds;
                        if(attempt==0 && retryRemaining>=MinRetryRemainingMs){
                            sentVisitor=responseVisitor;
                            continue;
                        }
                        return mapped;
                    }
                    if(sentVisitor.Length>0)ClearVisitorData();
                }
                return mapped;
            }
            return Stage0Result.Fail(Stage0Failure.LoginRequired);
        }

        internal static Stage0Failure ClassifyHttpStatus(int statusCode){
            if(statusCode==403)return Stage0Failure.Http403;
            if(statusCode==429)return Stage0Failure.Http429;
            return Stage0Failure.HttpError;
        }

        static async Task<Stage0Response> DefaultHttpTransport(Stage0Request input,CancellationToken ct){
            int timeoutMs=input.TimeoutMs>0 && input.TimeoutMs<=TimeoutMs?input.TimeoutMs:TimeoutMs;
            int maxBytes=input.MaxResponseBytes>0 && input.MaxResponseBytes<=MaxResponseBytes?input.MaxResponseBytes:MaxResponseBytes;
            var request=(HttpWebRequest)WebRequest.Create(input.Url);
            request.Method="POST";
            request.CookieContainer=null;
            request.AllowAutoRedirect=false;
            request.AutomaticDecompression=DecompressionMethods.GZip|DecompressionMethods.Deflate;
            request.ServicePoint.Expect100Continue=false;
            request.ServicePoint.UseNagleAlgorithm=false;
            request.KeepAlive=true;
            request.Timeout=timeoutMs;
            request.ReadWriteTimeout=timeoutMs;
            request.ContentType="application/json";
            foreach(var header in input.Headers){
                if(header.Key.Equals("Accept",StringComparison.OrdinalIgnoreCase))request.Accept=header.Value;
                else if(header.Key.Equals("User-Agent",StringComparison.OrdinalIgnoreCase))request.UserAgent=header.Value;
                else if(header.Key.Equals("Content-Type",StringComparison.OrdinalIgnoreCase))request.ContentType=header.Value;
                else request.Headers[header.Key]=header.Value;
            }
            byte[] bodyBytes=Encoding.UTF8.GetBytes(input.Body??"");
            request.ContentLength=bodyBytes.Length;

            using(var timeout=CancellationTokenSource.CreateLinkedTokenSource(ct)){
                timeout.CancelAfter(timeoutMs);
                // HttpWebRequest.Timeout/ReadWriteTimeout do not reliably cancel async calls on .NET 4.8.
                using(timeout.Token.Register(delegate{try{request.Abort();}catch{}})){
                    try{
                        using(var outStream=await request.GetRequestStreamAsync().ConfigureAwait(false)){
                            await outStream.WriteAsync(bodyBytes,0,bodyBytes.Length,timeout.Token).ConfigureAwait(false);
                        }
                        using(var response=(HttpWebResponse)await request.GetResponseAsync().ConfigureAwait(false)){
                            int status=(int)response.StatusCode;
                            if(status!=200)return new Stage0Response{StatusCode=status,Body=""};
                            if(response.ContentLength>maxBytes)throw new InvalidDataException("Stage 0 response exceeds limit.");
                            using(var stream=response.GetResponseStream())
                            using(var buffer=new MemoryStream()){
                                if(stream==null)return new Stage0Response{StatusCode=status,Body=""};
                                byte[] chunk=new byte[8192];
                                int read;
                                while((read=await stream.ReadAsync(chunk,0,chunk.Length,timeout.Token).ConfigureAwait(false))>0){
                                    if(buffer.Length+read>maxBytes)throw new InvalidDataException("Stage 0 response exceeds limit.");
                                    buffer.Write(chunk,0,read);
                                }
                                return new Stage0Response{StatusCode=status,Body=Encoding.UTF8.GetString(buffer.ToArray())};
                            }
                        }
                    }catch(WebException ex){
                        ct.ThrowIfCancellationRequested();
                        if(timeout.IsCancellationRequested)throw new TimeoutException("Stage 0 request timed out.");
                        var webResp=ex.Response as HttpWebResponse;
                        if(webResp!=null){
                            int status=(int)webResp.StatusCode;
                            webResp.Dispose();
                            return new Stage0Response{StatusCode=status,Body=""};
                        }
                        throw;
                    }catch(OperationCanceledException){
                        ct.ThrowIfCancellationRequested();
                        throw new TimeoutException("Stage 0 request timed out.");
                    }catch(ObjectDisposedException){
                        ct.ThrowIfCancellationRequested();
                        if(timeout.IsCancellationRequested)throw new TimeoutException("Stage 0 request timed out.");
                        throw new IOException("Stage 0 connection closed.");
                    }catch(IOException){
                        ct.ThrowIfCancellationRequested();
                        if(timeout.IsCancellationRequested)throw new TimeoutException("Stage 0 request timed out.");
                        throw;
                    }
                }
            }
        }

        internal static Stage0Result MapPlayerResponse(string expectedVideoId,string json){
            string unusedVisitor;
            return MapPlayerResponse(expectedVideoId,json,Encoding.UTF8.GetByteCount(json??""),out unusedVisitor);
        }

        internal static Stage0Result MapPlayerResponse(string expectedVideoId,string json,int byteCount){
            string unusedVisitor;
            return MapPlayerResponse(expectedVideoId,json,byteCount,out unusedVisitor);
        }

        internal static Stage0Result MapPlayerResponse(string expectedVideoId,string json,int byteCount,out string visitorData){
            visitorData="";
            if(String.IsNullOrEmpty(json) || byteCount>MaxResponseBytes)return Stage0Result.Fail(Stage0Failure.InvalidResponse);
            Dictionary<string,object> root;
            try{root=Json.Object(json);}
            catch(ArgumentException){return Stage0Result.Fail(Stage0Failure.InvalidResponse);}
            if(root==null)return Stage0Result.Fail(Stage0Failure.InvalidResponse);

            string rawVisitor=InnerTubeJson.StringAt(root,"responseContext","visitorData");
            if(IsValidVisitorData(rawVisitor))visitorData=rawVisitor;

            var playability=InnerTubeJson.Map(InnerTubeJson.At(root,"playabilityStatus"));
            if(playability.Count==0)return Stage0Result.Fail(Stage0Failure.InvalidResponse);
            string status=Json.Str(playability,"status").Trim().ToUpperInvariant();
            if(status!="OK"){
                string reason=Json.Str(playability,"reason");
                string messages=String.Join(" ",ReadStringArray(playability,"messages"));
                string combined=(reason+" "+messages).Trim();
                if(Backend.IsAccountOnlyGate(combined)){
                    string safeReason=SanitizeAuthReason(reason.Length>0?reason:combined);
                    return Stage0Result.Fail(Stage0Failure.AccountOnly,safeReason);
                }
                if(status=="LOGIN_REQUIRED")return Stage0Result.Fail(Stage0Failure.LoginRequired);
                return Stage0Result.Fail(Stage0Failure.Unplayable);
            }

            var details=InnerTubeJson.Map(InnerTubeJson.At(root,"videoDetails"));
            if(details.Count==0)return Stage0Result.Fail(Stage0Failure.InvalidResponse);
            string videoId=Json.Str(details,"videoId");
            if(String.IsNullOrEmpty(expectedVideoId) || !String.Equals(videoId,expectedVideoId,StringComparison.Ordinal))
                return Stage0Result.Fail(Stage0Failure.InvalidResponse);

            var liveBroadcast=InnerTubeJson.Map(InnerTubeJson.At(root,"microformat","playerMicroformatRenderer","liveBroadcastDetails"));
            if(IsTrue(details,"isLive") || IsTrue(details,"isLiveContent") || IsTrue(details,"isUpcoming") ||
                IsTrue(details,"isPostLiveDvr") || IsTrue(liveBroadcast,"isLiveNow"))
                return Stage0Result.Fail(Stage0Failure.Live);

            var streaming=InnerTubeJson.Map(InnerTubeJson.At(root,"streamingData"));
            if(streaming.Count==0)return Stage0Result.Fail(Stage0Failure.NoDirectFormats);

            bool sawCipher=false;
            var audioFormats=new List<Dictionary<string,object>>();
            var videoFormats=new List<Dictionary<string,object>>();

            foreach(var item in Json.Items(streaming,"adaptiveFormats")){
                bool cipher;
                var mapped=MapFormat(item,true,out cipher);
                if(cipher)sawCipher=true;
                if(mapped==null)continue;
                if(FormatPicker.Video(mapped))videoFormats.Add(mapped);
                else if(FormatPicker.Audio(mapped))audioFormats.Add(mapped);
            }
            foreach(var item in Json.Items(streaming,"formats")){
                bool cipher;
                var mapped=MapFormat(item,false,out cipher);
                if(cipher)sawCipher=true;
                if(mapped==null)continue;
                if(FormatPicker.Video(mapped))videoFormats.Add(mapped);
                else if(FormatPicker.Audio(mapped))audioFormats.Add(mapped);
            }

            if(videoFormats.Count==0 && audioFormats.Count==0)
                return Stage0Result.Fail(sawCipher?Stage0Failure.CipherOnly:Stage0Failure.NoDirectFormats);

            // FormatPicker.Select reverses the formats list before calling PreferredAudio,
            // so sort audio ascending by bitrate (and language preference) to put the highest-bitrate default track last (picked first).
            // DRC copies differ by a few bit/s, so they go first whatever their bitrate.
            var orderedAudio=audioFormats
                .OrderBy(f=>Rules.IsDrc(f)?0:1)
                .ThenBy(f=>Rules.Number(f,"tbr"))
                .ThenBy(f=>(int)Rules.Number(f,"language_preference"))
                .ThenBy(f=>ParseItagOrder(Json.Str(f,"format_id")))
                .ToList();

            var formats=new List<object>(orderedAudio.Count+videoFormats.Count);
            foreach(var f in orderedAudio)formats.Add(f);
            foreach(var f in videoFormats)formats.Add(f);

            string author=Json.Str(details,"author");
            var result=new Dictionary<string,object>{
                {"id",videoId},
                {"title",Json.Str(details,"title")},
                {"channel",author},
                {"uploader",author},
                {"channel_id",Json.Str(details,"channelId")},
                {"webpage_url",Origin+"/watch?v="+videoId},
                {"availability","public"},
                {"is_live",false},
                {"live_status","not_live"},
                {"http_headers",new Dictionary<string,object>{{"User-Agent",UserAgent}}},
                {"formats",formats.ToArray()}
            };

            long lengthSeconds;
            string rawLength=Json.Str(details,"lengthSeconds");
            if(Int64.TryParse(rawLength,NumberStyles.Integer,CultureInfo.InvariantCulture,out lengthSeconds) && lengthSeconds>=0){
                result["duration"]=lengthSeconds;
                var parsedChapters=Chapters.FromDescription(Json.Str(details,"shortDescription"),lengthSeconds);
                if(parsedChapters.Count>0)result["chapters"]=Chapters.ToJsonList(parsedChapters);
            }

            string hlsManifest=Json.Str(streaming,"hlsManifestUrl");
            Uri hlsUri;
            if(hlsManifest.Length>0 && Uri.TryCreate(hlsManifest,UriKind.Absolute,out hlsUri) &&
                hlsUri.Scheme.Equals("https",StringComparison.OrdinalIgnoreCase) && String.IsNullOrEmpty(hlsUri.UserInfo))
                result["hls_manifest_url"]=hlsManifest;

            Dictionary<string,object> manualSubs,autoSubs;
            ExtractCaptionTracks(root,out manualSubs,out autoSubs);
            if(manualSubs.Count>0)result["subtitles"]=manualSubs;
            if(autoSubs.Count>0)result["automatic_captions"]=autoSubs;

            return Stage0Result.Success(result,byteCount);
        }

        static Dictionary<string,object> MapFormat(Dictionary<string,object> raw,bool adaptive,out bool sawCipher){
            sawCipher=false;
            if(raw==null)return null;
            if(Json.Str(raw,"signatureCipher").Length>0 || Json.Str(raw,"cipher").Length>0){
                sawCipher=true;
                return null;
            }
            string url=Json.Str(raw,"url");
            Uri uri;
            if(url.Length==0 || !Uri.TryCreate(url,UriKind.Absolute,out uri) ||
                (uri.Scheme!="https" && uri.Scheme!="http") || !String.IsNullOrEmpty(uri.UserInfo))
                return null;

            string formatId=Json.Str(raw,"itag");
            if(formatId.Length==0 || !FormatIdPattern.IsMatch(formatId))return null;

            string mimeType=Json.Str(raw,"mimeType");
            string mimePrefix,ext,vcodec,acodec;
            if(!ParseMime(mimeType,adaptive,out mimePrefix,out ext,out vcodec,out acodec))return null;

            bool isVideo=vcodec.Length>0 && vcodec!="none";
            double height=Rules.Number(raw,"height");
            if(isVideo && height<=0)return null;

            bool hasDrm=HasNonEmptyArray(raw,"drmFamilies");
            var mapped=new Dictionary<string,object>{
                {"format_id",formatId},
                {"url",url},
                {"protocol",uri.Scheme.ToLowerInvariant()},
                {"ext",ext},
                {"vcodec",vcodec},
                {"acodec",acodec},
                {"has_drm",hasDrm}
            };

            double width=Rules.Number(raw,"width");
            if(width>0)mapped["width"]=width;
            if(height>0)mapped["height"]=height;

            double fps=Rules.Number(raw,"fps");
            if(fps>0)mapped["fps"]=fps;

            string note=Json.Str(raw,"qualityLabel",Json.Str(raw,"audioQuality"));
            if(IsTrue(raw,"isDrc"))note+=note.Length>0?", DRC":"DRC";
            if(note.Length>0)mapped["format_note"]=note;

            double bitrate=Rules.Number(raw,"bitrate");
            if(bitrate>0){
                double kbps=bitrate/1000.0;
                mapped["tbr"]=kbps;
                if(!isVideo)mapped["abr"]=kbps;
            }

            long filesize;
            if(Int64.TryParse(Json.Str(raw,"contentLength"),NumberStyles.Integer,CultureInfo.InvariantCulture,out filesize) && filesize>0)
                mapped["filesize"]=filesize;

            if(!isVideo){
                var audioTrack=InnerTubeJson.Map(InnerTubeJson.At(raw,"audioTrack"));
                if(audioTrack.Count>0){
                    string trackId=Json.Str(audioTrack,"id");
                    if(trackId.Length>0){
                        mapped["audio_track_id"]=trackId;
                        int dot=trackId.IndexOf('.');
                        string rawLang=dot>0?trackId.Substring(0,dot):trackId;
                        string normLang=TrackSelection.NormalizeLanguageTag(rawLang);
                        if(normLang.Length>0)mapped["language"]=normLang;
                    }
                    string displayName=Json.Str(audioTrack,"displayName");
                    if(displayName.Length>0)mapped["audio_track_name"]=TrackSelection.SanitizeLabel(displayName,Json.Str(mapped,"language"));
                    // Same scale as yt-dlp, so both extractors choose the same track.
                    mapped["language_preference"]=displayName.IndexOf("descriptive",StringComparison.OrdinalIgnoreCase)>=0?-10:
                        displayName.IndexOf("original",StringComparison.OrdinalIgnoreCase)>=0?10:IsTrue(audioTrack,"audioIsDefault")?5:-1;
                }
            }

            return mapped;
        }

        static bool ParseMime(string mimeType,bool adaptive,out string mimePrefix,out string ext,out string vcodec,out string acodec){
            mimePrefix="";ext="";vcodec="none";acodec="none";
            if(String.IsNullOrWhiteSpace(mimeType))return false;
            int semi=mimeType.IndexOf(';');
            mimePrefix=(semi>=0?mimeType.Substring(0,semi):mimeType).Trim().ToLowerInvariant();
            int slash=mimePrefix.IndexOf('/');
            if(slash<=0 || slash>=mimePrefix.Length-1)return false;
            string kind=mimePrefix.Substring(0,slash);
            string subtype=mimePrefix.Substring(slash+1);
            if(kind!="video" && kind!="audio")return false;

            var match=CodecsPattern.Match(mimeType);
            if(!match.Success)return false;
            var codecs=match.Groups[1].Value.Split(',').Select(c=>c.Trim()).Where(c=>c.Length>0).ToArray();
            if(codecs.Length==0)return false;

            if(kind=="audio"){
                ext=subtype=="mp4"?"m4a":subtype=="webm"?"webm":subtype;
                vcodec="none";
                acodec=codecs[0];
                return true;
            }

            ext=subtype=="mp4"?"mp4":subtype=="webm"?"webm":subtype=="3gpp"?"3gp":subtype;
            vcodec=codecs[0];
            if(!adaptive && codecs.Length>=2)acodec=codecs[1];
            else acodec="none";
            return true;
        }

        static bool IsTrue(Dictionary<string,object> d,string key){
            return Json.Str(d,key).Equals("true",StringComparison.OrdinalIgnoreCase);
        }

        static bool HasNonEmptyArray(Dictionary<string,object> d,string key){
            object value;
            var array=d!=null && d.TryGetValue(key,out value)?value as object[]:null;
            return array!=null && array.Length>0;
        }

        static IEnumerable<string> ReadStringArray(Dictionary<string,object> d,string key){
            object value;
            var array=d!=null && d.TryGetValue(key,out value)?value as object[]:null;
            if(array==null)yield break;
            foreach(object item in array){
                if(item is string)yield return (string)item;
            }
        }

        static long ParseItagOrder(string formatId){
            long value;
            return Int64.TryParse(formatId,NumberStyles.Integer,CultureInfo.InvariantCulture,out value)?value:0;
        }

        static void ExtractCaptionTracks(Dictionary<string,object> root,out Dictionary<string,object> manualSubs,out Dictionary<string,object> autoSubs){
            manualSubs=new Dictionary<string,object>(StringComparer.Ordinal);
            autoSubs=new Dictionary<string,object>(StringComparer.Ordinal);
            var captionTracks=InnerTubeJson.At(root,"captions","playerCaptionsTracklistRenderer","captionTracks") as object[];
            if(captionTracks==null)return;
            int total=0;
            foreach(object item in captionTracks){
                if(total>=TrackSelection.MaxSubtitleTracks)break;
                var track=item as Dictionary<string,object>;
                if(track==null)continue;
                string lang=TrackSelection.NormalizeLanguageTag(Json.Str(track,"languageCode"));
                if(lang.Length==0)continue;
                string safeUrl=TrackSelection.ValidateSubtitleUrl(Json.Str(track,"baseUrl"),true,true);
                if(safeUrl.Length==0)continue;
                string name=ReadCaptionText(track,"name");
                string label=TrackSelection.SanitizeLabel(name,lang);
                bool isAuto=Json.Str(track,"kind").Equals("asr",StringComparison.OrdinalIgnoreCase);
                var target=isAuto?autoSubs:manualSubs;
                if(target.ContainsKey(lang))continue;
                target[lang]=new object[]{
                    new Dictionary<string,object>{
                        {"ext","vtt"},
                        {"url",safeUrl},
                        {"name",label}
                    }
                };
                total++;
            }
        }

        static string ReadCaptionText(Dictionary<string,object> map,string key){
            var obj=InnerTubeJson.Map(InnerTubeJson.At(map,key));
            if(obj.Count==0)return "";
            string simple=Json.Str(obj,"simpleText");
            if(simple.Length>0)return simple;
            var runs=obj.ContainsKey("runs")?obj["runs"] as object[]:null;
            if(runs==null)return "";
            var sb=new StringBuilder();
            foreach(object run in runs){
                var part=run as Dictionary<string,object>;
                if(part!=null)sb.Append(Json.Str(part,"text"));
            }
            return sb.ToString();
        }

        static string SanitizeAuthReason(string raw){
            string clean=Rules.Redact((raw??"").Trim());
            clean=Regex.Replace(clean,@"\s+"," ");
            if(clean.Length>300)clean=clean.Substring(0,300).TrimEnd()+"...";
            return clean;
        }
    }
}
