using System;
using System.Collections.Generic;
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
        var feed=InnerTubeJson.Parse(Json.Object(Page(Tab(null,Section(card(Id("p",0)),Token("INNER")),Section(card(Id("p",1))),Token("OUTER")))));
        Check(feed.Items.Count==2 && feed.Continuation=="OUTER","ordinary feeds keep every section and the outer token");
    }

    public static int Main(){
        L.Set("en");int failed=0;
        foreach(var test in new Func<Task>[]{CommandExecutorTokens,PlaylistOwnsItsToken}){
            try{test().GetAwaiter().GetResult();}catch(Exception error){failed++;Console.WriteLine("FAIL: "+test.Method.Name+": "+error.Message);}
        }
        if(failed==0)Console.WriteLine("TOTAL: "+count+" InnerTube regression checks passed");
        return failed;
    }
}
