using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
namespace LowTube {
    public sealed class FeedPreset {
        public int Batch,DelayMs,Minutes;
        public static readonly string[] Names={"Slow connection","Balanced connection","Fast connection"};
        public static FeedPreset Get(int index){return index==0?new FeedPreset{Batch=2,DelayMs=120000,Minutes=30}:index==2?new FeedPreset{Batch=6,DelayMs=30000,Minutes=5}:new FeedPreset{Batch=4,DelayMs=60000,Minutes=15};}
    }
    // A finite background allowance; pending work waits for the next window.
    public static class FeedQueuePolicy {
        public static bool IsManual(int priority){return priority<0;}
        public static bool MayQueue(bool running,bool attempted,bool manual){return !running && (!attempted || manual);}
        public static int FollowUpPriority(int priority){return IsManual(priority)?2:priority;}
        public static bool SameBudget(int left,int right){return IsManual(left)==IsManual(right);}
        public static bool PauseForBuffer(bool running,bool buffering,DateTime sampleTime,DateTime now){return running && buffering && sampleTime!=DateTime.MinValue && now>=sampleTime && now-sampleTime<TimeSpan.FromSeconds(12);}
    }
    public sealed class FeedWorkBudget {
        DateTime window=DateTime.MinValue;int starts,dates;double seconds;
        public bool CanStart(DateTime now,int minutes,bool date){
            if(window==DateTime.MinValue || now-window>=TimeSpan.FromMinutes(minutes)){window=now;starts=dates=0;seconds=0;}
            return starts<4 && seconds<60 && (!date || dates<1);
        }
        // Lists always have a lower priority number, so without this turn no date is ever looked up.
        public bool DateDue(){return dates==0 && (starts>=3 || seconds>=30);}
        public void Start(bool date){starts++;if(date)dates++;}
        public void Complete(double elapsed){seconds+=Math.Max(0,elapsed);}
    }
    public sealed class ChannelCacheEntry {
        public string Scope="",Channel="",Kind="";
        public int Depth,Format; // Format 0: written before channel tabs were verified
        public long Checked,Used;
        public bool End;
        public List<Video> Rows=new List<Video>();
    }
    // All disk access is serialized by gate and performed away from the UI thread.
    public sealed class FeedCache {
        readonly object gate=new object();readonly string path;
        List<ChannelCacheEntry> entries=new List<ChannelCacheEntry>();
        public FeedCache(string file){path=file;}
        public void Load(){lock(gate){entries=(Json.Load(path,new List<ChannelCacheEntry>())??new List<ChannelCacheEntry>()).Where(x=>x!=null && x.Rows!=null && LocalFeeds.ValidChannelId(x.Channel)).Take(2000).ToList();var seen=entries.ToDictionary(e=>e,Seen);var old=new HashSet<ChannelCacheEntry>(entries.Where(e=>e.Format<1));foreach(var e in entries)Repair(e);foreach(var e in entries.OrderBy(x=>x.Kind=="video"?0:1)){FeedDates.Estimate(e.Rows,seen[e],0,null,VideoRows(e));if(old.Contains(e))FeedDates.Limit(e.Rows);e.Rows=Merge(new Video[0],e.Rows).Take(5000).ToList();}}}
        List<Video> VideoRows(ChannelCacheEntry e){var videos=e.Kind=="video"?null:Find(e.Scope,e.Channel,"video");return videos==null?null:videos.Rows;}
        // Saved relative dates count from the last check. Repair clears it, and a list that was only
        // loaded from a later page never had one.
        static DateTime Seen(ChannelCacheEntry e){long now=DateTime.UtcNow.Ticks,ticks=e.Checked>0?e.Checked:e.Used;return new DateTime(ticks>0?Math.Min(ticks,now):now,DateTimeKind.Utc);}
        // Older versions filed a channel's Home videos under a tab the channel did not
        // have. A refresh merges with saved rows, so they have to be removed here.
        static void Repair(ChannelCacheEntry e){
            bool old=e.Format<1;e.Format=1;
            int removed=e.Rows.RemoveAll(v=>ContentFeeds.IsPlaylist(v.Url)!=(e.Kind=="playlist") || (old && (e.Kind=="live"?String.IsNullOrEmpty(v.LiveStatus):e.Kind!="playlist" && (v.Url.IndexOf("/shorts/",StringComparison.OrdinalIgnoreCase)>=0)!=(e.Kind=="shorts"))));
            if(removed>0){e.Depth=0;e.Checked=0;e.End=false;}
        }
        ChannelCacheEntry Find(string scope,string channel,string kind){return entries.FirstOrDefault(x=>x.Scope==scope && x.Channel==channel && x.Kind==kind);}
        public int Depth(string scope,string channel,string kind){lock(gate){var e=Find(scope,channel,kind);return e==null?0:e.Depth;}}
        public bool Fresh(string scope,string channel,string kind,int minutes){lock(gate){var e=Find(scope,channel,kind);return e!=null && DateTime.UtcNow.Ticks-e.Checked<TimeSpan.FromMinutes(minutes).Ticks;}}
        public bool End(string scope,string channel,string kind){lock(gate){var e=Find(scope,channel,kind);return e!=null && e.End;}}
        public List<Video> Read(string scope,IEnumerable<string> channels,string kind){lock(gate){var ids=new HashSet<string>(channels);return Merge(new Video[0],entries.Where(e=>e.Scope==scope && ids.Contains(e.Channel) && (kind=="all" || e.Kind==kind)).SelectMany(e=>e.Rows));}}
        // Returns whether a refresh must continue to find overlap with the saved head.
        public bool Add(string scope,string channel,string kind,int page,List<Video> rows,bool save=true){lock(gate){
            var e=Find(scope,channel,kind);if(e==null){e=new ChannelCacheEntry{Scope=scope,Channel=channel,Kind=kind,Format=1};entries.Add(e);}
            FeedDates.Estimate(rows,DateTime.UtcNow,page*25,e.Rows,VideoRows(e));
            e.Used=DateTime.UtcNow.Ticks;var old=new HashSet<string>(e.Rows.Select(Key));bool continueHead=old.Count>0 && rows.Count>=25 && !rows.Any(v=>old.Contains(Key(v)));
            e.Rows=Merge(page==0?rows:e.Rows,page==0?e.Rows:rows).Take(5000).ToList();if(page==0){e.End=false;e.Checked=DateTime.UtcNow.Ticks;}
            if(page<=e.Depth)e.Depth=Math.Max(e.Depth,page+1);if(rows.Count<25)e.End=true;
            if(save)Save();return continueHead;
        }}
        public void Enrich(string id,Video info){lock(gate){bool changed=false;foreach(var e in entries)for(int i=0;i<e.Rows.Count;i++){var v=e.Rows[i];if(v.Id!=id || !String.IsNullOrEmpty(v.Published))continue;
            // A stream is published when it starts but listed by its end, which can be years later.
            bool placed=v.LiveStatus!="is_live" && info.LiveStatus!="is_live" && FeedDates.Fits(v,info.Published);v.Published=info.Published;v.Date=info.Date;changed=true;
            // The channel list is newest first: an exact date also limits the estimates on both sides of it.
            if(placed)for(int j=0;j<e.Rows.Count;j++){var near=e.Rows[j];int order=String.CompareOrdinal(near.SortTime??"",info.Published);if(String.IsNullOrEmpty(near.Published) && (j<i?order<0:order>0) && FeedDates.Fits(near,info.Published))near.SortTime=info.Published;}
        }if(changed)Save();}}
        public void Flush(){lock(gate)Save();}
        public void Rescope(string from,string to){lock(gate)foreach(var e in entries.Where(x=>x.Scope==from).ToList())if(Find(to,e.Channel,e.Kind)==null)e.Scope=to;}
        void Save(){
            entries=entries.OrderByDescending(e=>e.Used==0?e.Checked:e.Used).Take(2000).ToList();int remaining=20000;
            foreach(var e in entries){int keep=Math.Min(5000,remaining);if(e.Rows.Count>keep){e.Rows=e.Rows.Take(keep).ToList();e.Depth=0;e.End=false;}remaining-=e.Rows.Count;}
            Json.Save(path,entries);
        }
        public static string Key(Video v){return String.IsNullOrEmpty(v.Id)?v.Url:v.Id;}
        public static List<Video> Merge(IEnumerable<Video> fresh,IEnumerable<Video> old){
            var map=new Dictionary<string,Video>();var order=new List<Video>();
            foreach(var v in fresh.Concat(old).Where(v=>v!=null && !String.IsNullOrEmpty(v.Url))){Video prior;string key=Key(v);if(map.TryGetValue(key,out prior)){if(String.IsNullOrEmpty(prior.Published) && !String.IsNullOrEmpty(v.Published)){prior.Published=v.Published;prior.Date=v.Date;}prior.SortTime=FeedDates.Closer(prior,v);if(String.IsNullOrEmpty(prior.ChannelUrl) && !String.IsNullOrEmpty(v.ChannelUrl))prior.ChannelUrl=v.ChannelUrl;if(String.IsNullOrEmpty(prior.ChannelAvatarUrl) && !String.IsNullOrEmpty(v.ChannelAvatarUrl))prior.ChannelAvatarUrl=v.ChannelAvatarUrl;continue;}map.Add(key,v);order.Add(v);}
            // LINQ's stable order preserves source order for unknown/tied dates.
            return order.OrderByDescending(FeedDates.Time,StringComparer.Ordinal).ToList();
        }
        public static void SetDate(Video v,Dictionary<string,object> d){
            double seconds;DateTime time;string date=Json.Str(d,"upload_date");
            if(Double.TryParse(Json.Str(d,"timestamp"),NumberStyles.Float,CultureInfo.InvariantCulture,out seconds) && seconds>0 && seconds<253402300799d)time=new DateTime(1970,1,1,0,0,0,DateTimeKind.Utc).AddSeconds(seconds);
            else if(!DateTime.TryParseExact(date,"yyyyMMdd",CultureInfo.InvariantCulture,DateTimeStyles.AssumeUniversal|DateTimeStyles.AdjustToUniversal,out time))return;
            v.Published=time.ToString("yyyy-MM-ddTHH:mm:ssZ",CultureInfo.InvariantCulture);v.Date=time.ToString("yyyy-MM-dd",CultureInfo.InvariantCulture);
        }
    }
    // Channel lists carry only "3 weeks ago", and Shorts carry no date at all. SortTime orders
    // such rows until an exact date arrives; Published is never filled with a guess.
    public static class FeedDates {
        static readonly string[] units={"second","minute","hour","day","week","month","year"};
        static readonly long[] seconds={1,60,3600,86400,604800,2592000,31536000};
        static readonly Regex relative=new Regex(@"\b(\d{1,4})\s+(second|minute|hour|day|week|month|year)s?\s+ago\b",RegexOptions.IgnoreCase|RegexOptions.CultureInvariant);
        static string Format(DateTime time){return time.ToString("yyyy-MM-ddTHH:mm:ssZ",CultureInfo.InvariantCulture);}
        static DateTime Back(DateTime now,double amount){return now.Ticks/(double)TimeSpan.TicksPerSecond>amount?now.AddSeconds(-amount):DateTime.MinValue;}
        public static string Time(Video v){return !String.IsNullOrEmpty(v.Published)?v.Published:v.SortTime??"";}
        // A received date is a latest possible time, so the earlier of two is the closer one.
        public static string Earlier(string left,string right){return String.IsNullOrEmpty(left)?right??"":String.IsNullOrEmpty(right) || String.CompareOrdinal(left,right)<=0?left:right;}
        // The time of a scheduled stream or an undated row is a guess. It gives way once the row is
        // seen live, and both give way to a received "2 hours ago".
        public static string Closer(Video left,Video right){
            int a=Source(left),b=Source(right);
            return a==b || String.IsNullOrEmpty(left.SortTime) || String.IsNullOrEmpty(right.SortTime)?Earlier(left.SortTime,right.SortTime):a>b?left.SortTime:right.SortTime;
        }
        static int Source(Video v){long amount;int unit;return v.LiveStatus=="is_live"?1:Parse(v.Date,out amount,out unit)?2:0;}
        static bool Parse(string text,out long amount,out int unit){
            amount=0;unit=0;var match=relative.Match(text??"");if(!match.Success)return false;
            amount=Int64.Parse(match.Groups[1].Value,CultureInfo.InvariantCulture);unit=Array.IndexOf(units,match.Groups[2].Value.ToLowerInvariant());return true;
        }
        static bool Exact(string text,out DateTime time){return DateTime.TryParseExact(text??"","yyyy-MM-ddTHH:mm:ssZ",CultureInfo.InvariantCulture,DateTimeStyles.AssumeUniversal|DateTimeStyles.AdjustToUniversal,out time);}
        // "3 weeks ago" leaves room for one more week, and a little more because months are not equal.
        public static bool Fits(Video v,string published){
            long amount;int unit;DateTime estimate,exact;
            return !Parse(v.Date,out amount,out unit) || !Exact(v.SortTime,out estimate) || !Exact(published,out exact) || Math.Abs((estimate-exact).TotalSeconds)<=seconds[unit]*1.25;
        }
        // rows are in channel order, newest first; known are the rows cached before them. Playlists get no
        // time: most have no date, and none is ever looked up. They stay below dated rows in channel order.
        public static void Estimate(List<Video> rows,DateTime now,int offset=0,IList<Video> known=null,IList<Video> videos=null){
            var saved=new Dictionary<string,string>();if(known!=null)foreach(var v in known)saved[FeedCache.Key(v)]=Time(v);
            var times=new string[rows.Count];int first=-1;bool overlap=false;
            for(int i=0;i<rows.Count;i++){
                var v=rows[i];if(v==null)continue;long amount;int unit;string before;
                if(v.Kind=="playlist"){v.SortTime="";continue;}
                times[i]=Time(v);
                if(times[i].Length==0 && v.LiveStatus=="is_live")times[i]=Format(now);
                if(times[i].Length==0 && Parse(v.Date,out amount,out unit))times[i]=Format(Back(now,amount*seconds[unit]));
                if(times[i].Length==0 && saved.TryGetValue(FeedCache.Key(v),out before) && before.Length>0){times[i]=before;overlap=true;}
                if(first<0 && times[i].Length>0)first=i;
            }
            string last=offset>0 && known!=null && known.Count>0?Time(known[Math.Min(known.Count,offset)-1]):"";
            for(int i=0;i<rows.Count;i++){
                var v=rows[i];if(v==null || v.Kind=="playlist")continue;
                if(times[i].Length==0){
                    if(first<0){
                        // Nothing in the list is dated. Follow the channel's videos, or assume one upload a day.
                        // Old videos do not make the Shorts old: assume at least one a week, the newest from yesterday.
                        // A row dated too late is on a visible page and gets an exact date; a buried one never does.
                        string pace=videos!=null && videos.Count>0?Time(videos[Math.Min(videos.Count-1,offset+i)]):"";
                        string weekly=Format(Back(now,86400.0+604800.0*(offset+i)));
                        times[i]=Earlier(pace.Length==0?Format(Back(now,86400.0*(offset+i+1))):String.CompareOrdinal(pace,weekly)>0?pace:weekly,last);
                    }else if(last.Length>0)times[i]=last;
                    // New above rows that were already saved: it appeared since the last check.
                    else times[i]=overlap?Format(now):times[first];
                }
                if(String.IsNullOrEmpty(v.Published) && String.IsNullOrEmpty(v.SortTime))v.SortTime=times[i];
                last=times[i];
            }
        }
        // v1.3.0 refreshed only the first page, so a row further down can still say "2 hours ago" weeks later.
        // The rows without an exact date start with that page, newest first; nothing below it is newer than
        // its end. The rest may be out of order, and a date that is too early would never be corrected.
        public static void Limit(List<Video> rows){
            string end="";bool below=false;int count=0;var exact=rows.Where(v=>!String.IsNullOrEmpty(v.Published)).ToList();
            foreach(var v in rows){
                if(!String.IsNullOrEmpty(v.Published) || String.IsNullOrEmpty(v.SortTime))continue;
                // The page had 25 rows; those that got an exact date since then were moved to the top.
                below|=end.Length>0 && (String.CompareOrdinal(v.SortTime,end)>0 || count+exact.Count(x=>String.CompareOrdinal(x.Published,v.SortTime)>0)>=25);
                if(!below){end=v.SortTime;count++;}else v.SortTime=Earlier(end,v.SortTime);
            }
        }
        // A saved "2 hours ago" would otherwise stay on screen for weeks.
        public static void RefreshText(IEnumerable<Video> rows,DateTime now){
            foreach(var v in rows){
                long amount;int unit;DateTime time;
                if(!String.IsNullOrEmpty(v.Published) || !Parse(v.Date,out amount,out unit) || !Exact(v.SortTime,out time))continue;
                long age=(long)(now-time).TotalSeconds;if(age/seconds[unit]<=amount)continue;
                int best=units.Length-1;while(best>0 && age<seconds[best])best--;
                long value=age/seconds[best];v.Date=relative.Replace(v.Date,value.ToString(CultureInfo.InvariantCulture)+" "+units[best]+(value==1?"":"s")+" ago",1);
            }
        }
    }
    // Instance-owned, bounded memory only: a new process can never restore old recommendation pages.
    public sealed class RecommendationCache {
        readonly Dictionary<string,List<Video>> pages=new Dictionary<string,List<Video>>();readonly Queue<string> order=new Queue<string>();
        readonly Dictionary<string,bool> continuation=new Dictionary<string,bool>();
        public List<Video> Get(string key){List<Video> rows;return pages.TryGetValue(key,out rows)?new List<Video>(rows):null;}
        public bool HasMore(string key){bool value;return continuation.TryGetValue(key,out value) && value;}
        public void Put(string key,List<Video> rows){Put(key,rows,rows.Count>0);}
        public void Put(string key,List<Video> rows,bool hasMore){if(!pages.ContainsKey(key))order.Enqueue(key);pages[key]=new List<Video>(rows);continuation[key]=hasMore;while(order.Count>12){string old=order.Dequeue();pages.Remove(old);continuation.Remove(old);}}
        // The key of any page: everything before the page number names the list.
        public void ForgetList(string key){
            string list=key.Substring(0,key.LastIndexOf('|')+1);var kept=order.Where(x=>!x.StartsWith(list,StringComparison.Ordinal)).ToList();
            foreach(string old in order.Except(kept)){pages.Remove(old);continuation.Remove(old);}
            order.Clear();foreach(string other in kept)order.Enqueue(other);
        }
        public void Clear(){pages.Clear();continuation.Clear();order.Clear();}
    }
}
