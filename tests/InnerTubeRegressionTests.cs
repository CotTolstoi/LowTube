using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using LowTube;

public static class InnerTubeRegressionTests {
    static int count;
    static Dictionary<string,object> Obj(params object[] pairs){var result=new Dictionary<string,object>();for(int i=0;i<pairs.Length;i+=2)result[(string)pairs[i]]=pairs[i+1];return result;}
    static string Encode(object data){return Json.Serializer().Serialize(data);}
    static string Id(string prefix,int n){return prefix+n.ToString("D"+(11-prefix.Length));}
    static object Row(string id){return Obj("playlistVideoRenderer",Obj("videoId",id,"title",Obj("simpleText",id)));}
    static object[] Rows(string prefix,int first,int size){return Enumerable.Range(first,size).Select(n=>Row(Id(prefix,n))).ToArray();}
    static object Command(string token){return Obj("continuationCommand",Obj("token",token));}
    static object Token(string token){return Obj("continuationItemRenderer",Obj("continuationEndpoint",Command(token)));}
    static object Executor(string token){return Obj("commandExecutorCommand",Obj("commands",new object[]{Obj("playlistVotingRefreshPopupCommand",Obj()),Command(token)}));}
    static object Section(params object[] rows){return Obj("itemSectionRenderer",Obj("contents",rows));}
    static object VideoList(params object[] rows){return Section(Obj("playlistVideoListRenderer",Obj("contents",rows)));}
    static object Tab(string url,params object[] sections){
        var tab=Obj("selected",true,"content",Obj("sectionListRenderer",Obj("contents",sections)));
        if(url!=null)tab["endpoint"]=Obj("commandMetadata",Obj("webCommandMetadata",Obj("url",url)));
        return Obj("tabRenderer",tab);
    }
    static string Page(object tab){return Encode(Obj("contents",Obj("twoColumnBrowseResultsRenderer",Obj("tabs",new[]{tab}))));}
    static string Next(params object[] rows){return Encode(Obj("onResponseReceivedActions",new[]{Obj("appendContinuationItemsAction",Obj("continuationItems",rows))}));}
    static string Config(){return "ytcfg.set("+Encode(Obj("INNERTUBE_CLIENT_VERSION","fixture","LOGGED_IN",false))+");";}
    static void Check(bool value,string label){if(!value)throw new Exception(label);count++;Console.WriteLine("PASS: "+label);}
    // Answers browse requests by continuation token ("" is the first page) and records what was asked.
    static InnerTubeClient Client(List<string> asked,Func<string,string> answer){
        return new InnerTubeClient(new Settings(),false,"en",(request,ct)=>{
            if(request.Path.StartsWith("/watch?",StringComparison.Ordinal)){asked.Add(request.Path);return Task.FromResult(answer(request.Path));}
            if(request.Body==null)return Task.FromResult(Config());
            var body=Json.Object(request.Body);
            if(request.Path.Contains("resolve_url"))return Task.FromResult(Encode(Obj("endpoint",Obj("browseEndpoint",Obj("browseId",Json.Str(body,"url"))))));
            string token=Json.Str(body,"continuation");asked.Add(token.Length>0?token:Json.Str(body,"browseId"));return Task.FromResult(answer(token));
        },new InnerTubeBackoff());
    }
    const string List="https://www.youtube.com/playlist?list=PLfixture";
    static Task<PlaylistBatch> Playlist(InnerTubeClient client,int size){return client.Playlist(List,0,size,false,CancellationToken.None,null);}

