using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
namespace LowTube {
    public sealed class FormatSelectionException : InvalidOperationException {
        public readonly bool CanRefresh;
        public FormatSelectionException(string message,bool canRefresh):base(L.T(message)){CanRefresh=canRefresh;}
    }
    internal sealed class ExtractedFormats {
        public readonly Dictionary<string,object> Root;
        public readonly int Bytes;
        public readonly bool ChallengeFailed;
        public readonly bool AuthRequired;
        public readonly bool AccountOnlyGate;
        public readonly string AuthReason;
        public string UnavailableReason="";
        public ExtractedFormats(Dictionary<string,object> root,int bytes,bool challengeFailed)
            :this(root,bytes,challengeFailed,false,false,""){}
        public ExtractedFormats(Dictionary<string,object> root,int bytes,bool challengeFailed,bool authRequired,bool accountOnlyGate)
            :this(root,bytes,challengeFailed,authRequired,accountOnlyGate,""){}
        public ExtractedFormats(Dictionary<string,object> root,int bytes,bool challengeFailed,bool authRequired,bool accountOnlyGate,string authReason){
            Root=root;Bytes=bytes;ChallengeFailed=challengeFailed;AuthRequired=authRequired;AccountOnlyGate=accountOnlyGate;AuthReason=authReason??"";
        }
    }
    // Choose the closest frame to the playback limits; yt-dlp order breaks ties.
    public static class FormatPicker {
        static double Number(Dictionary<string,object> f,string key,double missing){double n;return Double.TryParse(Json.Str(f,key),System.Globalization.NumberStyles.Any,System.Globalization.CultureInfo.InvariantCulture,out n) && !Double.IsNaN(n) && !Double.IsInfinity(n)?n:missing;}
        static readonly Dictionary<int,int> PlaybackLongSide=new Dictionary<int,int>{
            {144,256},{240,427},{360,640},{480,854},{720,1280},{1080,1920},{1440,2560},{2160,3840}
        };
        // 1 meets an edge, smaller values fit below it, larger values exceed the frame limits.
        internal static double FrameCoverage(Dictionary<string,object> format,int shortLimit){
            double height=Number(format,"height",0);
            if(height<=0)return Double.PositiveInfinity;
            double width=Number(format,"width",0);
            if(width<=0)return height/shortLimit;
            int longLimit;
            if(!PlaybackLongSide.TryGetValue(shortLimit,out longLimit))longLimit=(int)Math.Ceiling(shortLimit*16.0/9);
            double longSide=Math.Max(width,height),shortSide=Math.Min(width,height);
            return Math.Max(longSide/longLimit,shortSide/shortLimit);
        }
        internal static bool MeetsTargetHeight(Dictionary<string,object> format,int targetHeight){
            if(format==null || targetHeight<=0)return false;
            double coverage=FrameCoverage(format,targetHeight);
            if(Double.IsInfinity(coverage) || coverage>1)return false;
            return coverage>=1 || Rules.DownloadTier(format)>=targetHeight;
        }
        internal static bool GuestFastSatisfiesTarget(Dictionary<string,object> root,Dictionary<string,object> selectedVideo,Settings settings){
            if(selectedVideo==null || settings==null)return false;
            if(MeetsTargetHeight(selectedVideo,settings.Height))return true;
            if(!settings.Fps30)return false;
            // On 50/60 FPS uploads YouTube provides >=1080p at high FPS only and <=720p at 30 FPS.
            // If no-JS already returned a usable direct high-FPS stream at the target height, Node.js cannot invent a 1080p30 stream.
            return Json.Items(root,"formats").Any(f=>Usable(f) && IsDirect(f) && Video(f) &&
                (!settings.H264 || Json.Str(f,"vcodec").StartsWith("avc1",StringComparison.Ordinal)) &&
                Number(f,"fps",0)>30 && MeetsTargetHeight(f,settings.Height));
        }
        static bool Usable(Dictionary<string,object> f){
            Uri u;return !String.Equals(Json.Str(f,"has_drm"),"True",StringComparison.OrdinalIgnoreCase) && Uri.TryCreate(Json.Str(f,"url"),UriKind.Absolute,out u) && (u.Scheme=="https" || u.Scheme=="http") && String.IsNullOrEmpty(u.UserInfo);
        }
        internal static bool Audio(Dictionary<string,object> f){
            string codec=Json.Str(f,"acodec");
            if(codec.Length>0)return codec!="none";
            // YouTube HLS audio-only renditions (e.g. itag 233/234) omit CODECS in the master playlist,
            // leaving acodec unset while vcodec is "none" on an m3u8/m3u8_native stream.
            return IsHls(f) && Json.Str(f,"vcodec")=="none";
        }
        internal static bool Video(Dictionary<string,object> f){string codec=Json.Str(f,"vcodec");return codec.Length>0 && codec!="none" && codec!="images";}
        internal static bool IsHls(Dictionary<string,object> format){
            string protocol=Json.Str(format,"protocol");
            return protocol=="m3u8" || protocol=="m3u8_native";
        }
        internal static bool IsDirect(Dictionary<string,object> format){
            string protocol=Json.Str(format,"protocol");
            return protocol=="http" || protocol=="https";
        }
        static Dictionary<string,object> PreferredAudio(IEnumerable<Dictionary<string,object>> formats,string audioLanguage){
            var separate=formats.Where(f=>!Video(f) && Audio(f)).ToList();
            var candidates=TrackSelection.MatchAudioCandidates(separate,audioLanguage);
            return candidates.FirstOrDefault(f=>Json.Str(f,"ext")=="m4a")??candidates.FirstOrDefault();
        }
        internal static bool UsesHls(Dictionary<string,object> info){
            return Json.Items(info,"requested_formats").Any(IsHls);
        }
        internal static bool IsLive(Dictionary<string,object> info){
            return Json.Str(info,"is_live").Equals("true",StringComparison.OrdinalIgnoreCase) || Json.Str(info,"live_status")=="is_live" || Json.Str(info,"live_status")=="is_upcoming";
        }
        internal static List<Dictionary<string,object>> StreamFormats(Dictionary<string,object> root){
            var formats=Json.Items(root,"formats").Where(f=>Usable(f) && (Video(f) || Audio(f))).ToList();
            if(formats.Count==0 && Usable(root) && (Video(root) || Audio(root)))formats.Add(root);
            return formats;
        }
        public static bool HasMedia(Dictionary<string,object> root,bool audio){
            var formats=StreamFormats(root);
            bool hasAudio=formats.Any(Audio);
            return audio?hasAudio:formats.Any(Video) && hasAudio;
        }
        public static Dictionary<string,object> Select(Dictionary<string,object> root,Settings settings,bool audio){
            return Select(root,settings,audio,false,null);
        }
        internal static Dictionary<string,object> Select(Dictionary<string,object> root,Settings settings,bool audio,bool preferHls,bool? onlyHls,bool preferCompleteHls=false){
            var all=Json.Items(root,"formats").Where(Usable).Reverse().ToList();
            if(all.Count==0 && Usable(root))all.Add(root);
            string audioLang=settings!=null?settings.AudioLanguage:TrackSelection.Auto;
            var directAudio=PreferredAudio(all.Where(IsDirect),audioLang);
            var hlsAudio=PreferredAudio(all.Where(IsHls),audioLang);
            var audioOutsideGroups=PreferredAudio(all,audioLang);
            if(onlyHls.HasValue)all.RemoveAll(f=>onlyHls.Value?!IsHls(f):!IsDirect(f));
            var sound=onlyHls.HasValue?(onlyHls.Value?hlsAudio:directAudio):audioOutsideGroups;
            var result=new Dictionary<string,object>(root);result.Remove("requested_downloads");
            object rawChapters;
            if(root.TryGetValue("chapters",out rawChapters)){
                var sanitizedChapters=Chapters.FromYtDlp(rawChapters,Chapters.ReadDuration(root));
                if(sanitizedChapters.Count>0)result["chapters"]=Chapters.ToJsonList(sanitizedChapters);
                else result.Remove("chapters");
            }
            if(audio){if(sound==null)sound=all.Where(Audio).OrderBy(f=>Number(f,"tbr",Double.MaxValue)).ThenBy(f=>Number(f,"height",Double.MaxValue)).FirstOrDefault();if(sound==null)throw new FormatSelectionException("A separate audio stream is unavailable.",true);result["requested_formats"]=new object[]{sound};return result;}
            Rules.Filter(settings.Height,settings.Fps30); // validates cap
            var videos=all.Where(f=>Video(f) && Number(f,"height",0)>0).ToList();
            if(videos.Count==0)throw new FormatSelectionException("yt-dlp returned no usable video stream. The format list may contain IDs without playable stream URLs. Refresh and check the extractor version or network.",true);
            var underHeight=videos.Where(f=>FrameCoverage(f,settings.Height)<=1).ToList();
            if(underHeight.Count==0)throw new FormatSelectionException("Video formats were returned, but none are at or below the selected height limit.",false);
            var underFps=underHeight.Where(f=>!settings.Fps30 || Number(f,"fps",0)<=30).ToList();
            if(underFps.Count==0)throw new FormatSelectionException("Video formats were returned below the height limit, but all exceed the 30 FPS limit.",false);
            var underCodec=underFps.Where(f=>!settings.H264 || Json.Str(f,"vcodec").StartsWith("avc1",StringComparison.Ordinal)).ToList();
            if(underCodec.Count==0)throw new FormatSelectionException("Video formats were returned below the height and FPS limits, but none use H.264.",false);
            var candidates=underCodec.Where(f=>Audio(f) || (preferCompleteHls && IsHls(f)?hlsAudio:preferCompleteHls && IsDirect(f)?directAudio:sound)!=null)
                .OrderByDescending(f=>FrameCoverage(f,settings.Height)).ThenBy(f=>preferCompleteHls && IsHls(f)?0:1).ThenBy(f=>preferHls && IsHls(f) && Audio(f)?0:1).ThenBy(f=>Audio(f)?1:0).ToList();
            var video=candidates.FirstOrDefault();
            object[] streams;
            if(video==null)throw new FormatSelectionException("Video formats match the selected height, FPS and codec limits, but yt-dlp returned no audio stream.",true);
            if(!Audio(video)){
                var matching=IsHls(video)?hlsAudio:IsDirect(video)?directAudio:null;
                streams=new object[]{video,matching??sound};
            }else streams=new object[]{video};
            result["requested_formats"]=streams;result["format_id"]=String.Join("+",streams.Cast<Dictionary<string,object>>().Select(f=>Json.Str(f,"format_id")));
            foreach(string key in new[]{"width","height","fps","vcodec","acodec","url","ext"}){object value;if(video.TryGetValue(key,out value))result[key]=value;}
            return result;
        }
    }
    public sealed class FormatCache {
        sealed class Entry {public string Key,VerifiedPlayback;public DateTime ExpiresAt;public ExtractedFormats Formats;}
        static readonly DateTime UnixEpoch=new DateTime(1970,1,1,0,0,0,DateTimeKind.Utc);
        static bool EarlierDeadline(string value,ref DateTime deadline){
            long seconds;
            if(!Int64.TryParse(value,NumberStyles.None,CultureInfo.InvariantCulture,out seconds) ||
                seconds<=60 || seconds>253402300799L)return false;
            var safe=UnixEpoch.AddSeconds(seconds-60);
            if(safe<deadline)deadline=safe;
            return true;
        }
        internal static DateTime SafeExpiry(Dictionary<string,object> root,DateTime now){
            var formats=FormatPicker.StreamFormats(root);
            DateTime fallback=now.AddMinutes(3);
            if(formats.Count==0)return fallback;
            DateTime deadline=now.AddMinutes(30);
            foreach(var format in formats){
                Uri uri;
                bool known=false;
                if(Uri.TryCreate(Json.Str(format,"url"),UriKind.Absolute,out uri) &&
                    uri.Host.EndsWith(".googlevideo.com",StringComparison.OrdinalIgnoreCase)){
                    foreach(string part in uri.Query.TrimStart('?').Split('&'))
                        if(part.StartsWith("expire=",StringComparison.Ordinal))
                            known|=EarlierDeadline(part.Substring(7),ref deadline);
                    var parts=uri.AbsolutePath.Split('/');
                    for(int i=0;i<parts.Length-1;i++)if(parts[i]=="expire")
                        known|=EarlierDeadline(parts[i+1],ref deadline);
                }
                if(!known && fallback<deadline)deadline=fallback;
            }
            return deadline;
        }
        sealed class Pending {
            public readonly CancellationTokenSource Cancellation=new CancellationTokenSource();
            public Task<ExtractedFormats> Task;
            public int Waiters;
            public bool Finished;
        }
        readonly List<Entry> items=new List<Entry>();
        readonly Dictionary<string,Pending> pending=new Dictionary<string,Pending>();
        readonly object gate=new object();

