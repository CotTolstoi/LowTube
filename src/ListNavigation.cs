using System;
using System.Collections.Generic;
using System.Drawing;
using System.Linq;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
namespace LowTube {
    // A list as it was on screen. Kept in memory only.
    internal sealed class SavedView {
        public string Target="",Label="",Title="",Kind="all",Channel="",Selected;
        public bool Account,More;
        public int Page,TopIndex,TopOffset;
        public List<Video> Rows=new List<Video>();
    }
    internal sealed class ViewHistory {
        public const int Limit=10;
        readonly List<SavedView> views=new List<SavedView>();
        public int Count {get{return views.Count;}}
        // Pages, content filters and channel tabs belong to one list.
        public static bool SameList(string left,string right){return Identity(left)==Identity(right);}
        static string Identity(string target){
            string query=Query(target),channel=query==null?ContentFeeds.ChannelTab(target,"all"):"";
            return query!=null?"search:"+query:channel.Length>0?channel:target??"";
        }
        static string Query(string target){
            var search=Regex.Match(target??"",@"^ytsearch\d*:(.*)$",RegexOptions.Singleline);Uri uri;
            return search.Success?search.Groups[1].Value:Uri.TryCreate(target,UriKind.Absolute,out uri) && uri.AbsolutePath=="/results"?InnerTubeClient.Query(uri,"search_query"):null;
        }
        // What the search box has to contain to open this target again.
        public static string SearchText(string target){
            string query=Query(target);
            return query!=null && ContentFeeds.Kinds.Any(kind=>ContentFeeds.QueryTarget(query,kind)==target)?query:target;
        }
        // Called when the list "next" takes the place of the shown one.
        public void Leave(SavedView shown,string next){
            if(shown.Target.Length==0 || SameList(shown.Target,next))return;
            if(shown.Rows.Count>0){views.Add(shown);if(views.Count>Limit)views.RemoveAt(0);}
            // Nothing was loaded, so this step does not count: do not offer the list that is opened again.
            else if(views.Count>0 && SameList(views[views.Count-1].Target,next))views.RemoveAt(views.Count-1);
        }
        public SavedView Back(){
            if(views.Count==0)return null;
            var last=views[views.Count-1];views.RemoveAt(views.Count-1);return last;
        }
        public void Forget(Predicate<SavedView> match){views.RemoveAll(match);}
    }
    internal enum ListCommand { None,Back,Reload,Search,About }
    internal static class ListKeys {
        public static ListCommand For(Keys keys,Control focused){
            if(keys==(Keys.Control|Keys.L) || keys==(Keys.Control|Keys.F))return ListCommand.Search;
            if(keys==(Keys.Control|Keys.I))return ListCommand.About;
            if(keys==Keys.F5)return ListCommand.Reload;
            if(keys!=Keys.Back)return ListCommand.None;
            for(Control c=focused;c!=null;c=c.Parent)if(c is TextBoxBase || c is ComboBox || c is UpDownBase)return ListCommand.None;
            return ListCommand.Back;
        }
    }
    public sealed partial class MainForm {
        readonly ViewHistory backViews=new ViewHistory();
        TableLayoutPanel feedBar;
        Button backButton,reloadButton;
        string shownKind="all",shownChannel=""; // The filters of the rows on screen; a choice that failed to load differs.
        bool restoringView,otherAccountShown;
        Control BuildFeedBar(){
            feedBar=new TableLayoutPanel{Dock=DockStyle.Fill,ColumnCount=3,RowCount=1,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,Margin=Padding.Empty};
            feedBar.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));feedBar.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));feedBar.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
            feedBar.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            backButton=Button(L.T("Back"),GoBack,true);SetCompactTip(backButton,"Back to the previous list (Backspace)");
            reloadButton=Button(L.T("Refresh"),RunReload,true);SetCompactTip(reloadButton,"Reload this list (F5)");
            foreach(var button in new[]{backButton,reloadButton}){Tighten(button);button.Anchor=AnchorStyles.None;}
            feedBar.Controls.Add(backButton,0,0);feedBar.Controls.Add(feedTitle,1,0);feedBar.Controls.Add(reloadButton,2,0);
            var mouse=new BackMouseFilter(this);Application.AddMessageFilter(mouse);Disposed+=delegate{Application.RemoveMessageFilter(mouse);};
            return feedBar;
        }
        // The button reaches the control under the pointer, which would select a card or drop it.
        sealed class BackMouseFilter : IMessageFilter {
            readonly MainForm form;
            public BackMouseFilter(MainForm form){this.form=form;}
            public bool PreFilterMessage(ref Message m){
                const int down=0x20B,up=0x20C,doubleClick=0x20D;
                if(m.Msg<down || m.Msg>doubleClick || (((long)m.WParam>>16)&0xFFFF)!=1)return false;
                var target=System.Windows.Forms.Control.FromChildHandle(m.HWnd);
                if(target==null || target.FindForm()!=form)return false;
                if(m.Msg!=up)form.GoBack();
                return true;
            }
        }
        bool ExecuteListKey(ListCommand command,bool repeated){
            if(command==ListCommand.None)return false;
            if(command==ListCommand.Search){search.Focus();search.SelectAll();}
            else if(repeated)return true; // A held key must not run through all lists.
            else if(command==ListCommand.About)OpenVideoInfo(SelectedVideo());
            else if(command==ListCommand.Back)GoBack();
            else RunReload();
            return true;
        }
        async void RunReload(){try{await ReloadList();}catch(Exception e){Error(e);}}
        // Call it right before currentTarget changes: the rows on screen still belong to the old list.
        void RememberView(string next){
            bool forget=otherAccountShown;otherAccountShown=false;
            if(forget || currentTarget.Length==0)return;
            var selected=SelectedVideo();
            var view=new SavedView{Target=currentTarget,Label=currentLabel,Title=displayedLabel,Account=currentAccount,Page=page,More=pageHasMore,Rows=displayRows,Kind=shownKind,Channel=shownChannel,Selected=selected==null?null:selected.Url};
            if(settings.CardView)cards.GetScroll(out view.TopIndex,out view.TopOffset);
            else if(videos.TopItem!=null)view.TopIndex=videos.TopItem.Index;
            backViews.Leave(view,next);
        }
        void ForgetViews(Predicate<SavedView> match){backViews.Forget(match);UpdatePageButtons();}
        // The YouTube session was replaced or removed: its lists are not offered again.
        void ForgetAccountViews(){otherAccountShown=currentAccount;ForgetViews(view=>view.Account);}
        void GoBack(){
            if(operation!=null || initializing || closing || closePending)return;
            var view=backViews.Back();if(view==null)return;
            bool focused=backButton.Focused;
            // Whatever is still loading for the list being left must not reach the restored one.
            feedViewVersion++;pendingRecommendationPage=-1;DemoteFeedRequests();
            currentTarget=view.Target;currentLabel=L.Relocalize(view.Label);currentAccount=view.Account;page=view.Page;pageHasMore=view.More;
            changingFilters=true;try{contentType.SelectedIndex=Math.Max(0,Array.IndexOf(ContentFeeds.Kinds,view.Kind));}finally{changingFilters=false;}
            if(currentTarget==":local-subscriptions" || currentTarget==":youtube-subscriptions"){
                subscriptionFeed=view.Rows;SelectChannels(currentTarget==":youtube-subscriptions"?ContentFeeds.Load(settings).Channels:LocalFeeds.Load(),view.Channel);
            }
            // The content filter of a search repeats it with the text of the search box.
            if(currentLabel==L.T("Search results"))search.Text=ViewHistory.SearchText(currentTarget);
            restoringView=true;
            try{
                ShowVideos(view.Rows,RelocalizeLabel(view.Title));
                SelectRenderedVideo(view.Selected);
                if(settings.CardView)cards.SetScroll(view.TopIndex,view.TopOffset);
                else if(view.TopIndex<videos.Items.Count)videos.TopItem=videos.Items[view.TopIndex];
            }finally{restoringView=false;}
            if(focused){if(settings.CardView)cards.Focus();else videos.Focus();}
        }
        // The old rows stay until the new ones arrive, also when the request fails or is cancelled.
        async Task ReloadList(){
            if(operation!=null || initializing || closing || closePending || currentTarget.Length==0)return;
            bool youtube=currentTarget==":ytrec" || currentTarget==":youtube-subscriptions";
            if(youtube && settings.Auth=="none"){Error(new InvalidOperationException(L.T("Connect a browser session in Account first.")));return;}
            // The chosen filter has not been loaded yet. A playlist is only filtered on screen, so it is reloaded below.
            if(ContentKind!=shownKind && QueueRules.PlaylistUrl(currentTarget).Length==0)await ChangeContentKind();
            else if(currentTarget==":local-history"){
                var rows=ContentFeeds.Filter(history,ContentKind,"").ToList();page=Math.Min(page,Math.Max(0,rows.Count-1)/PageSize);
                ShowVideosPreserving(rows.Skip(page*PageSize).Take(PageSize),currentLabel+L.T(" — page ")+(page+1));Notify(L.T("List refreshed."));
            }
            else if(currentTarget==":local-subscriptions" || youtube && currentTarget!=":ytrec")await ReloadSubscriptions(youtube);
            else if(currentTarget==":guest-recommendations" || youtube){
                BeginFeedView(currentLabel);QueueRecommendation(youtube,page,-1,true);WakeFeedRequest();
            }
            else await LoadList(currentTarget,currentLabel,currentAccount,page,true);
        }
        async Task ReloadSubscriptions(bool youtube){
            string label=L.T(youtube?"YouTube subscriptions":"Subscription videos"),filter=ChannelFilterId,kind=ContentKind,scope=FeedScope(youtube);int number=page;
            BeginFeedView(label);
            if(!feedsReady){status.Text=L.T("Waiting for feed service initialization.");Append(status.Text);return;}
            if(displayRows.Count==0){
                string target=currentTarget;await DisplaySubscriptionCache(true);
                if(currentTarget!=target || page!=number || ContentKind!=kind || ChannelFilterId!=filter)return;
            }
            // One request brings the new videos of every subscribed channel. It has no playlists and no complete channels.
            if(youtube && filter.Length==0 && kind!="playlist"){QueueSubscriptionList(label);WakeFeedRequest();return;}
            var chosen=(youtube?ContentFeeds.Load(settings).Channels:LocalFeeds.Load()).Where(c=>filter.Length==0 || c.Id==filter).ToList();
            foreach(var channel in chosen)foreach(string type in kind=="all"?ContentFeeds.Kinds.Skip(1):new[]{kind}){
                string prefix=scope+"|"+channel.Id+"|"+type+"|";
                attemptedFeedKeys.RemoveWhere(key=>key.StartsWith(prefix,StringComparison.Ordinal));headChecks.Remove(prefix+"0");
            }
            QueueChannels(chosen,youtube,kind,0,0,true);PromoteSubscriptionRequest(youtube,kind,number);
        }
        void QueueSubscriptionList(string label){
            var config=FeedSettings();string scope=FeedScope(true);
            FeedJob request=null;
            request=new FeedJob{Key=scope+"|list",Scope=scope,Account=true,Priority=-1,Target=":youtube-subscriptions",ViewKind=ContentKind,ViewPage=page,Label=label,Action=async ct=>{
                // Never fewer rows than are saved, or later pages would become shorter.
                int size=Paging.Size(Math.Max((request.ViewPage+1)*Paging.Size(config.PageSize),ContentFeeds.Load(settings).Subscriptions.Count));
                var batch=await Task.Run(()=>new Backend(config).BrowsePage(":ytsubs",0,true,ct,Append,false,size,null,true));
                ct.ThrowIfCancellationRequested();if(closing || request.Scope!=FeedScope(true))return;
                var data=ContentFeeds.Load(settings);data.Subscriptions=batch.Items;ContentFeeds.Save(data);
                await DisplaySubscriptionCache();FeedNotice(request,L.T("List refreshed."));
            }};
            QueueJob(request);
        }
    }
}