    static async Task CommandExecutorTokens(){
        var asked=new List<string>();
        var client=Client(asked,token=>token==""?Page(Tab(null,VideoList(Rows("p",0,100).Concat(new[]{Obj("continuationItemRenderer",Obj("continuationEndpoint",Executor("INNER")))}).ToArray()))):
            token=="INNER"?Next(Rows("p",100,30).Concat(new[]{Obj("continuationItemRenderer",Obj("button",Obj("buttonRenderer",Obj("command",Executor("BUTTON")))))}).ToArray()):Next(Rows("p",130,20)));
        var batch=await Playlist(client,150);
        Check(batch.Items.Count==150 && !batch.HasMore && String.Join(",",asked)=="VLPLfixture,INNER,BUTTON","playlist continues through tokens wrapped in commandExecutorCommand");
        var model=InnerTubeJson.Parse(Json.Object(Next(Row(Id("p",0)),Obj("continuationItemViewModel",Obj("continuationCommand",Obj("innertubeCommand",Command("MODEL")))))));
        Check(model.Items.Count==1 && model.Continuation=="MODEL","continuationItemViewModel carries the next page token");
        bool rejected=false;try{InnerTubeJson.Parse(Json.Object(Next(Obj("continuationItemRenderer",Obj("continuationEndpoint",Obj("commandExecutorCommand",Obj("commands",new object[]{Obj("unknownCommand",Obj())})))))));}catch(InnerTubeException){rejected=true;}
        Check(rejected,"an executor without any token is still rejected as a broken continuation");
    }

    static async Task PlaylistOwnsItsToken(){
        var asked=new List<string>();
        var foreign=Section(Obj("videoRenderer",Obj("videoId",Id("r",0),"title",Obj("simpleText","Suggested"))));
        var client=Client(asked,token=>token==""?Page(Tab(null,VideoList(Rows("p",0,100).Concat(new[]{Token("INNER")}).ToArray()),foreign,Token("OUTER"))):
            token=="INNER"?Next(Rows("p",100,50)):Next(foreign));
        var batch=await Playlist(client,200);
        Check(String.Join(",",asked)=="VLPLfixture,INNER","a section after the playlist cannot replace the playlist's own token");
        Check(batch.Items.Count==150 && batch.Items.All(x=>x.Id[0]=='p') && !batch.HasMore,"playlist lists exactly its own entries");

        asked.Clear();
        client=Client(asked,token=>token==""?Page(Tab(null,VideoList(Rows("p",0,10)),Token("OUTER"))):"{\"responseContext\":{}}");
        batch=await Playlist(client,50);
        Check(batch.Items.Count==10 && !batch.HasMore && asked.Count==1,"short playlist opens without requesting the suggestions token");

        Func<string,object> card=id=>Obj("lockupViewModel",Obj("contentType","LOCKUP_CONTENT_TYPE_VIDEO","contentId",id));
        asked.Clear();
        client=Client(asked,token=>token==""?Page(Tab(null,Section(card(Id("p",0)),Token("INNER")),Token("OUTER"))):Next(card(Id(token=="INNER"?"p":"r",1))));
        batch=await Playlist(client,50);
        Check(batch.Items.Count==2 && batch.Items[1].Id==Id("p",1) && asked[1]=="INNER","playlist of lockup cards prefers the token beside its rows");
        asked.Clear();
        var suggestions=Obj("continuationItemViewModel",Obj("continuationCommand",Obj("innertubeCommand",Command("OUTER"))));
        client=Client(asked,token=>token==""?Page(Tab(null,Section(card(Id("p",0)),card(Id("p",1))),suggestions)):"{\"responseContext\":{}}");
        batch=await Playlist(client,25);
        Check(batch.Items.Count==2 && !batch.HasMore && asked.Count==1,"short playlist of lockup cards opens without requesting the suggestions token");
        asked.Clear();
        client=Client(asked,token=>token==""?Page(Tab(null,Section(card(Id("p",0)),Token("INNER")),suggestions)):token=="INNER"?Next(card(Id("p",1))):Next(Obj("lockupViewModel",Obj("contentType","LOCKUP_CONTENT_TYPE_PLAYLIST","contentId","PLstranger"))));
        batch=await Playlist(client,25);
        Check(batch.Items.Count==2 && !batch.HasMore && String.Join(",",asked)=="VLPLfixture,INNER","last page of a lockup playlist adds no suggested playlists");
        var feed=InnerTubeJson.Parse(Json.Object(Page(Tab(null,Section(card(Id("p",0)),Token("INNER")),Section(card(Id("p",1))),Token("OUTER")))));
        Check(feed.Items.Count==2 && feed.Continuation=="OUTER","ordinary feeds keep every section and the outer token");
    }

