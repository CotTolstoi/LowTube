using System;
using System.Collections;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Net;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

// Back and Refresh of the main list: MainForm that is never shown, a disposable profile and an offline catalogue.
public static class ListNavigationRegressionTests {
    const BindingFlags Any=BindingFlags.Instance|BindingFlags.Static|BindingFlags.Public|BindingFlags.NonPublic;
    static string data;static int profiles;
    static void Check(bool ok,string name){
        if(!ok)throw new Exception("FAIL: "+name);
        Console.WriteLine("PASS: "+name);
    }
    static object Field(object o,string name){return o.GetType().GetField(name,Any).GetValue(o);}
    static T Get<T>(object o,string name){return (T)Field(o,name);}
    static void Set(object o,string name,object value){o.GetType().GetField(name,Any).SetValue(o,value);}
    static object Call(object o,string name,params object[] args){return o.GetType().GetMethod(name,Any).Invoke(o,args);}
    static Task Run(object o,string name,params object[] args){return Call(o,name,args) as Task??Task.FromResult(0);}
    static string Channel(int i){return "UC"+i.ToString("0000000000000000000000");}
    static Video Row(int i){string id="old"+i.ToString("00000000");return new Video{Id=id,Url="https://www.youtube.com/watch?v="+id,Title="old "+i,Channel="c1",ChannelId=Channel(1),Kind=i%2==0?"video":"shorts"};}
    static List<Video> Shown(object form){return Get<List<Video>>(form,"displayRows");}
    static string First(object form){return Shown(form).Count==0?"":Shown(form)[0].Id;}
    static string Target(object form){return Get<string>(form,"currentTarget");}
    static string Title(object form){return Get<Label>(form,"feedTitle").Text;}
    static string Status(object form){return Get<Label>(form,"status").Text;}
    static int Entries(object form){return Get<ViewHistory>(form,"backViews").Count;}
    static MainForm Form(Settings settings){
        // The previous window may still be writing its settings.
        string folder=Path.Combine(data,(++profiles).ToString());Directory.CreateDirectory(folder);typeof(Paths).GetField("Data").SetValue(null,folder);
        Json.Save(Path.Combine(folder,"settings.json"),settings);L.Set("en");
        var form=new MainForm();var handle=form.Handle;Set(form,"initializing",false);Set(form,"feedsReady",true);Set(form,"nextFeedRefresh",DateTime.MaxValue);
        Set(form,"history",Enumerable.Range(0,30).Select(Row).ToList());Call(form,"HistoryView",0);
        return form;
    }
    static async Task Idle(object form){for(int i=0;i<3;i++){await Task.Delay(20);while(Field(form,"feedActive")!=null || Field(form,"operation")!=null)await Task.Delay(5);}}
    static async Task Kind(object form,string kind){Get<ComboBox>(form,"contentType").SelectedIndex=Array.IndexOf(ContentFeeds.Kinds,kind);await Idle(form);}
    static async Task Search(object form,string text){Get<TextBox>(form,"search").Text=text;await Run(form,"Search");}

