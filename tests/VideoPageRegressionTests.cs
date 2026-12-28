using System;
using System.Collections;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

// "About video", comments and similar videos: offline answers, windows that are never shown on screen.
public static class VideoPageRegressionTests {
    const BindingFlags Any=BindingFlags.Instance|BindingFlags.Static|BindingFlags.Public|BindingFlags.NonPublic;
    const string Id="video000001",Other="video000002",Channel="UC0000000000000000000001";
    static void Check(bool ok,string name){if(!ok)throw new Exception("FAIL: "+name);Console.WriteLine("PASS: "+name);}
    static T Get<T>(object o,string name){return (T)o.GetType().GetField(name,Any).GetValue(o);}
    static void Set(object o,string name,object value){o.GetType().GetField(name,Any).SetValue(o,value);}
    static object Call(object o,string name,params object[] args){return o.GetType().GetMethod(name,Any).Invoke(o,args);}
    static Dictionary<string,object> Obj(params object[] pairs){var result=new Dictionary<string,object>();for(int i=0;i<pairs.Length;i+=2)result[(string)pairs[i]]=pairs[i+1];return result;}
    static object[] Arr(params object[] items){return items;}
    static string Encode(object data){return Json.Serializer().Serialize(data);}
    static Dictionary<string,object> Wire(object data){return Json.Object(Encode(data));}
    static object Text(string text){return Obj("simpleText",text);}
    static object Token(string token){return Obj("continuationItemRenderer",Obj("continuationEndpoint",Obj("continuationCommand",Obj("token",token))));}
    static object Run(int start,int length,object command){return Obj("startIndex",start,"length",length,"onTap",Obj("innertubeCommand",command));}
    static object Watch(string id,int seconds){var w=Obj("videoId",id);if(seconds>0)w["startTimeSeconds"]=seconds;return Obj("watchEndpoint",w);}
    static object Web(string url){return Obj("urlEndpoint",Obj("url",url));}
    static object Page(string url){return Obj("commandMetadata",Obj("webCommandMetadata",Obj("url",url)),"browseEndpoint",Obj("browseId","x"));}
    static object Marker(string title,int seconds){return Obj("macroMarkersListItemRenderer",Obj("title",Text(title),"onTap",Watch(Id,seconds)));}
    static object Markers(string name,params object[] rows){return Obj("engagementPanelSectionListRenderer",Obj("panelIdentifier",name,"content",Obj("macroMarkersListRenderer",Obj("contents",rows))));}
    const string Prefix="\uD83D\uDE00 ";
    static Dictionary<string,object> VideoPage(string text,object[] runs,bool comments=true){
        return Obj("contents",Obj("twoColumnWatchNextResults",Obj("results",Obj("results",Obj("contents",Arr(
            Obj("videoPrimaryInfoRenderer",Obj("title",Obj("runs",Arr(Obj("text","A "),Obj("text","title"))),"dateText",Text("11 Jul 2018"),"viewCount",Obj("videoViewCountRenderer",Obj("viewCount",Text("1,234 views"))))),
            Obj("videoSecondaryInfoRenderer",Obj("owner",Obj("videoOwnerRenderer",Obj("title",Text("Author"),"navigationEndpoint",Obj("browseEndpoint",Obj("browseId",Channel,"canonicalBaseUrl","/@author")))),"attributedDescription",Obj("content",text,"commandRuns",runs))),
            Obj("itemSectionRenderer",Obj("sectionIdentifier","comment-item-section","contents",comments?Arr(Token("COMMENTS")):Arr(Obj("messageRenderer",Obj("text",Text("off"))))))
        ))))),
        "engagementPanels",Arr(Markers("engagement-panel-macro-markers-auto-chapters",Marker("Automatic",0)),Markers("engagement-panel-macro-markers-description-chapters",Marker("Start",0),Marker("Middle",65),Marker("Repeated",65),Marker("End",3700))));
    }
    static string Part(LinkedText text,TextLink link){return text.Text.Substring(link.Start,link.Length);}

