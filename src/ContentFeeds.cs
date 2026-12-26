using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
namespace LowTube {
    public sealed class YouTubeSnapshot {
        public string SessionStamp=""; // or the cookies.txt path, see ContentFeeds.Account
        public List<LocalChannel> Channels=new List<LocalChannel>();
        public List<Video> Subscriptions=new List<Video>();
    }
    public static class ContentFeeds {
        public static readonly string[] Kinds={"all","video","shorts","live","playlist"};
        public static readonly string[] Labels={"All content","Videos","Shorts","Live streams","Playlists"};
        public static string Store {get{return Path.Combine(Paths.Data,"youtube-feeds.json");}}
        static readonly object storeGate=new object();
        // The account that a list belongs to. The write time of the cookies.txt file is left out: yt-dlp updates the file.
        static string Account(Settings s){return s.Auth=="file"?"file:"+s.CookiesFile:SavedSession.Stamp;}
        public static YouTubeSnapshot Load(Settings s){return Load(Account(s));}
        public static YouTubeSnapshot Load(){return Load(SavedSession.Stamp);}
        static YouTubeSnapshot Load(string account){lock(storeGate){var data=Read();return data.SessionStamp==account?data:new YouTubeSnapshot{SessionStamp=account};}}
        // Relative dates count from the download, so rows without a sort time get one from its time. v1.3.0
        // rewrote the file at every start, but saved the session right before each download.
        static DateTime Downloaded(YouTubeSnapshot data){
            var written=File.Exists(Store)?File.GetLastWriteTimeUtc(Store):DateTime.UtcNow;long ticks;
            return Int64.TryParse(data.SessionStamp,NumberStyles.None,CultureInfo.InvariantCulture,out ticks) && ticks>0 && ticks<written.Ticks?new DateTime(ticks,DateTimeKind.Utc):written;
        }
        static YouTubeSnapshot Read(){
            var data=Json.Load(Store,new YouTubeSnapshot())??new YouTubeSnapshot();
            data.Subscriptions=(data.Subscriptions??new List<Video>()).Where(x=>x!=null).ToList();FeedDates.Estimate(data.Subscriptions,Downloaded(data));
            data.Channels=data.Channels??new List<LocalChannel>();return data;
        }
        public static void Save(YouTubeSnapshot data){lock(storeGate){FeedDates.Estimate(data.Subscriptions,DateTime.UtcNow);Json.Save(Store,data);}}
        public static void RemoveLegacyRecommendations(){lock(storeGate){if(!File.Exists(Store))return;Json.Save(Store,Read());}}
        // The cookies of the same account were renewed. Only the list saved for exactly that earlier
        // session is kept: an older one may belong to another account.
        public static bool Adopt(string earlier,string current){lock(storeGate){
            if(!File.Exists(Store))return false;var data=Read();
            if(data.SessionStamp!=earlier || SavedSession.Stamp!=current)return false;
            data.SessionStamp=current;Json.Save(Store,data);return true;
        }}
        public static string Kind(Dictionary<string,object> d){
            string url=Json.Str(d,"webpage_url",Json.Str(d,"url")),live=Json.Str(d,"live_status"),id=Json.Str(d,"id");
            if(url.IndexOf("/shorts/",StringComparison.OrdinalIgnoreCase)>=0 || Json.Str(d,"original_url").IndexOf("/shorts/",StringComparison.OrdinalIgnoreCase)>=0)return "shorts";
            if(new[]{"is_live","is_upcoming","was_live","post_live"}.Contains(live) || Json.Str(d,"is_live").Equals("True",StringComparison.OrdinalIgnoreCase) || Json.Str(d,"was_live").Equals("True",StringComparison.OrdinalIgnoreCase))return "live";
            if(IsPlaylist(url) || (Json.Str(d,"_type")=="playlist" && !Regex.IsMatch(id,@"^[A-Za-z0-9_-]{11}$")))return "playlist";
            return "video";
        }
        public static string SearchTarget(string input,string kind){
            string target=Rules.Search(input,100);return target.StartsWith("ytsearch",StringComparison.Ordinal)?QueryTarget(input.Trim(),kind):target;
        }
        // The text is always searched for, even when it looks like a link.
        public static string QueryTarget(string query,string kind){
            if(kind!="playlist" && kind!="live")return "ytsearch100:"+query;
            return "https://www.youtube.com/results?search_query="+Uri.EscapeDataString(query)+"&sp="+Uri.EscapeDataString(kind=="playlist"?"EgIQAw==":"EgJAAQ==");
        }
        public static bool IsPlaylist(string url){Uri uri;return Uri.TryCreate(url,UriKind.Absolute,out uri) && uri.AbsolutePath.TrimEnd('/').Equals("/playlist",StringComparison.OrdinalIgnoreCase);}
        public static IEnumerable<Video> Filter(IEnumerable<Video> rows,string kind,string channel){return rows.Where(x=>x!=null && (kind=="all" || x.Kind==kind) && (String.IsNullOrEmpty(channel) || x.ChannelId==channel));}
        public static string ChannelTarget(string id,string kind){
            if(!LocalFeeds.ValidChannelId(id))throw new ArgumentException(L.T("Invalid channel ID."));
            return "https://www.youtube.com/channel/"+id+"/"+Tab(kind);
        }
        static string Tab(string kind){return kind=="shorts"?"shorts":kind=="live"?"streams":kind=="playlist"?"playlists":"videos";}
        // The tab of an opened channel that lists this kind, or "" when the target is not a channel page.
        public static string ChannelTab(string target,string kind){
            var page=Regex.Match(target??"",@"^(https://(?:(?:www|m)\.)?youtube\.com/(?:@[^/?#]+|(?:channel|c|user)/[^/?#]+))(?:/(?:featured|videos|shorts|streams|playlists))?/?(?:[?#].*)?$",RegexOptions.IgnoreCase);
            return page.Success?page.Groups[1].Value+"/"+Tab(kind):"";
        }
        public static List<LocalChannel> Channels(Dictionary<string,object> root){return Json.Items(root,"entries").Select(x=>new LocalChannel{Id=Json.Str(x,"channel_id",Json.Str(x,"id")),Title=Json.Str(x,"channel",Json.Str(x,"title"))}).Where(x=>LocalFeeds.ValidChannelId(x.Id)).GroupBy(x=>x.Id).Select(x=>x.First()).ToList();}
    }
}