    // Ten rows per response. The first letter of an ID names the generation, so that reloaded rows are recognized.
    static readonly List<string> requests=new List<string>();
    static char generation='a';
    static Func<string,CancellationToken,Task> before=(token,ct)=>Task.FromResult(0);
    static InnerTubeClient Client(bool account=false,Settings settings=null){
        return new InnerTubeClient(settings??new Settings(),account,"en",async (request,ct)=>{
            if(request.Body==null)return "ytcfg.set({\"INNERTUBE_CLIENT_VERSION\":\"x\",\"LOGGED_IN\":"+(account?"true":"false")+"});";
            var body=Json.Object(request.Body);string url=Json.Str(body,"url"),token=Json.Str(body,"continuation");
            if(url.Length>0)return "{\"endpoint\":{\"browseEndpoint\":{\"browseId\":\"channel\"}}}";
            lock(requests)requests.Add(token);
            char made=generation;await before(token,ct);
            int page=token.Length==0?0:Int32.Parse(token);
            string rows=String.Join(",",Enumerable.Range(page*10,10).Select(i=>"{\"videoRenderer\":{\"videoId\":\""+made+"id"+i.ToString("00000000")+"\",\"title\":{\"simpleText\":\"t"+i+"\"},\"publishedTimeText\":{\"simpleText\":\""+(i+1)+" hours ago\"}}}"))+
                ",{\"continuationItemRenderer\":{\"continuationEndpoint\":{\"continuationCommand\":{\"token\":\""+(page+1)+"\"}}}}";
            if(page>0)return "{\"onResponseReceivedActions\":[{\"appendContinuationItemsAction\":{\"continuationItems\":["+rows+"]}}]}";
            return body.ContainsKey("query")?"{\"contents\":{\"twoColumnSearchResultsRenderer\":{\"primaryContents\":{\"sectionListRenderer\":{\"contents\":["+rows+"]}}}}}":"{\"contents\":{\"richGridRenderer\":{\"contents\":["+rows+"]}}}";
        });
    }
    static void Catalogue(Settings account=null){
        requests.Clear();generation='a';before=(token,ct)=>Task.FromResult(0);
        InnerTubeClient.ClearCache();var clients=(IDictionary)typeof(InnerTubeClient).GetField("clients",Any).GetValue(null);
        clients["en|guest"]=clients["any|guest"]=Client();
        if(account!=null)clients["en|"+String.Join("|",new[]{account.Auth,SavedSession.Stamp,BrowserSessions.Browser(account),BrowserSessions.Profile(account),account.CookiesFile,""})]=Client(true,account);
    }
    static Task Offline(string token,CancellationToken ct){throw new InnerTubeException(InnerTubeFailure.Network,"offline fixture");}
    static Task Paused(string token,CancellationToken ct){throw InnerTubeException.Http(429,"600");}

