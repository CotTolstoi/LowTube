using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
namespace LowTube {
    public sealed partial class MainForm {
        sealed class PreparedItem { public string Owner,Ticket;public WatchEntry Entry;public Media Media;public Dictionary<string,object> Info;public bool Audio,Repeat;public DateTime ExpiresAt; }
        PreparedItem prepared;
        CancellationTokenSource preloadCancel,recoveryCancel,selectionPreload;
        string selectionPreloadId;
        Task recoveryTask=Task.FromResult(false);
        bool preparingNext,recovering,cancellingPreloadForBuffer;
        string preloadAttempt="";
        string waitingPrepared="";DateTime preparedDeadline;
        int continuityGeneration;
        readonly RecoveryBudget recoveryBudget=new RecoveryBudget();
        readonly List<string> continuityEvents=new List<string>();
        DateTime stalledSince=DateTime.MinValue;
        double lastStallPosition=-1;
        void CancelSelectedPreload(){
            var previous=selectionPreload;
            selectionPreload=null;selectionPreloadId=null;
            if(previous!=null)previous.Cancel();
        }
        bool CanWarmSelectedVideo(){
            return settings.PreloadNext && !restoringView && !initializing && !closing && !closePending && !stoppingPlayer &&
                operation==null && !advancingQueue && !recovering && !preparingNext && !feedModal &&
                feedActive==null && startupSessionRefresh==null && !BufferNeedsNetwork();
        }
        async void WarmSelectedVideo(){
            var video=SelectedVideo();
            string id=video==null?null:ResumeRules.Key(video.Url);
            if(String.IsNullOrEmpty(id) || video.Kind=="playlist" || video.IsKnownLive || !CanWarmSelectedVideo()){
                CancelSelectedPreload();return;
            }
            if(selectionPreloadId==id)return;
            CancelSelectedPreload();
            var own=new CancellationTokenSource();
            selectionPreload=own;selectionPreloadId=id;
            try{
                await Task.Delay(650,own.Token);
                if(!CanWarmSelectedVideo())return;
                own.CancelAfter(GuestExtractor.PrefetchDeadlineMs);
                StartupTrace.Mark("selected video stream preparation started");
                await new Backend(FeedSettings()).PrimePlayback(video.Url,own.Token,video.IsKnownLive);
                StartupTrace.Mark("selected video stream preparation completed");
            }catch(OperationCanceledException){}
            catch(Exception e){StartupTrace.Mark("selected video stream preparation failed: "+e.GetType().Name);}
            finally{
                if(selectionPreload==own){selectionPreload=null;selectionPreloadId=null;}
                own.Dispose();
            }
        }
        void EventNote(string code){continuityEvents.Add(DateTime.UtcNow.ToString("HH:mm:ss.fff")+" "+DiagnosticReport.Atom(code));if(continuityEvents.Count>200)continuityEvents.RemoveAt(0);}
        void CancelRecovery(){waitingPrepared="";continuityGeneration++;if(recoveryCancel!=null)recoveryCancel.Cancel();stalledSince=DateTime.MinValue;}
        async Task ResetContinuity(){CancelRecovery();if(recovering){player.Stop();await recoveryTask;}await InvalidatePrepared();recoveryBudget.Reset();preloadAttempt="";}
        async Task InvalidatePrepared(){
            if(preloadCancel!=null)preloadCancel.Cancel();var previous=prepared;
            try{await player.CancelNext();}catch(Exception){EventNote("prefetch cancel failed");}
            if(previous!=null && Object.ReferenceEquals(prepared,previous)){
                if(player.Session==previous.Ticket && player.Running)AdoptPrepared(previous.Ticket);else prepared=null;
            }
        }
        async void CheckPreparedTransition(){
            if(waitingPrepared.Length==0 || DateTime.UtcNow<preparedDeadline || closing || closePending)return;
            if(operation!=null || advancingQueue){preparedDeadline=DateTime.UtcNow.AddSeconds(1);return;}
            string owner=waitingPrepared;waitingPrepared="";
            if(prepared!=null && player.Session==prepared.Ticket){if(player.Running)AdoptPrepared(prepared.Ticket);else ReopenPrepared(prepared.Ticket);return;}
            await InvalidatePrepared();
            if(player.Session==owner && !player.Running && operation==null)await ContinueQueue(owner);
        }
        // mpv moved on to the prepared video but could not open it. Resolve that queue item again, with a fresh link.
        async void ReopenPrepared(string ticket){
            var item=prepared;
            // A manual Next falls back to a regular open by itself.
            if(item==null || item.Ticket!=ticket || player.Session!=ticket || player.Running || advancingQueue || closing || closePending || stoppingPlayer)return;
            waitingPrepared="";prepared=null;EventNote("prepared stream failed");
            if(resumeSession==item.Owner)FinishCurrent(); // The transition was faster than OnEnded.
            try{Backend.RecordStreamOpenResult(item.Info,false);new Backend(settings).InvalidateStreamCache(item.Entry.Video.Url);await ContinueQueue(ticket);}
            catch(Exception e){Error(e);}
        }
        async void QueueChanged(){
            if(prepared==null || IsNext(prepared.Entry,prepared.Repeat))return;
            preloadAttempt=""; // The new next video may still be prepared before the end.
            await InvalidatePrepared();
        }
        // The current video starts again at its end, so it is prepared itself: mpv keeps its window and there is no gap. A live stream has no beginning.
        bool RepeatsCurrent {get{return QueueRepeat.Mode(settings.QueueRepeat)==QueueRepeat.One && !mediaLive;}}
        bool PreparesNext {get{return settings.PreloadNext && (settings.AutoNext || RepeatsCurrent);}}
        bool IsNext(WatchEntry entry,bool repeat){return PreparesNext && repeat==RepeatsCurrent && (repeat || Object.ReferenceEquals(watchQueue.FirstOrDefault(x=>String.IsNullOrEmpty(x.Error)),entry));}
        void ObserveContinuity(Dictionary<string,object> sample){
            if(closing || closePending || playbackStarting || recovering || videoSettingsOpen || stoppingPlayer || resumeSession.Length==0)return;
            if(Json.Str(sample,"ending")=="True")return; // OnEnded decides what follows; nothing left to prefetch or recover here.
            double pos=Number(Json.Str(sample,"time-pos"),-1),duration=Number(Json.Str(sample,"duration"),0);
            bool paused=Json.Str(sample,"pause")=="True",seeking=Json.Str(sample,"seeking")=="True",buffering=Json.Str(sample,"paused-for-cache")=="True";
            if(buffering && !paused && !seeking){CancelSelectedPreload();PauseAutomaticFeedsForBuffer();}
            if(buffering && !paused && !seeking && (preparingNext || prepared!=null) && !cancellingPreloadForBuffer)CancelPreloadForBuffer();
            if(!paused && !seeking && buffering && pos>=0){
                if(Math.Abs(pos-lastStallPosition)>0.25 || stalledSince==DateTime.MinValue)stalledSince=DateTime.UtcNow;
                lastStallPosition=pos;
                if((DateTime.UtcNow-stalledSince).TotalSeconds>=45)RequestRecovery("buffer stalled");
            }else stalledSince=DateTime.MinValue;
            if(PreparesNext && (!RepeatsCurrent || QueueRepeat.Played(pos,duration)) && !mediaLive && !paused && !seeking && !buffering && duration>0 && pos>=0 && duration-pos<=20 && duration-pos>0 && player.Running && operation==null && !preparingNext && prepared==null && preloadAttempt!=resumeSession)PrepareNext();
        }
        async void CancelPreloadForBuffer(){
            cancellingPreloadForBuffer=true;
            try{EventNote("next stream preparation cancelled during buffering");await InvalidatePrepared();}
            finally{cancellingPreloadForBuffer=false;}
        }
        async void PrepareNext(){
            CancelSelectedPreload();
            string owner=resumeSession;preloadAttempt=owner;preparingNext=true;bool failed=false;
            var cancelNext=new CancellationTokenSource();preloadCancel=cancelNext;cancelNext.CancelAfter(25000);var ct=cancelNext.Token;
            try{
                await PauseFeeds();ct.ThrowIfCancellationRequested();
                bool repeat=RepeatsCurrent;
                var entry=repeat?new WatchEntry{Video=CurrentVideo()}:watchQueue.FirstOrDefault(x=>String.IsNullOrEmpty(x.Error));if(entry==null)return;
                var snapshot=Json.Serializer().Deserialize<Settings>(Json.Serializer().Serialize(settings));
                // Only one page, one video and one attempt per playback session.
                if(entry.Playlist){
                    var batch=await new Backend(snapshot).PlaylistPage(entry.Video.Url,entry.Page,entry.PageSize,entry.Account,ct,Append);ct.ThrowIfCancellationRequested();
                    if(resumeSession!=owner || !player.Running || !Object.ReferenceEquals(watchQueue.FirstOrDefault(x=>String.IsNullOrEmpty(x.Error)),entry))return;
                    int index=watchQueue.IndexOf(entry);if(watchQueue.Count-1+batch.Items.Count+(batch.HasMore?1:0)>5000)return;
                    watchQueue.Remove(entry);var added=batch.Items.Select(v=>new WatchEntry{Video=v,Origin=entry.Origin}).ToList();
                    if(batch.HasMore){entry.Page++;added.Add(entry);}watchQueue.InsertRange(index,added);SaveQueue();
                    entry=watchQueue.FirstOrDefault(x=>String.IsNullOrEmpty(x.Error));if(entry==null || entry.Playlist)return;
                }
                bool nextKnownLive=entry.Video!=null && entry.Video.IsKnownLive;
                var info=await new Backend(snapshot).ResolvePlayback(entry.Video.Url,mediaAudio,ct,Append,false,!nextKnownLive,nextKnownLive);ct.ThrowIfCancellationRequested();
                if(resumeSession!=owner || !player.Running || operation!=null || !IsNext(entry,repeat))return;
                var media=Media.From(info,mediaAudio);if(media.IsLive)return;
                var item=new PreparedItem{Owner=owner,Ticket=Guid.NewGuid().ToString("N"),Entry=entry,Media=media,Info=info,Audio=mediaAudio,Repeat=repeat,ExpiresAt=FormatCache.SafeExpiry(info,DateTime.UtcNow)};prepared=item;
                double position=snapshot.ResumePlayback && ResumeRules.Key(entry.Video.Url)!=ResumeRules.Key(mediaUrl)?ResumeRules.Position(resumePoints,entry.Video.Url,false):0;
                await player.StageNext(snapshot,media,item.Audio,position,owner,item.Ticket);
                if(ct.IsCancellationRequested){await InvalidatePrepared();return;}
                EventNote("next stream prepared");
            }catch(OperationCanceledException){EventNote("prefetch cancelled");}
            catch(Exception e){EventNote("prefetch unavailable "+e.GetType().Name);failed=true;}
            finally{if(preloadCancel==cancelNext)preloadCancel=null;cancelNext.Dispose();preparingNext=false;}
            if(failed)await InvalidatePrepared();
        }
        async Task<bool> AdvancePrepared(WatchEntry entry){
            var item=prepared;
            if(item==null || !Object.ReferenceEquals(item.Entry,entry) || item.Audio!=mediaAudio ||
                item.ExpiresAt<=DateTime.UtcNow)return false;
            if(player.Session!=item.Owner && player.Session!=item.Ticket)return false;
            await CapturePosition();
            if(queueCancelled || closing || closePending || stoppingPlayer)return false;
            if(player.Session!=item.Ticket && (!Object.ReferenceEquals(prepared,item) ||
                !Object.ReferenceEquals(watchQueue.FirstOrDefault(x=>String.IsNullOrEmpty(x.Error)),entry)))return false;
            bool opened=false;
            try{opened=await player.PlayPreparedNext(item.Owner,item.Ticket);}
            catch(System.IO.IOException){}
            catch(TimeoutException){}
            catch(InvalidOperationException){}
            if(opened && player.Running && player.Session==item.Ticket){
                AdoptPrepared(item.Ticket);
                EventNote("manual next used prepared stream");
                return true;
            }
            if(Object.ReferenceEquals(prepared,item)){
                prepared=null;
                if(player.Session==item.Ticket){
                    Backend.RecordStreamOpenResult(item.Info,false);new Backend(settings).InvalidateStreamCache(entry.Video.Url);
                    if(resumeSession==item.Owner)resumeSession=""; // mpv has closed that video: if the reopen fails too, Play hides the mini-player.
                }
            }
            return false;
        }
        void AdoptPrepared(string ticket){
            var item=prepared;if(item==null || item.Ticket!=ticket || closing || closePending || stoppingPlayer || player.Session!=ticket || !player.Running)return;
            FlushWatched();
            waitingPrepared="";prepared=null;mediaId=Json.Str(item.Info,"id");mediaChannel=Json.Str(item.Info,"channel",Json.Str(item.Info,"uploader"));mediaTitle=item.Media.Title;mediaUrl=item.Entry.Video.Url;mediaAudio=item.Audio;mediaLive=item.Media.IsLive;
            latestPlayback.Clear();resumeSession=ticket;preloadAttempt="";recoveryBudget.Reset();stalledSince=DateTime.MinValue;
            // Only here does the media identity match the new session, for automatic and manual transitions alike.
            CancelSponsorBlock();StartSponsorBlockForCurrent(ticket);
            if(!item.Repeat){watchQueue.Remove(item.Entry);LeaveQueueItem();playingEntry=item.Entry;SaveQueue();}
            OpenCompactPlayer(item.Info);RememberVideo(item.Info,mediaUrl);
            EventNote("prepared stream started");SyncPlayerMenu();
        }
        void OpenCompactPlayer(Dictionary<string,object> info){
            string id=Json.Str(info,"id");
            string channel=Json.Str(info,"channel",Json.Str(info,"uploader"));
            mediaId=id;
            mediaChannel=channel;
            var thumb=cards==null?null:cards.TryCloneThumbnail(id,new System.Drawing.Size(64,36));
            miniPlayer.SetOnTop(settings.PlayerOnTop);
            miniPlayer.UpdateAudio(settings.PlayerVolume,settings.PlayerMuted);
            miniPlayer.SetTrack(id,mediaTitle,channel,mediaAudio,mediaLive,thumb);
            statusVisibleSent=false;
            SetMiniPlayerVisible(true);
        }
        void RememberVideo(Dictionary<string,object> info,string url){var v=Video.From(info);v.Url=url;v.Date=DateTime.Now.ToString("dd.MM.yyyy HH:mm");history.RemoveAll(x=>x==null || x.Url==url);history.Insert(0,v);history=history.Take(500).ToList();SaveHistory();}
        void RequestRecovery(string reason){
            if(closing || closePending || recovering || stoppingPlayer || playbackStarting || videoSettingsOpen || resumeSession.Length==0 || player.Session!=resumeSession)return;
            EventNote("stream failure "+reason);
            if(!settings.AutoRecover || recoveryBudget.Attempts>=2){Notify(L.T("Stream recovery stopped. Check the connection, quality or browser session, then press Play."));return;}
            CancelSelectedPreload();
            recoveryTask=RecoverStream();
        }
        Video CurrentVideo(){return new Video{Id=mediaId,Url=mediaUrl,Title=mediaTitle,Channel=mediaChannel,LiveStatus=mediaLive?"is_live":""};}
        // Recovery has given up: the mini-player still shows the video, but mpv is idle. Play opens it again where it stopped.
        bool CanReopenInterrupted {get{return !player.Running && !recovering && !advancingQueue && !stoppingPlayer && operation==null && resumeSession.Length>0 && mediaUrl.Length>0;}}
        async Task ReopenInterrupted(){
            double position=mediaLive?0:Number(Json.Str(latestPlayback,"time-pos"),ResumeRules.Position(resumePoints,mediaUrl,false));
            new Backend(settings).InvalidateStreamCache(mediaUrl);
            await PlayFrom(mediaAudio,CurrentVideo(),true,await CurrentSpeed(),position);
        }
        static bool PausedByUser(Dictionary<string,object> sample){return Json.Str(sample,"pause-intent",Json.Str(sample,"pause"))=="True";}
        // liveEnded: a live stream ended by itself. OnEnded finishes it if it is over or cannot be restored.
        async Task RecoverStream(bool liveEnded=false){
            recovering=true;string owner=resumeSession,url=mediaUrl;bool audio=mediaAudio,live=mediaLive;
            int generation=continuityGeneration;var own=new CancellationTokenSource();recoveryCancel=own;
            double position=Number(Json.Str(latestPlayback,"time-pos"),ResumeRules.Position(resumePoints,url,live));
            bool paused=PausedByUser(latestPlayback);
            double speed=Number(Json.Str(latestPlayback,"speed"),1);
            try{
                await InvalidatePrepared();await PauseFeeds();
                if(player.Running && player.Session==owner){
                    try{
                        position=Number(await player.Command("get_property","time-pos"),position);
                        paused=await player.PausedByUser();
                        speed=Number(await player.Command("get_property","speed"),speed);
                    }catch(Exception){}
                }
                // Wait for a foreground operation without spawning concurrent extractors.
                for(int i=0;operation!=null && i<150;i++)await Task.Delay(200,own.Token);
                if(operation!=null){if(!liveEnded)Notify(L.T("Stream recovery stopped. Check the connection, quality or browser session, then press Play."));return;}
                while(resumeSession==owner && generation==continuityGeneration && recoveryBudget.Take()){
                    own.Token.ThrowIfCancellationRequested();EventNote("recovery attempt "+recoveryBudget.Attempts);Notify(L.T("Restoring stream… attempt {0}/2",recoveryBudget.Attempts));
                    Dictionary<string,object> info=null;
                    try{
                        await Task.Delay(recoveryBudget.Attempts==1?1000:3000,own.Token);
                        using(var timeout=CancellationTokenSource.CreateLinkedTokenSource(own.Token)){
                            timeout.CancelAfter(45000);info=await new Backend(settings).ResolvePlayback(url,audio,timeout.Token,Append,true);
                        }
                        own.Token.ThrowIfCancellationRequested();if(generation!=continuityGeneration || owner!=resumeSession)return;
                        var media=Media.From(info,audio);
                        if(liveEnded && !media.IsLive){playingEntry=null;EventNote("live stream is over");return;} // A repeated queue would open its recording.
                        await player.Start(settings,media,audio,Append,live?0:position,paused,speed,StartupTrace.StartAttempt("stream recovery",settings,audio),own.Token);
                        if(own.IsCancellationRequested || generation!=continuityGeneration || owner!=resumeSession){player.Stop();own.Token.ThrowIfCancellationRequested();return;}
                        resumeSession=player.Session;mediaAudio=audio;mediaTitle=media.Title;mediaLive=media.IsLive;latestPlayback.Clear();preloadAttempt="";stalledSince=DateTime.MinValue;
                        OpenCompactPlayer(info);
                        StartSponsorBlockForCurrent(player.Session); // The new load cleared the segments in mpv.
                        EventNote("recovery succeeded");Notify(L.T("Stream restored."));return;
                    }catch(OperationCanceledException){if(own.IsCancellationRequested)throw;EventNote("recovery request timed out");}
                    catch(StreamOpenException e){if(e.CanRefresh)Backend.RecordStreamOpenResult(info,false);EventNote("recovery failed "+e.GetType().Name);}
                    catch(Exception e){EventNote("recovery failed "+e.GetType().Name);}
                }
                if(!liveEnded)Notify(L.T("Stream recovery stopped. Check the connection, quality or browser session, then press Play."));
            }catch(OperationCanceledException){EventNote("recovery cancelled");}
            catch(Exception e){EventNote("recovery aborted "+e.GetType().Name);}
            finally{if(recoveryCancel==own)recoveryCancel=null;own.Dispose();recovering=false;}
        }
    }
}