        public void Clear(){lock(gate){items.Clear();pending.Clear();}}
        public void Remove(string key){lock(gate){items.RemoveAll(x=>x.Key==key);pending.Remove(key);}}
        internal void RemoveWhere(Predicate<string> match){lock(gate)items.RemoveAll(x=>match(x.Key));}
        public Dictionary<string,object> Get(string key){lock(gate){var hit=FindEntry(key);return hit==null?null:hit.Formats.Root;}}
        public void Put(string key,Dictionary<string,object> root,int bytes){lock(gate)Store(key,new ExtractedFormats(root,bytes,false));}
        internal Dictionary<string,object> GetVerifiedPlayback(string key,string selection){
            lock(gate){var hit=FindEntry(key);return hit!=null && hit.VerifiedPlayback==selection?hit.Formats.Root:null;}
        }
        internal void VerifyPlayback(string key,Dictionary<string,object> root,string selection){
            lock(gate){
                Expire(DateTime.UtcNow);
                var hit=items.FirstOrDefault(x=>x.Key==key && Object.ReferenceEquals(x.Formats.Root,root));
                if(hit!=null)hit.VerifiedPlayback=selection;
            }
        }

        void Expire(DateTime now){items.RemoveAll(x=>now>=x.ExpiresAt);}
        Entry FindEntry(string key){
            Expire(DateTime.UtcNow);
            var hit=items.FirstOrDefault(x=>x.Key==key);
            if(hit==null)return null;
            items.Remove(hit);
            items.Add(hit);
            return hit;
        }
        void Store(string key,ExtractedFormats formats){
            if(formats.Bytes>4*1024*1024 || FormatPicker.IsLive(formats.Root))return;
            var now=DateTime.UtcNow;
            var deadline=SafeExpiry(formats.Root,now);
            if(deadline<=now)return;
            Expire(now);
            items.RemoveAll(x=>x.Key==key);
            while(items.Count>=4 || (items.Count>0 && items.Sum(x=>x.Formats.Bytes)+formats.Bytes>8*1024*1024))items.RemoveAt(0);
            items.Add(new Entry{Key=key,Formats=formats,ExpiresAt=deadline});
        }
        bool IsCurrent(string key,Pending work){
            Pending current;
            return pending.TryGetValue(key,out current) && Object.ReferenceEquals(current,work);
        }
        async Task<ExtractedFormats> Extract(string key,Pending work,Func<CancellationToken,Task<ExtractedFormats>> load){
            try{
                var result=await load(work.Cancellation.Token).ConfigureAwait(false);
                lock(gate){
                    if(IsCurrent(key,work) && !result.ChallengeFailed && FormatPicker.HasMedia(result.Root,true))Store(key,result);
                }
                return result;
            }finally{
                lock(gate){
                    if(IsCurrent(key,work))pending.Remove(key);
                    work.Finished=true;
                    work.Cancellation.Dispose();
                }
            }
        }
        internal async Task<ExtractedFormats> GetOrExtract(string key,bool fresh,CancellationToken ct,Func<CancellationToken,Task<ExtractedFormats>> load,Action<string> source){
            ct.ThrowIfCancellationRequested();
            ExtractedFormats cached=null;
            Pending work=null;
            string origin;
            lock(gate){
                if(fresh)items.RemoveAll(x=>x.Key==key);
                else{var hit=FindEntry(key);if(hit!=null)cached=hit.Formats;}
                if(cached!=null)origin="cache";
                else if(pending.TryGetValue(key,out work))origin="pending";
                else{
                    origin="new";
                    work=new Pending();
                    pending.Add(key,work);
                    var started=work;
                    work.Task=Task.Run(()=>Extract(key,started,load));
                    ObserveFault(work.Task);
                }
                if(work!=null)work.Waiters++;
            }
            if(cached!=null){source(origin);return cached;}
            try{
                source(origin);
                var cancelled=new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
                using(ct.Register(()=>cancelled.TrySetResult(true))){
                    if(await Task.WhenAny(work.Task,cancelled.Task).ConfigureAwait(false)!=work.Task)ct.ThrowIfCancellationRequested();
                }
                ct.ThrowIfCancellationRequested();
                return await work.Task.ConfigureAwait(false);
            }finally{
                lock(gate){
                    if(--work.Waiters==0 && !work.Finished){
                        if(IsCurrent(key,work))pending.Remove(key);
                        work.Cancellation.Cancel();
                    }
                }
            }
        }
        // A detached worker can finish or fault after its last waiter left.
        static void ObserveFault(Task task){
            task.ContinueWith(t=>{var ignored=t.Exception;},TaskContinuationOptions.OnlyOnFaulted | TaskContinuationOptions.ExecuteSynchronously);
        }
    }
}
