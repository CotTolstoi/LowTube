using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;
namespace LowTube {
    public sealed partial class MainForm {
        List<ResumePoint> resumePoints;
        List<WatchEntry> watchQueue;
        DownloadManager downloads;
        Form queueWindow,downloadsWindow,playbackWindow;
        ListView queueList,downloadList;
        List<WatchEntry> queueRows=new List<WatchEntry>(); // what queueList shows; watchQueue changes first
        WatchEntry playingEntry; // the queue item in the player; null for a video opened outside the queue
        bool finishedPlayed; // the last finished video can be repeated: it was not live and really played
        TextBox playbackText,downloadDetail;
        Button openDownload;
        internal Action<string> OpenDownloadOverride;
        string resumeSession="";bool mediaLive,advancingQueue,queueCancelled,closePending,stoppingPlayer;
        PlaybackWrites playbackWrites;
        PlaybackCheckpoints checkpoints;
        readonly System.Windows.Forms.Timer playerSettingsTimer=new System.Windows.Forms.Timer{Interval=750};
        void SchedulePlayerSettings(){playerSettingsTimer.Stop();playerSettingsTimer.Start();}
        async Task FlushPlayerSettings(){
            player.CaptureWindowSize(settings);SaveSettings();await playbackWrites.Flush();
        }
        DateTime lastResumeWrite=DateTime.MinValue;
        Dictionary<string,object> latestPlayback=new Dictionary<string,object>();
        bool playerWindowUnused;
        readonly System.Windows.Forms.Timer featureTimer=new System.Windows.Forms.Timer{Interval=1000};
        string ResumePath {get{return Path.Combine(Paths.Data,"resume.json");}}
        string QueuePath {get{return Path.Combine(Paths.Data,"watch-queue.json");}}
        void InitializeWorkspace(){
            playbackWrites=new PlaybackWrites(Error);
            checkpoints=new PlaybackCheckpoints(playbackWrites,ResumePath,WatchedPath);
            Action dataIssue=delegate{ui.Post(ShowDataIssues);};UserData.IssueAdded+=dataIssue;Disposed+=delegate{UserData.IssueAdded-=dataIssue;};
            resumePoints=UserData.Load(ResumePath,new List<ResumePoint>())??new List<ResumePoint>();
            watchQueue=QueueRules.Clean(UserData.Load(QueuePath,new List<WatchEntry>()));
            downloads=new DownloadManager(Path.Combine(Paths.Data,"downloads.json"),()=>settings,Error);
            var statusHelp=new ToolTip();status.MouseEnter+=delegate{statusHelp.SetToolTip(status,status.Text);};Disposed+=delegate{statusHelp.Dispose();};
            status.Click+=delegate{if(log.TextLength>0)ShowReport(L.T("Details"),status.Text+Environment.NewLine+log.Text);};
            InitializeLibraryFeatures();
            player.Progress+=OnPlaybackProgress;
            player.AudioControlsChanged+=(volume,mute)=>{
                if(closing || IsDisposed)return;
                ui.Post(delegate{
                    if(closing || IsDisposed)return;
                    if(miniPlayer!=null)miniPlayer.UpdateAudio(volume,mute);
                    if((!volume.HasValue || volume.Value==settings.PlayerVolume) && (!mute.HasValue || mute.Value==settings.PlayerMuted))return;
                    if(volume.HasValue)settings.PlayerVolume=volume.Value;
                    if(mute.HasValue)settings.PlayerMuted=mute.Value;
                    SchedulePlayerSettings();
                });
            };
            player.PauseChanged+=paused=>{
                if(closing || IsDisposed)return;
                ui.Post(delegate{
                    if(!closing && !IsDisposed && miniPlayer!=null && miniPlayerVisible)miniPlayer.SetPaused(paused);
                });
            };
            playerSettingsTimer.Tick+=delegate{SaveSettings();};
            Disposed+=delegate{playerSettingsTimer.Dispose();};
            player.NextRequested+=delegate{
                if(closing || closePending || !IsHandleCreated)return;
                try{BeginInvoke(new Action(async delegate{if(!closing && !closePending)await AdvanceQueue(true);}));}catch(InvalidOperationException){}
            };
            player.WindowResized+=delegate{if(!closing && IsHandleCreated)BeginInvoke(new Action(SchedulePlayerSettings));};
            player.PreparedStarted+=ticket=>{if(!closing && IsHandleCreated)BeginInvoke(new Action(delegate{AdoptPrepared(ticket);}));};
            player.PreparedDropped+=ticket=>{if(!closing && IsHandleCreated)BeginInvoke(new Action(delegate{if(prepared!=null && prepared.Ticket==ticket){prepared=null;preloadAttempt="";}}));};
            player.Stopped+=()=>{if(!closing && IsHandleCreated){
                int request=playRequest; // The same request may have sent its video before the call below runs. A newer one must go on.
                if(InvokeRequired)BeginInvoke(new Action(delegate{if(player.Session==null || playRequest==request)OnPlayerStopped();}));else OnPlayerStopped();
            }};
            player.PlaybackFailed+=(failedSession,message)=>{if(!closing && IsHandleCreated)BeginInvoke(new Action(delegate{if(failedSession==resumeSession)RequestRecovery("mpv error");else ReopenPrepared(failedSession);}));};
            featureTimer.Tick+=async delegate{
                if(closing)return;
                if(settings.PlayerOnTop && settings.AboveFullscreen && player.Running && !mediaAudio)player.RaiseTopmost();
                if(!player.WindowBeingDragged() && player.CaptureWindowSize(settings)){
                    SchedulePlayerSettings();
                    try{await player.UpdateWindowAutofit(settings);}catch(IOException){}catch(InvalidOperationException){}catch(TimeoutException){}catch(OperationCanceledException){}
                }
                RefreshDownloadRows();RefreshPlaybackStatus();CheckPreparedTransition();UpdateMediaKeys();
                // Two ticks in a row, so that the moment between the end of a video and the next one does not count.
                bool unused=PlayerWindowUnused;if(unused && playerWindowUnused)CloseIdlePlayerWindow();playerWindowUnused=unused;
            };featureTimer.Start();Disposed+=delegate{featureTimer.Dispose();};
        }
        int pendingVolume=-1;
        bool adjustingVolume;
        async void QueueVolumeUpdate(int volume){
            pendingVolume=volume;
            settings.PlayerVolume=volume;
            SchedulePlayerSettings();
            if(adjustingVolume || !player.Alive)return; // An idle mpv keeps its volume for the next video.
            adjustingVolume=true;
            try{
                while(pendingVolume>=0 && player.Alive && !closing){
                    int send=pendingVolume;
                    pendingVolume=-1;
                    await player.Command("set_property","volume",send);
                }
            }catch(Exception){}
            finally{adjustingVolume=false;pendingVolume=-1;}
        }
        void Notify(string text){if(closing || status==null)return;status.Text=Rules.Redact(text);}
        void CancelPlaybackWork(){playRequest++;CancelSelectedPreload();CancelRecovery();queueCancelled=true;if(operation!=null && (playbackStarting || videoSettingsOpen || advancingQueue))operation.Cancel();}
        async void OnPlayerStopped(){
            if(closing || closePending)return;
            CancelPlaybackWork();resumeSession="";statusVisibleSent=false;SetMiniPlayerVisible(false);LeaveQueueItem();
            FlushWatched();await FlushPlayerSettings();await InvalidatePrepared();
        }
        void ShowDataIssues(){
            if(initializing || closing)return;
            foreach(string text in UserData.TakeIssues()){Append(text);Notify(text);}
        }
        void SaveResume(bool durable=false){checkpoints.SaveResume(resumePoints,durable);}
        void FlushWatched(){checkpoints.FlushWatched(watched.Values);}
        void SaveHistory(){
            var snapshot=history.Select(v=>v.Copy()).ToArray();
            string path=Path.Combine(Paths.Data,"history.json");
            playbackWrites.Queue(path,()=>Json.SaveDurable(path,snapshot));
        }
        void SaveQueue(bool durable=false){try{if(durable)Json.SaveDurable(QueuePath,watchQueue);else Json.Save(QueuePath,watchQueue);}catch(Exception e){Error(e);}QueueChanged();RefreshQueueRows();}
        void OnPlaybackProgress(Dictionary<string,object> sample){
            if(closing || IsDisposed || !IsHandleCreated)return;
            if(InvokeRequired){try{BeginInvoke(new Action<Dictionary<string,object>>(OnPlaybackProgress),sample);}catch(InvalidOperationException){}return;}
            if(Json.Str(sample,"session")!=resumeSession || resumeSession.Length==0)return;
            double position=Number(Json.Str(sample,"time-pos"),-1),duration=Number(Json.Str(sample,"duration"),0);
            recoveryBudget.Played(position-Number(Json.Str(latestPlayback,"time-pos"),position));
            latestPlayback=sample;lastPlaybackSampleUtc=DateTime.UtcNow;
            bool paused=Json.Str(sample,"pause")=="True";
            if(position>=0){RecordWatched(position,duration);ResumeRules.Record(resumePoints,mediaUrl,mediaTitle,position,duration,mediaLive);if((DateTime.UtcNow-lastResumeWrite).TotalSeconds>=5){SaveResume();lastResumeWrite=DateTime.UtcNow;}}
            if(miniPlayer!=null && miniPlayerVisible)miniPlayer.UpdateProgress(position,duration,paused);
            ObserveContinuity(sample);
            CheckSlowPlayback(sample);
            RefreshPlaybackStatus();
        }
        bool TryPlaybackSnapshot(string session,out Dictionary<string,object> snapshot){
            snapshot=latestPlayback;
            return session!=null && Json.Str(snapshot,"session")==session &&
                lastPlaybackSampleUtc>=DateTime.UtcNow.AddMilliseconds(-250);
        }
        async Task CapturePosition(){
            string own=resumeSession,url=mediaUrl,title=mediaTitle;bool live=mediaLive;
            if(!player.Running || own!=player.Session || String.IsNullOrEmpty(url))return;
            try{
                double pos=Number(await player.Command("get_property","time-pos"),-1);
                double duration=Number(Json.Str(latestPlayback,"duration"),0);
                if(own!=resumeSession || own!=player.Session)return;
                if(pos>=0){ResumeRules.Record(resumePoints,url,title,pos,duration,live);RecordWatched(pos,duration);SaveResume();}
            }catch(Exception){/* Periodic checkpoint remains available if IPC is already closed. */}
        }
        // The last sample also covers a video that has ended: an idle mpv no longer has its speed.
        async Task<double> CurrentSpeed(){
            double last=Number(Json.Str(latestPlayback,"speed"),1);
            if(!player.Running)return last;
            try{return Number(await player.Command("get_property","speed"),last);}catch(Exception){return last;}
        }
        async Task CloseWorkspace(FormClosingEventArgs e){
            if(closing)return;e.Cancel=true;if(closePending)return;closePending=true;if(startupSessionRefresh!=null)startupSessionRefresh.Cancel();
            featureTimer.Stop();extractorWarmup.Stop();extractorWarmup.Dispose();CancelSelectedPreload();CancelRecovery();await InvalidatePrepared();if(recovering){player.Stop();await recoveryTask;}StopFeeds();if(operation!=null)operation.Cancel();
            await Task.Run(()=>GuestExtractor.Shared.Shutdown());
            await CapturePosition();await FlushPlayerSettings();resumeSession="";closing=true;
            await startupRefreshTask;
            SaveResume(true);FlushWatched();await playbackWrites.Flush();
            try{await downloads.Shutdown();}catch(Exception){}
            LeaveQueueItem();SaveQueue(true);player.Dispose();await playbackWrites.Flush();
            Close();
        }
        internal void ShowForSecondLaunch(Action shown){
            try{BeginInvoke(new Action(delegate{
                // A closing window is not an answer: the second launch waits for the exit and then starts.
                if(closing || closePending || IsDisposed)return;
                SingleInstance.BringToFront(Handle);shown();
            }));}catch(InvalidOperationException){}
        }
        void AddToQueue(){
            try{
                if(initializing)return;
                var v=SelectedVideo();if(v==null){string url=Rules.YouTubeUrl(search.Text);v=new Video{Url=url,Title=url,Kind=ContentFeeds.IsPlaylist(url)?"playlist":"video"};}
                if(watchQueue.Count>=5000)throw new InvalidOperationException(L.T("Watch queue is full."));
                watchQueue.Add(new WatchEntry{Video=v,Account=currentAccount && v.Kind=="playlist"});SaveQueue();Notify(L.T("Added to watch queue: {0}",v.Title));
            }catch(Exception e){Error(e);}
        }
        void SeedPlaylist(string url,bool switching){
            string playlist=QueueRules.PlaylistUrl(currentTarget);if(playlist.Length==0 || !displayRows.Any(x=>x.Url==url))return;
            if(switching && playingEntry!=null && playingEntry.Origin==playlist)return; // Audio or video only: keep the order and the page reached.
            // Replace only continuation generated by the currently browsed playlist, keep custom entries.
            watchQueue.RemoveAll(x=>x.Origin==playlist);
            var tail=displayRows.Where(x=>x.Kind!="playlist").SkipWhile(x=>x.Url!=url).Skip(1).Select(v=>new WatchEntry{Video=v,Origin=playlist}).ToList();
            tail.Add(new WatchEntry{Video=new Video{Url=playlist,Title=currentLabel,Kind="playlist"},Page=page+1,PageSize=PageSize,Account=currentAccount,Origin=playlist});
            if(watchQueue.Count+tail.Count>5000){Notify(L.T("Watch queue is full."));SaveQueue();return;}watchQueue.InsertRange(0,tail);SaveQueue();
            // The chosen video belongs to the same list, so repeating the queue brings it back too.
            if(playingEntry==null)playingEntry=new WatchEntry{Video=displayRows.First(x=>x.Url==url),Origin=playlist};
        }
        async Task BeginPlaylist(Video selected,string url,bool audio){
            if(operation!=null || initializing)return;
            if(watchQueue.Count>=5000){Notify(L.T("Watch queue is full."));return;}
            watchQueue.Insert(0,new WatchEntry{Video=selected??new Video{Url=Rules.YouTubeUrl(url),Title=L.T("Playlist"),Kind="playlist"},Account=currentAccount});
            SaveQueue();await AdvanceQueue(true,audio);
        }
        async Task OnEnded(string endedSession,bool preloaded){
            if(closing || closePending || stoppingPlayer || resumeSession.Length==0 || endedSession!=resumeSession || player.Session!=endedSession)return;
            if(!preloaded && RecoveryBudget.Premature(Number(Json.Str(latestPlayback,"time-pos"),-1),Number(Json.Str(latestPlayback,"duration"),0),mediaLive)) {RequestRecovery("early EOF");return;}
            // mpv reports a lost connection to a live stream as its end. Only fresh video information can tell them apart.
            if(mediaLive && !preloaded && !playbackStarting && !videoSettingsOpen){
                int generation=continuityGeneration;
                if(!recovering && settings.AutoRecover && recoveryBudget.Attempts<2){EventNote("stream failure live ended");CancelSelectedPreload();recoveryTask=RecoverStream(true);}
                await recoveryTask;
                if(closing || closePending || stoppingPlayer || generation!=continuityGeneration || resumeSession!=endedSession || player.Running)return;
                endedSession=player.Session; // A failed attempt closes the ended session.
                Notify(L.T("Player stopped")); // Replaces the text about restoring the stream.
            }
            FinishCurrent();
            if(preloaded){waitingPrepared=endedSession;preparedDeadline=DateTime.UtcNow.AddSeconds(8);return;}
            await ContinueQueue(endedSession);
        }
        void FinishCurrent(){
            double duration=Number(Json.Str(latestPlayback,"duration"),0);
            RecordWatched(duration,duration,true);
            finishedPlayed=!mediaLive && QueueRepeat.Played(Number(Json.Str(latestPlayback,"time-pos"),-1),duration);
            ResumeRules.Record(resumePoints,mediaUrl,mediaTitle,0,0,false);SaveResume();resumeSession="";
            if(RepeatsFinished)return;
            // Also a live stream whose connection could not be restored. One that is over has already left the queue.
            if(!finishedPlayed && playingEntry!=null)playingEntry.Error=L.T("Could not play this item. Select it and retry.");
            LeaveQueueItem();
        }
        bool RepeatsFinished {get{return finishedPlayed && QueueRepeat.Mode(settings.QueueRepeat)==QueueRepeat.One;}}
        // With the whole queue repeated, an item that leaves the player goes back to the end.
        void LeaveQueueItem(){
            var left=playingEntry;playingEntry=null;
            if(left==null || QueueRepeat.Mode(settings.QueueRepeat)!=QueueRepeat.All)return;
            if(watchQueue.Count>=5000){Notify(L.T("Watch queue is full."));return;}
            watchQueue.Add(left);SaveQueue();
        }
        async Task ContinueQueue(string endedSession){
            if(!settings.AutoNext && !RepeatsFinished){SetMiniPlayerVisible(false);CloseIdlePlayerWindow();return;}
            // Next pressed at the very end comes first; the video repeats only if nothing else was opened.
            while((operation!=null || (advancingQueue && RepeatsFinished)) && !closing && !closePending && player.Session==endedSession)await Task.Delay(150);
            if(!closing && !closePending && player.Session==endedSession){
                if(RepeatsFinished)await PlayFrom(mediaAudio,CurrentVideo(),true,await CurrentSpeed(),0);else await AdvanceQueue(false);
            }
            if(!closing && !closePending && !player.Running)SetMiniPlayerVisible(false);
        }
        async Task AdvanceQueue(bool explicitRequest,bool? audio=null){
            if(advancingQueue || closing || closePending || operation!=null || initializing)return;
            if(!explicitRequest && !settings.AutoNext)return;
            advancingQueue=true;CancelSelectedPreload();queueCancelled=false;int failures=0,emptyPages=0;
            try{
                // The next video keeps the speed of the one it follows, as a prepared one does. A newly started list names its mode.
                double speed=!audio.HasValue && (!explicitRequest || resumeSession.Length>0)?await CurrentSpeed():1;
                while(!closing && !closePending && !queueCancelled){
                    var entry=watchQueue.FirstOrDefault(x=>String.IsNullOrEmpty(x.Error));
                    if(entry==null){Notify(L.T("No playable items left in the queue."));return;}
                    if(entry.Playlist){
                        PlaylistBatch batch=null;bool cancelled=false;Exception failure=null;
                        await Work(L.T("Loading playlist page…"),async ct=>{
                            try{batch=await new Backend(settings).PlaylistPage(entry.Video.Url,entry.Page,entry.PageSize,entry.Account,ct,Append);ct.ThrowIfCancellationRequested();}
                            catch(OperationCanceledException){cancelled=true;throw;}catch(Exception e){failure=e;throw;}
                        });
                        if(cancelled || queueCancelled)return;
                        if(batch==null){entry.Error=failure==null?L.T("Request failed"):Rules.Redact(failure.Message);SaveQueue();if(++failures>=3)return;continue;}
                        int index=watchQueue.IndexOf(entry);if(index<0)continue;
                        watchQueue.RemoveAt(index);
                        if(batch.Items.Count>0 || batch.HasMore){
                            entry.Page++;var valid=batch.Items.Select(v=>new WatchEntry{Video=v,Origin=entry.Origin}).ToList();
                            // Fetch the next page only when these items finish. No unbounded background extraction.
                            if(batch.HasMore)valid.Add(entry);
                            if(watchQueue.Count+valid.Count>5000){entry.Page--;entry.Error=L.T("Watch queue is full.");watchQueue.Insert(index,entry);SaveQueue();Notify(entry.Error);return;}watchQueue.InsertRange(index,valid);
                            if(batch.Items.Count==0 && batch.HasMore && ++emptyPages>=3){entry.Error=L.T("Playlist page has no playable videos.");SaveQueue();return;}
                        }
                        SaveQueue();continue;
                    }
                    if(explicitRequest && (audio??mediaAudio)==mediaAudio && await AdvancePrepared(entry))return;
                    if(queueCancelled || closing || closePending)return;
                    string before=player.Session;queuePlaybackCancelled=false;await PlayFrom(audio??mediaAudio,entry.Video,true,speed);
                    if(queuePlaybackCancelled || queueCancelled)return;
                    if(player.Running && player.Session!=before){watchQueue.Remove(entry);LeaveQueueItem();playingEntry=entry;SaveQueue();return;}
                    entry.Error=L.T("Could not play this item. Select it and retry.");SaveQueue();
                    Notify(L.T("Skipped an unavailable queue item: {0}",entry.Video.Title));if(++failures>=3){Notify(L.T("Queue paused after three failures. Check the connection or session and retry."));return;}
                }
            }catch(Exception e){Error(e);}finally{
                HideIdleMiniPlayer(); // Play returns early while another operation runs.
                advancingQueue=false;RefreshQueueRows();CloseIdlePlayerWindow();
                // A video that is still playing keeps its own mode; otherwise a retry uses the requested one.
                if(audio.HasValue && !player.Running)mediaAudio=audio.Value;
            }
        }
        bool queuePlaybackCancelled;
        // The caller adds its controls and then calls Ui.Attach, which applies the theme once.
        Form FeatureWindow(string title,Size size){return new Form{Text=L.T(title),Size=size,MinimumSize=new Size(600,350),StartPosition=FormStartPosition.CenterParent,Font=Font,AutoScaleDimensions=new SizeF(96F,96F),AutoScaleMode=AutoScaleMode.Dpi};}
        ListView FeatureList(string[] columns,int[] widths){var l=new ListView{Dock=DockStyle.Fill,View=View.Details,FullRowSelect=true,HideSelection=false,MultiSelect=false};for(int i=0;i<columns.Length;i++)l.Columns.Add(L.T(columns[i]),widths[i]);return l;}
        void OpenQueue(){
            if(queueWindow!=null){queueWindow.Activate();return;}
            queueWindow=FeatureWindow("Watch queue",new Size(850,480));var f=queueWindow;
            queueList=QueueList();f.Controls.Add(queueList);
            var buttons=new FlowLayoutPanel{Dock=DockStyle.Bottom,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink};f.Controls.Add(buttons);
            Func<WatchEntry> chosen=ChosenQueueEntry;
            buttons.Controls.Add(Ui.Button("Play selected",async delegate{var item=chosen();if(item==null || advancingQueue || operation!=null)return;item.Error="";watchQueue.Remove(item);watchQueue.Insert(0,item);SaveQueue();await AdvanceQueue(true);}));
            foreach(int direction in new[]{-1,1}){int d=direction;buttons.Controls.Add(Ui.Button(d<0?"Move up":"Move down",delegate{if(advancingQueue)return;var item=chosen();int i=watchQueue.IndexOf(item);QueueRules.Move(watchQueue,i,i+d);SaveQueue();SelectQueue(item);}));}
            buttons.Controls.Add(Ui.Button("Remove",delegate{if(advancingQueue)return;var item=chosen();if(item!=null){watchQueue.Remove(item);SaveQueue();}}));
            buttons.Controls.Add(Ui.Button("Clear queue",delegate{if(advancingQueue)return;watchQueue.Clear();SaveQueue();}));
            buttons.Controls.Add(Ui.Button("Shuffle",delegate{if(advancingQueue)return;QueueRules.Shuffle(watchQueue,new Random());SaveQueue();}));
            var auto=new CheckBox{Text=L.T("Automatically play next"),Checked=settings.AutoNext,AutoSize=true};auto.CheckedChanged+=delegate{settings.AutoNext=auto.Checked;SaveSettings();QueueChanged();};buttons.Controls.Add(auto);
            // One panel, so that a narrow window does not part the caption from its list.
            var repeat=new FlowLayoutPanel{AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,WrapContents=false,Margin=Padding.Empty};buttons.Controls.Add(repeat);
            repeat.Controls.Add(Ui.Label("Repeat",200));repeat.Controls.Add(QueueRepeatChoice());
            buttons.Controls.Add(Ui.Label("Playlists load in pages. Failed items stay here for retry. Stopping playback keeps the queue.",560));
            f.FormClosed+=delegate{queueWindow=null;queueList=null;};RefreshQueueRows();Ui.Attach(f);f.Show(this);
        }
        ComboBox QueueRepeatChoice(){
            var choice=Ui.Combo(new[]{QueueRepeat.Off,QueueRepeat.One,QueueRepeat.All},QueueRepeat.Mode(settings.QueueRepeat),150);choice.FormattingEnabled=true;
            choice.Format+=(sender,e)=>{string mode=e.ListItem as string;e.Value=L.T(mode==QueueRepeat.One?"One video":mode==QueueRepeat.All?"Whole queue":"Off");};
            choice.Width=SystemInformation.VerticalScrollBarWidth+12+choice.Items.Cast<object>().Max(x=>TextRenderer.MeasureText(choice.GetItemText(x),Font).Width);
            choice.MouseWheel+=(sender,e)=>{if(!choice.DroppedDown)((HandledMouseEventArgs)e).Handled=true;};
            choice.SelectedIndexChanged+=delegate{
                string mode=choice.SelectedItem as string;if(mode==null || mode==settings.QueueRepeat)return; // A language change selects the same item again.
                settings.QueueRepeat=mode;SaveSettings();QueueChanged();
            };
            return choice;
        }
        // Virtual: a queue holds up to 5000 rows, and adding them all again after every change is slow.
        ListView QueueList(){
            var list=FeatureList(new[]{"Video","State"},new[]{510,280});list.VirtualMode=true;
            list.RetrieveVirtualItem+=(sender,e)=>{
                var item=queueRows[e.ItemIndex];
                e.Item=new ListViewItem(new[]{item.Video.Title,item.Error.Length>0?item.Error:item.Playlist?L.T("Playlist — page {0}",item.Page+1):L.T("Queued")});
            };
            list.SearchForVirtualItem+=(sender,e)=>{
                if(!e.IsTextSearch)return;
                for(int i=0;i<queueRows.Count;i++){int at=(e.StartIndex+i)%queueRows.Count;if((queueRows[at].Video.Title??"").StartsWith(e.Text,StringComparison.CurrentCultureIgnoreCase)){e.Index=at;return;}}
            };
            return list;
        }
        WatchEntry ChosenQueueEntry(){return queueList==null || queueList.SelectedIndices.Count==0?null:queueRows[queueList.SelectedIndices[0]];}
        void SelectQueue(WatchEntry value){int i=queueList==null || value==null?-1:queueRows.IndexOf(value);if(i>=0){queueList.SelectedIndices.Add(i);queueList.EnsureVisible(i);}}
        void RefreshQueueRows(){
            if(queueList==null || queueList.IsDisposed)return;var selected=ChosenQueueEntry();
            queueList.BeginUpdate();queueList.SelectedIndices.Clear();queueRows=watchQueue.ToList();queueList.VirtualListSize=queueRows.Count;SelectQueue(selected);queueList.EndUpdate();queueList.Invalidate();
        }
        void OpenDownloads(){
            if(downloadsWindow!=null){downloadsWindow.Activate();return;}
            downloadsWindow=FeatureWindow("Downloads",new Size(970,520));var f=downloadsWindow;
            downloadList=FeatureList(new[]{"Video","Format","State","Progress / details"},new[]{310,90,120,400});f.Controls.Add(downloadList);
            downloadDetail=new TextBox{Dock=DockStyle.Bottom,Height=70,Multiline=true,ReadOnly=true,ScrollBars=ScrollBars.Vertical};f.Controls.Add(downloadDetail);
            var buttons=new FlowLayoutPanel{Dock=DockStyle.Bottom,Height=145,AutoScroll=true};f.Controls.Add(buttons);
            Func<DownloadJob> chosen=ChosenDownload;
            downloadList.SelectedIndexChanged+=delegate{RefreshDownloadDetail();};
            buttons.Controls.Add(Ui.Button("Cancel",delegate{downloads.Cancel(chosen());RefreshDownloadRows();}));
            buttons.Controls.Add(Ui.Button("Retry / resume",delegate{downloads.Retry(chosen());RefreshDownloadRows();}));
            buttons.Controls.Add(Ui.Button("Resume pending",delegate{downloads.RetryAll("Interrupted");RefreshDownloadRows();}));
            buttons.Controls.Add(Ui.Button("Retry failed",delegate{downloads.RetryAll("Failed");RefreshDownloadRows();}));
            buttons.Controls.Add(Ui.Button("Remove",delegate{downloads.Remove(chosen());RefreshDownloadRows();}));
            buttons.Controls.Add(Ui.Button("Clear completed",delegate{downloads.ClearCompleted();RefreshDownloadRows();}));
            openDownload=Ui.Button("Open file",delegate{OpenDownloadedFile(chosen());});buttons.Controls.Add(openDownload);
            buttons.Controls.Add(Ui.Button("Open folder",delegate{try{var j=chosen();string path=j==null?settings.DownloadFolder:j.Folder;Directory.CreateDirectory(path);System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(path){UseShellExecute=true});}catch(Exception e){Error(e);}}));
            buttons.Controls.Add(Ui.Label("Download limit (KiB/s; 0 = unlimited)",300));var rate=DownloadRateInput();buttons.Controls.Add(rate);
            rate.ValueChanged+=delegate{settings.DownloadLimitKiB=(int)rate.Value;SaveSettings();};
            var resume=new CheckBox{Text=L.T("Continue interrupted downloads when LowTube starts"),Checked=settings.ResumeDownloads,AutoSize=true,Margin=new Padding(3,8,3,3)};
            resume.CheckedChanged+=delegate{settings.ResumeDownloads=resume.Checked;SaveSettings();};buttons.Controls.Add(resume);
            buttons.Controls.Add(Ui.Label("Applies to new or retried jobs. Cancel and retry an active download to apply the limit.",890));
            buttons.Controls.Add(Ui.Label("One download at a time. Interrupted jobs wait for Resume. Partial files are kept; conversion may restart.",890));
            f.FormClosed+=delegate{downloadsWindow=null;downloadList=null;downloadDetail=null;openDownload=null;};RefreshDownloadRows();Ui.Attach(f);f.Show(this);
        }
        DownloadJob ChosenDownload(){return downloadList==null || downloadList.SelectedItems.Count==0?null:downloadList.SelectedItems[0].Tag as DownloadJob;}
        void OpenDownloadedFile(DownloadJob j){
            if(j==null || j.State!="Completed")return;
            try{
                string file=DownloadFiles.Existing(j);
                if(OpenDownloadOverride!=null)OpenDownloadOverride(file);
                else using(System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(file){UseShellExecute=true})){}
            }catch(Exception e){MessageBox.Show(downloadsWindow,e.Message,L.T("Open file"),MessageBoxButtons.OK,MessageBoxIcon.Information);}
        }
        void RefreshDownloadDetail(){
            if(downloadDetail==null)return;var j=ChosenDownload();openDownload.Enabled=j!=null && j.State=="Completed";
            string text=j==null?"":j.Title+Environment.NewLine+j.Folder+Environment.NewLine+j.Detail;if(downloadDetail.Text!=text)downloadDetail.Text=text;
        }
        void RefreshDownloadRows(){
            if(downloadList==null || downloadList.IsDisposed)return;
            var ids=new HashSet<string>(downloads.Jobs.Select(j=>j.Id));
            var existing=downloadList.Items.Cast<ListViewItem>().ToDictionary(x=>((DownloadJob)x.Tag).Id,x=>x);
            downloadList.BeginUpdate();
            for(int i=downloadList.Items.Count-1;i>=0;i--)if(!ids.Contains(((DownloadJob)downloadList.Items[i].Tag).Id))downloadList.Items.RemoveAt(i);
            foreach(var j in downloads.Jobs){ListViewItem row;existing.TryGetValue(j.Id,out row);
                if(row==null){row=new ListViewItem(new[]{j.Title,j.Selection.Kind,"",""}){Tag=j};downloadList.Items.Add(row);}
                string state=L.T(j.State),text=((j.State=="Downloading"?j.LastOutput:j.Detail)??"").Split('\r','\n')[0];
                if(row.SubItems[2].Text!=state)row.SubItems[2].Text=state;if(row.SubItems[3].Text!=text)row.SubItems[3].Text=text;
            }downloadList.EndUpdate();RefreshDownloadDetail();
        }
        void OpenPlaybackStatus(){
            if(playbackWindow!=null){playbackWindow.Activate();return;}
            playbackWindow=FeatureWindow("Playback status",new Size(700,560));var f=playbackWindow;
            playbackText=new TextBox{Dock=DockStyle.Fill,Multiline=true,ReadOnly=true,ScrollBars=ScrollBars.Vertical,Font=new Font("Consolas",10F)};f.Controls.Add(playbackText);
            var buttons=new FlowLayoutPanel{Dock=DockStyle.Bottom,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,Padding=new Padding(4)};f.Controls.Add(buttons);
            buttons.Controls.Add(Ui.Button("Copy",delegate{try{Clipboard.SetText(playbackText.Text);}catch(Exception e){Error(e);}}));
            buttons.Controls.Add(Ui.Button("Start over",async delegate{await RestartPlayback();}));
            buttons.Controls.Add(Ui.Button("Video settings",async delegate{await VideoSettings();}));
            buttons.Controls.Add(Ui.Button("Export diagnostics",ExportDiagnostics));
            buttons.Controls.Add(Ui.Button("Player diagnostics",async delegate{await Diagnose();}));
            f.FormClosed+=delegate{playbackWindow=null;playbackText=null;SyncStatusVisibility();};
            RefreshPlaybackStatus();Ui.Attach(f);f.Show(this);
            SyncStatusVisibility();
        }
        void RefreshPlaybackStatus(){
            if(playbackText==null)return;var p=latestPlayback;var b=new StringBuilder();
            string state=recovering?L.T("Restoring stream…"):playbackStarting?L.T("Starting mpv…"):!player.Running?L.T("Player stopped"):Json.Str(p,"paused-for-cache")=="True"?L.T("Buffering…"):Json.Str(p,"seeking")=="True"?L.T("Seeking…"):Json.Str(p,"pause")=="True"?L.T("Paused"):L.T("Playing");
            b.AppendLine(L.T("State")+": "+state);b.AppendLine(mediaTitle);b.AppendLine();
            b.AppendLine(L.T("Position")+": "+Ui.Time(Number(Json.Str(p,"time-pos"),-1))+" / "+Ui.Time(Number(Json.Str(p,"duration"),-1)));
            string[,] fields={{"Video codec","video-codec"},{"Audio codec","audio-codec"},{"Active decoder","hwdec-current"},{"Video output","current-vo"},{"GPU context","gpu-context"},{"Source FPS","container-fps"},{"Estimated video FPS","estimated-vf-fps"},{"Dropped display frames","frame-drop-count"},{"Dropped decoder frames","decoder-frame-drop-count"},{"A/V difference, s","avsync"},{"Buffered seconds","demuxer-cache-duration"},{"Cache readiness, %","cache-buffering-state"},{"Playback speed","speed"}};
            b.AppendLine(L.T("Resolution")+": "+Json.Str(p,"video-params/w","—")+" × "+Json.Str(p,"video-params/h","—"));
            for(int i=0;i<fields.GetLength(0);i++)b.AppendLine(L.T(fields[i,0])+": "+Json.Str(p,fields[i,1],"—"));
            b.AppendLine();b.AppendLine(L.T("Unavailable metrics are shown as —. Values refresh once per second while this window is open."));
            string text=b.ToString();if(playbackText.Text!=text)playbackText.Text=text;
        }
    }
}
