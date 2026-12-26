using System;
using System.Collections;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

// Hidden MainForm on a disposable profile with an offline catalogue transport.
public static class FeedViewRegressionTests {
    const BindingFlags Any=BindingFlags.Instance|BindingFlags.Static|BindingFlags.Public|BindingFlags.NonPublic;
    static string data;
    static void Check(bool ok,string name){
        if(!ok)throw new Exception("FAIL: "+name);
        Console.WriteLine("PASS: "+name);
    }
    static object Field(object o,string name){return o.GetType().GetField(name,Any).GetValue(o);}
    static void Set(object o,string name,object value){var f=o.GetType().GetField(name,Any);if(f!=null)f.SetValue(o,value);}
    static object Call(object o,string name,params object[] args){return o.GetType().GetMethod(name,Any).Invoke(o,args);}
    static Task Run(object o,string name,params object[] args){return Call(o,name,args) as Task??Task.FromResult(0);}
    static string Channel(int i){return "UC"+i.ToString("0000000000000000000000");}
    static Video Row(int i,int channel){string id="vid"+i.ToString("00000000");return new Video{Id=id,Url="https://www.youtube.com/watch?v="+id,Title="v"+i,Channel="c"+channel,ChannelId=Channel(channel)};}
    static List<Video> Shown(object form){return (List<Video>)Field(form,"displayRows");}
    static string Status(object form){return ((Label)Field(form,"status")).Text;}
    static MainForm Form(Settings settings){
        foreach(string file in Directory.GetFiles(data))File.Delete(file);
        Json.Save(Path.Combine(data,"settings.json"),settings);
        var form=new MainForm();var handle=form.Handle;Set(form,"initializing",false);Set(form,"feedsReady",true);return form;
    }
    // The stamp is the modification time of this file; its content is never read here.
    static string Session(int day){
        string path=Path.Combine(data,"youtube-session.bin");if(!File.Exists(path))File.WriteAllBytes(path,new byte[]{1});
        File.SetLastWriteTimeUtc(path,new DateTime(2026,1,day,0,0,0,DateTimeKind.Utc));return SavedSession.Stamp;
    }
    static List<LocalChannel> Channels(int count){return Enumerable.Range(0,count).Select(i=>new LocalChannel{Id=Channel(i),Title="c"+i}).ToList();}

