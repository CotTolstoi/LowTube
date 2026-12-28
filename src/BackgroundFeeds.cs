using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
namespace LowTube {
    public sealed partial class MainForm {
        sealed class FeedJob {
            public string Key,Scope,Kind;public string Target="",ViewKind="",Label="";public int ViewPage,FetchCount=25;public int Page,Priority;public bool Account,Refresh;public LocalChannel Channel;
            public Func<CancellationToken,Task> Action;
        }
        readonly FeedCache feedCache=new FeedCache(Path.Combine(Paths.Data,"channel-cache-v1.json"));
        readonly RecommendationCache recommendationCache=new RecommendationCache();
        readonly List<FeedJob> feedJobs=new List<FeedJob>();
        List<FeedJob> activeFeedBatch=new List<FeedJob>();
        readonly HashSet<string> runningFeedKeys=new HashSet<string>();
        readonly FeedWorkBudget feedBudget=new FeedWorkBudget();
        readonly HashSet<string> attemptedFeedKeys=new HashSet<string>();
        readonly HashSet<string> dateAttempts=new HashSet<string>();
        readonly Dictionary<string,DateTime> headChecks=new Dictionary<string,DateTime>();
        readonly CancellationTokenSource feedLifetime=new CancellationTokenSource();
        CancellationTokenSource feedRequest,catalogueWarmup;Task feedActive;
        System.Windows.Forms.Timer feedTimer;
        DateTime nextFeedRefresh=DateTime.MinValue,nextFeedJob=DateTime.MinValue;
        bool feedsReady,feedModal;int feedViewVersion,activeFeedPriority=9;
        DateTime lastPlaybackSampleUtc=DateTime.MinValue;
        bool BufferNeedsNetwork(){return FeedQueuePolicy.PauseForBuffer(player.Running && resumeSession.Length>0 && player.Session==resumeSession,Json.Str(latestPlayback,"paused-for-cache").Equals("true",StringComparison.OrdinalIgnoreCase),lastPlaybackSampleUtc,DateTime.UtcNow);}
        void PauseAutomaticFeedsForBuffer(){if(feedActive!=null && feedRequest!=null && !FeedQueuePolicy.IsManual(activeFeedPriority) && !feedRequest.IsCancellationRequested){EventNote("background feed paused during buffering");feedRequest.Cancel();}}
        string FeedScope(bool youtube){return youtube?SessionScope(SavedSession.Stamp):"local";}
        string SessionScope(string stamp){return "youtube:"+settings.Auth+":"+stamp+":"+BrowserSessions.Profile(settings)+":"+settings.CookiesFile;}
        Settings FeedSettings(){return Json.Serializer().Deserialize<Settings>(Json.Serializer().Serialize(settings));}
        async void StartFeeds(){
            ShowDataIssues();
            try{await Task.Run(()=>{feedCache.Load();ContentFeeds.RemoveLegacyRecommendations();});}
            catch(Exception e){if(!closing)Append(L.T("Background update failed: {0}",e.Message));}
            if(closing)return;feedsReady=true;
            if(sessionRefreshNeedsSync){sessionRefreshNeedsSync=false;await QueueSessionRefreshSync();if(closing)return;}
            try{QueueFeedRefresh();}catch(Exception e){Append(L.T("Background update failed: {0}",e.Message));}
            feedTimer=new System.Windows.Forms.Timer{Interval=1000};feedTimer.Tick+=async delegate{
                if(closing || feedModal || operation!=null)return;
                try{if(DateTime.UtcNow>=nextFeedRefresh && feedActive==null)QueueFeedRefresh();await RunFeedJob();}
                catch(Exception e){if(!closing)Append(L.T("Background update failed: {0}",e.Message));}
            };feedTimer.Start();
            var warm=WarmCatalogue();
            if(currentTarget==":local-subscriptions" || currentTarget==":youtube-subscriptions")try{await SubscriptionView(currentTarget==":youtube-subscriptions",page);}catch(Exception e){Error(e);}
            await warm;
        }
        async Task WarmCatalogue(){
            if(operation!=null || closing || closePending)return;
            using(var own=CancellationTokenSource.CreateLinkedTokenSource(feedLifetime.Token)){
                catalogueWarmup=own;
                own.CancelAfter(TimeSpan.FromSeconds(8));
                try{
                    var backend=new Backend(FeedSettings());
                    await Task.Run(()=>backend.WarmCatalogue(own.Token));
                }catch(OperationCanceledException){}
                catch(Exception e){StartupTrace.Mark("InnerTube warmup failed: "+e.GetType().Name);}
                finally{if(catalogueWarmup==own)catalogueWarmup=null;}
            }
        }
        // Renewed cookies change the session stamp, but the account is the same: keep its
        // channels, saved rows, queued work and a page being loaded until the lists have been downloaded again.
        Task AdoptRefreshedSession(){return AdoptSession(sessionBeforeRefresh,sessionAfterRefresh,SessionScope(sessionBeforeRefresh),SessionScope(sessionAfterRefresh));}
        async Task AdoptSession(string before,string after,string from,string to){
            if(before.Length==0 || from==to)return;
            Action<FeedJob,string> rename=(job,key)=>{bool running=runningFeedKeys.Remove(job.Key);job.Key=key;if(running)runningFeedKeys.Add(key);};
            // Recommendations do not depend on a saved channel list.
            string pages="rec:"+from+"|";
            foreach(var job in feedJobs.Concat(activeFeedBatch).Where(x=>x.Key.StartsWith(pages,StringComparison.Ordinal)))rename(job,"rec:"+to+"|"+job.Key.Substring(pages.Length));
            if(await Task.Run(()=>ContentFeeds.Adopt(before,after))){
                foreach(var job in feedJobs.Concat(activeFeedBatch).Where(x=>x.Account && x.Scope==from)){
                    job.Scope=to;rename(job,to+job.Key.Substring(from.Length));
                }
                // Saving a cache that has not been loaded yet would erase it.
                if(feedsReady)await Task.Run(()=>{feedCache.Rescope(from,to);feedCache.Flush();});
            }
        }
        // Call it before the saved session can be replaced, and the result afterwards. The lists
        // are kept only when both sessions share a sign-in; the scope also contains the mode and profile.
        Func<Task> KeepListsOfSameAccount(){
            string before=SavedSession.Stamp,from=FeedScope(true),earlier=SessionCookies();
            return async delegate{
                string after=SavedSession.Stamp,current=SessionCookies();
                if(settings.Auth!="saved" || before==after || earlier==null || current==null || !SavedSession.SameSignIn(earlier,current))return;
                try{await AdoptSession(before,after,from,FeedScope(true));}catch(Exception e){Append(L.T("Background update failed: {0}",e.Message));}
            };
        }
        static string SessionCookies(){
            try{return SavedSession.Exists?SavedSession.ReadCookies():null;}
            catch(InvalidOperationException){return null;}catch(InvalidDataException){return null;}catch(IOException){return null;}catch(UnauthorizedAccessException){return null;}
        }
        // Work queued for another session can only be thrown away, so it must not use the background allowance.
        void RemoveStaleFeedJobs(){
            string account=FeedScope(true);
            feedJobs.RemoveAll(x=>(x.Account && x.Scope!=account) || (x.Key.StartsWith("date:youtube:",StringComparison.Ordinal) && !x.Key.StartsWith("date:"+account+":",StringComparison.Ordinal)));
        }
        async Task QueueSessionRefreshSync(){
            try{await AdoptRefreshedSession();}catch(Exception e){Append(L.T("Background update failed: {0}",e.Message));}
            if(closing)return;RemoveStaleFeedJobs();
            string stamp=SavedSession.Stamp;var config=FeedSettings();
            QueueJob(new FeedJob{Key="session-refresh:"+stamp,Priority=0,Action=async ct=>{
                var backend=new Backend(config);var channels=await backend.SessionChannels(ct,Append);
                var subscriptions=await backend.Browse(":ytsubs",0,true,ct,Append);ct.ThrowIfCancellationRequested();
                if(closing || closePending || settings.Auth!="saved" || SavedSession.Stamp!=stamp)return;
                ContentFeeds.Save(new YouTubeSnapshot{SessionStamp=stamp,Channels=channels,Subscriptions=subscriptions});
                QueueFeedRefresh();
                if(currentTarget==":youtube-subscriptions"){ConfigureChannels(channels);await DisplaySubscriptionCache(true);}
                Append(L.T("YouTube subscriptions refreshed after the session update."));
            }});
        }
        bool MatchesFeedView(FeedJob job){return job.Target==currentTarget && job.ViewKind==ContentKind && job.ViewPage==page;}
        void FeedNotice(FeedJob job,string text){Append(text);if(MatchesFeedView(job) && operation==null)status.Text=text;}
        void CancelCatalogueWarmup(){
            var warm=catalogueWarmup;
            if(warm!=null){try{warm.Cancel();}catch(ObjectDisposedException){}}
        }
        // Only the currently requested view may bypass the automatic budget.
        void DemoteFeedRequests(){foreach(var job in feedJobs.Where(x=>FeedQueuePolicy.IsManual(x.Priority)))job.Priority=job.Action==null?2:1;}
        void BeginFeedView(string label){
            feedViewVersion++;
            CancelCatalogueWarmup();
            CancelSelectedPreload();
            DemoteFeedRequests();
            string text=L.T("Feed requested: {0}",label);status.Text=text;Append(text);
        }
        async void WakeFeedRequest(){
            if(!feedsReady){Append(L.T("Waiting for feed service initialization."));return;}
            if(feedActive!=null && feedRequest!=null && (!FeedQueuePolicy.IsManual(activeFeedPriority) || !activeFeedBatch.Any(MatchesFeedView))){
                foreach(var job in activeFeedBatch.Where(x=>FeedQueuePolicy.IsManual(x.Priority)))job.Priority=job.Action==null?2:1;
                Append(L.T("Pausing background work for the requested list."));feedRequest.Cancel();
            }
            var active=feedActive;
            try{
                if(active!=null)await active;
                if(feedJobs.Any(job=>FeedQueuePolicy.IsManual(job.Priority) && MatchesFeedView(job)))await RunFeedJob();
            }catch(Exception e){if(!closing)Append(L.T("Background update failed: {0}",e.Message));}
        }
        void PromoteSubscriptionRequest(bool youtube,string kind,int viewPage){
            string scope=FeedScope(youtube),filter=ChannelFilterId;
            var running=activeFeedBatch.FirstOrDefault(x=>x.Action==null && x.Scope==scope && (kind=="all" || x.Kind==kind) && (filter.Length==0 || x.Channel.Id==filter));
            if(running!=null){
                foreach(var part in activeFeedBatch){part.Priority=-1;part.Target=currentTarget;part.ViewKind=kind;part.ViewPage=viewPage;part.Label=L.T(youtube?"YouTube subscriptions":"Subscription videos");}
                activeFeedPriority=-1;FeedNotice(running,L.T("The requested list is already loading."));return;
            }
            var candidates=feedJobs.Where(x=>x.Action==null && x.Scope==scope && (kind=="all" || x.Kind==kind) && (filter.Length==0 || x.Channel.Id==filter)).OrderBy(x=>x.Priority).ToList();
            var first=candidates.FirstOrDefault();
            if(first==null){string message=L.T("Cached list shown; no new request is queued.");status.Text=message;Append(message);return;}
            foreach(var job in candidates.Where(x=>x.Kind==first.Kind && x.Page==first.Page && x.Refresh==first.Refresh).Take(FeedPreset.Get(settings.FeedPreset).Batch)){
                job.Priority=-1;job.FetchCount=Paging.BatchCount(PageSize);job.Target=currentTarget;job.ViewKind=kind;job.ViewPage=viewPage;job.Label=L.T(youtube?"YouTube subscriptions":"Subscription videos");
            }
            string queued=L.T("Requested list queued; one channel batch will load now. Remaining channels keep the background limits.");status.Text=queued;Append(queued);WakeFeedRequest();
        }
        void StopFeeds(){feedLifetime.Cancel();if(feedRequest!=null)feedRequest.Cancel();if(feedTimer!=null){feedTimer.Stop();feedTimer.Dispose();}feedJobs.Clear();}
        async Task PauseFeeds(){if(feedRequest!=null)feedRequest.Cancel();var active=feedActive;if(active!=null)await active;}
        void QueueJob(FeedJob job){
            // Promote an in-flight prefetch when the user opens that exact page.
            var running=activeFeedBatch.FirstOrDefault(x=>x.Key==job.Key);
            if(running!=null && runningFeedKeys.Contains(job.Key) && FeedQueuePolicy.IsManual(job.Priority)){running.Priority=-1;running.Target=job.Target;running.ViewKind=job.ViewKind;running.ViewPage=job.ViewPage;running.Label=job.Label;activeFeedPriority=-1;FeedNotice(running,L.T("The requested list is already loading."));return;}
            // Enqueueing a duplicate must never cancel and restart the active batch.
            var pending=feedJobs.FirstOrDefault(x=>x.Key==job.Key);if(pending!=null){pending.Priority=Math.Min(pending.Priority,job.Priority);pending.Refresh|=job.Refresh;if(FeedQueuePolicy.IsManual(job.Priority)){pending.Target=job.Target;pending.ViewKind=job.ViewKind;pending.ViewPage=job.ViewPage;pending.Label=job.Label;}return;}
            if(FeedQueuePolicy.MayQueue(runningFeedKeys.Contains(job.Key),attemptedFeedKeys.Contains(job.Key),FeedQueuePolicy.IsManual(job.Priority)))feedJobs.Add(job);
        }
        void QueueChannels(IEnumerable<LocalChannel> channels,bool youtube,string kind,int wantedPage,int priority,bool refresh){
            string scope=FeedScope(youtube);foreach(string type in kind=="all"?ContentFeeds.Kinds.Skip(1):new[]{kind})foreach(var channel in channels){
                string key=scope+"|"+channel.Id+"|"+type+"|"+wantedPage;DateTime checkedAt;
                if(priority==0 && refresh && headChecks.TryGetValue(key,out checkedAt) && DateTime.UtcNow-checkedAt<TimeSpan.FromMinutes(FeedPreset.Get(settings.FeedPreset).Minutes))continue;
                QueueJob(new FeedJob{Key=key,Scope=scope,Kind=type,Channel=channel,Page=wantedPage,Priority=priority,Account=youtube,Refresh=refresh});
            }
        }
        void QueueFeedRefresh(){
            if(!feedsReady || closing)return;
            nextFeedRefresh=DateTime.UtcNow.AddMinutes(FeedPreset.Get(settings.FeedPreset).Minutes);attemptedFeedKeys.Clear();
            QueueChannels(LocalFeeds.Load(),false,"all",0,2,true);
            if(settings.Auth!="none")QueueChannels(ContentFeeds.Load(settings).Channels,true,"all",0,2,true);
        }
        async Task RunFeedJob(){
            if(feedActive!=null || operation!=null || recovering || preparingNext || feedModal || !feedsReady || closing || feedJobs.Count==0)return;
            if(DateTime.UtcNow<nextFeedJob && !feedJobs.Any(x=>FeedQueuePolicy.IsManual(x.Priority)))return;
            RemoveStaleFeedJobs();if(feedJobs.Count==0)return;
            var first=feedJobs.OrderBy(x=>x.Priority).First();
            if(first.Action==null && !FeedQueuePolicy.IsManual(first.Priority) && feedBudget.DateDue())first=feedJobs.Where(x=>x.Key.StartsWith("date:",StringComparison.Ordinal)).OrderBy(x=>x.Priority).FirstOrDefault()??first;
            bool demand=FeedQueuePolicy.IsManual(first.Priority);
            if(!demand && (selectionPreload!=null || BufferNeedsNetwork()))return;
            bool date=first.Key.StartsWith("date:",StringComparison.Ordinal);
            if(!demand && (DateTime.UtcNow<nextFeedJob || !feedBudget.CanStart(DateTime.UtcNow,FeedPreset.Get(settings.FeedPreset).Minutes,date)))return;
            if(!demand)feedBudget.Start(date);var clock=System.Diagnostics.Stopwatch.StartNew();
            var batch=first.Action!=null?new List<FeedJob>{first}:feedJobs.Where(x=>x.Action==null && x.Scope==first.Scope && x.Kind==first.Kind && x.Page==first.Page && x.Refresh==first.Refresh && x.FetchCount==first.FetchCount && FeedQueuePolicy.SameBudget(x.Priority,first.Priority)).OrderBy(x=>x.Priority).Take(FeedPreset.Get(settings.FeedPreset).Batch).ToList();
            foreach(var job in batch){feedJobs.Remove(job);runningFeedKeys.Add(job.Key);}
            activeFeedBatch=batch;activeFeedPriority=first.Priority;feedRequest=CancellationTokenSource.CreateLinkedTokenSource(feedLifetime.Token);
            // Yield first, so feedActive is assigned before this operation can complete.
            feedActive=ExecuteFeedJobs(batch,feedRequest.Token);
            try{await feedActive;}finally{activeFeedBatch=new List<FeedJob>();activeFeedPriority=9;feedActive=null;if(!demand)feedBudget.Complete(clock.Elapsed.TotalSeconds);feedRequest.Dispose();feedRequest=null;foreach(var job in batch)runningFeedKeys.Remove(job.Key);nextFeedJob=DateTime.UtcNow.AddMilliseconds(FeedPreset.Get(settings.FeedPreset).DelayMs);}
        }
        async Task ExecuteFeedJobs(List<FeedJob> batch,CancellationToken ct){
            await Task.Yield();
            try{
                if(FeedQueuePolicy.IsManual(batch[0].Priority))FeedNotice(batch[0],L.T("Loading requested list: {0}",batch[0].Label));
                var job=batch[0];if(job.Action!=null){await job.Action(ct);return;}
                if(job.Scope!=FeedScope(job.Account))return;
                var config=FeedSettings();
                var backend=new Backend(config);
                var results=await Task.Run(()=>backend.ChannelBatch(batch.Select(x=>x.Channel).ToList(),job.Kind,job.Page,job.Account,ct,Append,job.FetchCount));
                ct.ThrowIfCancellationRequested();if(closing || job.Scope!=FeedScope(job.Account))return;
                foreach(var part in batch){List<Video> rows;if(!results.TryGetValue(part.Channel.Id,out rows)){Append(L.T("Channel content unavailable: {0}",part.Channel.Title));continue;}
                    bool more=false;int slices=Math.Max(1,(rows.Count+24)/25);
                    for(int offset=0;offset<slices;offset++){int chunkPage=part.Page+offset;var chunk=rows.Skip(offset*25).Take(25).ToList();more=await Task.Run(()=>feedCache.Add(part.Scope,part.Channel.Id,part.Kind,chunkPage,chunk,false));}
                    if(rows.Count>0 && rows.Count<part.FetchCount && rows.Count%25==0){int endPage=part.Page+slices;await Task.Run(()=>feedCache.Add(part.Scope,part.Channel.Id,part.Kind,endPage,new List<Video>(),false));}
                    if(part.Page==0)headChecks[part.Key]=DateTime.UtcNow;
                    int after=part.Page+Math.Max(1,part.FetchCount/25);
                    if(part.Refresh && rows.Count>=part.FetchCount && (more || ((part.Kind=="live" || part.Kind=="playlist") && part.Page==0 && rows.Count>=part.FetchCount)) && after<=7)QueueChannels(new[]{part.Channel},part.Account,part.Kind,after,FeedQueuePolicy.FollowUpPriority(part.Priority),true);
                }
                await Task.Run(()=>feedCache.Flush());
                foreach(var part in batch)attemptedFeedKeys.Add(part.Key);
                if(!closing){if(results.Count>0)await DisplaySubscriptionCache();Append(L.T("Background channels updated: {0}",results.Count));
                    if(FeedQueuePolicy.IsManual(batch[0].Priority))FeedNotice(batch[0],results.Count==0 && backend.BatchFailure.Length>0?L.T("List failed: {0}. Reopen this list to retry.",backend.BatchFailure):results.Count==0?L.T("No channel results received. Check the log and reopen this list to retry."):L.T("Requested batch completed: {0} channels, {1} items. Remaining channels update in background.",results.Count,results.Values.Sum(x=>x.Count)));
                }
            }catch(OperationCanceledException){if(!closing){foreach(var job in batch){runningFeedKeys.Remove(job.Key);QueueJob(job);}}}
            catch(Exception e){foreach(var part in batch)attemptedFeedKeys.Add(part.Key);if(!closing){if(FeedQueuePolicy.IsManual(batch[0].Priority))FeedNotice(batch[0],L.T("List failed: {0}. Reopen this list to retry.",Rules.Redact(e.Message)));else Append(L.T("Background update failed: {0}",e.Message));}}
        }
        async Task DisplaySubscriptionCache(bool requestMissing=false){
            if(!feedsReady || (currentTarget!=":local-subscriptions" && currentTarget!=":youtube-subscriptions"))return;
            int version=++feedViewVersion,wantedPage=page,size=PageSize;bool youtube=currentTarget==":youtube-subscriptions";string scope=FeedScope(youtube),kind=ContentKind,filter=ChannelFilterId;
            var synced=youtube?ContentFeeds.Load(settings):null;
            var channels=youtube?synced.Channels:LocalFeeds.Load();var chosen=channels.Where(c=>filter.Length==0 || c.Id==filter).ToList();
            var snapshot=await Task.Run(()=>{
                var cachedRows=feedCache.Read(scope,chosen.Select(c=>c.Id),kind);var missing=new List<Tuple<LocalChannel,string,int>>();
                if(requestMissing && cachedRows.Count<(wantedPage+1)*size)foreach(string type in kind=="all"?ContentFeeds.Kinds.Skip(1):new[]{kind})foreach(var channel in chosen){int depth=feedCache.Depth(scope,channel.Id,type);if(depth*25<(wantedPage+1)*size && !feedCache.End(scope,channel.Id,type))missing.Add(Tuple.Create(channel,type,depth));}
                // The synchronized list fills the view until channel batches arrive. It does not count
                // as channel depth above, or those batches would never be requested.
                var saved=new HashSet<string>(cachedRows.Select(FeedCache.Key));
                if(youtube){var known=new HashSet<string>(channels.Select(c=>c.Id));cachedRows=FeedCache.Merge(cachedRows,ContentFeeds.Filter(synced.Subscriptions,kind,filter).Where(v=>known.Count==0 || String.IsNullOrEmpty(v.ChannelId) || known.Contains(v.ChannelId)));}
                bool more=cachedRows.Count>(wantedPage+1)*size || chosen.Any(c=>(kind=="all"?ContentFeeds.Kinds.Skip(1):new[]{kind}).Any(type=>!feedCache.End(scope,c.Id,type)));
                return Tuple.Create(cachedRows,missing,more,saved);
            });var rows=snapshot.Item1;
            if(closing || version!=feedViewVersion || currentTarget!=(youtube?":youtube-subscriptions":":local-subscriptions") || page!=wantedPage || PageSize!=size || ContentKind!=kind || ChannelFilterId!=filter || FeedScope(youtube)!=scope)return;
            FeedDates.RefreshText(rows.Skip(wantedPage*size).Take(size),DateTime.UtcNow);
            subscriptionFeed=rows;pageHasMore=snapshot.Item3;ShowVideosPreserving(rows.Skip(wantedPage*size).Take(size),L.T(youtube?"YouTube subscriptions":"Subscription videos")+L.T(" — page ")+(wantedPage+1));
            // Expand depth only when the requested global page cannot be filled from saved rows.
            foreach(var missing in snapshot.Item2)QueueChannels(new[]{missing.Item1},youtube,missing.Item2,missing.Item3,0,false);
            QueueMissingDates(rows.Skip(wantedPage*size).Take(size).Where(v=>snapshot.Item4.Contains(FeedCache.Key(v))),scope,3);
        }
        void ShowVideosPreserving(IEnumerable<Video> rows,string label){
            var selected=SelectedVideo();string url=selected==null?null:selected.Url;
            var scroll=settings.CardView?cards.AutoScrollPosition:System.Drawing.Point.Empty;
            int top=settings.CardView || videos.TopItem==null?0:videos.TopItem.Index;
            ShowVideos(rows,label);
            SelectRenderedVideo(url);
            if(settings.CardView)cards.AutoScrollPosition=new System.Drawing.Point(-scroll.X,-scroll.Y);
            else if(top<videos.Items.Count)videos.TopItem=videos.Items[top];
        }
        void QueueMissingDates(IEnumerable<Video> rows,string scope,int priority=4){
            if(feedJobs.Count(x=>x.Key.StartsWith("date:",StringComparison.Ordinal))>=25)return;
            // Rows without any date (Shorts) first: the others are already sorted by "3 weeks ago".
            foreach(var video in rows.Where(v=>String.IsNullOrEmpty(v.Published) && v.Kind!="playlist" && v.LiveStatus!="is_upcoming").OrderBy(v=>String.IsNullOrEmpty(v.Date)?0:1).Take(25)){
                if(feedJobs.Count(x=>x.Key.StartsWith("date:",StringComparison.Ordinal))>=25)break;
                string id=video.Id,key="date:"+scope+":"+id;if(dateAttempts.Contains(key))continue;
                var captured=video;
                QueueJob(new FeedJob{Key=key,Priority=priority,Action=async ct=>{
                    if(scope!=FeedScope(scope.StartsWith("youtube:",StringComparison.Ordinal)))return;
                    var config=FeedSettings();Dictionary<string,object> metadata;
                    try{metadata=await Task.Run(()=>new Backend(config).VideoMetadata(captured.Url,ct,Append));ct.ThrowIfCancellationRequested();}
                    catch(OperationCanceledException){throw;}catch{dateAttempts.Add(key);throw;}
                    var info=Video.From(metadata);dateAttempts.Add(key);if(info.Published.Length>0){await Task.Run(()=>feedCache.Enrich(id,info));await DisplaySubscriptionCache();}
                }});
            }
        }
        int pendingRecommendationPage=-1;
        string RecommendationKey(bool youtube,int number){return (youtube?FeedScope(true):"guest")+"|"+settings.DiscoveryTopic+"|"+settings.DiscoveryLanguage+"|"+ContentKind+"|"+PageSize+"|"+number;}
        Task RecommendationView(bool youtube,int nextPage){
            if(youtube && settings.Auth=="none"){Error(new InvalidOperationException(L.T("Connect a browser session in Account first.")));return Task.FromResult(0);}
            string target=youtube?":ytrec":":guest-recommendations";
            if(currentTarget==target && nextPage!=page && recommendationCache.Get(RecommendationKey(youtube,nextPage))==null){pendingRecommendationPage=nextPage;status.Text=L.T("Loading in background…");QueueRecommendation(youtube,nextPage,-1);WakeFeedRequest();return Task.FromResult(0);}
            pendingRecommendationPage=-1;
            BeginFeedView(L.T(youtube?"YouTube recommendations":"Recommendations"));
            RememberView(target);currentTarget=target;currentLabel=L.T(youtube?"YouTube recommendations":"Recommendations");currentAccount=youtube;page=nextPage;
            var cached=recommendationCache.Get(RecommendationKey(youtube,nextPage));pageHasMore=cached!=null && recommendationCache.HasMore(RecommendationKey(youtube,nextPage));ShowVideos(cached??new List<Video>(),currentLabel+L.T(" — page ")+(page+1));
            if(cached==null){status.Text=L.T("Loading in background…");QueueRecommendation(youtube,nextPage,-1);WakeFeedRequest();}else{string text=L.T("Cached recommendation page: {0} items.",cached.Count);status.Text=text;Append(text);if(pageHasMore)QueueRecommendation(youtube,nextPage+1,1);}
            return Task.FromResult(0);
        }
        void QueueRecommendation(bool youtube,int number,int priority,bool reload=false){
            if(number<0)return;
            string key=RecommendationKey(youtube,number),kind=ContentKind;
            var saved=recommendationCache.Get(key);if(saved!=null && !reload)return;
            var config=FeedSettings();string viewTarget=youtube?":ytrec":":guest-recommendations";string target=youtube?":ytrec":ContentFeeds.QueryTarget(LocalFeeds.DiscoveryTarget(config.DiscoveryTopic,config.DiscoveryLanguage).Substring("ytsearch100:".Length),kind);
            int viewVersion=feedViewVersion;
            // Compared with the job, whose key follows a renewed session.
            FeedJob request=null;Func<bool> current=()=>request.Key=="rec:"+RecommendationKey(youtube,number);
            request=new FeedJob{Key="rec:"+key,Priority=priority,Target=viewTarget,ViewKind=kind,ViewPage=pendingRecommendationPage==number?page:number,Label=L.T(youtube?"YouTube recommendations":"Recommendations"),Action=async ct=>{
                bool finished=false;
                Action<PlaylistBatch> onPartial=null;
                if(number==0 && !reload){
                    onPartial=delegate(PlaylistBatch partial){
                        if(partial==null || partial.Items==null || partial.Items.Count==0)return;
                        ui.Post(delegate{
                            if(closing || IsDisposed || finished || ct.IsCancellationRequested || !current() || viewVersion!=feedViewVersion || currentTarget!=viewTarget || page!=number || pendingRecommendationPage!=-1)return;
                            pageHasMore=partial.HasMore;
                            ShowVideosPreserving(partial.Items,currentLabel+L.T(" — page ")+(page+1));
                            status.Text=L.T("Loading in background…");
                        });
                    };
                }
                PlaylistBatch result;try{result=await Task.Run(()=>new Backend(config).BrowseVisiblePage(target,number,youtube,kind,ct,Append,!youtube,0,onPartial,reload));ct.ThrowIfCancellationRequested();}
                catch(OperationCanceledException){throw;} // The same job is queued again and still has to open its page.
                catch{if(pendingRecommendationPage==number)pendingRecommendationPage=-1;throw;}finally{finished=true;}var rows=result.Items;
                if(!closing && !current() && pendingRecommendationPage==number)pendingRecommendationPage=-1;
                if(closing || !current())return;
                // The other saved pages continue the list that has just been replaced.
                if(reload)recommendationCache.ForgetList(RecommendationKey(youtube,number));
                recommendationCache.Put(RecommendationKey(youtube,number),rows,result.HasMore);
                if(currentTarget==viewTarget && pendingRecommendationPage==number){pendingRecommendationPage=-1;page=number;}
                if(currentTarget==viewTarget && page==number){pageHasMore=result.HasMore;ShowVideosPreserving(rows,currentLabel+L.T(" — page ")+(page+1));string loaded=rows.Count==0?L.T("No results on this page."):L.T("Recommendation page loaded: {0} items.",rows.Count);status.Text=loaded;Append(loaded);if(pageHasMore)QueueRecommendation(youtube,number+1,1);}
            }};
            QueueJob(request);
        }
    }
}
