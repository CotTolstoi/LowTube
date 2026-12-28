using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace LowTube {
    // A part of a text that opens something. Seconds: the time in the video, or -1.
    internal sealed class TextLink {
        public int Start,Length;
        public string Url="";
        public double Seconds=-1;
    }
    internal sealed class LinkedText {
        public string Text="";
        public readonly List<TextLink> Links=new List<TextLink>();
    }
    internal sealed class VideoDetails {
        public string Id="",Title="",Channel="",ChannelId="",ChannelUrl="",Views="",Date="";
        public LinkedText Description=new LinkedText();
        public List<ChapterEntry> Chapters=new List<ChapterEntry>();
        public string CommentsToken=""; // empty: the video has no comments to read
    }
    internal sealed class VideoComment {
        public string Author="",Time="",Likes="",Replies="",Pinned="";
        public LinkedText Text=new LinkedText();
    }
    internal sealed class CommentPage {
        public string Count="",Continuation="";
        public readonly List<VideoComment> Items=new List<VideoComment>();
    }
    // The answers of the "next" endpoint: what YouTube shows around a video.
    internal static class VideoPageJson {
        internal const string RelatedPrefix=":related:";
        internal static readonly HashSet<string> DetailsSkipKeys=new HashSet<string>(StringComparer.Ordinal){
            "topbar","secondaryResults","playerOverlays","frameworkUpdates","menu","cards","pageVisualEffects",
            "trackingParams","loggingDirectives","serviceTrackingParams","shareButton","repeatButton",
            "watchEndpointSupportedOnesieConfig","adSlotRenderer"
        };
        internal static readonly HashSet<string> CommentSkipKeys=new HashSet<string>(StringComparer.Ordinal){
            "topbar","trackingParams","loggingDirectives","serviceTrackingParams","createRenderer","customEmojis",
            "sortMenu","replies","watchEndpointSupportedOnesieConfig"
        };
        internal static string RelatedId(string target){
            if(target==null || !target.StartsWith(RelatedPrefix,StringComparison.Ordinal))return "";
            return ResumeRules.Key("https://youtu.be/"+target.Substring(RelatedPrefix.Length));
        }
        internal static object[] Related(Dictionary<string,object> root){
            return InnerTubeJson.At(root,"contents","twoColumnWatchNextResults","secondaryResults","secondaryResults","results") as object[];
        }
        internal static VideoDetails Details(Dictionary<string,object> root,string id){
            var rows=Json.Items(InnerTubeJson.Map(InnerTubeJson.At(root,"contents","twoColumnWatchNextResults","results","results")),"contents").ToList();
            var primary=rows.Select(x=>InnerTubeJson.At(x,"videoPrimaryInfoRenderer")).FirstOrDefault(x=>x!=null);
            var secondary=rows.Select(x=>InnerTubeJson.At(x,"videoSecondaryInfoRenderer")).FirstOrDefault(x=>x!=null);
            if(primary==null)throw new InvalidOperationException(L.T("YouTube has no information about this video. It may be private or removed."));
            var details=new VideoDetails{Id=id,Title=InnerTubeJson.Text(InnerTubeJson.At(primary,"title")),Date=InnerTubeJson.Text(InnerTubeJson.At(primary,"dateText"))};
            details.Views=InnerTubeJson.Text(InnerTubeJson.At(primary,"viewCount","videoViewCountRenderer","viewCount"));
            var owner=InnerTubeJson.At(secondary,"owner","videoOwnerRenderer");
            details.Channel=InnerTubeJson.Text(InnerTubeJson.At(owner,"title"));
            var channel=InnerTubeJson.At(owner,"navigationEndpoint","browseEndpoint");
            string channelId=InnerTubeJson.StringAt(channel,"browseId");
            if(LocalFeeds.ValidChannelId(channelId))details.ChannelId=channelId;
            details.ChannelUrl=InnerTubeJson.NormalizeChannelUrl(InnerTubeJson.StringAt(channel,"canonicalBaseUrl"));
            details.Description=Linked(InnerTubeJson.At(secondary,"attributedDescription"),id);
            if(details.Description.Text.Length==0)details.Description.Text=Clean(InnerTubeJson.Text(InnerTubeJson.At(secondary,"description")));
            foreach(var panel in Json.Items(root,"engagementPanels")){
                var section=InnerTubeJson.At(panel,"engagementPanelSectionListRenderer");
                if(InnerTubeJson.StringAt(section,"panelIdentifier").IndexOf("macro-markers",StringComparison.Ordinal)<0)continue;
                var found=ReadChapters(InnerTubeJson.Map(InnerTubeJson.At(section,"content","macroMarkersListRenderer")));
                // The author's chapters come before the automatic ones.
                if(found.Count>0 && (details.Chapters.Count==0 || InnerTubeJson.StringAt(section,"panelIdentifier").IndexOf("description",StringComparison.Ordinal)>=0))details.Chapters=found;
            }
            foreach(var row in rows){
                var section=InnerTubeJson.Map(InnerTubeJson.At(row,"itemSectionRenderer"));
                if(Json.Str(section,"sectionIdentifier")!="comment-item-section")continue;
                foreach(var item in Json.Items(section,"contents"))details.CommentsToken=Token(item,details.CommentsToken);
            }
            return details;
        }
        static List<ChapterEntry> ReadChapters(Dictionary<string,object> list){
            var result=new List<ChapterEntry>();
            foreach(var row in Json.Items(list,"contents")){
                var item=InnerTubeJson.Map(InnerTubeJson.At(row,"macroMarkersListItemRenderer"));if(item.Count==0)continue;
                double start=Seconds(InnerTubeJson.At(item,"onTap","watchEndpoint"));
                if(result.Count>0 && start<=result[result.Count-1].Start)continue;
                result.Add(new ChapterEntry{Title=Chapters.SanitizeTitle(InnerTubeJson.Text(InnerTubeJson.At(item,"title")),result.Count+1),Start=start});
                if(result.Count>=500)break;
            }
            return result;
        }
        // YouTube leaves the time out when it is zero.
        static double Seconds(object watch){
            double value;
            return Double.TryParse(InnerTubeJson.StringAt(watch,"startTimeSeconds"),NumberStyles.Float,CultureInfo.InvariantCulture,out value) && value>0 && value<=31536000?value:0;
        }
        static string Token(Dictionary<string,object> item,string fallback){
            var row=InnerTubeJson.At(item,"continuationItemRenderer");if(row==null)return fallback;
            string token=InnerTubeJson.CommandToken(InnerTubeJson.At(row,"continuationEndpoint"));
            if(token.Length==0)token=InnerTubeJson.CommandToken(InnerTubeJson.At(row,"button","buttonRenderer","command"));
            return token.Length>0?token:fallback;
        }
        // One character stays one character: the positions of the links count them.
        static string Clean(string text){return (text??"").Replace('\r',' ').Replace('\0',' ');}
        static LinkedText Linked(object source,string videoId){
            var map=InnerTubeJson.Map(source);var result=new LinkedText{Text=Clean(Json.Str(map,"content"))};int end=0;
            foreach(var run in Json.Items(map,"commandRuns")){
                int start,length;
                if(!Int32.TryParse(Json.Str(run,"startIndex","0"),out start) || !Int32.TryParse(Json.Str(run,"length"),out length))continue;
                if(start<end || length<=0 || start>result.Text.Length-length)continue;
                var link=Link(InnerTubeJson.At(run,"onTap","innertubeCommand"),videoId);if(link==null)continue;
                // The spaces around a name are not a part of the link.
                while(length>0 && Char.IsWhiteSpace(result.Text[start])){start++;length--;}
                while(length>0 && Char.IsWhiteSpace(result.Text[start+length-1]))length--;
                if(length==0)continue;
                link.Start=start;link.Length=length;result.Links.Add(link);end=start+length;
            }
            return result;
        }
        static TextLink Link(object command,string videoId){
            var watch=InnerTubeJson.At(command,"watchEndpoint");
            if(watch!=null){
                string id=ResumeRules.Key("https://youtu.be/"+InnerTubeJson.StringAt(watch,"videoId"));if(id.Length==0)return null;
                double time=Seconds(watch);
                return new TextLink{Url="https://www.youtube.com/watch?v="+id,Seconds=id==videoId || time>0?time:-1};
            }
            string url=InnerTubeJson.StringAt(command,"urlEndpoint","url");
            if(url.Length==0)url=InnerTubeJson.StringAt(command,"commandMetadata","webCommandMetadata","url");
            url=Address(url);return url.Length==0?null:new TextLink{Url=url};
        }
        // The address itself instead of YouTube's redirect, which records the click. Only web pages can be opened.
        internal static string Address(string url){
            if(String.IsNullOrWhiteSpace(url))return "";
            if(url.StartsWith("/",StringComparison.Ordinal) && !url.StartsWith("//",StringComparison.Ordinal))url="https://www.youtube.com"+url;
            Uri uri;if(!Web(url,out uri))return "";
            if(uri.AbsolutePath=="/redirect" && Regex.IsMatch(uri.Host,@"^(?:www\.|m\.)?youtube\.com$",RegexOptions.IgnoreCase)){
                if(!Web(InnerTubeClient.Query(uri,"q"),out uri))return "";
            }
            return uri.AbsoluteUri;
        }
        static bool Web(string url,out Uri uri){return Uri.TryCreate(url,UriKind.Absolute,out uri) && (uri.Scheme=="https" || uri.Scheme=="http") && uri.UserInfo.Length==0;}
        internal static string Hashtag(string url){
            var match=Regex.Match(url??"",@"^https://www\.youtube\.com/hashtag/([^/?#]+)");
            return match.Success?"#"+Uri.UnescapeDataString(match.Groups[1].Value):"";
        }
        internal static CommentPage Comments(Dictionary<string,object> root,string videoId){
            var texts=new Dictionary<string,Dictionary<string,object>>();
            foreach(var change in Json.Items(InnerTubeJson.Map(InnerTubeJson.At(root,"frameworkUpdates","entityBatchUpdate")),"mutations")){
                var comment=InnerTubeJson.Map(InnerTubeJson.At(change,"payload","commentEntityPayload"));
                string key=Json.Str(comment,"key");if(key.Length>0)texts[key]=comment;
            }
            var page=new CommentPage();bool recognized=false;int threads=0;
            foreach(var part in Json.Items(root,"onResponseReceivedEndpoints"))foreach(string command in new[]{"reloadContinuationItemsCommand","appendContinuationItemsAction"}){
                var body=InnerTubeJson.At(part,command);if(body==null)continue;recognized=true;
                foreach(var item in Json.Items(InnerTubeJson.Map(body),"continuationItems")){
                    var header=InnerTubeJson.At(item,"commentsHeaderRenderer");
                    if(header!=null){page.Count=InnerTubeJson.Text(InnerTubeJson.At(header,"countText"));continue;}
                    page.Continuation=Token(item,page.Continuation);
                    var thread=InnerTubeJson.At(item,"commentThreadRenderer");if(thread==null)continue;threads++;
                    var view=InnerTubeJson.At(thread,"commentViewModel","commentViewModel");
                    Dictionary<string,object> comment;if(!texts.TryGetValue(InnerTubeJson.StringAt(view,"commentKey"),out comment))continue;
                    string replies=InnerTubeJson.StringAt(comment,"toolbar","replyCount").Trim(),likes=InnerTubeJson.StringAt(comment,"toolbar","likeCountNotliked").Trim();
                    page.Items.Add(new VideoComment{
                        Author=Clean(InnerTubeJson.StringAt(comment,"author","displayName")),Time=InnerTubeJson.StringAt(comment,"properties","publishedTime"),
                        Likes=likes=="0"?"":likes,Replies=replies=="0"?"":replies,Pinned=Clean(InnerTubeJson.StringAt(view,"pinnedText")),
                        Text=Linked(InnerTubeJson.At(comment,"properties","content"),videoId)
                    });
                }
            }
            if(!recognized || (threads>0 && page.Items.Count==0))throw InnerTubeException.InvalidResponse();
            return page;
        }
    }
    public sealed partial class InnerTubeClient {
        // Texts for the user are asked for in the language of the window. Lists stay in English, because their dates are parsed.
        Dictionary<string,object> ContextIn(string language){
            var copy=new Dictionary<string,object>(context);
            var client=new Dictionary<string,object>(InnerTubeJson.Map(InnerTubeJson.At(context,"client")));client["hl"]=language;copy["client"]=client;return copy;
        }
        internal Task<VideoDetails> Details(string url,string language,CancellationToken ct){
            string id=ResumeRules.Key(url);if(id.Length==0)throw new ArgumentException(L.T("Paste a YouTube URL or an 11-character video ID."));
            return Operation(ct,null,async token=>VideoPageJson.Details(await Api("next",new Dictionary<string,object>{{"videoId",id},{"context",ContextIn(language)}},token,VideoPageJson.DetailsSkipKeys),id));
        }
        internal Task<CommentPage> Comments(string id,string continuation,string language,CancellationToken ct){
            return Operation(ct,null,async token=>VideoPageJson.Comments(await Api("next",new Dictionary<string,object>{{"continuation",continuation},{"context",ContextIn(language)}},token,VideoPageJson.CommentSkipKeys),id));
        }
    }
}
