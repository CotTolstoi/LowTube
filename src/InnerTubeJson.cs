using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Text.RegularExpressions;

namespace LowTube {
    // YouTube's catalogue has several renderer generations. Keep them out of the UI
    // and of the stream resolver. Never interpret navigation/menu links as entries.
    public sealed class InnerTubePage {
        public readonly List<Video> Items=new List<Video>(); // null = unavailable playlist slot
        public readonly List<LocalChannel> Channels=new List<LocalChannel>();
        public string Continuation="";
        public bool Recognized;
        internal bool Playlist,Complete; // Complete: the playlist's own rows and token were found
    }
    public static class InnerTubeJson {
        static readonly HashSet<string> containers=new HashSet<string>{"richGridRenderer","sectionListRenderer","itemSectionRenderer","gridRenderer","playlistVideoListRenderer","playlistPanelRenderer","richGridContinuation","sectionListContinuation","itemSectionContinuation","gridContinuation","playlistVideoListContinuation","messageRenderer","backgroundPromoRenderer"};
        static readonly HashSet<string> legacyVideoRenderers=new HashSet<string>(StringComparer.Ordinal){"videoRenderer","gridVideoRenderer","playlistVideoRenderer","playlistPanelVideoRenderer","reelItemRenderer"};
        static readonly HashSet<string> playlistLabels=new HashSet<string>(StringComparer.Ordinal){"Playlist","Course","Podcast","Show"};
        public static Dictionary<string,object> Map(object value){return value as Dictionary<string,object>??new Dictionary<string,object>();}
        public static object At(object value,params string[] path){foreach(string key in path){var map=value as Dictionary<string,object>;object next;if(map==null || !map.TryGetValue(key,out next))return null;value=next;}return value;}
        public static string StringAt(object value,params string[] path){return Convert.ToString(At(value,path),CultureInfo.InvariantCulture)??"";}
        public static string Text(object value){
            if(value is string)return (string)value;
            var map=Map(value);string simple=Json.Str(map,"simpleText",Json.Str(map,"content"));
            return simple.Length>0?simple:String.Join("",Json.Items(map,"runs").Select(x=>Json.Str(x,"text")));
        }
        // Balanced extraction, not a greedy regex: strings may contain braces and escapes.
        public static Dictionary<string,object> Embedded(string html,string marker){
            int offset=0;
            while(offset<html.Length){
                int start=html.IndexOf(marker,offset,StringComparison.Ordinal);if(start<0)break;
                offset=start+marker.Length;start=offset;while(start<html.Length && Char.IsWhiteSpace(html[start]))start++;
                // The same name also occurs in JS function definitions/calls. Only
                // a literal object directly after the marker is JSON configuration.
                if(start>=html.Length || html[start]!='{')continue;
                int depth=0;bool quoted=false,escaped=false;
                for(int i=start;i<html.Length;i++){
                    char c=html[i];if(quoted){if(escaped)escaped=false;else if(c=='\\')escaped=true;else if(c=='"')quoted=false;continue;}
                    if(c=='"')quoted=true;else if(c=='{')depth++;else if(c=='}' && --depth==0){
                        try{return Json.Object(html.Substring(start,i-start+1));}catch(ArgumentException){offset=i+1;break;}
                    }
                }
            }
            return new Dictionary<string,object>();
        }
        public static InnerTubePage Parse(Dictionary<string,object> root){return Parse(root,false);}
        internal static InnerTubePage Parse(Dictionary<string,object> root,bool playlist){
            var page=new InnerTubePage{Playlist=playlist};
            var contents=Map(At(root,"contents"));bool selected=false;
            foreach(string layout in new[]{"twoColumnBrowseResultsRenderer","singleColumnBrowseResultsRenderer"}){
                var tab=SelectedTab(contents,layout);
                if(tab!=null){Scan(At(tab,"content"),page,0);selected=true;}
            }
            var related=VideoPageJson.Related(root);if(related!=null){page.Recognized=true;Scan(related,page,0);selected=true;}
            if(!selected){
                object primary=At(contents,"twoColumnSearchResultsRenderer","primaryContents");
                if(primary!=null)Scan(primary,page,0);
                else if(contents.ContainsKey("sectionListRenderer") || contents.ContainsKey("richGridRenderer"))Scan(contents,page,0);
            }
            foreach(string commands in new[]{"onResponseReceivedActions","onResponseReceivedEndpoints","onResponseReceivedCommands"})
                foreach(var action in Json.Items(root,commands))foreach(string command in new[]{"appendContinuationItemsAction","reloadContinuationItemsCommand"}){
                    var items=At(action,command,"continuationItems") as object[];if(items!=null){if(items.Length==0)page.Recognized=true;Scan(items,page,0);}
                }
            object continuation=At(root,"continuationContents");if(continuation!=null)Scan(continuation,page,0);
            return page;
        }
        static Dictionary<string,object> SelectedTab(Dictionary<string,object> contents,string layout){
            return Json.Items(Map(At(contents,layout)),"tabs").Select(x=>Map(At(x,"tabRenderer"))).FirstOrDefault(x=>Json.Str(x,"selected").Equals("true",StringComparison.OrdinalIgnoreCase));
        }
        // YouTube answers a request for a tab the channel does not have with another
        // tab, usually Home. Returns the missing tab's name; a tab without an address is trusted.
        internal static string MissingChannelTab(Dictionary<string,object> root,string target){
            var wanted=Regex.Match(target,@"youtube\.com/(?:@[^/?#]+|(?:channel|c|user)/[^/?#]+)/(videos|shorts|streams|playlists)/?(?:[?#]|$)",RegexOptions.IgnoreCase);if(!wanted.Success)return "";
            var contents=Map(At(root,"contents"));
            string url=StringAt(SelectedTab(contents,"twoColumnBrowseResultsRenderer")??SelectedTab(contents,"singleColumnBrowseResultsRenderer"),"endpoint","commandMetadata","webCommandMetadata","url");
            string tab=wanted.Groups[1].Value.ToLowerInvariant();
            return url.Length==0 || Regex.IsMatch(url,"/"+tab+"/?(?:[?#]|$)",RegexOptions.IgnoreCase)?"":tab;
        }
        static void Scan(object value,InnerTubePage page,int depth){
            if(depth>100 || page.Complete)return;
            var array=value as object[];if(array!=null){foreach(var item in array)Scan(item,page,depth+1);return;}
            var map=value as Dictionary<string,object>;if(map==null)return;
            foreach(var pair in map){
                if(page.Complete)return;
                string key=pair.Key;var r=pair.Value as Dictionary<string,object>;
                if(containers.Contains(key))page.Recognized=true;
                // Sections around a playlist hold suggestions with a token of their own.
                if(key=="playlistVideoListRenderer" || key=="playlistVideoListContinuation"){
                    page.Items.Clear();page.Channels.Clear();page.Continuation="";
                    Scan(r,page,depth+1);page.Complete=true;return;
                }
                if(page.Playlist && key=="itemSectionRenderer"){
                    int before=page.Items.Count;string outer=page.Continuation;page.Continuation="";
                    Scan(r,page,depth+1);if(page.Complete)return;
                    // Without a token beside its rows the playlist is complete.
                    if(page.Items.Count>before){page.Complete=true;return;}
                    if(page.Continuation.Length==0)page.Continuation=outer;continue;
                }
                if(key=="continuationItemRenderer" || key=="continuationItemViewModel"){
                    page.Recognized=true;
                    string token=CommandToken(At(r,"continuationEndpoint"));
                    if(token.Length==0)token=CommandToken(At(r,"button","buttonRenderer","command"));
                    if(token.Length==0)token=CommandToken(At(r,"continuationCommand","innertubeCommand"));
                    if(token.Length==0)throw InnerTubeException.InvalidResponse();page.Continuation=token;continue;
                }
                if(key=="nextContinuationData"){string token=Json.Str(r,"continuation");if(token.Length==0)throw InnerTubeException.InvalidResponse();page.Continuation=token;continue;}
                if(key=="channelRenderer" || key=="gridChannelRenderer"){
                    page.Recognized=true;
                    string id=Json.Str(r,"channelId");if(LocalFeeds.ValidChannelId(id))page.Channels.Add(new LocalChannel{Id=id,Title=Text(At(r,"title"))});continue;
                }
                if(legacyVideoRenderers.Contains(key)){
                    page.Recognized=true;
                    Video video=LegacyVideo(r,key);if(video!=null || key=="playlistVideoRenderer")page.Items.Add(video);continue;
                }
                if(key=="playlistRenderer" || key=="gridPlaylistRenderer"){
                    page.Recognized=true;
                    string id=Json.Str(r,"playlistId");if(ValidPlaylist(id)){
                        var pv=new Video{Id=id,Title=Text(At(r,"title")),Kind="playlist",Url="https://www.youtube.com/playlist?list="+id,Duration="—"};
                        var pby=At(r,"shortBylineText")??At(r,"longBylineText");pv.Channel=Text(pby);
                        foreach(var run in Json.Items(Map(pby),"runs")){
                            string ch=StringAt(run,"navigationEndpoint","browseEndpoint","browseId");
                            if(LocalFeeds.ValidChannelId(ch))pv.ChannelId=ch;
                            if(pv.ChannelUrl.Length==0)pv.ChannelUrl=NormalizeChannelUrl(StringAt(run,"navigationEndpoint","browseEndpoint","canonicalBaseUrl"));
                            if(LocalFeeds.ValidChannelId(pv.ChannelId))break;
                        }
                        page.Items.Add(pv);
                    }
                    continue;
                }
                if(key=="lockupViewModel"){page.Recognized=true;Video video=Lockup(r);if(video!=null)page.Items.Add(video);continue;}
                if(key=="shortsLockupViewModel"){
                    page.Recognized=true;
                    string id=StringAt(r,"onTap","innertubeCommand","reelWatchEndpoint","videoId");
                    if(ValidVideo(id))page.Items.Add(new Video{Id=id,Title=Text(At(r,"overlayMetadata","primaryText")),Kind="shorts",Url="https://www.youtube.com/shorts/"+id,Duration="—"});continue;
                }
                // Sidebars, ads, carousels linking to other lists, menus and headers
                // must not contribute entries or steal the active continuation token.
                if(key=="menu" || key=="navigationEndpoint" || key=="header" || key=="sidebar" || key=="secondaryContents" || key=="engagementPanels" || key=="frameworkUpdates" || key.IndexOf("promoted",StringComparison.OrdinalIgnoreCase)>=0 || key.IndexOf("adSlot",StringComparison.OrdinalIgnoreCase)>=0)continue;
                Scan(pair.Value,page,depth+1);
            }
        }
        // The token is either in the command itself or in one of the commands of an executor.
        internal static string CommandToken(object command){
            string token=StringAt(command,"continuationCommand","token");if(token.Length>0)return token;
            foreach(var item in Json.Items(Map(At(command,"commandExecutorCommand")),"commands")){token=StringAt(item,"continuationCommand","token");if(token.Length>0)return token;}
            return "";
        }
        static bool ValidVideo(string id){return Regex.IsMatch(id??"",@"^[A-Za-z0-9_-]{11}$");}
        static bool ValidPlaylist(string id){return Regex.IsMatch(id??"",@"^[A-Za-z0-9_-]{1,256}$");}
        public static string NormalizeChannelUrl(string raw){
            if(String.IsNullOrWhiteSpace(raw))return "";
            string s=raw.Trim();
            if(s.StartsWith("//",StringComparison.Ordinal))s="https:"+s;
            else if(s.StartsWith("/",StringComparison.Ordinal))s="https://www.youtube.com"+s;
            Uri uri;
            if(!Uri.TryCreate(s,UriKind.Absolute,out uri))return "";
            if(!uri.Scheme.Equals("https",StringComparison.OrdinalIgnoreCase) || !String.IsNullOrEmpty(uri.UserInfo))return "";
            string host=uri.Host;
            if(!host.Equals("youtube.com",StringComparison.OrdinalIgnoreCase) && !host.Equals("www.youtube.com",StringComparison.OrdinalIgnoreCase) && !host.Equals("m.youtube.com",StringComparison.OrdinalIgnoreCase))return "";
            string path=uri.AbsolutePath.TrimEnd('/');
            if(path.StartsWith("/@",StringComparison.Ordinal) && path.Length>2)return "https://www.youtube.com"+path;
            if(path.StartsWith("/channel/",StringComparison.Ordinal)){
                string cid=path.Substring(9);int slash=cid.IndexOf('/');if(slash>=0)cid=cid.Substring(0,slash);
                return LocalFeeds.ValidChannelId(cid)?"https://www.youtube.com/channel/"+cid:"";
            }
            if((path.StartsWith("/c/",StringComparison.Ordinal) && path.Length>3) || (path.StartsWith("/user/",StringComparison.Ordinal) && path.Length>6))
                return "https://www.youtube.com"+path;
            return "";
        }
        public static string PickAvatarUrl(object sources){
            var list=sources as object[];
            if(list==null){var map=sources as Dictionary<string,object>;if(map!=null)list=(At(map,"thumbnails") as object[])??(At(map,"sources") as object[]);}
            if(list==null)return "";
            string bestLarge="",bestSmall="",bestUnknown="";
            int bestLargeDim=Int32.MaxValue,bestSmallDim=0;
            foreach(object entry in list){
                var item=entry as Dictionary<string,object>;if(item==null)continue;
                string url=Json.Str(item,"url").Trim();if(url.Length==0)continue;
                if(url.StartsWith("//",StringComparison.Ordinal))url="https:"+url;
                Uri uri;
                if(!Uri.TryCreate(url,UriKind.Absolute,out uri) || !uri.Scheme.Equals("https",StringComparison.OrdinalIgnoreCase) || !String.IsNullOrEmpty(uri.UserInfo))continue;
                int w,h;
                w=Int32.TryParse(Json.Str(item,"width"),NumberStyles.Integer,CultureInfo.InvariantCulture,out w) && w>0?w:0;
                h=Int32.TryParse(Json.Str(item,"height"),NumberStyles.Integer,CultureInfo.InvariantCulture,out h) && h>0?h:0;
                if(w>0 && h>0 && Math.Max(w,h)*2>Math.Min(w,h)*3)continue;
                int dim=w>0 && h>0?Math.Min(w,h):Math.Max(w,h);
                if(dim>=48){if(dim<bestLargeDim){bestLargeDim=dim;bestLarge=url;}}
                else if(dim>0){if(dim>bestSmallDim){bestSmallDim=dim;bestSmall=url;}}
                else if(bestUnknown.Length==0)bestUnknown=url;
            }
            if(bestLarge.Length>0)return bestLarge;
            if(bestSmall.Length>0)return bestSmall;
            return bestUnknown;
        }
        static string FirstAvatarUrl(params object[] candidates){
            foreach(object c in candidates){string picked=PickAvatarUrl(c);if(picked.Length>0)return picked;}
            return "";
        }
        static bool HasLiveBadge(object value,int depth){
            if(value==null || depth>25)return false;
            var s=value as string;
            if(s!=null)return s.IndexOf("BADGE_STYLE_TYPE_LIVE_NOW",StringComparison.Ordinal)>=0;
            var array=value as object[];
            if(array!=null){
                for(int i=0;i<array.Length;i++)if(HasLiveBadge(array[i],depth+1))return true;
                return false;
            }
            var map=value as Dictionary<string,object>;
            if(map!=null){
                foreach(var pair in map){
                    if(pair.Key=="style"){
                        var style=pair.Value as string;
                        if(style=="LIVE")return true;
                    }
                    if(HasLiveBadge(pair.Value,depth+1))return true;
                }
            }
            return false;
        }
        static Video LegacyVideo(Dictionary<string,object> r,string renderer){
            string id=Json.Str(r,"videoId");if(!ValidVideo(id) || Json.Str(r,"isPlayable").Equals("false",StringComparison.OrdinalIgnoreCase))return null;
            var v=new Video{Id=id,Title=Text(At(r,"title")),Url="https://www.youtube.com/watch?v="+id,Duration=Text(At(r,"lengthText"))};
            if(v.Title=="[Deleted video]" || v.Title=="[Private video]")return null;
            var byline=At(r,"ownerText")??At(r,"shortBylineText")??At(r,"longBylineText");v.Channel=Text(byline);
            foreach(var run in Json.Items(Map(byline),"runs")){
                string channel=StringAt(run,"navigationEndpoint","browseEndpoint","browseId");
                if(LocalFeeds.ValidChannelId(channel))v.ChannelId=channel;
                if(v.ChannelUrl.Length==0)v.ChannelUrl=NormalizeChannelUrl(StringAt(run,"navigationEndpoint","browseEndpoint","canonicalBaseUrl"));
                if(LocalFeeds.ValidChannelId(v.ChannelId))break;
            }
            var chThumb=Map(At(r,"channelThumbnailSupportedRenderers","channelThumbnailWithLinkRenderer"));
            if(v.ChannelId.Length==0){string chId=StringAt(chThumb,"navigationEndpoint","browseEndpoint","browseId");if(LocalFeeds.ValidChannelId(chId))v.ChannelId=chId;}
            if(v.ChannelUrl.Length==0)v.ChannelUrl=NormalizeChannelUrl(StringAt(chThumb,"navigationEndpoint","browseEndpoint","canonicalBaseUrl"));
            v.ChannelAvatarUrl=FirstAvatarUrl(At(chThumb,"thumbnail","thumbnails"),At(r,"channelThumbnail","thumbnails"),At(r,"avatar","decoratedAvatarViewModel","avatar","avatarViewModel","image","sources"));
            v.Date=Text(At(r,"publishedTimeText"));
            if(renderer=="reelItemRenderer" || StringAt(r,"navigationEndpoint","commandMetadata","webCommandMetadata","url").StartsWith("/shorts/",StringComparison.Ordinal))v.Kind="shorts";
            if(At(r,"upcomingEventData")!=null)v.LiveStatus="is_upcoming";
            else if(HasLiveBadge(At(r,"badges"),0) || HasLiveBadge(At(r,"thumbnailOverlays"),0))v.LiveStatus="is_live";
            else if(v.Date.IndexOf("streamed",StringComparison.OrdinalIgnoreCase)>=0)v.LiveStatus="was_live";
            if(v.LiveStatus.Length>0)v.Kind="live";
            if(v.Duration.Length==0){long seconds;if(Int64.TryParse(Json.Str(r,"lengthSeconds"),out seconds) && seconds>0 && seconds<864000)v.Duration=Ui.Time(seconds);else v.Duration="—";}
            return v;
        }
        static Video Lockup(Dictionary<string,object> r){
            string type=Json.Str(r,"contentType"),id=Json.Str(r,"contentId");
            bool playlist=type.IndexOf("PLAYLIST",StringComparison.OrdinalIgnoreCase)>=0 || type.IndexOf("PODCAST",StringComparison.OrdinalIgnoreCase)>=0;
            // Courses and shows can be ordinary playlists. Paid ones have other IDs.
            if((type.IndexOf("COURSE",StringComparison.OrdinalIgnoreCase)>=0 || type.IndexOf("SHOW",StringComparison.OrdinalIgnoreCase)>=0) && id.StartsWith("PL",StringComparison.Ordinal))playlist=true;
            // YouTube has shipped lockup cards with an omitted or newly named
            // contentType. A valid video ID is enough to preserve a normal feed
            // recommendation; Shorts use their own shortsLockupViewModel renderer.
            bool video=type.IndexOf("VIDEO",StringComparison.OrdinalIgnoreCase)>=0 || type.Length==0;
            if((!playlist && (!video || !ValidVideo(id))) || (playlist && !ValidPlaylist(id)))return null;
            var md=Map(At(r,"metadata","lockupMetadataViewModel"));
            var v=new Video{Id=id,Title=Text(At(md,"title")),Kind=playlist?"playlist":"video",Url=playlist?"https://www.youtube.com/playlist?list="+id:"https://www.youtube.com/watch?v="+id,Duration="—"};
            string firstRow="";int metadataRows=0;
            foreach(var row in Json.Items(Map(At(md,"metadata","contentMetadataViewModel")),"metadataRows")){
                var parts=Json.Items(row,"metadataParts").ToList();
                if(metadataRows++==0 && parts.Count==1)firstRow=Text(At(parts[0],"text"));
            }
            foreach(var row in Json.Items(Map(At(md,"metadata","contentMetadataViewModel")),"metadataRows"))foreach(var part in Json.Items(row,"metadataParts")){
                var text=Map(At(part,"text"));string channel="",baseUrl="";
                foreach(var run in Json.Items(text,"commandRuns")){
                    var be=At(run,"onTap","innertubeCommand","browseEndpoint");
                    channel=StringAt(be,"browseId");
                    baseUrl=NormalizeChannelUrl(StringAt(be,"canonicalBaseUrl"));
                    if(LocalFeeds.ValidChannelId(channel) || baseUrl.Length>0)break;
                }
                if(LocalFeeds.ValidChannelId(channel) || baseUrl.Length>0){
                    if(LocalFeeds.ValidChannelId(channel))v.ChannelId=channel;
                    if(baseUrl.Length>0)v.ChannelUrl=baseUrl;
                    // A playlist card links the channel name first and then its type label, or only the label.
                    if(!playlist || (v.Channel.Length==0 && !playlistLabels.Contains(Text(text))))v.Channel=Text(text);
                }else if(Text(text).Length>0 && (!playlist || Regex.IsMatch(Text(text),@"^Updated [^\r\n]{1,40}$")))v.Date=Text(text);
            }
            var avatarVm=At(md,"image","decoratedAvatarViewModel");
            var avatarTap=At(avatarVm,"rendererContext","commandContext","onTap","innertubeCommand","browseEndpoint");
            if(v.ChannelId.Length==0){string chId=StringAt(avatarTap,"browseId");if(LocalFeeds.ValidChannelId(chId))v.ChannelId=chId;}
            if(v.ChannelUrl.Length==0)v.ChannelUrl=NormalizeChannelUrl(StringAt(avatarTap,"canonicalBaseUrl"));
            v.ChannelAvatarUrl=FirstAvatarUrl(At(avatarVm,"avatar","avatarViewModel","image","sources"),At(md,"image","avatarViewModel","image","sources"));
            // Cards beside a video name the channel without a link; only the avatar leads to it.
            if(!playlist && v.Channel.Length==0 && metadataRows>1 && (v.ChannelId.Length>0 || v.ChannelUrl.Length>0))v.Channel=firstRow;
            if(!playlist && v.ChannelId.Length==0 && v.ChannelUrl.Length==0)FirstCollaborator(At(md,"image","avatarStackViewModel"),v);
            FindBadges(At(r,"contentImage"),v,0);
            if(!playlist && v.Date.IndexOf("streamed",StringComparison.OrdinalIgnoreCase)>=0){v.LiveStatus="was_live";v.Kind="live";}
            return v;
        }
        // A video credited to several channels has no channel link in its byline, only in the dialog behind the avatars.
        static void FirstCollaborator(object stack,Video v){
            object list=At(stack,"rendererContext","commandContext","onTap","innertubeCommand","showDialogCommand","panelLoadingStrategy","inlineContent","dialogViewModel","customContent","listViewModel");
            foreach(var item in Json.Items(Map(list),"listItems")){
                var title=Map(At(item,"listItemViewModel","title"));
                foreach(var run in Json.Items(title,"commandRuns")){
                    var be=At(run,"onTap","innertubeCommand","browseEndpoint");string id=StringAt(be,"browseId"),url=NormalizeChannelUrl(StringAt(be,"canonicalBaseUrl"));
                    if(!LocalFeeds.ValidChannelId(id) && url.Length==0)continue;
                    if(LocalFeeds.ValidChannelId(id))v.ChannelId=id;
                    v.ChannelUrl=url;v.Channel=Text(title);
                    if(v.ChannelAvatarUrl.Length==0)v.ChannelAvatarUrl=FirstAvatarUrl(Json.Items(Map(stack),"avatars").Select(x=>At(x,"avatarViewModel","image","sources")).FirstOrDefault());
                    return;
                }
            }
        }
        static void FindBadges(object value,Video video,int depth){
            if(depth>25)return;var array=value as object[];if(array!=null){foreach(var item in array)FindBadges(item,video,depth+1);return;}
            var map=value as Dictionary<string,object>;if(map==null)return;
            foreach(var item in map){
                if(item.Key=="thumbnailBadgeViewModel"){
                    var badge=Map(item.Value);string text=Text(At(badge,"text"));
                    if(Regex.IsMatch(text,@"^\d+:\d{2}(?::\d{2})?$"))video.Duration=text;
                    string style=Json.Str(badge,"badgeStyle");
                    if(style.IndexOf("LIVE",StringComparison.Ordinal)>=0){video.LiveStatus="is_live";video.Kind="live";}
                    if(text.Equals("UPCOMING",StringComparison.OrdinalIgnoreCase)){video.LiveStatus="is_upcoming";video.Kind="live";}
                }else FindBadges(item.Value,video,depth+1);
            }
        }
        public static Dictionary<string,object> Metadata(Dictionary<string,object> player){
            var details=Map(At(player,"videoDetails"));string id=Json.Str(details,"videoId");
            if(!ValidVideo(id))throw new InvalidOperationException(L.T("InnerTube returned an unsupported response. Retry later."));
            var micro=Map(At(player,"microformat","playerMicroformatRenderer"));
            var result=new Dictionary<string,object>{{"id",id},{"title",Json.Str(details,"title")},{"channel",Json.Str(details,"author")},{"channel_id",Json.Str(details,"channelId")},{"duration",Json.Str(details,"lengthSeconds")},{"webpage_url","https://www.youtube.com/watch?v="+id}};
            string date=Json.Str(micro,"publishDate",Json.Str(micro,"uploadDate"));DateTimeOffset parsed;
            if(DateTimeOffset.TryParse(date,CultureInfo.InvariantCulture,DateTimeStyles.AssumeUniversal,out parsed))result["timestamp"]=(parsed.UtcDateTime-new DateTime(1970,1,1,0,0,0,DateTimeKind.Utc)).TotalSeconds;
            var live=Map(At(micro,"liveBroadcastDetails"));
            if(Json.Str(details,"isLive").Equals("true",StringComparison.OrdinalIgnoreCase) || Json.Str(live,"isLiveNow").Equals("true",StringComparison.OrdinalIgnoreCase))result["live_status"]="is_live";
            else if(Json.Str(details,"isUpcoming").Equals("true",StringComparison.OrdinalIgnoreCase))result["live_status"]="is_upcoming";
            else if(live.Count>0)result["live_status"]="was_live";
            return result;
        }
    }
}