    static async Task SessionRefresh(){
        using(var form=Form(new Settings{Auth="saved"})){
            string before=Session(1);
            ContentFeeds.Save(new YouTubeSnapshot{SessionStamp=before,Channels=Channels(25),Subscriptions=Enumerable.Range(100,5).Select(i=>Row(i,1)).ToList()});
            string old=(string)Call(form,"FeedScope",true);
            var cache=(FeedCache)Field(form,"feedCache");cache.Add(old,Channel(0),"video",0,Enumerable.Range(0,20).Select(i=>Row(i,0)).ToList(),false);
            Call(form,"QueueFeedRefresh");Call(form,"QueueMissingDates",new List<Video>{Row(0,0)},old,3);
            var jobs=(IList)Field(form,"feedJobs");int queued=jobs.Count;
            string after=Session(2);Set(form,"sessionBeforeRefresh",before);Set(form,"sessionAfterRefresh",after);
            await Run(form,"QueueSessionRefreshSync");

            Check(ContentFeeds.Load().Channels.Count==25,"renewed cookies keep the synchronized channel list");
            var order=jobs.Cast<object>().OrderBy(j=>(int)Field(j,"Priority")).ToList();
            Check(((string)Field(order[0],"Key")).StartsWith("session-refresh:",StringComparison.Ordinal),"the list download runs before queued channel work");
            Check(order.All(j=>!((string)Field(j,"Key")).Contains(old)) && jobs.Count==queued,"no queued job is left for the replaced session, and channel jobs move to the new one");
            Set(form,"currentTarget",":youtube-subscriptions");await Run(form,"DisplaySubscriptionCache",false);
            Check(Shown(form).Count>=20,"saved videos stay visible after the refresh");
            await Run(form,"SubscriptionView",true,0);
            Check(!Status(form).StartsWith("Synchronize to import",StringComparison.Ordinal),"opening subscriptions does not ask to synchronize again");

            while(Field(form,"feedActive")!=null)await Task.Delay(5);
            string third=Session(3);Set(form,"sessionBeforeRefresh","another session");Set(form,"sessionAfterRefresh",third);
            await Run(form,"QueueSessionRefreshSync");
            Check(ContentFeeds.Load().Channels.Count==0 && !jobs.Cast<object>().Any(j=>(bool)Field(j,"Account")),"a list saved for a different session is not adopted");

            Set(form,"currentTarget",":local-history");jobs.Clear();Call(form,"QueueChannels",Channels(25),true,"all",0,2,true);
            Session(4);Set(form,"nextFeedJob",DateTime.MinValue);await Run(form,"RunFeedJob");
            var budget=(FeedWorkBudget)Field(form,"feedBudget");
            Check(jobs.Count==0 && (int)Field(budget,"starts")==0,"work of a replaced session does not use the background allowance");
        }
    }
    // Offline catalogue: ten results per page. Requests are recorded.
    static readonly List<string> requests=new List<string>();
    static Func<int,CancellationToken,Task> beforePage=(number,ct)=>Task.FromResult(0);
    static void Catalogue(Settings account=null){
        Func<int,string> rows=page=>String.Join(",",Enumerable.Range(page*10,10).Select(i=>"{\"videoRenderer\":{\"videoId\":\"vid"+i.ToString("00000000")+"\",\"title\":{\"simpleText\":\"t\"}}}"))+
            ",{\"continuationItemRenderer\":{\"continuationEndpoint\":{\"continuationCommand\":{\"token\":\""+(page+1)+"\"}}}}";
        var client=new InnerTubeClient(account??new Settings(),account!=null,"en",async (request,ct)=>{
            if(request.Body==null)return "ytcfg.set({\"INNERTUBE_CLIENT_VERSION\":\"x\",\"LOGGED_IN\":"+(account==null?"false":"true")+"});";
            requests.Add(request.Body);
            var body=Json.Object(request.Body);string token=Json.Str(body,"continuation");
            if(token.Length==0 && account!=null){await beforePage(0,ct);return "{\"contents\":{\"richGridRenderer\":{\"contents\":["+rows(0)+"]}}}";}
            if(token.Length==0)return "{\"contents\":{\"twoColumnSearchResultsRenderer\":{\"primaryContents\":{\"sectionListRenderer\":{\"contents\":["+rows(0)+"]}}}}}";
            await beforePage(Int32.Parse(token),ct);
            return "{\"onResponseReceivedActions\":[{\"appendContinuationItemsAction\":{\"continuationItems\":["+rows(Int32.Parse(token))+"]}}]}";
        });
        requests.Clear();InnerTubeClient.ClearCache();var clients=(IDictionary)typeof(InnerTubeClient).GetField("clients",Any).GetValue(null);
        clients["en|guest"]=clients["any|guest"]=client;
        if(account!=null)clients["en|"+String.Join("|",new[]{account.Auth,SavedSession.Stamp,BrowserSessions.Browser(account),BrowserSessions.Profile(account),account.CookiesFile,""})]=client;
    }
    static async Task Idle(object form){for(int i=0;i<3;i++){await Task.Delay(20);while(Field(form,"feedActive")!=null)await Task.Delay(5);}}
    static async Task Topics(){
        foreach(string topic in new[]{"https://example.com/news","https:","https://www.youtube.com/watch?v=abcdefghijk","cats"})
        using(var form=Form(new Settings{DiscoveryTopic=topic,PageSize=10})){
            Catalogue();
            var button=((Dictionary<Button,string>)Field(form,"navTargets")).First(x=>x.Value==":guest-recommendations").Key;
            typeof(Button).GetMethod("OnClick",Any).Invoke(button,new object[]{EventArgs.Empty});await Idle(form);
            Check(Shown(form).Count==10 && requests.Count>0 && requests[0].Contains(Json.Serializer().Serialize(topic).Trim('"')),"topic '"+topic+"' is searched as text");
        }
        Check(ContentFeeds.QueryTarget("https://a b","live")=="https://www.youtube.com/results?search_query=https%3A%2F%2Fa%20b&sp=EgJAAQ%3D%3D" && ContentFeeds.QueryTarget("cats","shorts")=="ytsearch100:cats","playlist and live topics stay a search on youtube.com");
        Check(ContentFeeds.SearchTarget(" cats ","playlist")=="https://www.youtube.com/results?search_query=cats&sp=EgIQAw%3D%3D" && ContentFeeds.SearchTarget("https://youtu.be/abcdefghijk","all").StartsWith("https://youtu.be/",StringComparison.Ordinal),"links typed into the search box still open as links");
    }
    static async Task Synchronized(){
        using(var form=Form(new Settings{Auth="saved",PageSize=25})){
            string stamp=Session(1),scope=(string)Call(form,"FeedScope",true);
            var rows=Enumerable.Range(0,30).Select(i=>Row(i,i%5)).ToList();
            for(int i=0;i<30;i++)rows[i].Date=(i+1)+" hours ago";
            rows[3].ChannelId="";rows[4].Kind="shorts";rows[5].ChannelId=Channel(77);
            ContentFeeds.Save(new YouTubeSnapshot{SessionStamp=stamp,Channels=Channels(5),Subscriptions=rows});
            Set(form,"currentTarget",":youtube-subscriptions");Call(form,"ConfigureChannels",Channels(5));
            await Run(form,"DisplaySubscriptionCache",false);
            Check(Shown(form).Count==25 && (bool)Field(form,"pageHasMore"),"the synchronized list survives a finished background batch");
            Check(Shown(form).Any(v=>v.Id==rows[3].Id) && Shown(form).All(v=>v.Id!=rows[5].Id),"rows of removed channels are left out, rows without a channel stay");
            await Run(form,"DisplaySubscriptionCache",true);
            Check(((IList)Field(form,"feedJobs")).Cast<object>().Count(j=>(bool)Field(j,"Account"))==20,"synchronized rows do not suppress loading of the channels");
            var fresh=Row(500,2);fresh.Date="5 minutes ago";
            ((FeedCache)Field(form,"feedCache")).Add(scope,Channel(2),"video",0,new List<Video>{fresh,Row(2,2)},false);
            await Run(form,"DisplaySubscriptionCache",false);
            Check(Shown(form)[0].Id==fresh.Id && Shown(form).Count(v=>v.Id==rows[2].Id)==1,"channel results are merged into the synchronized list without duplicates");
            var type=(ComboBox)Field(form,"contentType");Set(form,"changingFilters",true);type.SelectedIndex=2;Set(form,"changingFilters",false);
            await Run(form,"DisplaySubscriptionCache",false);
            Check(Shown(form).Count==1 && Shown(form)[0].Id==rows[4].Id,"the content filter applies to synchronized rows");
        }
    }
    static async Task InterruptedNext(){
        using(var form=Form(new Settings{DiscoveryTopic="cats",PageSize=10})){
            Catalogue();var gate=new TaskCompletionSource<bool>();bool block=true;
            try{
                await Run(form,"RecommendationView",false,0);await Idle(form);
                await Run(form,"RunFeedJob");Check((int)Field(form,"page")==0 && Shown(form).Count==10,"first recommendation page is loaded");
                ((RecommendationCache)Field(form,"recommendationCache")).Clear();((IList)Field(form,"feedJobs")).Clear();
                Catalogue();beforePage=async (number,ct)=>{if(block && number==1){gate.TrySetResult(true);await Task.Delay(30000,ct);}};
                await Run(form,"ChangePage",1);await gate.Task;
                // Starting a video pauses feeds in the same way.
                await Run(form,"PauseFeeds");Check((int)Field(form,"page")==0,"interrupted request leaves the current page open");
                block=false;Set(form,"nextFeedJob",DateTime.MinValue);await Run(form,"RunFeedJob");
                Check((int)Field(form,"page")==1 && Shown(form).Count==10 && Shown(form)[0].Id=="vid00000010","the page requested with Next opens when the interrupted job is repeated");
                Check(!Status(form).StartsWith("Loading",StringComparison.Ordinal),"the status line does not keep saying that the page is loading");

                block=true;gate=new TaskCompletionSource<bool>();beforePage=async (number,ct)=>{gate.TrySetResult(true);while(block)await Task.Delay(5,ct);};
                await Run(form,"ChangePage",2);await gate.Task;((Settings)Field(form,"settings")).DiscoveryTopic="dogs";block=false;await Idle(form);
                Check((int)Field(form,"pendingRecommendationPage")==-1 && (int)Field(form,"page")==1,"a page for changed settings is dropped together with its pending mark");
            }finally{beforePage=(number,ct)=>Task.FromResult(0);}
        }
    }
    // The startup refresh saves renewed cookies while a recommendation page is still loading.
    static async Task RenewedRecommendations(){
        var gate=new TaskCompletionSource<bool>();bool block=false;
        beforePage=async (number,ct)=>{gate.TrySetResult(true);while(block)await Task.Delay(5,ct);};
        try{
            foreach(bool next in new[]{false,true})using(var form=Form(new Settings{Auth="saved",PageSize=10})){
                string name=next?"the page requested with Next":"the first recommendation page";
                SavedSession.Save(".youtube.com\tTRUE\t/\tTRUE\t4102444800\tSID\tx\n");string before=Session(1);Catalogue((Settings)Field(form,"settings"));
                Set(form,"nextFeedRefresh",DateTime.MaxValue);
                if(next){await Run(form,"RecommendationView",true,0);await Idle(form);((IList)Field(form,"feedJobs")).Clear();if(Shown(form).Count!=10)throw new Exception("fixture page was not loaded: "+Status(form));}
                gate=new TaskCompletionSource<bool>();block=true;
                if(next)await Run(form,"ChangePage",1);else await Run(form,"RecommendationView",true,0);
                await gate.Task;int asked=requests.Count;
                string after=Session(2);Set(form,"sessionBeforeRefresh",before);Set(form,"sessionAfterRefresh",after);
                var sync=Run(form,"QueueSessionRefreshSync");block=false;await sync;await Idle(form);
                Check((int)Field(form,"page")==(next?1:0) && Shown(form).Count==10 && Shown(form)[0].Id==(next?"vid00000010":"vid00000000"),name+" opens although the session was renewed meanwhile");
                Check(!Status(form).StartsWith("Loading",StringComparison.Ordinal) && (int)Field(form,"pendingRecommendationPage")==-1,name+" does not stay marked as loading");
                Check(requests.Count==asked && ((HashSet<string>)Field(form,"runningFeedKeys")).Count==0,name+" is not requested twice");
                Check(((IList)Field(form,"feedJobs")).Cast<object>().Select(j=>(string)Field(j,"Key")).Where(k=>k.StartsWith("rec:",StringComparison.Ordinal)).All(k=>k.StartsWith("rec:"+(string)Call(form,"FeedScope",true)+"|",StringComparison.Ordinal)),name+" leaves no work for the replaced session");
            }
            // Another session is not a renewal: its result must still be dropped.
            using(var form=Form(new Settings{Auth="saved",PageSize=10})){
                SavedSession.Save(".youtube.com\tTRUE\t/\tTRUE\t4102444800\tSID\tx\n");Session(1);Catalogue((Settings)Field(form,"settings"));
                gate=new TaskCompletionSource<bool>();block=true;await Run(form,"RecommendationView",true,0);await gate.Task;
                string after=Session(2);Set(form,"sessionBeforeRefresh","another session");Set(form,"sessionAfterRefresh",after);
                var sync=Run(form,"QueueSessionRefreshSync");block=false;await sync;await Idle(form);
                Check(Shown(form).Count==0,"recommendations of a different session are not shown");
            }
        }finally{beforePage=(number,ct)=>Task.FromResult(0);}
    }
    // Every tab of the offline channel lists its own kind; the requested tabs are recorded.
    static void ChannelCatalogue(){
        var client=new InnerTubeClient(new Settings(),false,"en",(request,ct)=>{
            if(request.Body==null)return Task.FromResult("ytcfg.set({\"INNERTUBE_CLIENT_VERSION\":\"x\",\"LOGGED_IN\":false});");
            var body=Json.Object(request.Body);string url=Json.Str(body,"url"),tab=Json.Str(body,"browseId");
            if(url.Length>0)return Task.FromResult("{\"endpoint\":{\"browseEndpoint\":{\"browseId\":\""+url.Substring(url.LastIndexOf('/')+1)+"\"}}}");
            requests.Add(tab);
            string row=tab=="shorts"?"{\"shortsLockupViewModel\":{\"onTap\":{\"innertubeCommand\":{\"reelWatchEndpoint\":{\"videoId\":\"vid00000001\"}}}}}":
                tab=="playlists"?"{\"playlistRenderer\":{\"playlistId\":\"PLfixture\"}}":"{\"videoRenderer\":{\"videoId\":\"vid00000002\""+(tab=="streams"?",\"publishedTimeText\":{\"simpleText\":\"Streamed 2 days ago\"}":"")+"}}";
            return Task.FromResult("{\"contents\":{\"richGridRenderer\":{\"contents\":["+row+"]}}}");
        });
        requests.Clear();InnerTubeClient.ClearCache();((IDictionary)typeof(InnerTubeClient).GetField("clients",Any).GetValue(null))["en|guest"]=client;
    }
    static async Task ChannelFilter(){
        using(var form=Form(new Settings{PageSize=10})){
            var type=(ComboBox)Field(form,"contentType");
            Func<string,Task<List<Video>>> choose=async kind=>{
                requests.Clear();type.SelectedIndex=Array.IndexOf(ContentFeeds.Kinds,kind);while(Field(form,"operation")!=null)await Task.Delay(5);
                return (List<Video>)Field(form,"filteredRows");
            };
            ChannelCatalogue();await Run(form,"OpenChannel",Row(1,1));
            foreach(string kind in new[]{"shorts","live","playlist"}){
                var rows=await choose(kind);
                Check(rows.Count==1 && rows[0].Kind==kind && (string)Field(form,"currentTarget")==ContentFeeds.ChannelTarget(Channel(1),kind) && requests.Count==1,"the "+kind+" filter opens that tab of the channel");
                Check(((Label)Field(form,"feedTitle")).Text=="c1 — page 1","the channel name stays in the title, filter "+kind);
            }
            Check((await choose("video")).Count==1 && requests.Single()=="videos" && (await choose("all")).Count==1 && requests.Count==0,"videos and all content share the Videos tab");
            await Run(form,"Browse","https://www.youtube.com/@fixture",L.T("Search results"),false,0);
            Check((await choose("playlist")).Count==1 && requests.Single()=="playlists" && (string)Field(form,"currentTarget")=="https://www.youtube.com/@fixture/playlists","a channel link from the search box is filtered in the same way");
        }
        foreach(string page in new[]{"https://www.youtube.com/@Назва","https://www.youtube.com/c/name","https://www.youtube.com/user/name"})
            Check(ContentFeeds.ChannelTab(page,"live")==page+"/streams" && ContentFeeds.ChannelTab(page+"/featured?view=0","shorts")==page+"/shorts","channel tabs of "+page);
        Check(new[]{null,"","ytsearch100:https://www.youtube.com/@name",":ytrec","https://www.youtube.com/playlist?list=PLx","https://www.youtube.com/results?search_query=x","https://www.youtube.com/@name/search?query=x"}.All(x=>ContentFeeds.ChannelTab(x,"shorts")==""),"searches, playlists and feeds are not channel pages");
    }
    static async Task Everything(){
        await ChannelFilter();
        await RenewedRecommendations();
        await InterruptedNext();
        await SessionRefresh();
        await Synchronized();
        await Topics();
    }
    [STAThread] public static int Main(){
        data=Path.Combine(Path.GetTempPath(),"lowtube-views-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(data);
        typeof(Paths).GetField("Data").SetValue(null,data);WebRequest.DefaultWebProxy=new WebProxy("http://127.0.0.1:9");
        int code=1;
        try{
            if(Paths.Data!=data)throw new Exception("profile is not isolated");
            L.Set("en");Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
            Exception failure=null;Application.ThreadException+=(sender,e)=>{failure=e.Exception;Application.ExitThread();};
            var start=new System.Windows.Forms.Timer{Interval=1};
            start.Tick+=async delegate{start.Stop();try{await Everything();}catch(Exception e){failure=e;}Application.ExitThread();};
            start.Start();Application.Run();if(failure!=null)throw failure;code=0;
        }catch(Exception e){Console.WriteLine(e);}
        finally{Directory.Delete(data,true);}
        return code;
    }
}