    static void Details(){
        string text=Prefix+"0:00 1:05  @friend  https://example.com/a #tag file next\r\nend";
        Func<string,int> at=x=>text.IndexOf(x,StringComparison.Ordinal);
        var page=VideoPage(text,Arr(
            Run(at("0:00"),4,Watch(Id,0)),Run(at("1:05"),4,Watch(Id,65)),Run(at(" @friend"),9,Page("/@friend")),
            Run(at("https"),21,Web("https://www.youtube.com/redirect?event=video_description&redir_token=secret&q=https%3A%2F%2Fexample.com%2Fa&v="+Id)),
            Run(at("#tag"),4,Page("/hashtag/tag")),Run(at("file"),4,Web("file:///C:/Windows/notepad.exe")),Run(at("next"),4,Watch(Other,0)),
            Run(at("end"),400,Web("https://example.com/")),Run(-5,2,Web("https://example.com/")),Run(at("0:00"),4,Web("https://example.com/"))));
        var d=VideoPageJson.Details(Wire(page),Id);
        Check(d.Title=="A title" && d.Channel=="Author" && d.ChannelId==Channel && d.ChannelUrl=="https://www.youtube.com/@author" && d.Views=="1,234 views" && d.Date=="11 Jul 2018","title, channel, views and date");
        Check(d.Description.Text.Length==text.Length && d.Description.Text.IndexOf('\r')<0,"cleaning the text keeps the positions of the links");
        var links=d.Description.Links;
        Check(String.Join("|",links.Select(x=>Part(d.Description,x)))=="0:00|1:05|@friend|https://example.com/a|#tag|next","links stand on their own words, also after an emoji; overlapping and impossible ones are dropped");
        Check(links[0].Seconds==0 && links[1].Seconds==65,"a time link carries its time, zero included");
        Check(links[2].Url=="https://www.youtube.com/@friend" && links[3].Url=="https://example.com/a","an outside link is its own address, not the YouTube redirect");
        Check(VideoPageJson.Hashtag(links[4].Url)=="#tag" && links[5].Seconds==-1 && ResumeRules.Key(links[5].Url)==Other,"hashtags and other videos are recognized");
        foreach(string bad in new[]{"javascript:alert(1)","file:///C:/x.exe","ms-settings:display","//server/share","https://user:pass@example.com/","https://www.youtube.com/redirect?q=file%3A%2F%2F%2Fc%3A%2Fx.exe","https://www.youtube.com/redirect","",null})
            Check(VideoPageJson.Address(bad)=="","not a web page: "+(bad??"null"));
        Check(String.Join("|",d.Chapters.Select(x=>x.Title+x.Start))=="Start0|Middle65|End3700","the author's chapters win over automatic ones, repeated times are dropped");
        Check(d.CommentsToken=="COMMENTS" && VideoPageJson.Details(Wire(VideoPage("",Arr(),false)),Id).CommentsToken=="","turned off comments have no token");
        bool refused=false;try{VideoPageJson.Details(Wire(Obj("contents",Obj())),Id);}catch(InvalidOperationException){refused=true;}
        Check(refused,"a removed video is an error with a text");
    }
    static object Comment(string key,string text,string likes,string replies){
        return Obj("payload",Obj("commentEntityPayload",Obj("key",key,"properties",Obj("content",Obj("content",text,"commandRuns",Arr(Run(0,4,Watch(Id,83)))),"publishedTime","1 year ago"),"author",Obj("displayName","@"+key),"toolbar",Obj("likeCountNotliked",likes,"replyCount",replies))));
    }
    static object Thread(string key,string pinned=null){var view=Obj("commentKey",key);if(pinned!=null)view["pinnedText"]=pinned;return Obj("commentThreadRenderer",Obj("commentViewModel",Obj("commentViewModel",view),"replies",Obj("commentRepliesRenderer",Obj("contents",Arr(Token("REPLIES"))))));}
    static object CommentAnswer(string next,params string[] keys){
        var rows=keys.Select((k,i)=>Thread(k,i==0 && next.Length>0?"Pinned":null)).ToList();if(next.Length>0)rows.Add(Token(next));
        return Obj("onResponseReceivedEndpoints",Arr(Obj("reloadContinuationItemsCommand",Obj("continuationItems",Arr(Obj("commentsHeaderRenderer",Obj("countText",Obj("runs",Arr(Obj("text","3"),Obj("text"," Comments")))))))),
            Obj("appendContinuationItemsAction",Obj("continuationItems",rows.ToArray()))),
            "frameworkUpdates",Obj("entityBatchUpdate",Obj("mutations",keys.Reverse().Select(k=>Comment(k,"1:23 "+k,k=="a"?"5":"0",k=="a"?"2":"")).ToArray())));
    }
    static void Comments(){
        var page=VideoPageJson.Comments(Wire(CommentAnswer("MORE","a","b")),Id);
        Check(String.Join(",",page.Items.Select(x=>x.Author))=="@a,@b" && page.Count=="3 Comments" && page.Continuation=="MORE","comments keep the order of the page and its next token, not the token of replies");
        var a=page.Items[0];Check(a.Likes=="5" && a.Replies=="2" && a.Pinned=="Pinned" && a.Time=="1 year ago" && page.Items[1].Likes=="" && page.Items[1].Pinned=="","likes, replies and the pin; zero likes are not shown");
        Check(a.Text.Links.Count==1 && a.Text.Links[0].Seconds==83,"times in comments are links");
        Check(VideoPageJson.Comments(Wire(CommentAnswer("")),Id).Items.Count==0,"no comments is an empty page");
        foreach(var broken in new object[]{Obj("responseContext",Obj()),Obj("onResponseReceivedEndpoints",Arr(Obj("appendContinuationItemsAction",Obj("continuationItems",Arr(Thread("lost"))))))}){
            bool rejected=false;try{VideoPageJson.Comments(Wire(broken),Id);}catch(InnerTubeException){rejected=true;}Check(rejected,"an unknown comment format is an error, not an empty list");
        }
    }
    static object Card(string id,bool playlist=false){
        return Obj("lockupViewModel",Obj("contentType","LOCKUP_CONTENT_TYPE_"+(playlist?"PLAYLIST":"VIDEO"),"contentId",id,"metadata",Obj("lockupMetadataViewModel",Obj("title",Obj("content","T"+id),
            "image",Obj("decoratedAvatarViewModel",Obj("rendererContext",Obj("commandContext",Obj("onTap",Obj("innertubeCommand",Obj("browseEndpoint",Obj("browseId",Channel))))))),
            "metadata",Obj("contentMetadataViewModel",Obj("metadataRows",Arr(Obj("metadataParts",Arr(Obj("text",Obj("content","Author")))),Obj("metadataParts",Arr(Obj("text",Obj("content","5M")),Obj("text",Obj("content","2w ago")))))))))));
    }
    static readonly List<Dictionary<string,object>> bodies=new List<Dictionary<string,object>>();
    static readonly List<string> paths=new List<string>();
    static InnerTubeClient Client(){
        return new InnerTubeClient(new Settings(),false,"en",(request,ct)=>{
            if(request.Body==null)return Task.FromResult("ytcfg.set({\"INNERTUBE_CLIENT_VERSION\":\"x\",\"LOGGED_IN\":false});");
            var body=Json.Object(request.Body);string token=Json.Str(body,"continuation");lock(bodies){bodies.Add(body);paths.Add(request.Path);}
            if(token=="COMMENTS" || token=="MORE")return Task.FromResult(Encode(CommentAnswer(token=="MORE"?"":"MORE",token=="MORE"?"c":"a")));
            if(token=="NEXT")return Task.FromResult(Encode(Obj("onResponseReceivedEndpoints",Arr(Obj("appendContinuationItemsAction",Obj("continuationItems",Arr(Card("r0000000002"),Card("r0000000003"))))))));
            var page=VideoPage("Text 0:00",Arr(Run(5,4,Watch(Id,0))));
            InnerTubeJson.Map(InnerTubeJson.At(page,"contents","twoColumnWatchNextResults"))["secondaryResults"]=Obj("secondaryResults",Obj("results",Arr(Card("r0000000001"),Card("RDvideo000001",true),Card("PLreal",true),Card("r0000000002"),Token("NEXT"))));
            return Task.FromResult(Encode(page));
        },new InnerTubeBackoff());
    }
    static string Hl(int i){return InnerTubeJson.StringAt(bodies[i],"context","client","hl");}
    static async Task Requests(){
        var client=Client();bodies.Clear();
        var rows=(await client.BrowsePage(":related:"+Id,0,25,false,CancellationToken.None,null)).Items;
        Check(String.Join(",",rows.Select(x=>x.Id))=="r0000000001,PLreal,r0000000002,r0000000003","similar videos: every page once, without repeats and without mixes that cannot be opened");
        Check(rows[0].Channel=="Author" && rows[0].ChannelId==Channel && rows[0].Date=="2w ago","a card without a channel link still names its channel");
        Check(paths.All(x=>x.StartsWith("/youtubei/v1/next?",StringComparison.Ordinal)) && Json.Str(bodies[0],"videoId")==Id && Hl(0)=="en","similar videos come from one endpoint and in English, because dates are parsed");
        bodies.Clear();await client.Details("https://youtu.be/"+Id,"uk",CancellationToken.None);await client.Comments(Id,"COMMENTS","uk",CancellationToken.None);
        Check(bodies.Count==2 && Hl(0)=="uk" && Hl(1)=="uk","texts are asked for in the language of the window, one request each");
        bodies.Clear();await client.BrowsePage(":related:"+Other,0,25,false,CancellationToken.None,null);Check(Hl(0)=="en","the language of a text does not stay for the lists");
        bool refused=false;try{await client.BrowsePage(":related:../x",0,25,false,CancellationToken.None,null);}catch(ArgumentException){refused=true;}Check(refused,"an impossible video ID is not requested");
    }
    static VideoDetails Sample(string id,string token="COMMENTS"){var d=VideoPageJson.Details(Wire(VideoPage(Prefix+"0:00 x",Arr(Run(3,4,Watch(id,0))))),id);d.CommentsToken=token;return d;}
    static Video Row(string id){return new Video{Id=id,Url="https://www.youtube.com/watch?v="+id,Title="T "+id,Duration="1:02"};}
    static async Task Window(){
        var asked=new List<string>();var gates=new Dictionary<string,TaskCompletionSource<VideoDetails>>();CancellationToken last=CancellationToken.None;int comments=0;bool failComments=false;
        var f=new VideoInfoForm(SystemFonts.MessageBoxFont);
        f.LoadDetails=(v,ct)=>{asked.Add(v.Id);last=ct;return (gates[v.Id]=new TaskCompletionSource<VideoDetails>()).Task;};
        f.LoadComments=(id,token,ct)=>{comments++;if(failComments)throw new InvalidOperationException("offline");return Task.FromResult(VideoPageJson.Comments(Wire(CommentAnswer(token=="COMMENTS"?"MORE":"",token=="COMMENTS"?"a":"b")),id));};
        double time=-1;string opened="";f.TimeRequested+=(v,s)=>time=s;f.LinkRequested+=(v,l)=>opened=l.Url;
        var handle=f.Handle;var text=Get<LinkTextBox>(f,"description");var box=Get<LinkTextBox>(f,"comments");foreach(var c in new Control[]{text,box}){var h=c.Handle;}
        var facts=Get<Label>(f,"facts");var tabs=Get<Button[]>(f,"tabs");var retry=Get<Button>(f,"retry");
        f.Open(Row(Id));var first=last;var old=f.Loading;f.Open(Row(Other));
        Check(first.IsCancellationRequested,"choosing another video cancels the request of the previous one");
        gates[Other].SetResult(Sample(Other));await f.Loading;gates[Id].SetResult(Sample(Id));await old;
        Check(Get<VideoDetails>(f,"details").Id==Other && Get<Label>(f,"title").Text=="T "+Other,"a late answer does not replace the newer video");
        Check(facts.Text.Contains("1,234 views") && facts.Text.Contains("1:02") && text.Text==Prefix+"0:00 x","the window shows the facts and the description");
        Check(comments==0,"comments are not requested with the video");
        f.Open(Row(Other));Check(asked.Count==2,"opening the shown video again makes no request");
        Check(text.LinkAtCharacter(3)!=null && text.LinkAtCharacter(2)==null && text.LinkAtCharacter(7)==null,"the link covers exactly its characters");
        text.Select(4,0);Call(text,"OnKeyDown",new KeyEventArgs(Keys.Enter));Check(time==0,"Enter on a time link asks for that time");
        Call(f,"Follow",new TextLink{Url="https://example.com/"});Check(opened=="https://example.com/" && time==0,"another link is passed on");
        f.ShowTab(2);await f.Loading;
        Check(comments==1 && box.Text.StartsWith("@a",StringComparison.Ordinal) && box.Text.Contains("1:23 a"),"the comments tab requests the first page");
        f.ShowTab(0);f.ShowTab(2);Check(comments==1,"returning to the tab makes no request");
        failComments=true;Call(f,"BeginComments");await f.Loading;var more=Get<Button>(f,"more");
        Check(Get<Label>(f,"commentNote").Text=="offline" && more.Enabled && box.Text.Contains("1:23 a"),"a failed page keeps the comments and can be repeated");
        failComments=false;Call(f,"BeginComments");await f.Loading;
        Check(box.Text.IndexOf("@a",StringComparison.Ordinal)<box.Text.IndexOf("@b",StringComparison.Ordinal) && Get<string>(f,"nextComments")=="" && box.Links.Count==2 && box.Text.Substring(box.Links[1].Start,4)=="1:23","the next page is added below with its own links");
        f.ShowTab(2);Theme.Set("dark");
        try{
            box.Select(box.Links[0].Start,1);Check(box.SelectionColor.ToArgb()==Theme.Link.ToArgb() && box.ForeColor.ToArgb()==Theme.Text.ToArgb(),"links keep their own colour in the dark theme");
            Check(!Styled(text),"a theme change does not bring a hidden page back");
        }finally{Theme.Set("light");}
        f.Open(Row(Id));gates[Id].SetException(new InvalidOperationException("no network"));await f.Loading;
        Check(facts.Text=="no network" && box.TextLength==0 && Get<bool>(f,"commentsStarted")==false,"an error is shown in the window and nothing of the previous video stays");
        Call(f,"BeginLoad");gates[Id].SetResult(Sample(Id,""));await f.Loading;f.ShowTab(2);await f.Loading;
        Check(facts.Text.Contains("views") && Get<Label>(f,"commentNote").Text==L.T("Comments are turned off or unavailable."),"the request can be repeated; turned off comments are explained");
        f.Open(Row(Other));var open=last;f.Close();f.Dispose();Check(open.IsCancellationRequested,"closing the window cancels its request");
        gates[Other].SetResult(Sample(Other));await f.Loading;Check(true,"an answer after closing is ignored");
    }
    [System.Runtime.InteropServices.DllImport("user32.dll")]static extern int GetWindowLong(IntPtr h,int index);
    static bool Styled(Control c){return (GetWindowLong(c.Handle,-16)&0x10000000)!=0;}
    static async Task Main_(string folder){
        typeof(Paths).GetField("Data").SetValue(null,folder);Json.Save(Path.Combine(folder,"settings.json"),new Settings());L.Set("en");
        InnerTubeClient.ClearCache();var clients=(IDictionary)typeof(InnerTubeClient).GetField("clients",Any).GetValue(null);clients["en|guest"]=Client();
        using(var form=new MainForm()){
            var handle=form.Handle;Set(form,"initializing",false);
            Call(form,"UpdateMetricsForFont");Call(form,"UpdateMetricsForFont");
            var headers=Get<FlowLayoutPanel>(form,"nav").Controls.OfType<Label>().Where(x=>(x.Tag as string)=="nav-header").ToList();
            Check(headers.Count>0 && headers.All(x=>{try{return x.Font.GetHeight()>0;}catch(ArgumentException){return false;}}),"sidebar headers keep a usable font after the layout is measured again");
            Func<Video,List<string>> menu=v=>{using(var m=form.BuildVideoContextMenu(v))return m.Items.Cast<ToolStripItem>().Select(x=>x.Text).ToList();};
            Check(menu(Row(Id)).Contains("About video") && menu(Row(Id)).Contains("Similar videos"),"the video menu offers both");
            Check(!menu(new Video{Kind="playlist",Url="https://www.youtube.com/playlist?list=PLx"}).Contains("About video"),"a playlist has no video page");
            Check(ListKeys.For(Keys.Control|Keys.I,null)==ListCommand.About,"Ctrl+I opens it for the selected video");
            Set(form,"history",new List<Video>{Row("old00000001")});Call(form,"HistoryView",0);bodies.Clear();
            await (Task)Call(form,"OpenSimilar",Row(Id));
            Check(Get<List<Video>>(form,"displayRows").Count==4 && Get<Label>(form,"feedTitle").Text.StartsWith("Similar videos: T "+Id,StringComparison.Ordinal),"similar videos are an ordinary list");
            Call(form,"GoBack");Check(Get<string>(form,"currentTarget")==":local-history" && Get<List<Video>>(form,"displayRows")[0].Id=="old00000001","Back returns to the list before it");
            var busy=new CancellationTokenSource();Set(form,"operation",busy);bodies.Clear();await (Task)Call(form,"OpenSimilar",Row(Id));
            Check(bodies.Count==0 && Get<string>(form,"currentTarget")==":local-history","nothing is replaced while another operation runs");Set(form,"operation",null);
        }
    }
    [STAThread] public static int Main(){
        string folder=Path.Combine(Path.GetTempPath(),"lowtube-page-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(folder);int result=1;
        Application.SetUnhandledExceptionMode(UnhandledExceptionMode.ThrowException);SynchronizationContext.SetSynchronizationContext(new WindowsFormsSynchronizationContext());
        Func<Task> all=async delegate{try{Details();Comments();await Requests();await Window();await Main_(folder);result=0;}catch(Exception e){Console.WriteLine(e);}Application.ExitThread();};
        SynchronizationContext.Current.Post(delegate{var run=all();},null);Application.Run();
        try{Directory.Delete(folder,true);}catch(IOException){}catch(UnauthorizedAccessException){}
        return result;
    }
}