    const string ChannelId="UCabcdefghijklmnopqrstuv";
    static object Home(string url){
        return Tab(url,Section(
            Obj("videoRenderer",Obj("videoId",Id("h",1),"title",Obj("simpleText","Upload"))),
            Obj("shortsLockupViewModel",Obj("onTap",Obj("innertubeCommand",Obj("reelWatchEndpoint",Obj("videoId",Id("s",1)))))),
            Obj("playlistRenderer",Obj("playlistId","PLhome","title",Obj("simpleText","Playlist")))));
    }
    static async Task<List<Video>> Batch(string kind,Func<string,string> answer){
        var channel=new LocalChannel{Id=ChannelId,Title="Channel"};
        var result=await new Backend(new Settings(),null,Client(new List<string>(),answer)).ChannelBatch(new List<LocalChannel>{channel},kind,0,false,CancellationToken.None,null);
        return result.ContainsKey(ChannelId)?result[ChannelId]:null;
    }
    static async Task MissingChannelTab(){
        foreach(string kind in new[]{"playlist","live","shorts"}){
            var none=await Batch(kind,token=>Page(Home("/@fixture/featured")));
            Check(none!=null && none.Count==0,"channel without the requested tab saves an empty "+kind+" list");
        }
        var rows=await Batch("video",token=>Page(Home("/@fixture")));
        Check(rows.Count==1 && rows[0].Id==Id("h",1) && rows[0].Kind=="video","channel without a Videos tab keeps only the real videos of its Home tab");
        rows=await Batch("live",token=>Page(Tab("/@fixture/streams",Section(Obj("videoRenderer",Obj("videoId",Id("h",1),"title",Obj("simpleText","Stream")))))));
        Check(rows.Count==1 && rows[0].Kind=="live","the requested tab is still accepted by its address");
        rows=await Batch("playlist",token=>Page(Home(null)));
        Check(rows.Count==1 && rows[0].Url=="https://www.youtube.com/playlist?list=PLhome","a tab without an address cannot turn a video into a playlist");
        var client=Client(new List<string>(),token=>Page(Home("/@fixture/featured")));
        var open=await client.BrowsePage("https://www.youtube.com/@fixture/videos",0,25,false,CancellationToken.None,null);
        Check(open.Items.Count==3,"opening a channel without a Videos tab still shows its Home tab");
    }
    static Task OldChannelCache(){
        string directory=Path.Combine(Path.GetTempPath(),"lowtube-feed-regression-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(directory);
        try{
            string path=Path.Combine(directory,"cache.json");
            Func<string,string,string,Video> row=(id,kind,live)=>new Video{Id=id,Title=id,Kind=kind,LiveStatus=live,Url=kind=="playlist" && id.StartsWith("PL",StringComparison.Ordinal)?"https://www.youtube.com/playlist?list="+id:"https://www.youtube.com/watch?v="+id};
            Func<string,Video[],object> entry=(kind,rows)=>Obj("Scope","local","Channel",ChannelId,"Kind",kind,"Depth",2,"Checked",DateTime.UtcNow.Ticks,"Used",1,"End",true,"Rows",rows);
            var brief=row(Id("s",1),"shorts","");brief.Url="https://www.youtube.com/shorts/"+brief.Id;
            Json.Save(path,new[]{
                entry("video",new[]{row(Id("h",1),"video","")}),
                entry("live",new[]{row(Id("h",1),"live",""),row(Id("l",1),"live","was_live")}),
                entry("shorts",new[]{row(Id("h",1),"shorts",""),brief}),
                entry("playlist",new[]{row(Id("h",1),"playlist",""),row("PLgood","playlist","")})});
            var cache=new FeedCache(path);cache.Load();
            Func<string,string> ids=kind=>String.Join(",",cache.Read("local",new[]{ChannelId},kind).Select(x=>x.Id));
            Check(ids("playlist")=="PLgood" && ids("live")==Id("l",1) && ids("shorts")==Id("s",1),"Home videos saved under another kind are removed from an old cache");
            Check(cache.Read("local",new[]{ChannelId},"all").Single(x=>x.Id==Id("h",1)).Kind=="video","the correct video row returns to the All view");
            Check(!cache.End("local",ChannelId,"live") && cache.Depth("local",ChannelId,"live")==0 && cache.End("local",ChannelId,"video") && cache.Depth("local",ChannelId,"video")==2,"only repaired lists are loaded again");
            cache.Add("local",ChannelId,"live",0,new List<Video>{row(Id("l",2),"live","")});
            cache=new FeedCache(path);cache.Load();
            Check(ids("live")==Id("l",1)+","+Id("l",2) || ids("live")==Id("l",2)+","+Id("l",1),"localized live rows without a status survive the next start");
        }finally{Directory.Delete(directory,true);}
        return Task.FromResult(0);
    }

    static async Task MixLinks(){
        string id="CdEpmU9pRaE",link="https://www.youtube.com/watch?v="+id;var asked=new List<string>();
        Func<string,string> watch=path=>path.StartsWith("/watch?",StringComparison.Ordinal)?"ytInitialPlayerResponse = "+Encode(Obj("videoDetails",Obj("videoId",id,"title","Linked","lengthSeconds","90")))+";":Page(Tab(null,VideoList(Row(id))));
        var client=Client(asked,watch);
        var batch=await client.BrowsePage(link+"&list=RD"+id+"&start_radio=1",0,25,false,CancellationToken.None,null);
        Check(batch.Items.Count==1 && batch.Items[0].Id==id && !batch.HasMore && asked.Count==1 && asked[0].StartsWith("/watch?v="+id,StringComparison.Ordinal),"video link copied from a Mix opens the linked video");
        batch=await client.BrowseVisiblePage("https://youtu.be/"+id+"?list=RDMM",0,25,false,"all",CancellationToken.None,null);
        Check(batch.Items.Count==1 && !asked.Any(x=>x.StartsWith("VL",StringComparison.Ordinal)),"filtered lists treat Mix links the same way");
        Check(QueueRules.PlaylistUrl(link+"&list=RD"+id)=="","playing a video from a Mix link queues no unopenable playlist");
        Check(QueueRules.PlaylistUrl(link+"&list=RDCLAK5uy_fixture")=="https://www.youtube.com/playlist?list=RDCLAK5uy_fixture","curated music playlists keep their continuation");
        asked.Clear();string error="";
        try{await client.Playlist("https://www.youtube.com/playlist?list=RD"+id,0,25,false,CancellationToken.None,null);}catch(InvalidOperationException e){error=e.Message;}
        Check(error.Contains("Mix") && asked.Count==0,"a Mix card explains that Mixes cannot be opened as a list");
        batch=await client.Playlist("https://www.youtube.com/playlist?list=RDCLAK5uy_fixture",0,25,false,CancellationToken.None,null);
        Check(batch.Items.Count==1 && asked.Single()=="VLRDCLAK5uy_fixture","curated music playlists still open");
    }

    static object Part(string text){return Obj("text",Obj("content",text));}
    static object Collaborator(string name,string id,string handle){
        return Obj("listItemViewModel",Obj("title",Obj("content",name,"commandRuns",new object[]{Obj("onTap",Obj("innertubeCommand",Obj("browseEndpoint",Obj("browseId",id,"canonicalBaseUrl",handle))))})));
    }
    static object Collaboration(string type,string id){
        var dialog=Obj("dialogViewModel",Obj("customContent",Obj("listViewModel",Obj("listItems",new object[]{Collaborator("Alice",ChannelId,"/@alice"),Collaborator("Bob","UCzyxwvutsrqponmlkjihgfe","/@bob")}))));
        var stack=Obj("avatars",new object[]{Obj("avatarViewModel",Obj("image",Obj("sources",new object[]{Obj("url","https://yt3.ggpht.com/alice","width",68,"height",68)})))},
            "rendererContext",Obj("commandContext",Obj("onTap",Obj("innertubeCommand",Obj("showDialogCommand",Obj("panelLoadingStrategy",Obj("inlineContent",dialog)))))));
        return Obj("lockupViewModel",Obj("contentType",type,"contentId",id,"metadata",Obj("lockupMetadataViewModel",Obj("title",Obj("content","Together"),"image",Obj("avatarStackViewModel",stack),
            "metadata",Obj("contentMetadataViewModel",Obj("metadataRows",new object[]{Obj("metadataParts",new object[]{Part("Alice and Bob")}),Obj("metadataParts",new object[]{Part("1K views"),Part("2 days ago")})}))))));
    }
    static async Task CollaborationCards(){
        var client=Client(new List<string>(),token=>Page(Tab(null,Section(Collaboration("LOCKUP_CONTENT_TYPE_VIDEO",Id("c",1)),Collaboration("LOCKUP_CONTENT_TYPE_PLAYLIST","PLtogether")))));
        var rows=await client.Browse("https://www.youtube.com/@fixture",0,25,false,CancellationToken.None,null);
        Check(rows[0].Channel=="Alice" && rows[0].ChannelId==ChannelId && rows[0].ChannelUrl=="https://www.youtube.com/@alice","video by several channels links to its first channel");
        Check(rows[0].Date=="2 days ago" && rows[0].ChannelAvatarUrl=="https://yt3.ggpht.com/alice","collaboration card keeps its upload age and channel picture");
        Check(rows[1].Kind=="playlist" && rows[1].ChannelId=="","playlist cards are not attributed to a collaborator");
    }

    static object Linked(string text){
        return Obj("text",Obj("content",text,"commandRuns",new object[]{Obj("onTap",Obj("innertubeCommand",Obj("browseEndpoint",Obj("browseId",ChannelId,"canonicalBaseUrl","/@fixture"))))}));
    }
    static object Card(string type,string id,params object[] parts){
        return Obj("lockupViewModel",Obj("contentType","LOCKUP_CONTENT_TYPE_"+type,"contentId",id,"metadata",Obj("lockupMetadataViewModel",Obj("title",Obj("content",id),
            "metadata",Obj("contentMetadataViewModel",Obj("metadataRows",parts.Select(x=>Obj("metadataParts",new object[]{x})).ToArray()))))));
    }
    static Task<List<Video>> Cards(params object[] cards){return Client(new List<string>(),token=>Page(Tab(null,Section(cards)))).Browse("https://www.youtube.com/@fixture",0,25,false,CancellationToken.None,null);}
    static async Task PlaylistCards(){
        var rows=await Cards(
            Card("PLAYLIST","PLsearch",Linked("Real name"),Linked("Playlist"),Part("A long\ndescription"),Part("View full playlist")),
            Card("PLAYLIST","PLtab",Linked("Playlist"),Part("Updated 3 days ago"),Part("View full playlist")),
            Card("VIDEO",Id("v",1),Linked("Playlist"),Part("1K views"),Part("2 days ago")));
        Check(rows[0].Channel=="Real name" && rows[0].ChannelId==ChannelId && rows[0].Date=="","playlist card shows its channel, not its type or description");
        Check(rows[1].Channel=="" && rows[1].ChannelId==ChannelId && rows[1].ChannelUrl=="https://www.youtube.com/@fixture" && rows[1].Date=="Updated 3 days ago","type label is not a channel name, but its link and the update time are kept");
        Check(rows[2].Channel=="Playlist" && rows[2].Date=="2 days ago","video cards are read as before");
    }
    static async Task CourseCards(){
        var rows=await Cards(Card("COURSE","PLcourse",Linked("Real name"),Linked("Course"),Part("View full course")),Card("SHOW","PLshow",Part("View full playlist")),Card("SHOW","SCpaid"),Card("COURSE","ELpaid"));
        Check(String.Join(",",rows.Select(x=>x.Url.Split('=')[1]))=="PLcourse,PLshow" && rows.All(x=>x.Kind=="playlist"),"courses and shows with a playlist ID are listed as playlists");
        Check(rows[0].Channel=="Real name" && rows[0].Date=="" && rows[1].Date=="","course card shows its channel");
    }

    static object Brief(int n){return Obj("shortsLockupViewModel",Obj("onTap",Obj("innertubeCommand",Obj("reelWatchEndpoint",Obj("videoId",Id("s",n))))));}
    static object Found(string id){return Obj("videoRenderer",Obj("videoId",id,"title",Obj("simpleText",id)));}
    static string Results(params object[] rows){return Encode(Obj("contents",Obj("twoColumnSearchResultsRenderer",Obj("primaryContents",Obj("sectionListRenderer",Obj("contents",rows))))));}
    static async Task RepeatedSearchRows(){
        // Every part of the search brings two new videos and the same shelf, which also holds one new Short.
        Func<int,object[]> part=n=>new[]{Found(Id("v",2*n)),Found(Id("v",2*n+1)),Brief(0),Brief(1),Brief(n+2),Token((n+1).ToString())};
        Func<string,string> answer=token=>token==""?Results(part(0)):Next(part(Int32.Parse(token)));
        foreach(string kind in new[]{null,"all","shorts"}){
            var client=Client(new List<string>(),answer);var ids=new List<string>();bool full=true;
            for(int page=0;page<4;page++){
                var batch=kind==null?await client.BrowsePage("ytsearch100:cats",page,10,false,CancellationToken.None,null):await client.BrowseVisiblePage("ytsearch100:cats",page,10,false,kind,CancellationToken.None,null);
                full&=batch.Items.Count==10;ids.AddRange(batch.Items.Select(x=>x.Id));
            }
            Check(full && ids.Distinct().Count()==40 && (kind!="shorts" || ids.All(x=>x[0]=='s')),"search pages repeat no result, filter "+(kind??"none"));
        }
        var hidden=await Client(new List<string>(),token=>token==""?Results(Obj("reelItemRenderer",Obj("videoId",Id("v",1))),Token("1")):Next(Found(Id("v",1)))).BrowseVisiblePage("ytsearch100:cats",0,10,false,"video",CancellationToken.None,null);
        Check(hidden.Items.Count==1,"a row hidden by the filter does not hide a later visible one");
        var asked=new List<string>();
        var stuck=await Client(asked,token=>token==""?Results(part(0)):Next(Brief(0),Brief(1),Token(token+"x"))).BrowsePage("ytsearch100:cats",0,10,false,CancellationToken.None,null);
        Check(stuck.Items.Count==5 && !stuck.HasMore && asked.Count==6,"a search that only repeats itself ends instead of using up the request limit");
        var twice=await Playlist(Client(new List<string>(),token=>Page(Tab(null,VideoList(Row(Id("p",1)),Row(Id("p",2)),Row(Id("p",1)))))),25);
        Check(twice.Items.Count==3,"a playlist keeps a video that it holds twice");
    }

    public static int Main(){
        L.Set("en");int failed=0;
        foreach(var test in new Func<Task>[]{CommandExecutorTokens,PlaylistOwnsItsToken,MissingChannelTab,OldChannelCache,MixLinks,CollaborationCards,PlaylistCards,CourseCards,RepeatedSearchRows}){
            try{test().GetAwaiter().GetResult();}catch(Exception error){failed++;Console.WriteLine("FAIL: "+test.Method.Name+": "+error.Message);}
        }
        if(failed==0)Console.WriteLine("TOTAL: "+count+" InnerTube regression checks passed");
        return failed;
    }
}
