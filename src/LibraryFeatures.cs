using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Text;
using System.Windows.Forms;
namespace LowTube {
    public sealed partial class MainForm {
        Dictionary<string,WatchedVideo> watched=new Dictionary<string,WatchedVideo>();
        List<LocalPlaylist> localPlaylists=new List<LocalPlaylist>();
        Form localPlaylistWindow;
        ComboBox localPlaylistNames;
        ListView localPlaylistItems;
        TextBox localPlaylistFilter;
        List<int> localPlaylistRows=new List<int>(); // positions in the playlist of the rows that the filter shows
        string WatchedPath {get{return Path.Combine(Paths.Data,"watched.json");}}
        string LocalPlaylistsPath {get{return Path.Combine(Paths.Data,"local-playlists.json");}}
        void InitializeLibraryFeatures(){
            foreach(var p in UserData.Load(WatchedPath,new List<WatchedVideo>())??new List<WatchedVideo>())if(p!=null && p.Key.Length==11)watched[p.Key]=p;
            if(watched.Count==0){
                foreach(var p in resumePoints.Where(x=>x!=null))WatchedRules.Record(watched,"https://youtu.be/"+p.Key,p.Position,p.Duration,false);
                if(watched.Count>0)checkpoints.MarkWatchedDirty();
            }
            localPlaylists=LocalPlaylistRules.Clean(UserData.Load(LocalPlaylistsPath,new List<LocalPlaylist>()));
            cards.WatchProgress=v=>{WatchedVideo progress;return watched.TryGetValue(ResumeRules.Key(v.Url),out progress)?WatchedRules.Fraction(progress):0;};
            cards.ContextRequested+=(v,point)=>ShowVideoContext(v,cards,point);
            cards.QuickActionRequested+=async delegate(Video v,VideoGrid.QuickAction action){
                try{
                    if(action==VideoGrid.QuickAction.Audio)await Play(true,v);
                    else if(action==VideoGrid.QuickAction.Queue)EnqueueVideos(new[]{v});
                    else if(action==VideoGrid.QuickAction.Download)await Download(v);
                }catch(Exception e){Error(e);}
            };
            cards.ChannelRequested+=async delegate(Video v){try{await OpenChannel(v);}catch(Exception e){Error(e);}};
            videos.MouseUp+=(sender,e)=>{if(e.Button!=MouseButtons.Right)return;var hit=videos.GetItemAt(e.X,e.Y);if(hit==null)return;videos.SelectedItems.Clear();hit.Selected=true;ShowVideoContext(hit.Tag as Video,videos,e.Location);};
        }
        void RecordWatched(double pos,double duration,bool complete=false){
            WatchedVideo previous;watched.TryGetValue(ResumeRules.Key(mediaUrl),out previous);
            var change=WatchedRules.Update(watched,mediaUrl,pos,duration,mediaLive,complete);
            if(change==WatchedUpdate.Unchanged)return;
            checkpoints.MarkWatchedDirty();
            if(change==WatchedUpdate.Completed)FlushWatched();
            cards.ProgressChanged(mediaUrl,WatchedRules.Fraction(previous));
        }
        void ClearWatched(Video video){
            var key=ResumeRules.Key(video.Url);
            if(watched.Remove(key))checkpoints.MarkWatchedDirty();
            resumePoints.RemoveAll(x=>x.Key==key);
            SaveResume();FlushWatched();cards.Invalidate();
        }
        internal ContextMenuStrip BuildVideoContextMenu(Video video){
            if(video==null)return null;
            var menu=new ContextMenuStrip();
            Action<string,Action> item=(name,action)=>{var entry=menu.Items.Add(L.T(name));entry.Click+=delegate{try{action();}catch(Exception e){Error(e);}};};
            item("Play video",async delegate{await Play(false,video);});item("Audio only",async delegate{await Play(true,video);});
            item("Copy video URL",delegate{Clipboard.SetText(Rules.YouTubeUrl(video.Url));Notify(L.T("Video URL copied."));});
            item("Open in browser",delegate{Process.Start(new ProcessStartInfo(Rules.YouTubeUrl(video.Url)){UseShellExecute=true});});
            menu.Items.Add(new ToolStripSeparator());
            item("Add to queue",delegate{EnqueueVideos(new[]{video});});
            item("Play next",delegate{PlayNext(video);});
            if(ChannelTargetFor(video).Length>0)item("Open channel",async delegate{await OpenChannel(video);});
            if(video.Kind=="playlist" || ContentFeeds.IsPlaylist(video.Url)){
                item("Browse playlist",async delegate{changingFilters=true;contentType.SelectedIndex=0;changingFilters=false;await Browse(Rules.YouTubeUrl(video.Url),video.Title,currentAccount,0);});
                item("Download playlist",delegate{DownloadPlaylist(video,currentAccount);});
            }else{
                item("About video",delegate{OpenVideoInfo(video);});
                item("Similar videos",async delegate{await OpenSimilar(video);});
                item("Download",async delegate{await Download(video);});
                item("Subscribe locally",async delegate{await Subscribe(video);});
                item("Add to local playlist",delegate{ChooseLocalPlaylist(video);});
                item("Clear watched progress",delegate{ClearWatched(video);});
            }
            return menu;
        }
        void ShowVideoContext(Video video,Control owner,Point point){
            var menu=BuildVideoContextMenu(video);if(menu==null)return;
            menu.Closed+=delegate{BeginInvoke(new Action(menu.Dispose));};menu.Show(owner,point);
        }
        void EnqueueVideos(IEnumerable<Video> source){
            var items=source.Where(x=>x!=null).ToList();if(watchQueue.Count+items.Count>5000){Notify(L.T("Watch queue is full."));return;}
            watchQueue.AddRange(items.Select(v=>new WatchEntry{Video=v}));SaveQueue();Notify(L.T("Added {0} items to the watch queue.",items.Count));
        }
        void PlayNext(Video video){
            if(watchQueue.Count>=5000){Notify(L.T("Watch queue is full."));return;}
            watchQueue.Insert(0,new WatchEntry{Video=video,Account=currentAccount && video.Kind=="playlist"});SaveQueue();Notify(L.T("Added to the top of the queue: {0}",video.Title));
        }
        string AskText(string caption,string value){
            using(var f=new Form{Text=L.T(caption),ClientSize=new Size(440,115),StartPosition=FormStartPosition.CenterParent,FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false,Font=Font}){
                f.SuspendLayout();
                var text=new TextBox{Left=15,Top=15,Width=410,Text=value,MaxLength=100};f.Controls.Add(text);
                var ok=Ui.Button("Save",delegate{f.DialogResult=DialogResult.OK;});
                var cancel=Ui.Button("Cancel",delegate{f.DialogResult=DialogResult.Cancel;});ok.TabIndex=0;cancel.TabIndex=1;ok.AutoSizeMode=cancel.AutoSizeMode=AutoSizeMode.GrowAndShrink;
                // Captions differ in width, so the panel places the buttons.
                var buttons=new FlowLayoutPanel{Dock=DockStyle.Bottom,Height=55,FlowDirection=FlowDirection.RightToLeft,Padding=new Padding(0,0,7,0)};buttons.Controls.Add(cancel);buttons.Controls.Add(ok);f.Controls.Add(buttons);
                f.AcceptButton=ok;f.CancelButton=cancel;Ui.Attach(f);
                f.AutoScaleDimensions=new SizeF(96F,96F);f.AutoScaleMode=AutoScaleMode.Dpi;f.ResumeLayout(false);f.PerformLayout();
                return f.ShowDialog(this)==DialogResult.OK?text.Text:null;
            }
        }
        LocalPlaylist NewLocalPlaylist(){
            if(localPlaylists.Count>=200){Notify(L.T("Up to 200 local playlists are supported."));return null;}
            string name=AskText("New playlist","");if(name==null)return null;
            try{var p=new LocalPlaylist{Name=LocalPlaylistRules.Name(name)};localPlaylists.Add(p);SaveLocalPlaylists();RefreshLocalPlaylistNames(p.Id);return p;}catch(Exception e){Error(e);return null;}
        }
        bool SaveLocalPlaylists(){
            // The write queue reports a refused file once; an edit made by the user is reported every time.
            try{UserData.RequireLoaded(LocalPlaylistsPath);}catch(UnreadDataException e){Error(e);return false;}
            string path=LocalPlaylistsPath,snapshot=Json.Serializer().Serialize(localPlaylists);
            playbackWrites.Queue(path,()=>Json.SaveSerialized(path,snapshot,true));return true;
        }
        void AddLocalVideo(LocalPlaylist p,Video v){
            if(p==null)return;if(p.Items.Count>=1000){Notify(L.T("A local playlist can contain up to 1000 videos."));return;}
            p.Items.Add(v);bool saved=SaveLocalPlaylists();RefreshLocalPlaylistRows();if(saved)Notify(L.T("Added to local playlist: {0}",p.Name));
        }
        void ChooseLocalPlaylist(Video video){
            if(localPlaylists.Count==0){AddLocalVideo(NewLocalPlaylist(),video);return;}
            using(var f=FeatureWindow("Add to local playlist",new Size(620,360))){
                var list=new ListBox{Dock=DockStyle.Fill};foreach(var p in localPlaylists)list.Items.Add(p.Name);list.SelectedIndex=0;f.Controls.Add(list);
                var buttons=new FlowLayoutPanel{Dock=DockStyle.Bottom,Height=50};f.Controls.Add(buttons);
                buttons.Controls.Add(Ui.Button("Add",delegate{if(list.SelectedIndex>=0){AddLocalVideo(localPlaylists[list.SelectedIndex],video);f.Close();}}));
                buttons.Controls.Add(Ui.Button("New playlist",delegate{var p=NewLocalPlaylist();if(p!=null){AddLocalVideo(p,video);f.Close();}}));Ui.Attach(f);f.ShowDialog(this);
            }
        }
        LocalPlaylist SelectedLocalPlaylist(){return localPlaylistNames==null || localPlaylistNames.SelectedIndex<0 || localPlaylistNames.SelectedIndex>=localPlaylists.Count?null:localPlaylists[localPlaylistNames.SelectedIndex];}
        void RefreshLocalPlaylistNames(string id=null){
            if(localPlaylistNames==null)return;id=id??(SelectedLocalPlaylist()==null?"":SelectedLocalPlaylist().Id);
            localPlaylistNames.BeginUpdate();localPlaylistNames.Items.Clear();foreach(var p in localPlaylists)localPlaylistNames.Items.Add(p.Name);localPlaylistNames.EndUpdate();
            int index=localPlaylists.FindIndex(x=>x.Id==id);localPlaylistNames.SelectedIndex=localPlaylists.Count==0?-1:Math.Max(0,index);RefreshLocalPlaylistRows();
        }
        void RefreshLocalPlaylistRows(int selected=-1){
            if(localPlaylistItems==null)return;var p=SelectedLocalPlaylist();localPlaylistItems.BeginUpdate();localPlaylistItems.Items.Clear();
            localPlaylistRows=p==null?new List<int>():LocalPlaylistRules.Find(p.Items,localPlaylistFilter.Text);
            foreach(int i in localPlaylistRows){var v=p.Items[i];localPlaylistItems.Items.Add(new ListViewItem(new[]{v.Title,v.Channel}){Tag=v});}localPlaylistItems.EndUpdate();
            selected=Math.Min(selected,localPlaylistItems.Items.Count-1);
            if(selected>=0){localPlaylistItems.Items[selected].Selected=true;localPlaylistItems.Items[selected].EnsureVisible();}
        }
        void OpenLocalPlaylists(){
            if(localPlaylistWindow!=null){localPlaylistWindow.Activate();return;}
            var f=FeatureWindow("Local playlists",new Size(900,550));localPlaylistWindow=f;
            localPlaylistItems=FeatureList(new[]{"Video","Channel"},new[]{560,260});f.Controls.Add(localPlaylistItems);
            var top=new FlowLayoutPanel{Dock=DockStyle.Top,AutoSize=true};f.Controls.Add(top);localPlaylistNames=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList,Width=300};localPlaylistNames.SelectedIndexChanged+=delegate{RefreshLocalPlaylistRows();};top.Controls.Add(localPlaylistNames);
            top.Controls.Add(Ui.Button("New playlist",delegate{NewLocalPlaylist();}));
            top.Controls.Add(Ui.Button("Rename",delegate{var p=SelectedLocalPlaylist();if(p==null)return;string name=AskText("Rename",p.Name);if(name==null)return;try{p.Name=LocalPlaylistRules.Name(name);SaveLocalPlaylists();RefreshLocalPlaylistNames(p.Id);}catch(Exception e){Error(e);}}));
            var delete=Ui.Button("Delete playlist",delegate{var p=SelectedLocalPlaylist();if(p!=null && MessageBox.Show(f,L.T("Delete local playlist “{0}”?",p.Name),L.T("Delete playlist"),MessageBoxButtons.YesNo)==DialogResult.Yes){localPlaylists.Remove(p);SaveLocalPlaylists();RefreshLocalPlaylistNames();}});top.Controls.Add(delete);top.SetFlowBreak(delete,true);
            var move=new List<Button>();
            var find=Ui.Label("Find in playlist",300);find.Margin=new Padding(3,10,3,3);top.Controls.Add(find);localPlaylistFilter=new TextBox{Width=230,MaxLength=100,Margin=new Padding(3,6,12,3),AccessibleName=L.T("Find in playlist")};top.Controls.Add(localPlaylistFilter);
            // A step past hidden rows would look like nothing happened.
            localPlaylistFilter.TextChanged+=delegate{foreach(var button in move)button.Enabled=String.IsNullOrWhiteSpace(localPlaylistFilter.Text);RefreshLocalPlaylistRows();};
            top.Controls.Add(Ui.Button("Export library",delegate{ExportLibrary(f);}));top.Controls.Add(Ui.Button("Import library",delegate{ImportLibrary(f);}));
            var bottom=new FlowLayoutPanel{Dock=DockStyle.Bottom,Height=115,AutoScroll=true};f.Controls.Add(bottom);
            bottom.Controls.Add(Ui.Button("Play playlist",async delegate{
                var p=SelectedLocalPlaylist();if(p==null || p.Items.Count==0 || operation!=null || advancingQueue)return;
                if(watchQueue.Count+p.Items.Count>5000){Notify(L.T("Watch queue is full."));return;}
                await ResetContinuity();watchQueue.InsertRange(0,p.Items.Select(v=>new WatchEntry{Video=v}));SaveQueue();await AdvanceQueue(true,false);
            }));
            bottom.Controls.Add(Ui.Button("Add to queue",delegate{var p=SelectedLocalPlaylist();if(p!=null)EnqueueVideos(p.Items);}));
            bottom.Controls.Add(Ui.Button("Download playlist",delegate{var p=SelectedLocalPlaylist();if(p!=null && p.Items.Count>0)DownloadPlaylist(p);}));
            foreach(int dir in new[]{-1,1}){int d=dir;var step=Ui.Button(d<0?"Move up":"Move down",delegate{var p=SelectedLocalPlaylist();int i=localPlaylistItems.SelectedIndices.Count==0?-1:localPlaylistItems.SelectedIndices[0];if(p==null || i<0 || i+d<0 || i+d>=p.Items.Count)return;QueueRules.Move(p.Items,i,i+d);SaveLocalPlaylists();RefreshLocalPlaylistRows(i+d);});move.Add(step);bottom.Controls.Add(step);}
            bottom.Controls.Add(Ui.Button("Remove",delegate{var p=SelectedLocalPlaylist();if(p==null || localPlaylistItems.SelectedIndices.Count==0)return;int row=localPlaylistItems.SelectedIndices[0];p.Items.RemoveAt(localPlaylistRows[row]);SaveLocalPlaylists();RefreshLocalPlaylistRows(row);}));
            var url=new TextBox{Width=430,MaxLength=2048};bottom.Controls.Add(url);
            bottom.Controls.Add(Ui.Button("Add video URL",delegate{try{var p=SelectedLocalPlaylist();if(p==null)return;string clean=Rules.YouTubeUrl(url.Text);if(ResumeRules.Key(clean).Length==0)throw new ArgumentException(L.T("Enter a video URL, not a playlist URL."));localPlaylistFilter.Clear();AddLocalVideo(p,new Video{Url=clean,Id=ResumeRules.Key(clean),Title=clean});url.Clear();}catch(Exception e){Error(e);}}));
            localPlaylistItems.ItemActivate+=async delegate{if(localPlaylistItems.SelectedItems.Count>0)await Play(false,localPlaylistItems.SelectedItems[0].Tag as Video);};
            localPlaylistItems.MouseUp+=(sender,e)=>{if(e.Button==MouseButtons.Right){var hit=localPlaylistItems.GetItemAt(e.X,e.Y);if(hit!=null)ShowVideoContext(hit.Tag as Video,localPlaylistItems,e.Location);}};
            f.FormClosed+=delegate{localPlaylistWindow=null;localPlaylistItems=null;localPlaylistNames=null;localPlaylistFilter=null;};RefreshLocalPlaylistNames();Ui.Attach(f);f.Show(this);
        }
        void ExportLibrary(Form owner){
            using(var dialog=new SaveFileDialog{Title=L.T("Export library"),Filter="JSON (*.json)|*.json",FileName="LowTube-library-"+DateTime.Now.ToString("yyyyMMdd")+".json"})
                if(dialog.ShowDialog(owner)==DialogResult.OK)ExportLibrary(dialog.FileName,text=>MessageBox.Show(owner,text,L.T("Export library"),MessageBoxButtons.OK,MessageBoxIcon.Warning));
        }
        void ExportLibrary(string path,Action<string> failed){
            // A list that could not be read must not become an empty backup.
            try{UserData.RequireLoaded(LocalPlaylistsPath);Json.SaveSerialized(path,LibraryBackup.Write(localPlaylists,LocalFeeds.LoadForEdit()),true);Notify(L.T("Library exported."));}
            catch(Exception e){failed(L.T("The library was not exported.")+"\n\n"+e.Message);}
        }
        void ImportLibrary(Form owner){
            using(var dialog=new OpenFileDialog{Title=L.T("Import library"),Filter="JSON (*.json)|*.json"})
                if(dialog.ShowDialog(owner)==DialogResult.OK)ImportLibrary(dialog.FileName,text=>MessageBox.Show(owner,text,L.T("Import library"),MessageBoxButtons.YesNo,MessageBoxIcon.Question)==DialogResult.Yes,
                    text=>MessageBox.Show(owner,text,L.T("Import library"),MessageBoxButtons.OK,MessageBoxIcon.Information));
        }
        // Each file is saved before the window or the feeds use its new contents. The import can be repeated, so a half that failed needs no undo.
        void ImportLibrary(string path,Func<string,bool> confirm,Action<string> tell){
            bool playlistsSaved=false;
            try{
                UserData.RequireLoaded(LocalPlaylistsPath);
                var file=LibraryBackup.Read(UserData.Read(path));var plan=file.Merge(localPlaylists,LocalFeeds.LoadForEdit());
                if(!plan.ChangesPlaylists && !plan.ChangesChannels){tell(plan.Summary());return;}
                if(!confirm(plan.Summary()+"\n\n"+L.T("Nothing is removed or renamed. Import?")))return;
                // A subscription could be added while the question was open.
                plan=file.Merge(localPlaylists,LocalFeeds.LoadForEdit());
                if(plan.ChangesPlaylists){
                    string snapshot=LibraryBackup.Serialize(plan.Playlists);playbackWrites.Flush().Wait(); // The writer thread uses the same file.
                    Json.SaveSerialized(LocalPlaylistsPath,snapshot,true);localPlaylists=plan.Playlists;playlistsSaved=true;RefreshLocalPlaylistNames();
                }
                if(plan.ChangesChannels){LocalFeeds.Save(plan.Channels);QueueChannels(plan.NewChannels,false,"all",0,1,true);}
                Notify(L.T("Library imported."));
            }catch(Exception e){tell(L.T(playlistsSaved?"The playlists were imported, but the channels were not saved. Import the file again to add them.":"The library was not imported. Nothing was changed.")+"\n\n"+e.Message);}
        }
        NumericUpDown DownloadRateInput(){return new NumericUpDown{Minimum=0,Maximum=1048576,Value=Math.Max(0,Math.Min(1048576,settings.DownloadLimitKiB)),Width=120,ThousandsSeparator=true,Increment=128};}
        void ExportDiagnostics(){
            try{using(var dialog=new SaveFileDialog{Title=L.T("Export diagnostics"),Filter="Text (*.txt)|*.txt",FileName="LowTube-diagnostics-"+DateTime.Now.ToString("yyyyMMdd-HHmmss")+".txt"}){
                if(dialog.ShowDialog(this)!=DialogResult.OK)return;
                var versions=new StringBuilder();versions.AppendLine("LowTube: "+AppVersion.Current);
                foreach(string tool in new[]{"mpv","yt-dlp","ffmpeg","ffprobe","node"}){
                    try{bool embedded=tool=="yt-dlp" && ExtractorRuntime.Embedded;var path=embedded?ExtractorRuntime.Python:Paths.Tool(tool);versions.AppendLine((embedded?"yt-dlp CPython":tool)+": "+(File.Exists(path)?DiagnosticReport.Atom(FileVersionInfo.GetVersionInfo(path).FileVersion):"not installed"));}catch(Exception){versions.AppendLine(tool+": unavailable");}
                }
                File.WriteAllText(dialog.FileName,DiagnosticReport.Build(settings,latestPlayback,continuityEvents,watchQueue.Count,downloads.Jobs.Count,versions.ToString()),new UTF8Encoding(true));Notify(L.T("Diagnostics exported."));
            }}catch(Exception e){Error(e);}
        }
    }
}