    static void History(){
        Func<string,int,SavedView> view=(target,rows)=>new SavedView{Target=target,Rows=Enumerable.Range(0,rows).Select(Row).ToList()};
        var history=new ViewHistory();
        for(int i=0;i<12;i++)history.Leave(view("ytsearch100:"+i,1),"ytsearch100:"+(i+1));
        Check(history.Count==10 && Enumerable.Range(0,10).Select(i=>history.Back().Target).SequenceEqual(Enumerable.Range(2,10).Reverse().Select(i=>"ytsearch100:"+i)) && history.Back()==null,"ten lists are kept, the newest is returned first");
        history.Leave(view("",3),":ytrec");history.Leave(view("ytsearch100:a",0),":ytrec");
        Check(history.Count==0,"a list without a target or rows is not kept");
        history.Leave(view("ytsearch100:a",1),":ytrec");history.Leave(view(":ytrec",0),"ytsearch100:a");
        Check(history.Count==0,"opening the previous list again after an empty one leaves no step to itself");
        Check(new[]{"live","playlist","shorts"}.All(kind=>ViewHistory.SameList("ytsearch100:a & b",ContentFeeds.QueryTarget("a & b",kind))) && !ViewHistory.SameList("ytsearch100:a","ytsearch100:b"),"content filters of one search are the same list");
        Check(ViewHistory.SameList(ContentFeeds.ChannelTarget(Channel(1),"all"),ContentFeeds.ChannelTarget(Channel(1),"live")) && !ViewHistory.SameList(ContentFeeds.ChannelTarget(Channel(1),"all"),ContentFeeds.ChannelTarget(Channel(2),"all")) && !ViewHistory.SameList(":ytrec",":ythistory"),"tabs of one channel are the same list");
        string link="https://www.youtube.com/results?search_query=a&sp=CAI%253D",playlist="https://www.youtube.com/playlist?list=PLx";
        Check(ViewHistory.SearchText(ContentFeeds.QueryTarget("a+b c","live"))=="a+b c" && ViewHistory.SearchText("ytsearch100:x: y")=="x: y" && ViewHistory.SearchText(link)==link && ViewHistory.SearchText(playlist)==playlist,"the search box gets the text or the link that opens the list");
    }
    static void Keyboard(){
        using(var text=new TextBox())using(var combo=new ComboBox())using(var number=new NumericUpDown())using(var grid=new VideoGrid())using(var button=new Button()){
            Check(new Control[]{text,combo,number,number.Controls[1]}.All(c=>ListKeys.For(Keys.Back,c)==ListCommand.None) && new Control[]{null,grid,button}.All(c=>ListKeys.For(Keys.Back,c)==ListCommand.Back),"Backspace goes back except in text, drop-down and number fields");
            Check(new Control[]{null,text,grid}.All(c=>ListKeys.For(Keys.F5,c)==ListCommand.Reload && ListKeys.For(Keys.Control|Keys.L,c)==ListCommand.Search && ListKeys.For(Keys.Control|Keys.F,c)==ListCommand.Search),"F5, Ctrl+L and Ctrl+F work everywhere");
            Check(new[]{Keys.Alt|Keys.Left,Keys.Alt|Keys.Right,Keys.L,Keys.F,Keys.Control|Keys.Back,Keys.Shift|Keys.F5}.All(k=>ListKeys.For(k,grid)==ListCommand.None),"player shortcuts and other combinations are left alone");
        }
    }
    // Holds the rows of a hidden window off screen, because a control inside a hidden form does not scroll.
    sealed class Host : Form {
        protected override bool ShowWithoutActivation {get{return true;}}
        public Host(Control content){ShowInTaskbar=false;StartPosition=FormStartPosition.Manual;Bounds=new Rectangle(-20000,-20000,900,260);Controls.Add(content);Show();}
    }
    static async Task Restores(){
        foreach(bool cards in new[]{true,false})
        using(var form=Form(new Settings{PageSize=20,CardView=cards}))using(new Host(Get<Panel>(form,"videoHost"))){
            string mode=cards?" (cards)":" (list)";Catalogue();
            Check(!Get<Button>(form,"backButton").Enabled,"Back is disabled without an earlier list"+mode);
            await Search(form,"cats");await Run(form,"ChangePage",1);await Kind(form,"video");await Run(form,"ChangePage",1);
            Check(Entries(form)==1 && First(form)=="aid00000020","pages and content filters of one list are no steps"+mode);
            var grid=Get<VideoGrid>(form,"cards");var list=Get<ListView>(form,"videos");
            string chosen=Shown(form)[12].Url,title=Title(form);
            Call(form,"SelectRenderedVideo",chosen);
            if(cards)grid.AutoScrollPosition=new Point(0,300);else list.TopItem=list.Items[8];
            int scroll=cards?-grid.AutoScrollPosition.Y:list.TopItem.Index;
            if(scroll<=0)throw new Exception("the fixture does not scroll"+mode);
            await Run(form,"OpenChannel",Row(1));
            Check(Entries(form)==2 && Title(form)=="c1 — page 1" && Get<Button>(form,"backButton").Enabled,"another list keeps the search as a step"+mode);
            Get<TextBox>(form,"search").Text="something else";requests.Clear();Set(form,"feedViewVersion",100);
            Get<Button>(form,"backButton").PerformClick();if(Target(form)!="ytsearch100:cats")Call(form,"GoBack"); // A button of a hidden window cannot be clicked.
            Check(Target(form)=="ytsearch100:cats" && Get<int>(form,"page")==1 && Get<bool>(form,"pageHasMore") && Title(form)==title && First(form)=="aid00000020" && Shown(form).Count==20,"Back restores the page and its rows"+mode);
            Check((string)Call(form,"get_ContentKind")=="video" && ((Video)Call(form,"SelectedVideo")).Url==chosen,"Back restores the content filter and the selection"+mode);
            Check((cards?-grid.AutoScrollPosition.Y:list.TopItem.Index)==scroll,"Back restores the scroll position"+mode);
            await Idle(form);
            Check(requests.Count==0 && Get<int>(form,"feedViewVersion")>100,"Back sends no request and drops late results"+mode);
            Check(Get<TextBox>(form,"search").Text=="cats","the search box shows the restored search"+mode);
            await Run(form,"ChangePage",2);
            Check(First(form)=="aid00000040" && Entries(form)==1,"the restored list continues with its next page"+mode);
            Call(form,"GoBack");
            Check(Target(form)==":local-history" && First(form)==Row(0).Id && (string)Call(form,"get_ContentKind")=="all" && Entries(form)==0 && !Get<Button>(form,"backButton").Enabled,"the first list is reached last"+mode);
            Call(form,"GoBack");Check(Target(form)==":local-history" && Shown(form).Count==20,"Back without a step does nothing"+mode);
        }
    }
    static async Task ColumnsChange(){
        using(var form=Form(new Settings{PageSize=30,CardView=true}))using(var host=new Host(Get<Panel>(form,"videoHost"))){
            Catalogue();var grid=Get<VideoGrid>(form,"cards");
            host.Width=1300;grid.AutoScrollPosition=new Point(0,2*Get<int>(grid,"cellHeight"));int top=2*Get<int>(grid,"columns");
            await Search(form,"cats");host.Width=700;Call(form,"GoBack");
            int first=-grid.AutoScrollPosition.Y/Get<int>(grid,"cellHeight")*Get<int>(grid,"columns"),columns=Get<int>(grid,"columns");
            Check(top>=6 && first<=top && first+columns>top,"the same card is on top after the window became narrower");
            await Search(form,"cats");Call(form,"SetView",false);Call(form,"GoBack");
            Check(Get<ListView>(form,"videos").TopItem.Index==first,"the place is kept when cards were changed to a list");
        }
    }
    static async Task Failures(){
        using(var form=Form(new Settings{PageSize=20,DiscoveryTopic="topic"})){
            Catalogue();before=Offline;await Search(form,"cats");
            Check(Entries(form)==0 && Target(form)==":local-history" && Status(form).Contains("offline fixture"),"a search that failed is not a step");
            var started=new TaskCompletionSource<bool>();before=async (token,ct)=>{started.TrySetResult(true);await Task.Delay(30000,ct);};
            var work=Search(form,"cats");await started.Task;
            Call(form,"GoBack");await Run(form,"ReloadList");
            Check(Field(form,"operation")!=null && Target(form)==":local-history","Back and Refresh wait for a running operation");
            Get<CancellationTokenSource>(form,"operation").Cancel();await work;
            Check(Entries(form)==0 && Target(form)==":local-history" && Shown(form).Count==20,"a cancelled search is not a step");

            // The first ten rows are shown while the second response is still loading.
            started=new TaskCompletionSource<bool>();before=async (token,ct)=>{if(token=="1"){started.TrySetResult(true);await Task.Delay(30000,ct);}};
            work=Search(form,"cats");await started.Task;while(Shown(form).Count!=10)await Task.Delay(5);
            Call(form,"GoBack");Check(Target(form)=="ytsearch100:cats","Back waits while the first rows are shown");
            Get<CancellationTokenSource>(form,"operation").Cancel();await work;
            Check(Entries(form)==1,"rows shown before the cancellation replaced one list once");
            Call(form,"GoBack");Check(Target(form)==":local-history" && Shown(form).Count==20,"the list before a cancelled search comes back");

            before=Offline;await Run(form,"Recommendations",0);await Idle(form);
            Check(Target(form)==":guest-recommendations" && Shown(form).Count==0 && Entries(form)==1,"recommendations open before their rows arrive");
            before=(token,ct)=>Task.FromResult(0);await Search(form,"dogs");
            Check(Entries(form)==1,"a list that never got rows is not a step");
            Call(form,"GoBack");Check(Target(form)==":local-history","the last list with rows comes back");

            // A page that arrives late belongs to a list that is no longer shown.
            started=new TaskCompletionSource<bool>();bool block=true;before=async (token,ct)=>{started.TrySetResult(true);while(block)await Task.Delay(5,ct);};
            await Run(form,"Recommendations",0);await started.Task;Call(form,"GoBack");block=false;await Idle(form);
            Check(Target(form)==":local-history" && First(form)==Row(0).Id,"late recommendations do not replace the restored list");
        }
    }
    static async Task ReloadsPages(){
        using(var form=Form(new Settings{PageSize=20})){
            Catalogue();await Search(form,"cats");await Run(form,"ChangePage",1);requests.Clear();
            string chosen=Shown(form)[3].Url;Call(form,"SelectRenderedVideo",chosen);
            await Run(form,"ChangePage",1);Check(requests.Count==0,"the fixture keeps loaded pages in memory");
            Call(form,"SelectRenderedVideo",chosen);

            before=Offline;await Run(form,"ReloadList");
            Check(First(form)=="aid00000020" && Get<int>(form,"page")==1 && ((Video)Call(form,"SelectedVideo")).Url==chosen && Status(form).Contains("offline fixture"),"a failed refresh keeps the rows and the selection and shows the reason");
            var started=new TaskCompletionSource<bool>();before=async (token,ct)=>{if(token=="2"){started.TrySetResult(true);await Task.Delay(30000,ct);}};
            var work=Run(form,"ReloadList");await started.Task;
            Check(First(form)=="aid00000020" && Shown(form).Count==20 && ((Video)Call(form,"SelectedVideo")).Url==chosen,"the old rows stay while the new ones are loading");
            Get<CancellationTokenSource>(form,"operation").Cancel();await work;
            Check(First(form)=="aid00000020" && Status(form)==L.T("Cancelled"),"a cancelled refresh keeps the rows");
            before=(token,ct)=>Task.FromResult(0);requests.Clear();await Run(form,"ChangePage",0);
            Check(First(form)=="aid00000000" && Entries(form)==1,"an unfinished refresh is not used for other pages");
            await Run(form,"ChangePage",1);

            Call(form,"SelectRenderedVideo",chosen);await Run(form,"ReloadList");
            Check(((Video)Call(form,"SelectedVideo")).Url==chosen,"a video that is still listed stays selected");
            Catalogue();await Search(form,"cats");await Run(form,"ChangePage",1);generation='b';requests.Clear();
            Call(form,"SelectRenderedVideo",Shown(form)[3].Url);await Run(form,"ReloadList");
            Check(requests.Count==4 && First(form)=="bid00000020" && Get<int>(form,"page")==1 && Entries(form)==1,"Refresh loads the current page again");
            requests.Clear();await Run(form,"ChangePage",2);
            Check(First(form)=="bid00000040" && String.Join(",",requests)=="4,5","the new list continues with its next page");
            await Run(form,"ChangePage",1);

            before=Paused;await Run(form,"ReloadList");
            before=(token,ct)=>Task.FromResult(0);requests.Clear();await Run(form,"ReloadList");
            Check(requests.Count==0 && First(form)=="bid00000020" && Status(form).Contains("paused"),"Refresh respects the pause after HTTP 429");
        }
        // A deep or thin list needs more requests than one reload may send.
        var client=Client();Catalogue();generation='c';
        await client.BrowseVisiblePage("ytsearch:deep",0,10,false,"video",CancellationToken.None,null);
        before=(token,ct)=>token=="3"?Offline(token,ct):Task.FromResult(0);generation='d';bool failed=false;
        Func<int,Task<PlaylistBatch>> reload=page=>client.BrowseVisiblePage("ytsearch:deep",page,10,false,"video",CancellationToken.None,null,false,null,true);
        try{await reload(4);}catch(InnerTubeException){failed=true;}
        requests.Clear();var saved=await client.BrowseVisiblePage("ytsearch:deep",0,10,false,"video",CancellationToken.None,null);
        Check(failed && requests.Count==0 && saved.Items[0].Id=="cid00000000","a failed reload leaves the pages in memory readable");
        before=(token,ct)=>Task.FromResult(0);var done=await reload(4);
        Check(String.Join(",",requests)=="3,4" && done.Items[0].Id=="did00000040","the next reload continues the interrupted one");
        requests.Clear();generation='e';done=await reload(0);
        Check(requests.Count==1 && done.Items[0].Id=="eid00000000","a reload after a complete one starts again");
    }
    static async Task ReloadsFilterChoice(){
        using(var form=Form(new Settings{PageSize=20})){
            Catalogue();await Search(form,"cats");before=Offline;await Kind(form,"live");
            Check(Target(form)=="ytsearch100:cats","the fixture could not apply the filter");
            before=(token,ct)=>Task.FromResult(0);await Run(form,"ReloadList");
            Check(Target(form)==ContentFeeds.QueryTarget("cats","live") && Entries(form)==1,"Refresh repeats a filter choice that failed");
            // Opening another playlist resets the filter before its request.
            await Run(form,"Browse","https://www.youtube.com/playlist?list=PLone","one",false,0);await Kind(form,"video");
            before=Offline;Set(form,"changingFilters",true);Get<ComboBox>(form,"contentType").SelectedIndex=0;Set(form,"changingFilters",false);
            await Run(form,"Browse","https://www.youtube.com/playlist?list=PLtwo","two",false,0);
            before=(token,ct)=>Task.FromResult(0);generation='b';requests.Clear();await Run(form,"ReloadList");
            Check(requests.Count>0 && Target(form).EndsWith("PLone") && First(form)=="bid00000000","Refresh reloads a playlist after another one could not be opened");
        }
    }
    static async Task ReloadsRecommendations(){
        using(var form=Form(new Settings{PageSize=10,DiscoveryTopic="topic"})){
            Catalogue();await Run(form,"Recommendations",0);await Idle(form);await Run(form,"ChangePage",1);await Idle(form);
            Check(First(form)=="aid00000010","the fixture shows the second recommendation page");
            string chosen=Shown(form)[2].Url;Call(form,"SelectRenderedVideo",chosen);
            before=Offline;await Run(form,"ReloadList");await Idle(form);
            Check(First(form)=="aid00000010" && ((Video)Call(form,"SelectedVideo")).Url==chosen && Status(form).Contains("offline fixture"),"a failed refresh of recommendations keeps the rows and shows the reason");
            var started=new TaskCompletionSource<bool>();bool block=true;generation='b';before=async (token,ct)=>{started.TrySetResult(true);while(block)await Task.Delay(5,ct);};
            await Run(form,"ReloadList");await started.Task;
            Check(First(form)=="aid00000010" && Shown(form).Count==10,"recommendations stay until the new ones arrive");
            block=false;await Idle(form);
            Check(First(form)=="bid00000010" && Get<int>(form,"page")==1 && Entries(form)==1,"Refresh loads the recommendation page again");
            await Run(form,"ChangePage",0);await Idle(form);
            Check(First(form)=="bid00000000","other saved recommendation pages do not mix with the new list");
        }
    }
    static async Task ReloadsSubscriptions(){
        using(var form=Form(new Settings{PageSize=10})){
            Catalogue();LocalFeeds.Save(new List<LocalChannel>{new LocalChannel{Id=Channel(1),Title="c1"}});
            await Search(form,"cats");await Run(form,"SubscriptionView",false,0);await Idle(form);
            Get<TextBox>(form,"search").Text="typed";Call(form,"HistoryView",0);Call(form,"GoBack");
            Check(Target(form)==":local-subscriptions" && Get<TextBox>(form,"search").Text=="typed","Back to subscriptions opened from a search leaves the search box alone");
            Call(form,"ForgetViews",new Predicate<SavedView>(view=>true));Call(form,"HistoryView",0);Call(form,"ForgetViews",new Predicate<SavedView>(view=>true));Get<HashSet<string>>(form,"attemptedFeedKeys").Clear();
            await Kind(form,"video");await Run(form,"SubscriptionView",false,0);await Idle(form);
            Check(First(form)=="aid00000000" && Entries(form)==1,"the fixture shows a local subscription");
            requests.Clear();generation='b';await Run(form,"SubscriptionView",false,0);await Idle(form);
            Check(requests.Count==0,"the fixture does not check a channel twice in a row");
            before=Paused;string chosen=Shown(form)[2].Url;Call(form,"SelectRenderedVideo",chosen);
            await Run(form,"ReloadList");await Idle(form);
            Check(requests.Count==1 && First(form)=="aid00000000" && ((Video)Call(form,"SelectedVideo")).Url==chosen && Status(form).Contains("429"),"a failed refresh of subscriptions keeps the rows and shows the reason");
            Catalogue();generation='b';await Run(form,"ReloadList");await Idle(form);
            Check(requests.Count>0 && Shown(form).Any(v=>v.Id=="bid00000000") && ((Video)Call(form,"SelectedVideo")).Url==chosen,"Refresh loads a recently checked channel again and keeps the selection");
        }
        using(var form=Form(new Settings{Auth="saved",PageSize=10})){
            SavedSession.Save(".youtube.com\tTRUE\t/\tTRUE\t4102444800\tSID\tx\n");Catalogue(Get<Settings>(form,"settings"));
            ContentFeeds.Save(new YouTubeSnapshot{SessionStamp=SavedSession.Stamp,Subscriptions=Enumerable.Range(0,15).Select(i=>{var v=Row(i);v.Date=(i+2)+" days ago";return v;}).ToList()});
            await Run(form,"SubscriptionView",true,0);await Idle(form);
            Check(First(form)==Row(0).Id,"the fixture shows the synchronized list");
            before=Offline;await Run(form,"ReloadList");await Idle(form);
            Check(First(form)==Row(0).Id && Status(form).Contains("offline fixture") && ContentFeeds.Load(Get<Settings>(form,"settings")).Subscriptions.Count==15,"a failed refresh keeps the synchronized list");
            before=(token,ct)=>Task.FromResult(0);requests.Clear();await Run(form,"ReloadList");await Idle(form);
            Check(String.Join(",",requests)==",1" && First(form)=="aid00000000" && Status(form)==L.T("List refreshed.") && ContentFeeds.Load(Get<Settings>(form,"settings")).Subscriptions.Count==15,"Refresh loads the subscription list of the account and does not shorten it");
            Call(form,"HistoryView",0);Check(Entries(form)==2,"the fixture has a step to the account list");
            Call(form,"ForgetAccountViews");Check(Entries(form)==1,"lists of a replaced YouTube session are not offered again");
            await Run(form,"SubscriptionView",true,0);await Idle(form);int steps=Entries(form);
            Call(form,"ForgetAccountViews");Call(form,"HistoryView",0);
            Check(Entries(form)==steps,"the account list on screen is not offered either");
        }
    }
    static async Task Local(){
        using(var form=Form(new Settings{PageSize=20})){
            Catalogue();await Run(form,"ChangePage",1);
            Get<List<Video>>(form,"history").Insert(0,Row(99));Call(form,"SelectRenderedVideo",Row(25).Url);await Run(form,"ReloadList");
            Check(First(form)==Row(19).Id && Get<int>(form,"page")==1 && ((Video)Call(form,"SelectedVideo")).Url==Row(25).Url && requests.Count==0,"Refresh of the local history only reads it again");
            Get<List<Video>>(form,"history").RemoveRange(5,25);await Run(form,"ReloadList");
            Check(Get<int>(form,"page")==0 && Shown(form).Count==6,"a page that no longer exists becomes the last one");
        }
    }
    [DllImport("user32.dll")]static extern bool PostMessage(IntPtr window,int message,IntPtr wParam,IntPtr lParam);
    static async Task MouseAndKeys(){
        using(var form=Form(new Settings{PageSize=20})){
            Catalogue();await Search(form,"cats");await Run(form,"OpenChannel",Row(1));
            var grid=Get<VideoGrid>(form,"cards");Call(form,"SelectRenderedVideo",Shown(form)[2].Url);
            PostMessage(grid.Handle,0x20B,(IntPtr)0x20040,(IntPtr)0);await Task.Delay(50);
            Check(Entries(form)==2,"the forward button is not used for Back");Call(form,"SelectRenderedVideo",Shown(form)[2].Url);
            foreach(int message in new[]{0x20B,0x20C})PostMessage(grid.Handle,message,(IntPtr)0x10020,(IntPtr)0);
            await Task.Delay(50);
            Check(Entries(form)==1 && Target(form)=="ytsearch100:cats","the mouse back button over the cards goes back once");

            Func<Keys,long,bool> press=(keys,flags)=>{var message=Message.Create(form.Handle,0x100,(IntPtr)(int)(keys&Keys.KeyCode),(IntPtr)flags);return (bool)Call(form,"ProcessCmdKey",message,keys);};
            var search=Get<TextBox>(form,"search");search.Text="abc";search.Select(0,0);
            Check(press(Keys.Control|Keys.L,1) && search.SelectionLength==3,"Ctrl+L selects the search text");
            search.Select(0,0);Check(press(Keys.Control|Keys.F,1) && search.SelectionLength==3,"Ctrl+F selects the search text");
            form.ActiveControl=search;
            Check(!press(Keys.Back,1) && Entries(form)==1,"Backspace in the search box edits its text");
            form.ActiveControl=null;
            Check(press(Keys.Back,0x40000001) && Entries(form)==1,"a held Backspace does not run through all lists");
            Check(press(Keys.Back,1) && Entries(form)==0 && Target(form)==":local-history","Backspace goes back");
            Get<List<Video>>(form,"history").Insert(0,Row(99));Check(press(Keys.F5,1) && First(form)==Row(99).Id,"F5 reloads the list");
            await Search(form,"cats");Set(form,"feedModal",true);
            Check(!press(Keys.Back,1) && Entries(form)==1,"keys do nothing while a dialog is open");Set(form,"feedModal",false);
        }
    }
    static async Task Everything(){
        History();Keyboard();
        await Restores();
        await ColumnsChange();
        await Failures();
        await ReloadsPages();
        await ReloadsFilterChoice();
        await ReloadsRecommendations();
        await ReloadsSubscriptions();
        await Local();
        await MouseAndKeys();
    }
    [STAThread] public static int Main(){
        data=Path.Combine(Path.GetTempPath(),"lowtube-navigation-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(data);
        typeof(Paths).GetField("Data").SetValue(null,data);WebRequest.DefaultWebProxy=new WebProxy("http://127.0.0.1:9");
        int code=1;
        try{
            if(Paths.Data!=data)throw new Exception("profile is not isolated");
            Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
            Exception failure=null;Application.ThreadException+=(sender,e)=>{failure=e.Exception;Application.ExitThread();};
            var start=new System.Windows.Forms.Timer{Interval=1};
            start.Tick+=async delegate{start.Stop();try{await Everything();}catch(Exception e){failure=e;}Application.ExitThread();};
            start.Start();Application.Run();if(failure!=null)throw failure;code=0;
        }catch(Exception e){Console.WriteLine(e);}
        finally{try{Directory.Delete(data,true);}catch(IOException){}}
        return code;
    }
}
