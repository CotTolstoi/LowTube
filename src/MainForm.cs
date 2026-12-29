using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace LowTube {
    public sealed partial class MainForm : Form {
        Settings settings;
        readonly UiPoster ui;
        readonly ToolTip compactTips=new ToolTip();
        Rectangle layoutWorkingArea;
        List<Video> history;
        List<Video> subscriptionFeed=new List<Video>();
        readonly Player player=new Player();
        CancellationTokenSource operation;
        CancellationTokenSource startupSessionRefresh;
        Task startupRefreshTask=Task.FromResult(false);
        bool sessionRefreshNeedsSync;
        string sessionBeforeRefresh="",sessionAfterRefresh="";
        TableLayoutPanel shell,mainLayout,top,brandHeader,statusBar;
        Label brand;
        PictureBox brandMark;
        Bitmap brandMarkBitmap;
        Color brandMarkColor;
        int brandMarkSize;
        Panel sidebar;
        FlowLayoutPanel nav,views,pageNavigation,row1,row2;
        readonly Dictionary<Button,string> navTargets=new Dictionary<Button,string>();
        Font navHeaderFont;
        int cachedNavWidth=174,cachedNavHeight=28,cachedHeaderHeight=18;
        bool updatingSidebar;
        Button searchButton,accountButton;
        TextBox search,log;
        ListView videos;
        VideoGrid cards;Panel videoHost;Label feedTitle;
        MiniPlayerBar miniPlayer;
        ComboBox quality,decoder,renderer,contentType,channelFilter;
        List<Video> displayRows=new List<Video>();bool changingFilters;string displayedLabel="";
        string ContentKind {get{return contentType==null?"all":ContentFeeds.Kinds[Math.Max(0,contentType.SelectedIndex)];}}
        string ChannelFilterId {get{var c=channelFilter==null?null:channelFilter.SelectedItem as LocalChannel;return c==null?"":c.Id;}}
        string mediaId="",mediaChannel="",mediaTitle="",mediaUrl="",mediaTracksUrl="";bool mediaAudio,videoSettingsOpen,playbackStarting,initializing=true,miniPlayerVisible,statusVisibleSent;
        List<SubtitleTrack> mediaSubtitleTracks=new List<SubtitleTrack>();
        List<AudioTrackOption> mediaAudioTracks=new List<AudioTrackOption>();
        readonly object sponsorGate=new object();
        CancellationTokenSource sponsorCancel;
        CheckBox avc,fps;
        Label status,accountLabel;
        Button cancel,consoleToggle,previousPage,nextPageButton;
        readonly System.Windows.Forms.Timer extractorWarmup=new System.Windows.Forms.Timer{Interval=900};
        Task activePlay;
        string openingKey="";
        bool openingAudio;
        int waitingPlays;
        int playRequest;
        int PageSize {get{return Paging.Size(settings.PageSize);}}
        readonly List<Control> locked=new List<Control>();
        string currentTarget="",currentLabel="";
        bool currentAccount;
        int page;
        bool pageHasMore;
        bool closing,diagnosing,consoleVisible;
        string playbackDetails="";
        
        public MainForm() {
            ui=new UiPoster(this);
            SuspendLayout();StartupTrace.Mark("main window construction");
            Directory.CreateDirectory(Paths.Data);
            settings=UserData.Load(Path.Combine(Paths.Data,"settings.json"),new Settings())??new Settings();
            ResourceProfiles.Normalize(settings);
            L.Set(settings.Language);Theme.Set(settings.Theme);
            history=new List<Video>();StartupTrace.Mark("settings loaded");
            Text=L.WindowTitle;
            Size=new Size(1200,820); StartPosition=FormStartPosition.CenterScreen;
            Font=new Font("Segoe UI",9F); BackColor=Color.FromArgb(245,247,250);
            shell=new TableLayoutPanel {Dock=DockStyle.Fill,ColumnCount=2,RowCount=2,Padding=new Padding(10,10,10,8)};
            shell.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute,200));shell.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));
            shell.RowStyles.Add(new RowStyle(SizeType.AutoSize));shell.RowStyles.Add(new RowStyle(SizeType.Percent,100));Controls.Add(shell);
            brandHeader=new TableLayoutPanel{Dock=DockStyle.Fill,ColumnCount=2,RowCount=1,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,Margin=new Padding(0,0,12,4),Padding=Padding.Empty};
            brandHeader.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));brandHeader.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));
            brandHeader.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            brandMark=new PictureBox{Size=new Size(26,26),SizeMode=PictureBoxSizeMode.Zoom,Margin=new Padding(2,2,3,2),Anchor=AnchorStyles.Left};
            brand=new Label{Text="LowTube",Tag="data",Dock=DockStyle.Fill,TextAlign=ContentAlignment.MiddleLeft,Font=new Font("Segoe UI",14F,FontStyle.Bold),Margin=Padding.Empty};
            brand.FontChanged+=delegate{UpdateBrandMark();};
            brandHeader.Controls.Add(brandMark,0,0);brandHeader.Controls.Add(brand,1,0);shell.Controls.Add(brandHeader,0,0);
            var layout=new TableLayoutPanel { Dock=DockStyle.Fill,ColumnCount=1,RowCount=8,Padding=new Padding(8,0,0,0) };
            mainLayout=layout;
            layout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));
            for(int i=0;i<8;i++)layout.RowStyles.Add(i==4?new RowStyle(SizeType.Percent,100):new RowStyle(SizeType.AutoSize));
            shell.Controls.Add(layout,1,1);
            top=new TableLayoutPanel { Dock=DockStyle.Fill,ColumnCount=3,RowCount=1,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,Margin=Padding.Empty };
            top.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100)); top.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize)); top.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
            search=new TextBox { Dock=DockStyle.Fill,Margin=new Padding(0,5,8,0),Font=new Font("Segoe UI",11F) };
            search.KeyDown+=async delegate(object sender,KeyEventArgs e) { if(e.KeyCode==Keys.Enter) { e.SuppressKeyPress=true; if(operation==null && !initializing) await Search(); } };
            searchButton=Button(L.T("Search / URL"),async delegate { await Search(); },true);searchButton.AutoSizeMode=AutoSizeMode.GrowAndShrink;
            accountButton=Button(L.T("Account"),delegate { Account(); },true);accountButton.AutoSizeMode=AutoSizeMode.GrowAndShrink;
            top.Controls.Add(search,0,0); top.Controls.Add(searchButton,1,0); top.Controls.Add(accountButton,2,0);
            shell.Controls.Add(top,1,0);
            sidebar=new Panel{Dock=DockStyle.Fill,Name="Sidebar",Padding=new Padding(0,0,4,0),Margin=Padding.Empty};
            nav=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,WrapContents=false,Margin=Padding.Empty,Padding=Padding.Empty};
            nav.SizeChanged+=delegate{UpdateSidebarScrollOnly();};
            accountLabel=new Label{Dock=DockStyle.Bottom,Height=26,AutoSize=false,AutoEllipsis=true,Padding=new Padding(0,0,0,4),TextAlign=ContentAlignment.MiddleLeft};
            sidebar.Controls.Add(nav);sidebar.Controls.Add(accountLabel);shell.Controls.Add(sidebar,0,1);
            feedTitle=new Label{UseMnemonic=false,AutoSize=true,AutoEllipsis=true,Text=L.T("Local history"),Dock=DockStyle.Fill,TextAlign=ContentAlignment.MiddleLeft,Font=new Font("Segoe UI",14F,FontStyle.Bold),Tag="data"};layout.Controls.Add(BuildFeedBar(),0,0);
            views=Flow();
            views.Controls.Add(Button(L.T("Cards"),delegate{SetView(true);},false));views.Controls.Add(Button(L.T("List"),delegate{SetView(false);},false));
            contentType=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList,Width=110};foreach(string name in ContentFeeds.Labels)contentType.Items.Add(L.T(name));contentType.SelectedIndex=0;views.Controls.Add(contentType);locked.Add(contentType);
            channelFilter=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList,Width=135,FormattingEnabled=true};channelFilter.Format+=(s,e)=>{var c=e.ListItem as LocalChannel;if(c!=null)e.Value=c.Title;};channelFilter.Items.Add(new LocalChannel{Title=L.T("All channels")});channelFilter.SelectedIndex=0;views.Controls.Add(channelFilter);locked.Add(channelFilter);
            contentType.SelectedIndexChanged+=async delegate{if(!changingFilters)await ChangeContentKind();};
            channelFilter.SelectedIndexChanged+=async delegate{if(!changingFilters && (currentTarget==":local-subscriptions" || currentTarget==":youtube-subscriptions"))await SubscriptionView(currentTarget==":youtube-subscriptions");};
            previousPage=CompactButton("← Previous",async delegate{await ChangePage(Math.Max(0,page-1));},true);
            nextPageButton=CompactButton("Next →",async delegate{await NextPage();},true);
            pageNavigation=new FlowLayoutPanel{AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,WrapContents=false,Margin=Padding.Empty};pageNavigation.Controls.Add(previousPage);pageNavigation.Controls.Add(nextPageButton);views.Controls.Add(pageNavigation);layout.Controls.Add(views,0,1);
            row1=Flow();row1.MinimumSize=new Size(0,29);quality=Combo(new[]{"144","240","360","480","720","1080","1440","2160"},settings.Height.ToString(),78);
            avc=new CheckBox { Text=L.T("H.264 only"),Checked=settings.H264,AutoSize=true,Margin=new Padding(9,7,2,0) };
            fps=new CheckBox { Text="≤30 FPS",Checked=settings.Fps30,AutoSize=true,Margin=new Padding(9,7,2,0) };
            SetCompactTip(fps,"Playback: up to 30 FPS");
            row1.Controls.Add(Label(L.T("Resolution:"))); row1.Controls.Add(quality); row1.Controls.Add(avc); row1.Controls.Add(fps);
            row2=Flow(); decoder=Combo(Rules.Decoders,settings.Decoder,112);renderer=Combo(Rules.Renderers,settings.Renderer,82);
            Action matchRenderer=delegate{renderer.SelectedItem=Rules.CompatibleRenderer((string)decoder.SelectedItem,(string)renderer.SelectedItem);};
            decoder.SelectedIndexChanged+=delegate{matchRenderer();};renderer.SelectedIndexChanged+=delegate{matchRenderer();};matchRenderer();
            SetCompactTip(decoder,"Decoder:");SetCompactTip(renderer,"Renderer:");
            row2.Controls.Add(Label(L.T("Decoder:")));row2.Controls.Add(decoder);row2.Controls.Add(Label(L.T("Renderer:")));row2.Controls.Add(renderer);
            row2.Controls.Add(CompactButton("Available formats",async delegate { await Formats(); },true));
            row2.Controls.Add(CompactButton("Player diagnostics",async delegate { await Diagnose(); },false));
            foreach(Control child in views.Controls)Tighten(child);
            foreach(Control child in pageNavigation.Controls)Tighten(child);
            foreach(Control child in row2.Controls)Tighten(child);
            layout.Controls.Add(row1,0,2);layout.Controls.Add(row2,0,3);
            foreach(Control c in new Control[]{quality,avc,fps,decoder,renderer}) locked.Add(c);
            videos=new ListView { Dock=DockStyle.Fill,View=View.Details,FullRowSelect=true,MultiSelect=false,HideSelection=false,BorderStyle=BorderStyle.FixedSingle };
            videos.Columns.Add(L.T("Video"),570);videos.Columns.Add(L.T("Channel"),210);videos.Columns.Add(L.T("Duration"),85);videos.Columns.Add(L.T("Date"),145);
            videos.ItemActivate+=async delegate { if(videos.SelectedItems.Count>0)await Play(false); };
            videoHost=new Panel{Dock=DockStyle.Fill};videoHost.Controls.Add(videos);
            cards=new VideoGrid{Dock=DockStyle.Fill};cards.ThumbnailConcurrency=VideoGrid.ThumbnailConcurrencyFor(settings);cards.Activated+=async delegate{await Play(false);};videoHost.Controls.Add(cards);
            cards.SelectionChanged+=delegate{if(cards.Focused)WarmSelectedVideo();};
            videos.SelectedIndexChanged+=delegate{if(!settings.CardView && videos.Focused)WarmSelectedVideo();};
            cards.Visible=settings.CardView;videos.Visible=!settings.CardView;layout.Controls.Add(videoHost,0,4);
            miniPlayer=new MiniPlayerBar{Visible=false,Height=0};
            layout.Controls.Add(miniPlayer,0,5);
            layout.RowStyles[5]=new RowStyle(SizeType.Absolute,0);
            miniPlayer.PlayPauseRequested+=delegate{TogglePause();};
            miniPlayer.SeekDeltaRequested+=async delegate(int delta){await Control("seek",delta,"relative");};
            miniPlayer.SeekAbsoluteRequested+=async delegate(double pos){await Control("seek",pos,"absolute");};
            miniPlayer.NextRequested+=async delegate{await AdvanceQueue(true);};
            miniPlayer.StopRequested+=delegate{StopPlayer();};
            miniPlayer.MuteToggled+=async delegate{await Control("cycle","mute");};
            miniPlayer.VolumeChanged+=delegate(int vol){QueueVolumeUpdate(vol);};
            miniPlayer.FocusPlayerRequested+=delegate{player.FocusWindow();};
            miniPlayer.SwitchToVideoRequested+=async delegate{
                if(!mediaAudio || String.IsNullOrEmpty(mediaUrl))return;
                await PlayFrom(false,CurrentVideo(),false,1,-1,true);
            };
            miniPlayer.OnTopChanged+=async delegate(bool onTop){
                try{settings.PlayerOnTop=onTop;SaveSettings();if(player.Running && !mediaAudio)await player.Command("set_property","ontop",onTop);}
                catch(Exception e){Error(e);}
            };
            miniPlayer.ContextRequested+=(owner,point)=>ShowMiniPlayerContext(owner,point);
            log=new TextBox { Dock=DockStyle.Fill,Multiline=true,ReadOnly=true,ScrollBars=ScrollBars.Vertical,Visible=false,Height=0,MinimumSize=Size.Empty,Margin=Padding.Empty,Font=new Font("Consolas",8.5F),BackColor=Color.White };
            layout.Controls.Add(log,0,6);
            statusBar=new TableLayoutPanel{Dock=DockStyle.Fill,Name="StatusBar",ColumnCount=3,RowCount=1,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,Margin=Padding.Empty};
            statusBar.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));
            statusBar.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
            statusBar.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
            statusBar.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            status=new Label{UseMnemonic=false,Dock=DockStyle.Fill,AutoEllipsis=true,TextAlign=ContentAlignment.MiddleLeft,Cursor=Cursors.Hand,Margin=Padding.Empty};
            cancel=Button(L.T("Cancel"),delegate{playRequest++;if(operation!=null)operation.Cancel();},false);
            cancel.AutoSizeMode=AutoSizeMode.GrowAndShrink;cancel.Enabled=false;cancel.Visible=false;
            consoleToggle=Button(L.T("Console"),delegate{ToggleConsole();},false);
            consoleToggle.AutoSizeMode=AutoSizeMode.GrowAndShrink;
            SetCompactTip(consoleToggle,"Show or hide log console");
            statusBar.Controls.Add(status,0,0);statusBar.Controls.Add(cancel,1,0);statusBar.Controls.Add(consoleToggle,2,0);
            layout.Controls.Add(statusBar,0,7);
            InitializeWorkspace();
            BuildSidebarNav();
            foreach(Control child in statusBar.Controls)if(child is Button){Tighten(child);child.Margin=new Padding(4,1,0,1);}
            log.DoubleClick+=delegate{if(log.TextLength>0)ShowReport(L.T("Details"),log.Text);};
            Disposed+=delegate{compactTips.Dispose();};
            Shown+=delegate{FitWorkingArea();};
            LocationChanged+=delegate{if(Visible && WindowState==FormWindowState.Normal)FitWorkingArea();};
            Resize+=delegate{if(!closing && !IsDisposed)SyncStatusVisibility();};
            UpdateAccountLabel(); HistoryView(0);
            foreach(var control in locked)control.Enabled=false;
            extractorWarmup.Tick+=delegate{
                if(initializing || closing || closePending || operation!=null || recovering || preparingNext ||
                    videoSettingsOpen || stoppingPlayer || playbackStarting)return;
                if(ExtractorRuntime.Embedded && startupSessionRefresh==null && (!settings.AuthMedia || settings.Auth=="none"))
                    GuestExtractor.Shared.Maintain(FeedSettings());
                player.Maintain(PlayerMaintenanceSettings(),Append);
            };
            bool painted=false;Paint+=async delegate{if(painted)return;painted=true;StartupTrace.Mark("first window paint");extractorWarmup.Start();await StartupTrace.Save();};
            Shown+=async delegate {
                StartupTrace.Mark("window shown");await Task.Yield();StartupTrace.Mark("UI message loop ready");
                status.Text=L.T("Loading local history…");
                try{
                    var loaded=await Task.Run(delegate{return UserData.Load(Path.Combine(Paths.Data,"history.json"),new List<Video>())??new List<Video>();});
                    if(closing)return;history=loaded.Where(v=>v!=null).Take(500).ToList();HistoryView(0);
                    string missing=await Task.Run(delegate{ExtractorUpdate.Restore();foreach(string name in new[]{"yt-dlp","mpv","ffmpeg","ffprobe"})try{if(name!="yt-dlp" || !ExtractorRuntime.Embedded)Paths.Tool(name);}catch(FileNotFoundException){return name;}return File.Exists(JavaScriptRuntime.Executable)?"":"node";});
                    if(closing)return;if(missing.Length>0)Append(L.T("Close LowTube and run SETUP.cmd first. Internet access is required to install components."));
                    else if(!ExtractorRuntime.Embedded && !File.Exists(Path.Combine(Paths.Root,"tools","yt-dlp","yt-dlp.exe")))Append(L.T("For faster HDD startup, close LowTube and run SETUP.cmd to install the portable extractor."));
                }catch(Exception e){if(!closing)Error(e);}
                finally{initializing=false;if(!closing && !closePending){foreach(var control in locked)control.Enabled=true;UpdatePageButtons();StartupTrace.Mark("history and tool checks ready");OfferInterruptedDownloads();}}
                if(!closing && !closePending){
                    var sessionCleanup=Task.Run(()=>SavedSession.Lease.Cleanup());
                    bool willRefreshBrowser=settings.Auth=="saved" && SavedSession.Exists && !String.IsNullOrWhiteSpace(BrowserSessions.Profile(settings));
                    if(!willRefreshBrowser && ExtractorRuntime.Embedded && operation==null && (!settings.AuthMedia || settings.Auth=="none"))
                        GuestExtractor.Shared.Maintain(FeedSettings());
                    StartFeeds();
                    if(settings.Auth=="saved" && SavedSession.Exists){
                        if(willRefreshBrowser)startupRefreshTask=RefreshSessionAtStartup();
                        else Append(L.T("Automatic session refresh needs a selected browser profile. Connect YouTube in Account."));
                    }
                    var saveTrace=StartupTrace.Save();
                    try{await player.Prepare(settings,Append);}catch(Exception e){if(!closing)Append(Rules.Redact(e.Message));}
                    await saveTrace;
                }
            };
            player.PlaybackEnded+=(endedSession,preparedNext)=>{if(!closing && !IsDisposed)BeginInvoke(new Action(async delegate{try{await OnEnded(endedSession,preparedNext);}catch(Exception e){Error(e);}}));};
            player.QuickSettingRequested+=delegate(string key,string value){if(!closing && !IsDisposed)BeginInvoke(new Action(async delegate{await VideoSettings(key,value);}));};
            player.SettingsRequested+=delegate{if(!closing && !IsDisposed)BeginInvoke(new Action(async delegate{await VideoSettings();}));};
            player.Stopped+=delegate{CancelSponsorBlock();};
            FormClosing+=delegate{CancelSponsorBlock();};
            Disposed+=delegate{CancelSponsorBlock();};
            Action languageChanged=delegate{
                Text=L.WindowTitle;
                changingFilters=true;int typeIndex=contentType.SelectedIndex;contentType.Items.Clear();foreach(string name in ContentFeeds.Labels)contentType.Items.Add(L.T(name));contentType.SelectedIndex=typeIndex;
                int channelIndex=channelFilter.SelectedIndex;channelFilter.Items[0]=new LocalChannel{Title=L.T("All channels")};channelFilter.SelectedIndex=channelIndex;changingFilters=false;
                UpdateAccountLabel();status.Text=L.T("Ready");
                currentLabel=L.Relocalize(currentLabel);RelocalizeFeed();
            };
            L.Changed+=languageChanged;Disposed+=delegate{L.Changed-=languageChanged;};Ui.Attach(this);
            Action themeChanged=delegate{if(!IsDisposed){UpdateBrandMark();if(miniPlayer!=null)miniPlayer.ApplyTheme();}};
            Theme.Changed+=themeChanged;Disposed+=delegate{
                Theme.Changed-=themeChanged;
                if(brandMark!=null)brandMark.Image=null;
                if(brandMarkBitmap!=null){brandMarkBitmap.Dispose();brandMarkBitmap=null;}
                if(navHeaderFont!=null){navHeaderFont.Dispose();navHeaderFont=null;}
            };
            UpdateBrandMark();
            Action metricsChanged=delegate{if(!IsDisposed){UpdateMetricsForFont();PerformLayout();}};
            L.Changed+=metricsChanged;Disposed+=delegate{L.Changed-=metricsChanged;};
            AutoScaleDimensions=new SizeF(96F,96F);
            AutoScaleMode=AutoScaleMode.Dpi;
            ResumeLayout(false);PerformLayout();
            UpdateMetricsForFont();PerformLayout();
            StartupTrace.Mark("main controls ready");
            FormClosing+=async delegate(object sender,FormClosingEventArgs e){await CloseWorkspace(e);};
        }
        async Task RefreshSessionAtStartup(){
            var own=new CancellationTokenSource();startupSessionRefresh=own;own.CancelAfter(15000);
            try{
                string browser=BrowserSessions.Browser(settings),profile=BrowserSessions.Profile(settings);
                string before=SavedSession.Stamp,after="";
                bool changed=await Task.Run(async ()=>{bool saved=await SavedSession.RefreshExistingBrowser(browser,profile,own.Token);after=SavedSession.Stamp;return saved;});
                if(closing || closePending)return;
                if(changed){sessionBeforeRefresh=before;sessionAfterRefresh=after;if(feedsReady)await QueueSessionRefreshSync();else sessionRefreshNeedsSync=true;}
                Append(L.T(changed?"Saved YouTube session refreshed from the selected browser.":"Saved YouTube session is already up to date."));
            }catch(OperationCanceledException){if(!closing && !closePending && !feedModal && operation==null)Append(L.T("Session refresh timed out; the previous session is unchanged."));}
            catch(Exception){if(!closing && !closePending)Append(L.T("Could not refresh the YouTube session. The previous session is unchanged; reconnect it in Account if needed."));}
            finally{
                if(startupSessionRefresh==own)startupSessionRefresh=null;own.Dispose();
                if(!initializing && !closing && !closePending && ExtractorRuntime.Embedded && operation==null && !recovering && !preparingNext && (!settings.AuthMedia || settings.Auth=="none"))
                    GuestExtractor.Shared.Maintain(FeedSettings());
            }
        }
        async Task CancelStartupRefresh(){
            if(startupSessionRefresh!=null)startupSessionRefresh.Cancel();
            await startupRefreshTask;
        }
        void FitWorkingArea(){
            var area=Screen.FromControl(this).WorkingArea;
            if(area==layoutWorkingArea)return;
            layoutWorkingArea=area;
            int minHeight=CurrentAutoScaleDimensions.Height>=144?700:640;
            MinimumSize=new Size(Math.Min(960,area.Width),Math.Min(minHeight,area.Height));
            int width=Math.Min(Width,area.Width),height=Math.Min(Height,area.Height);
            Bounds=new Rectangle(Math.Max(area.Left,Math.Min(Left,area.Right-width)),Math.Max(area.Top,Math.Min(Top,area.Bottom-height)),width,height);
        }
        protected override void OnFontChanged(EventArgs e){
            base.OnFontChanged(e);
            if(shell!=null){UpdateMetricsForFont();PerformLayout();}
        }
        static void SizeCombo(ComboBox combo,int minWidth,int maxWidth){
            if(combo==null)return;
            int maxText=0;
            foreach(object item in combo.Items){
                string label=combo.GetItemText(item);
                if(label.Length>0)maxText=Math.Max(maxText,TextRenderer.MeasureText(label,combo.Font).Width);
            }
            int target=Math.Max(minWidth,maxText+SystemInformation.VerticalScrollBarWidth+14);
            if(maxWidth>0)target=Math.Min(maxWidth,target);
            if(combo.Width!=target)combo.Width=target;
        }
        void UpdateBrandMark(){
            if(brand==null || brandMark==null || IsDisposed)return;
            int textHeight=TextRenderer.MeasureText(brand.Text,brand.Font).Height;
            brand.MinimumSize=new Size(0,textHeight+6);
            int px=Math.Max(22,Math.Min(40,textHeight+2));
            if(brandMark.Size.Width!=px || brandMark.Size.Height!=px)brandMark.Size=new Size(px,px);
            Color fg=Theme.Text;
            if(brandMarkBitmap!=null && brandMarkSize==px && brandMarkColor.ToArgb()==fg.ToArgb())return;
            var next=BrandAssets.CreateTintedMark(fg,px);
            var old=brandMarkBitmap;
            brandMarkBitmap=next;brandMarkSize=px;brandMarkColor=fg;
            brandMark.Image=next;
            if(old!=null)old.Dispose();
        }
        void BuildSidebarNav(){
            nav.SuspendLayout();
            nav.Controls.Clear();
            navTargets.Clear();
            UpdateNavHeaderFont();
            nav.Controls.Add(NavHeader(L.T("YouTube")));
            var ytRec=NavButton("Recommendations",async delegate{await Browse(":ytrec",L.T("YouTube recommendations"),true,0);},true,":ytrec");
            SetCompactTip(ytRec,"YouTube recommendations");nav.Controls.Add(ytRec);
            var ytSub=NavButton("Subscriptions",async delegate{await SubscriptionView(true);},true,":youtube-subscriptions");
            SetCompactTip(ytSub,"YouTube subscriptions");nav.Controls.Add(ytSub);
            var ytHist=NavButton("History",async delegate{await Browse(":ythistory",L.T("YouTube history"),true,0);},true,":ythistory");
            SetCompactTip(ytHist,"YouTube history");nav.Controls.Add(ytHist);

            nav.Controls.Add(NavDivider());
            nav.Controls.Add(NavHeader(L.T("Local")));
            var localRec=NavButton("Recommendations",async delegate{await Recommendations(0);},true,":guest-recommendations");
            SetCompactTip(localRec,"Recommendations");nav.Controls.Add(localRec);
            var localSub=NavButton("Subscriptions",async delegate{await Subscriptions();},true,":local-subscriptions");
            SetCompactTip(localSub,"Subscriptions");nav.Controls.Add(localSub);
            nav.Controls.Add(NavButton("Channels",async delegate{await ManageChannels();},true,null));
            nav.Controls.Add(NavButton("Synchronize",async delegate{await Synchronize();},true,null));

            nav.Controls.Add(NavDivider());
            nav.Controls.Add(NavHeader(L.T("Library")));
            var queueButton=NavButton("Watch queue",OpenQueue,false,null);
            SetCompactTip(queueButton,"Watch queue");nav.Controls.Add(queueButton);
            var playlistButton=NavButton("Playlists",OpenLocalPlaylists,false,null);
            SetCompactTip(playlistButton,"Local playlists");nav.Controls.Add(playlistButton);
            var localHist=NavButton("History",delegate{HistoryView(0);},true,":local-history");
            SetCompactTip(localHist,"Local history");nav.Controls.Add(localHist);
            var downloadsButton=NavButton("Downloads",OpenDownloads,false,null);
            SetCompactTip(downloadsButton,"Downloads");nav.Controls.Add(downloadsButton);
            nav.Controls.Add(NavButton("Folder",OpenFolder,false,null));

            nav.Controls.Add(NavDivider());
            nav.Controls.Add(NavHeader(L.T("App")));
            var playbackStatus=NavButton("Playback status",OpenPlaybackStatus,false,null);
            SetCompactTip(playbackStatus,"Playback status");nav.Controls.Add(playbackStatus);
            nav.Controls.Add(NavButton("Equalizer",OpenEqualizer,false,null));
            nav.Controls.Add(NavButton("Settings",Preferences,false,null));
            nav.ResumeLayout(false);
            UpdateActiveNav();
        }
        void UpdateActiveNav(){
            foreach(var pair in navTargets){
                string expected=pair.Value!=null && pair.Value==currentTarget?"nav-active":"nav";
                if((pair.Key.Tag as string)!=expected){
                    pair.Key.Tag=expected;
                    Theme.StyleButton(pair.Key);
                }
            }
        }
        void ToggleConsole(){SetConsoleVisible(!consoleVisible);}
        void SetConsoleVisible(bool visible){
            consoleVisible=visible;
            if(log==null || mainLayout==null)return;
            mainLayout.SuspendLayout();
            try{
                if(visible){
                    int h=Math.Max(96,TextRenderer.MeasureText("Agpq",Font).Height*6);
                    log.MinimumSize=new Size(0,h);
                    log.Height=h;
                    log.Margin=new Padding(0,4,0,2);
                    log.Visible=true;
                    mainLayout.RowStyles[6]=new RowStyle(SizeType.Absolute,h+log.Margin.Vertical);
                }else{
                    log.Visible=false;
                    log.Margin=Padding.Empty;
                    log.MinimumSize=Size.Empty;
                    log.Height=0;
                    mainLayout.RowStyles[6]=new RowStyle(SizeType.Absolute,0);
                }
            }finally{
                mainLayout.ResumeLayout(true);
                PerformLayout();
            }
        }
        void SetMiniPlayerVisible(bool visible){
            miniPlayerVisible=visible;
            if(miniPlayer==null || mainLayout==null)return;
            mainLayout.SuspendLayout();
            try{
                if(visible){
                    int h=miniPlayer.PreferredHeight(Font);
                    miniPlayer.Height=h;
                    miniPlayer.Visible=true;
                    mainLayout.RowStyles[5]=new RowStyle(SizeType.Absolute,h);
                }else{
                    miniPlayer.Visible=false;
                    miniPlayer.Height=0;
                    mainLayout.RowStyles[5]=new RowStyle(SizeType.Absolute,0);
                }
            }finally{
                mainLayout.ResumeLayout(true);
                PerformLayout();
            }
            SyncStatusVisibility();
        }
        // A replacement that failed or was cancelled after the previous video was closed raises no Stopped event.
        void HideIdleMiniPlayer(){if(!closing && !player.Running && resumeSession.Length==0){SetMiniPlayerVisible(false);LeaveQueueItem();}}
        // mpv keeps the window between two streams. Close it once nothing is going to use it.
        bool PlayerWindowUnused {get{return player.WindowHeld && operation==null && waitingPlays==0 && !playbackStarting && !recovering && !advancingQueue && !videoSettingsOpen && waitingPrepared.Length==0;}}
        void CloseIdlePlayerWindow(){if(!closing && PlayerWindowUnused)player.CloseIdleWindow();}
        async void SyncStatusVisibility(){
            bool want=player.Alive && ((miniPlayerVisible && WindowState!=FormWindowState.Minimized) || playbackWindow!=null);
            if(want==statusVisibleSent)return;
            statusVisibleSent=want;
            try{if(player.Alive)await player.Command("script-message","lowtube-status-visible",want?"yes":"no");}
            catch(Exception){}
        }
        void ShowMiniPlayerContext(Control owner,Point point){
            if(owner==null || !miniPlayerVisible)return;
            var menu=new ContextMenuStrip();
            Action<string,Action,bool> add=delegate(string label,Action action,bool enabled){
                var item=menu.Items.Add(L.T(label));
                item.Enabled=enabled;
                item.Click+=delegate{try{action();}catch(Exception ex){Error(ex);}};
            };
            add("Start over",async delegate{await RestartPlayback();},player.Running);
            add("Video settings",async delegate{await VideoSettings();},player.Running && !mediaAudio);
            add("About video",delegate{OpenVideoInfo(CurrentVideo());},HasVideoPage(CurrentVideo()));
            add("Similar videos",async delegate{await OpenSimilar(CurrentVideo());},HasVideoPage(CurrentVideo()));
            add("Playback status",delegate{OpenPlaybackStatus();},true);
            add("Equalizer",delegate{OpenEqualizer();},true);
            menu.Closed+=delegate{BeginInvoke(new Action(menu.Dispose));};
            menu.Show(owner,point);
        }
        async Task RestartPlayback(){
            try{
                if(player.Running){
                    await player.Command("seek",0,"absolute");
                    ResumeRules.Record(resumePoints,mediaUrl,mediaTitle,0,0,mediaLive);
                    SaveResume();
                }
            }catch(Exception e){Error(e);}
        }
        void UpdateMetricsForFont(){
            if(shell==null)return;
            int lineHeight=TextRenderer.MeasureText("Agpq",Font).Height;
            int buttonHeight=Math.Max(26,lineHeight+8);
            cachedNavHeight=Math.Max(26,lineHeight+8);
            UpdateBrandMark();
            feedTitle.MinimumSize=new Size(0,TextRenderer.MeasureText(String.IsNullOrEmpty(feedTitle.Text)?"Agpq":feedTitle.Text,feedTitle.Font).Height+4);
            searchButton.MinimumSize=new Size(0,buttonHeight);
            accountButton.MinimumSize=new Size(0,buttonHeight);
            foreach(Control group in new Control[]{feedBar,views,pageNavigation,row2,statusBar})
                foreach(Control c in group.Controls){var b=c as Button;if(b!=null)b.MinimumSize=new Size(0,buttonHeight);}
            row1.MinimumSize=new Size(0,Math.Max(29,buttonHeight+4));
            if(miniPlayer!=null){
                miniPlayer.ApplyFontMetrics(Font);
                if(miniPlayerVisible){
                    int mh=miniPlayer.PreferredHeight(Font);
                    miniPlayer.Height=mh;
                    mainLayout.RowStyles[5]=new RowStyle(SizeType.Absolute,mh);
                }
            }
            statusBar.MinimumSize=new Size(0,Math.Max(26,buttonHeight+2));
            if(log.Visible){
                int ch=Math.Max(96,lineHeight*6);
                log.MinimumSize=new Size(0,ch);log.Height=ch;
            }
            UpdateNavHeaderFont();
            int maxSingle=0;
            foreach(Control c in nav.Controls){
                var single=c as Button;
                if(single!=null)maxSingle=Math.Max(maxSingle,TextRenderer.MeasureText(single.Text,single.Font).Width+single.Padding.Horizontal+6);
                else if(c is Label && (c.Tag as string)=="nav-header")maxSingle=Math.Max(maxSingle,TextRenderer.MeasureText(c.Text,c.Font).Width+c.Padding.Horizontal+6);
            }
            cachedNavWidth=Math.Max(156,maxSingle);
            UpdateSidebarLayout(true);
            accountLabel.Height=Math.Max(26,TextRenderer.MeasureText("Agpq",accountLabel.Font).Height+8);
            SizeCombo(contentType,110,0);
            SizeCombo(channelFilter,135,220);
            SizeCombo(quality,78,0);
            SizeCombo(decoder,112,0);
            SizeCombo(renderer,82,0);
        }
        void UpdateNavHeaderFont(){
            var next=new Font(Font.FontFamily,Math.Max(7.5f,Font.SizeInPoints*0.85f),FontStyle.Bold);
            var old=navHeaderFont;
            // A label keeps its font when an equal one is assigned, so the old font would be disposed while in use.
            if(old!=null && next.Equals(old)){next.Dispose();next=old;}
            navHeaderFont=next;
            cachedHeaderHeight=Math.Max(18,TextRenderer.MeasureText("Agpq",next).Height+4);
            if(nav!=null){
                foreach(Control c in nav.Controls){
                    var lbl=c as Label;
                    if(lbl!=null && (lbl.Tag as string)=="nav-header")lbl.Font=next;
                }
            }
            if(old!=null && !Object.ReferenceEquals(old,next))old.Dispose();
        }
        void UpdateSidebarScrollOnly(){
            if(!updatingSidebar && shell!=null)UpdateSidebarLayout(false);
        }
        void UpdateSidebarLayout(bool forceColumnResize){
            if(updatingSidebar || nav==null || shell==null)return;
            updatingSidebar=true;
            try{
                int totalH=0;
                foreach(Control c in nav.Controls){
                    int h=c is Panel?1:(c is Label?cachedHeaderHeight:cachedNavHeight);
                    totalH+=h+c.Margin.Vertical;
                }
                int availH=nav.ClientSize.Height;
                bool needScroll=availH>0 && totalH>availH;
                if(nav.AutoScroll!=needScroll)nav.AutoScroll=needScroll;
                nav.HorizontalScroll.Enabled=false;
                nav.HorizontalScroll.Visible=false;
                nav.HorizontalScroll.Maximum=0;
                int scrollExtra=needScroll || totalH>440?SystemInformation.VerticalScrollBarWidth+2:0;
                float targetColW=cachedNavWidth+scrollExtra+sidebar.Padding.Horizontal+sidebar.Margin.Horizontal;
                if(forceColumnResize || Math.Abs(shell.ColumnStyles[0].Width-targetColW)>0.5f){
                    shell.ColumnStyles[0].Width=targetColW;
                    shell.PerformLayout();
                }
                int reserveScroll=needScroll && !nav.IsHandleCreated?SystemInformation.VerticalScrollBarWidth+2:2;
                int maxClientW=nav.ClientSize.Width>20?Math.Max(cachedNavWidth,nav.ClientSize.Width-reserveScroll):cachedNavWidth;
                int itemW=Math.Min(cachedNavWidth,maxClientW);
                foreach(Control c in nav.Controls){
                    if(c is Button)c.Size=new Size(itemW,cachedNavHeight);
                    else if(c is Label)c.Size=new Size(itemW,cachedHeaderHeight);
                    else if(c is Panel)c.Size=new Size(Math.Max(40,itemW-12),1);
                }
            }finally{updatingSidebar=false;}
        }
        Button NavButton(string text,Action action,bool busy=true,string targetKey=null){
            var b=Button(L.T(text),action,busy);
            b.Tag="nav";b.AutoSize=false;b.AutoEllipsis=true;b.MinimumSize=Size.Empty;
            b.Size=new Size(168,26);b.Margin=new Padding(0,0,0,1);
            b.TextAlign=ContentAlignment.MiddleLeft;b.Padding=new Padding(6,0,4,0);
            if(targetKey!=null)navTargets[b]=targetKey;
            return b;
        }
        Label NavHeader(string text){
            var l=new Label{
                Text=text,Tag="nav-header",AutoSize=false,AutoEllipsis=true,
                TextAlign=ContentAlignment.BottomLeft,Padding=new Padding(6,0,4,1),
                Margin=new Padding(0,3,0,1),Size=new Size(168,cachedHeaderHeight),TabStop=false
            };
            if(navHeaderFont!=null)l.Font=navHeaderFont;
            return l;
        }
        static Panel NavDivider(){
            return new Panel{Height=1,Width=156,Margin=new Padding(6,4,6,4),Tag="divider"};
        }
        void SetCompactTip(Control control,string full){
            Action update=delegate{string caption=L.T(full);compactTips.SetToolTip(control,caption);control.AccessibleName=caption;};
            update();L.Changed+=update;control.Disposed+=delegate{L.Changed-=update;};
        }
        Button CompactButton(string full,Action click,bool busy){var button=Button(L.T(L.CompactKey(full)),click,busy);SetCompactTip(button,full);return button;}
        static void Tighten(Control control){
            var button=control as Button;
            if(button!=null){button.AutoSizeMode=AutoSizeMode.GrowAndShrink;button.MinimumSize=new Size(0,26);button.Padding=new Padding(4,0,4,0);button.Margin=new Padding(0,1,3,2);}
        }
        Video SelectedVideo(){return settings.CardView?cards.Selected:videos.SelectedItems.Count>0?(Video)videos.SelectedItems[0].Tag:null;}
        void SetView(bool value){
            if(value==settings.CardView)return;
            var selected=SelectedVideo();
            settings.CardView=value;
            RenderVideoView();
            cards.Visible=value;videos.Visible=!value;
            SelectRenderedVideo(selected==null?null:selected.Url);
            SaveSettings();
        }
        static FlowLayoutPanel Flow() { return new FlowLayoutPanel { Dock=DockStyle.Fill,WrapContents=true,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,AutoScroll=false,Margin=Padding.Empty }; }
        static Label Label(string text) { return new Label { Text=text,AutoSize=true,Margin=new Padding(2,8,3,0) }; }
        Button Button(string text,Action click,bool busy) {
            var b=new Button { Text=text,AutoSize=true,Height=29,MinimumSize=new Size(0,28),Margin=new Padding(0,2,7,2),Padding=new Padding(5,0,5,0) };
            b.Click+=delegate { try{click();}catch(Exception e){Error(e);} };if(busy)locked.Add(b);return b;
        }
        static ComboBox Combo(string[] items,string selected,int width) {
            var c=new ComboBox { DropDownStyle=ComboBoxStyle.DropDownList,Width=width,Margin=new Padding(0,4,4,0),FormattingEnabled=true };
            c.Format+=delegate(object sender,ListControlConvertEventArgs e){string id=e.ListItem as string;if(id=="auto")e.Value=L.T("Automatic");else if(id=="no")e.Value=L.T("Software (no)");};
            c.Items.AddRange(items);c.SelectedItem=selected;if(c.SelectedIndex<0)c.SelectedIndex=0;return c;
        }
        void ReadPlaybackControls() {
            settings.Height=Int32.Parse((string)quality.SelectedItem);settings.H264=avc.Checked;settings.Fps30=fps.Checked;
            settings.Decoder=(string)decoder.SelectedItem;settings.Renderer=(string)renderer.SelectedItem;
        }
        Settings PlayerMaintenanceSettings() {
            var copy=FeedSettings();
            if(!initializing && decoder!=null && renderer!=null && decoder.SelectedItem!=null && renderer.SelectedItem!=null){
                copy.Decoder=(string)decoder.SelectedItem;
                copy.Renderer=(string)renderer.SelectedItem;
            }
            return copy;
        }
        void SaveSettings() {
            ReadPlaybackControls();
            playerSettingsTimer.Stop();
            string path=Path.Combine(Paths.Data,"settings.json");
            string snapshot=Json.Serializer().Serialize(settings);
            playbackWrites.Queue(path,()=>Json.SaveSerialized(path,snapshot,true));
        }
        void Append(string text){ui.Post(()=>AppendOnUi(text));}
        void AppendOnUi(string text){
            if(closing || log==null || log.Disposing || log.IsDisposed)return;
            if(log.TextLength>22000)log.Text=log.Text.Substring(log.TextLength-12000);
            log.AppendText(Rules.Redact(text).TrimEnd()+Environment.NewLine);
        }
        void Error(Exception e){
            ui.Post(delegate{
                if(closing)return;
                AppendOnUi(e.Message);
                Notify(L.T("Request failed. Click here for details.")+" "+e.Message);
            });
        }
        async Task WaitForPreload(){
            if(preloadCancel!=null)preloadCancel.Cancel();
            while(preparingNext)await Task.Delay(25);
        }
        // A notice that the finished operation leaves in the status line instead of "Done".
        string finalStatus;
        void SetFinalStatus(string text){finalStatus=text;Notify(text);}
        async Task Work(string title,Func<CancellationToken,Task> action,bool playback=false) {
            if(operation!=null || initializing || closePending)return;
            operation=new CancellationTokenSource();var own=operation;
            foreach(var c in locked)c.Enabled=false;cancel.Visible=true;cancel.Enabled=true;status.Text=title;finalStatus=null;
            try{if(!playback){CancelCatalogueWarmup();CancelSelectedPreload();await WaitForPreload();await PauseFeeds();SaveSettings();}await action(own.Token);if(!closing){status.Text=finalStatus??L.T("Done");}}
            catch(OperationCanceledException){if(!closing){status.Text=L.T("Cancelled");}}
            catch(Exception e){if(!closing){status.Text=L.T("Request failed");Error(e);}}
            finally{operation=null;own.Dispose();if(!closing){foreach(var c in locked)c.Enabled=true;cancel.Enabled=false;cancel.Visible=false;UpdatePageButtons();}}
        }
        async Task Search() {
            try{await Browse(ContentFeeds.SearchTarget(search.Text,ContentKind),L.T("Search results"),false,0);}catch(Exception e){Error(e);}
        }
        public static string ChannelTargetFor(Video video){
            if(video==null)return "";
            if(LocalFeeds.ValidChannelId(video.ChannelId))return ContentFeeds.ChannelTarget(video.ChannelId,"all");
            return InnerTubeJson.NormalizeChannelUrl(video.ChannelUrl);
        }
        async Task OpenChannel(Video video){
            string target=ChannelTargetFor(video);
            if(target.Length==0)return;
            string label=String.IsNullOrWhiteSpace(video.Channel)?L.T("Channel"):video.Channel.Trim();
            changingFilters=true;contentType.SelectedIndex=0;changingFilters=false;
            await Browse(target,label,false,0);
        }
        static bool IsProgressiveListTarget(string target){
            if(String.IsNullOrEmpty(target))return false;
            return target==":ythistory" || VideoPageJson.RelatedId(target).Length>0
                || target.StartsWith("ytsearch",StringComparison.Ordinal)
                || target.IndexOf("/results?",StringComparison.OrdinalIgnoreCase)>=0
                || target.EndsWith("/results",StringComparison.OrdinalIgnoreCase);
        }
        async Task Browse(string target,string label,bool account,int nextPage) {
            if(target==":ytrec"){await RecommendationView(true,nextPage);return;}
            await LoadList(target,label,account,nextPage,false);
        }
        async Task LoadList(string target,string label,bool account,int nextPage,bool reload) {
            await Work(L.T("Loading list…"),async delegate(CancellationToken ct) {
                int viewVersion=++feedViewVersion;
                bool finished=false,partialShown=false;
                Action<PlaylistBatch> onPartial=null;
                if(nextPage==0 && !reload && IsProgressiveListTarget(target)){
                    onPartial=delegate(PlaylistBatch partial){
                        if(partial==null || partial.Items==null || partial.Items.Count==0)return;
                        ui.Post(delegate{
                            if(closing || IsDisposed || finished || ct.IsCancellationRequested || viewVersion!=feedViewVersion)return;
                            bool firstPartial=!partialShown;
                            partialShown=true;
                            RememberView(target);currentTarget=target;currentLabel=label;currentAccount=account;page=nextPage;pageHasMore=partial.HasMore;
                            if(firstPartial)ShowVideos(partial.Items,label+L.T(" — page ")+(nextPage+1));
                            else ShowVideosPreserving(partial.Items,label+L.T(" — page ")+(nextPage+1));
                            status.Text=L.T("Loading list…");
                        });
                    };
                }
                PlaylistBatch result;
                try{
                    result=target==":ythistory"?await new Backend(settings).BrowseVisiblePage(target,nextPage,account,ContentKind,ct,Append,false,0,onPartial,reload):await new Backend(settings).BrowsePage(target,nextPage,account,ct,Append,false,0,onPartial,reload);
                }finally{finished=true;}
                if(closing || IsDisposed || viewVersion!=feedViewVersion)return;
                RememberView(target);currentTarget=target;currentLabel=label;currentAccount=account;page=nextPage;pageHasMore=result.HasMore;
                if(partialShown || reload)ShowVideosPreserving(result.Items,label+L.T(" — page ")+(nextPage+1));
                else ShowVideos(result.Items,label+L.T(" — page ")+(nextPage+1));
                if(result.Items.Count==0){SetFinalStatus(L.T("No results on this page."));Append(status.Text);}
            });
        }
        async Task Recommendations(int nextPage){try{await RecommendationView(false,nextPage);}catch(Exception e){Error(e);}}
        // Returns how many of the two lists could not be refreshed.
        async Task<int> SyncFeeds(CancellationToken ct){
            var data=ContentFeeds.Load(settings);var backend=new Backend(settings);int failed=0;
            try{data.Channels=await backend.SessionChannels(ct,Append);}catch(OperationCanceledException){throw;}catch(Exception e){failed++;Append(L.T("YouTube channels could not be synchronized: {0}",e.Message));}
            // A list that could not be downloaded stays as it was saved before.
            ct.ThrowIfCancellationRequested();bool channelsFailed=failed>0;
            if(!channelsFailed){ContentFeeds.Save(data);Append(L.T("YouTube channels saved: {0}",data.Channels.Count));}
            try{data.Subscriptions=await backend.Browse(":ytsubs",0,true,ct,Append);}catch(OperationCanceledException){throw;}catch(Exception e){failed++;Append(L.T("YouTube subscriptions could not be synchronized: {0}",e.Message));}
            ct.ThrowIfCancellationRequested();if(failed==(channelsFailed?1:0))ContentFeeds.Save(data);
            recommendationCache.Clear();QueueFeedRefresh();
            return failed;
        }
        // Called after the lists are shown, because showing them sets the status line.
        void ReportLists(int failed){
            if(failed==0)return;
            string text=L.T(failed==2?"YouTube lists could not be refreshed. Check your connection and retry. If this continues, connect YouTube again in Account.":"Some YouTube lists could not be refreshed. Retry Synchronize.");
            Append(text);SetFinalStatus(text);
        }
        internal Func<CancellationToken,BrowserDiscoveryResult> DetectProfilesOverride;
        internal Func<BrowserDiscoveryResult,BrowserProfileChoice> ChooseProfileOverride;
        internal Func<bool> ReplaceSessionOverride;
        bool ConfirmReplaceSession(){return MessageBox.Show(this,L.T("The selected browser profile has a different YouTube sign-in than the saved session. Signing in again to the same account can also look different.\n\nReplace the saved session? Choose Yes if it no longer works. Choose No to keep it and synchronize with it. You can change the account later in Account."),L.T("YouTube account — local browser session"),MessageBoxButtons.YesNo,MessageBoxIcon.Question,MessageBoxDefaultButton.Button2)==DialogResult.Yes;}
        // The user kept the saved session instead of importing another one. "No" is remembered in the settings, a
        // cancelled profile list only until LowTube closes. A new session or another browser profile needs a new decision.
        string cancelledImport="";
        string SessionChoice(){return SavedSession.Stamp+"|"+BrowserSessions.Browser(settings)+"|"+BrowserSessions.Profile(settings);}
        bool KeepsSavedSession(){
            string choice=SessionChoice();
            return settings.Auth=="saved" && (settings.KeptSession==choice || cancelledImport==choice) && SavedSession.Usable;
        }
        async Task Synchronize(){
            await Work(L.T("Synchronizing..."),async delegate(CancellationToken ct){
                await CancelStartupRefresh();
                ct.ThrowIfCancellationRequested();
                Exception importError=null;
                if(KeepsSavedSession())Append(L.T("Synchronizing with the saved session."));
                else if(!AccountForm.UsesCookiesFile(settings)){
                string browser=BrowserSessions.Browser(settings),profile=BrowserSessions.Profile(settings);
                // A stored profile can be older than the saved session and belong to another account.
                Func<bool> confirmReplace=ReplaceSessionOverride??ConfirmReplaceSession;
                // Without a new import the connected session, which can come from an older cookies.txt import, still synchronizes.
                bool keepSaved=settings.Auth=="saved" && SavedSession.Usable,stored=true,import=true,replaced=false;
                if(String.IsNullOrWhiteSpace(profile) || !Directory.Exists(profile)){
                    var found=await Task.Run(()=>(DetectProfilesOverride??BrowserDiscovery.Detect)(ct),ct);
                    if(found.Profiles.Count==0)importError=new InvalidOperationException(L.T("No compatible profile found. Open your browser, sign in to YouTube, then try again."));
                    // Never replace an existing session with a guessed profile.
                    var choice=importError!=null?null:found.Profiles.Count==1 && !found.Limited && !SavedSession.Exists?found.Profiles[0]:(ChooseProfileOverride??AccountForm.ChooseDetectedProfile)(found);
                    if(choice==null){
                        if(importError==null)Append(L.T("Import cancelled. Your saved session was not changed."));
                        if(!keepSaved)throw importError??new OperationCanceledException();
                        if(importError==null)cancelledImport=SessionChoice();
                        import=false;
                    }else{browser=choice.Browser;profile=choice.Profile;stored=false;Append(L.T("Importing from: {0}",choice.Label));}
                }
                var keepLists=KeepListsOfSameAccount();
                if(import)try{replaced=await SavedSession.CaptureBrowser(browser,profile,ct,confirmReplace);}
                catch(OperationCanceledException){throw;}
                catch(Exception e){if(!keepSaved || !stored)throw;importError=e;import=false;}
                ct.ThrowIfCancellationRequested();
                if(replaced){AccountForm.ApplySavedSession(settings,browser,profile);ForgetAccountViews();await keepLists();}
                else if(!import){if(importError!=null)Append(importError.Message);Append(L.T("Synchronizing with the saved session."));}
                else{settings.Auth="saved";settings.KeptSession=SessionChoice();Append(L.T("Import cancelled. Your saved session was not changed."));}
                SaveSettings();UpdateAccountLabel();
                }
                int failed=await SyncFeeds(ct);RememberView(":youtube-subscriptions");currentTarget=":youtube-subscriptions";currentLabel=L.T("YouTube subscriptions");currentAccount=true;page=0;var lists=ContentFeeds.Load(settings);ConfigureChannels(lists.Channels);ShowVideos(lists.Subscriptions,L.T("YouTube subscriptions"));
                // The kept session may no longer work, so the next Synchronize offers an import again.
                if(failed==2 && KeepsSavedSession()){settings.KeptSession=cancelledImport="";SaveSettings();}
                // The kept session did not work either, so the import problem needs attention.
                if(importError!=null && failed==2)throw importError;
                ReportLists(failed);
            });
        }
        void ConfigureChannels(List<LocalChannel> channels){SelectChannels(channels,ChannelFilterId);}
        void SelectChannels(List<LocalChannel> channels,string id){
            changingFilters=true;
            try{channelFilter.Items.Clear();channelFilter.Items.Add(new LocalChannel{Title=L.T("All channels")});foreach(var c in channels)channelFilter.Items.Add(c);channelFilter.SelectedIndex=0;for(int i=1;i<channelFilter.Items.Count;i++)if(((LocalChannel)channelFilter.Items[i]).Id==id)channelFilter.SelectedIndex=i;}finally{changingFilters=false;}
            SizeCombo(channelFilter,135,220);
        }
        async Task Subscriptions(){await SubscriptionView(false);}
        async Task SubscriptionView(bool youtube,int nextPage=0){
            BeginFeedView(L.T(youtube?"YouTube subscriptions":"Subscription videos"));
            var channels=youtube?ContentFeeds.Load(settings).Channels:LocalFeeds.Load();
            if(!youtube && channels.Count==0){await ManageChannels();return;}
            if(youtube && settings.Auth=="none"){Error(new InvalidOperationException(L.T("Connect a browser session in Account first.")));return;}
            RememberView(youtube?":youtube-subscriptions":":local-subscriptions");currentTarget=youtube?":youtube-subscriptions":":local-subscriptions";currentLabel=L.T(youtube?"YouTube subscriptions":"Subscription videos");currentAccount=youtube;page=nextPage;pageHasMore=false;ConfigureChannels(channels);
            ShowVideos(new List<Video>(),L.T(youtube?"YouTube subscriptions":"Subscription videos")+L.T(" — page ")+(page+1));
            if(feedsReady){
                string wantedTarget=currentTarget,wantedKind=ContentKind,wantedChannel=ChannelFilterId;int wantedPage=page;
                var chosen=channels.Where(c=>ChannelFilterId.Length==0 || c.Id==ChannelFilterId).ToList();
                foreach(var c in chosen)foreach(string type in ContentKind=="all"?ContentFeeds.Kinds.Skip(1):new[]{ContentKind}){
                    string prefix=FeedScope(youtube)+"|"+c.Id+"|"+type+"|";attemptedFeedKeys.RemoveWhere(key=>key.StartsWith(prefix,StringComparison.Ordinal));
                }
                await DisplaySubscriptionCache(true);
                if(currentTarget!=wantedTarget || ContentKind!=wantedKind || page!=wantedPage || ChannelFilterId!=wantedChannel)return;
                QueueChannels(chosen,youtube,ContentKind,0,0,true);PromoteSubscriptionRequest(youtube,wantedKind,wantedPage);
            }else{status.Text=L.T("Waiting for feed service initialization.");Append(status.Text);}
            if(channels.Count==0 && youtube){status.Text=L.T("Synchronize to import the subscribed channel list.");Append(status.Text);}
        }
        void UpdatePageButtons(){
            if(previousPage==null || nextPageButton==null)return;
            bool available=!initializing && operation==null && currentTarget.Length>0;
            previousPage.Enabled=available && page>0;
            nextPageButton.Enabled=available && pageHasMore;
            if(currentTarget==":local-history")nextPageButton.Enabled=available && (page+1)*PageSize<ContentFeeds.Filter(history,ContentKind,"").Count();
            reloadButton.Enabled=available;backButton.Enabled=!initializing && operation==null && backViews.Count>0;
        }
        void HistoryView(int number){
            feedViewVersion++;RememberView(":local-history");
            currentTarget=":local-history";currentAccount=false;page=Math.Max(0,number);currentLabel=L.T("Local playback history");
            var filtered=ContentFeeds.Filter(history,ContentKind,"");ShowVideos(filtered.Skip(page*PageSize).Take(PageSize),currentLabel+L.T(" — page ")+(page+1));
        }
        async Task ChangeContentKind(){
            string channelTab=ContentFeeds.ChannelTab(currentTarget,ContentKind);
            if(currentTarget==":local-subscriptions" || currentTarget==":youtube-subscriptions")await SubscriptionView(currentTarget==":youtube-subscriptions");
            else if(currentTarget==":guest-recommendations")await Recommendations(0);
            else if(currentTarget==":ytrec")await RecommendationView(true,0);
            else if(currentTarget==":local-history")HistoryView(0);
            else if(currentTarget==":ythistory")await Browse(currentTarget,currentLabel,currentAccount,0);
            else if(channelTab.Length>0 && channelTab!=currentTarget)await Browse(channelTab,currentLabel,currentAccount,0);
            else if(channelTab.Length==0 && currentLabel==L.T("Search results"))await Search();
            else ApplyContentFilters();
        }
        Task NextPage(){return ChangePage(page+1);}
        async Task ChangePage(int number){
            if(operation!=null || initializing)return;number=Math.Max(0,number);
            if(number>page && nextPageButton!=null && !nextPageButton.Enabled)return;
            if(currentTarget==":local-history"){HistoryView(number);return;}
            if(currentTarget==":local-subscriptions" || currentTarget==":youtube-subscriptions")await SubscriptionView(currentTarget==":youtube-subscriptions",number);
            else if(currentTarget==":guest-recommendations")await Recommendations(number);
            else if(currentTarget.Length>0)await Browse(currentTarget,currentLabel,currentAccount,number);
        }
        async Task Subscribe(Video requested=null){
            await Work(L.T("Adding channel…"),async delegate(CancellationToken ct){
                Video chosen=requested??SelectedVideo();
                var channel=chosen!=null && LocalFeeds.ValidChannelId(chosen.ChannelId)?new LocalChannel{Id=chosen.ChannelId,Title=chosen.Channel}:
                    await new Backend(settings).ResolveChannel(chosen!=null?chosen.Url:SelectedUrl(),ct,Append);
                ct.ThrowIfCancellationRequested();var channels=LocalFeeds.LoadForEdit();
                if(LocalFeeds.Add(channels,channel)){LocalFeeds.Save(channels);QueueChannels(new[]{channel},false,"all",0,1,true);Append(L.T("Subscribed locally: {0}",channel.Title));}
                else Append(L.T("Already subscribed: {0}",channel.Title));
            });
        }
        async Task ManageChannels(){
            using(var dialog=new ChannelsForm(settings)) {
                bool show=dialog.ShowDialog(this)==DialogResult.OK;
                // Refresh cached rows after removals, too.
                var ids=new HashSet<string>(LocalFeeds.Load().Select(c=>c.Id));
                if(currentTarget!=":youtube-subscriptions")subscriptionFeed=subscriptionFeed.Where(v=>ids.Contains(v.ChannelId)).ToList();
                if(currentTarget==":local-subscriptions"){page=0;ShowVideos(subscriptionFeed.Take(PageSize),L.T("Subscription videos"));}
                if(show && ids.Count>0)await Subscriptions();
            }
        }
        void ShowVideos(IEnumerable<Video> list,string label) {
            displayRows=list.Where(v=>v!=null).ToList();displayedLabel=label;ApplyContentFilters();
        }
        void ApplyContentFilters(){
            CancelSelectedPreload();
            bool subscriptions=currentTarget==":local-subscriptions" || currentTarget==":youtube-subscriptions";
            if(channelFilter!=null)channelFilter.Visible=subscriptions;
            shownKind=ContentKind;shownChannel=subscriptions?ChannelFilterId:"";
            filteredRows=ContentFeeds.Filter(displayRows,ContentKind,subscriptions?ChannelFilterId:"").ToList();
            gridDirty=listDirty=true;
            RenderVideoView();
            feedTitle.Text=displayedLabel;status.Text=displayedLabel;
            UpdatePageButtons();
            UpdateActiveNav();
            string noMatch=L.T("No matching content on this page. Try the next page or another filter.");
            if(filteredRows.Count==0 && displayRows.Count>0)SetFinalStatus(noMatch);
            else if(finalStatus==noMatch)finalStatus=null;
        }
        List<Video> filteredRows=new List<Video>();
        bool gridDirty,listDirty;
        void RenderVideoView(){
            if(settings.CardView){
                if(gridDirty){cards.SetVideos(filteredRows);gridDirty=false;}
            }else if(listDirty){
                videos.BeginUpdate();
                try{
                    videos.Items.Clear();
                    videos.Items.AddRange(filteredRows.Select(v=>new ListViewItem(new[]{
                        v.Title,v.Channel,DurationLabel(v),v.Date
                    }){Tag=v}).ToArray());
                    listDirty=false;
                }finally{videos.EndUpdate();}
            }
        }
        static string DurationLabel(Video v){return v.Kind=="playlist"?L.T("Playlist"):v.LiveStatus=="is_live"?L.T("LIVE"):v.Duration;}
        static string RelocalizeLabel(string label){
            foreach(string language in new[]{"en","uk","ru"}){
                string suffix=L.Get(" — page ",language);int split=label.LastIndexOf(suffix,StringComparison.Ordinal),number;
                if(split>=0 && Int32.TryParse(label.Substring(split+suffix.Length),out number))return L.Relocalize(label.Substring(0,split))+L.T(" — page ")+number;
            }
            return L.Relocalize(label);
        }
        // Updates the open list in place, so that the selection and the scroll position stay.
        void RelocalizeFeed(){
            displayedLabel=RelocalizeLabel(displayedLabel);feedTitle.Text=displayedLabel;
            foreach(ListViewItem item in videos.Items)item.SubItems[2].Text=DurationLabel((Video)item.Tag);
            cards.Invalidate();
        }
        void SelectRenderedVideo(string url){
            if(settings.CardView)cards.SelectVideo(url==null?null:filteredRows.FirstOrDefault(v=>v.Url==url));
            else{
                videos.SelectedItems.Clear();
                if(url!=null)foreach(ListViewItem item in videos.Items)if(((Video)item.Tag).Url==url){item.Selected=true;break;}
            }
        }
        string SelectedUrl() {
            var chosen=SelectedVideo();if(chosen!=null)return chosen.Url;
            return Rules.YouTubeUrl(search.Text);
        }
        // Stage 0 runs before Play joins the format cache, so this item's prefetch must keep
        // its waiter until resolution settles. Audio uses another cache key and never joins.
        async Task ReleaseSelectedPreload(string url,bool audio,Task resolution){
            var held=selectionPreload;
            if(!audio && held!=null && selectionPreloadId==ResumeRules.Key(url)){
                await Task.WhenAny(resolution);
                if(selectionPreload!=held)return;
            }
            CancelSelectedPreload();
        }
        Task Play(bool audio,Video requested=null,bool continuing=false){return PlayFrom(audio,requested,continuing,1);}
        async Task PlayFrom(bool audio,Video requested,bool continuing,double speed,double position=-1,bool keepPause=false) {
            if(stoppingPlayer || closing || closePending || initializing || (operation!=null && (activePlay==null || !playbackStarting)))return;
            var selected=requested??SelectedVideo();string selectedUrl=selected==null?search.Text:selected.Url;
            var previous=activePlay;
            // The same video is already being opened: a second click must not begin again.
            if(previous!=null && playbackStarting && operation!=null && !operation.IsCancellationRequested && position<0 && speed==1 && audio==openingAudio && openingKey.Length>0 && openingKey==ResumeRules.Key(selectedUrl)){await previous;return;}
            int request=++playRequest;
            ReadPlaybackControls();
            var trace=StartupTrace.StartAttempt("play",settings,audio);
            if(!audio && (!settings.AuthMedia || settings.Auth=="none"))GuestExtractor.Shared.PromoteWarmup(trace);
            if(previous!=null && !previous.IsCompleted){
                if(operation!=null)operation.Cancel();
                waitingPlays++;
                try{await previous;}finally{waitingPlays--;}
                if(request!=playRequest || stoppingPlayer || closing || closePending || operation!=null){CloseIdlePlayerWindow();return;}
            }
            if((selected!=null && selected.Kind=="playlist") || ContentFeeds.IsPlaylist(selectedUrl)){
                await ResetContinuity();await BeginPlaylist(selected,selectedUrl,audio);return;
            }
            var work=Work(audio?L.T("Resolving audio stream…"):L.T("Resolving video stream…"),async delegate(CancellationToken ct) {
                playbackStarting=true;openingKey=ResumeRules.Key(selectedUrl);openingAudio=audio;try{
                string url=selectedUrl;
                status.Text=L.T("Getting video information…");
                var backend=new Backend(settings,trace);
                trace.Event("foreground stream resolution started");
                // Join an extraction for this item before releasing the prefetch waiter.
                CancelCatalogueWarmup();
                bool knownLive=selected!=null && selected.IsKnownLive;
                var resolution=backend.ResolvePlayback(url,audio,ct,Append,false,!knownLive,knownLive);
                var prefetch=ReleaseSelectedPreload(url,audio,resolution);
                CancelSponsorBlock();
                var cleanup=ResetContinuity();
                var preload=WaitForPreload();
                var feeds=PauseFeeds();
                await Task.WhenAll(cleanup,preload,feeds,resolution,prefetch);
                ct.ThrowIfCancellationRequested();
                trace.Event("stream resolution and background cleanup complete");
                var info=await resolution;
                if(!audio && settings.Fps30) Append(L.T("The 30 FPS limit can select 480p when higher quality is only available at 50/60 FPS. See Available formats."));
                // Switching the running item between audio and video is not a new start: always continue.
                bool switching=player.Running && player.Session==resumeSession && url==mediaUrl && audio!=mediaAudio;
                var media=Media.From(info,audio,settings);await CapturePosition();FlushWatched();
                double resume=position>=0?(media.IsLive?0:position):settings.ResumePlayback || switching?ResumeRules.Position(resumePoints,url,media.IsLive):0;
                bool paused=false;
                if(switching){
                    speed=await CurrentSpeed();
                    if(keepPause)try{paused=await player.PausedByUser();}catch(Exception){/* The old stream has just closed. */}
                }
                resumeSession="";status.Text=L.T("Starting mpv…");
                info=await StreamOpenRecovery.Open(info,settings.AutoRecover,current=>backend.AlternatePlayback(current,audio),backend.CanRefreshPlayback?(Func<Dictionary<string,object>,Task<Dictionary<string,object>>>)(current=>backend.RefreshPlayback(url,audio,current,ct,Append)):null,async refreshed=>{var next=Media.From(refreshed,audio,settings);await player.Start(settings,next,audio,Append,next.IsLive?0:resume,paused,next.IsLive?1:speed,trace,ct);if(ct.IsCancellationRequested){player.Stop();ct.ThrowIfCancellationRequested();}},()=>backend.InvalidateStreamCache(url),ct,()=>{trace.Event("stream open failed; trying alternate playback");Append(L.T("Stream opening failed. Trying another stream…"));},Backend.IsGuestFast,Backend.RecordStreamOpenResult);
                backend.RememberOpenedPlayback(url,audio,info);
                if(url!=mediaUrl && !advancingQueue)LeaveQueueItem();
                media=Media.From(info,audio,settings);playbackDetails=PlaybackDetails(info);Append(playbackDetails);
                mediaId=Json.Str(info,"id");mediaChannel=Json.Str(info,"channel",Json.Str(info,"uploader"));mediaTitle=media.Title;mediaAudio=audio;mediaUrl=url;mediaLive=media.IsLive;mediaTracksUrl=url;mediaSubtitleTracks=media.SubtitleTracks;mediaAudioTracks=media.AudioTracks;latestPlayback.Clear();resumeSession=player.Session;
                if(resume>0)SetFinalStatus(L.T("Resumed at {0}. Use Start over to replay.",Ui.Time(resume)));
                if(!continuing)SeedPlaylist(url,switching);
                if(ct.IsCancellationRequested){player.Stop();ct.ThrowIfCancellationRequested();}
                OpenCompactPlayer(info);RememberVideo(info,url);
                if(!audio && !media.IsLive && settings.SponsorBlock)StartSponsorBlockForCurrent(player.Session);
                Append(L.T(audio?"Audio is playing in the mini-player.":"Video is playing in mpv. N: next video; F4 / right-click: settings; Space: pause; F: fullscreen; I: statistics."));
                }catch(OperationCanceledException){queuePlaybackCancelled=true;throw;}catch(Exception e){trace.Failure(e);throw;}finally{playbackStarting=false;openingKey="";HideIdleMiniPlayer();StartupTrace.Flush();}
            },true);
            activePlay=work;
            try{await work;}finally{if(activePlay==work)activePlay=null;CloseIdlePlayerWindow();}
        }
        string PlaybackDetails(Dictionary<string,object> info){
            return L.T("Video ID: ")+Json.Str(info,"id")+L.T("\r\nSelected: ")+Rules.SelectedFormat(info)+
                    L.T("\r\nPlayback settings: height ≤ ")+settings.Height+", H.264="+settings.H264+", ≤30 FPS="+settings.Fps30+
                    ", sub="+TrackSelection.SafeLangTag(settings.SubtitleLanguage)+", audio_lang="+TrackSelection.SafeLangTag(settings.AudioLanguage)+
                    L.T(", decoder=")+settings.Decoder+L.T(", renderer=")+settings.Renderer+
                    L.T("\r\nBuffer: up to ")+Rules.CacheSeconds(settings)+L.T(" s / ")+Rules.CacheMiB(settings)+L.T(" MiB per demuxer.\r\n");
        }
        void SyncResourceProfile(Settings previous){
            if(previous!=null && previous.PreloadNext && !settings.PreloadNext)CancelSelectedPreload();
            if(previous!=null && previous.FeedPreset!=settings.FeedPreset)nextFeedRefresh=DateTime.UtcNow.AddMinutes(FeedPreset.Get(settings.FeedPreset).Minutes);
            if(cards!=null)cards.ThumbnailConcurrency=VideoGrid.ThumbnailConcurrencyFor(settings);
        }
        static double Number(object value,double fallback){double n;return Double.TryParse(Convert.ToString(value,System.Globalization.CultureInfo.InvariantCulture),System.Globalization.NumberStyles.Any,System.Globalization.CultureInfo.InvariantCulture,out n) && !Double.IsNaN(n) && !Double.IsInfinity(n)?n:fallback;}
        void RefreshCachedTracksForCurrentMedia(){
            if(mediaUrl.Length==0){
                mediaTracksUrl="";mediaSubtitleTracks=new List<SubtitleTrack>();mediaAudioTracks=new List<AudioTrackOption>();
                return;
            }
            if(mediaTracksUrl==mediaUrl)return;
            List<SubtitleTrack> subs;List<AudioTrackOption> audioTracks;
            if(new Backend(settings).GetCachedMediaTracks(mediaUrl,out subs,out audioTracks)){
                mediaTracksUrl=mediaUrl;mediaSubtitleTracks=subs;mediaAudioTracks=audioTracks;
            }else{
                mediaTracksUrl="";mediaSubtitleTracks=new List<SubtitleTrack>();mediaAudioTracks=new List<AudioTrackOption>();
            }
        }
        async Task VideoSettings(string quickKey=null,string quickValue=null){
            if(videoSettingsOpen || recovering || operation!=null || initializing){if(quickKey!=null && player.Running)await SyncPlayerMenuAsync(false);return;}
            if(!player.Running || mediaAudio){Append(L.T("Start video playback first."));if(quickKey!=null && player.Running)await SyncPlayerMenuAsync(false);return;}
            videoSettingsOpen=true;string own=player.Session;
            try{
                RefreshCachedTracksForCurrentMedia();
                Dictionary<string,object> snapshot;
                double speed;string actualDecoder;
                if(TryPlaybackSnapshot(own,out snapshot) && snapshot.ContainsKey("speed")){
                    speed=Number(Json.Str(snapshot,"speed"),1);
                    actualDecoder=Json.Str(snapshot,"hwdec-current","?");
                }else{
                    var currentSpeed=player.Command("get_property","speed");
                    try{actualDecoder=Convert.ToString(await player.Command("get_property","hwdec-current"));}catch(Exception){actualDecoder="?";}
                    speed=Number(await currentSpeed,1);
                }
                if(player.Session!=own || !player.Running)return;
                using(var dialog=new VideoSettingsForm(settings,speed,actualDecoder,mediaSubtitleTracks,mediaAudioTracks)){
                    if(quickKey==null){if(dialog.ShowDialog(this)!=DialogResult.OK)return;}
                    else if(!dialog.SetQuickSelection(settings,speed,quickKey,quickValue))return;
                    if(player.Session!=own || !player.Running)return;
                    bool audioLangChanged=TrackSelection.NormalizeAudioLanguage(settings.AudioLanguage)!=TrackSelection.NormalizeAudioLanguage(dialog.Selection.AudioLanguage);
                    bool subtitleChanged=TrackSelection.NormalizeSubtitleLanguage(settings.SubtitleLanguage)!=TrackSelection.NormalizeSubtitleLanguage(dialog.Selection.SubtitleLanguage);
                    bool sponsorChanged=settings.SponsorBlock!=dialog.Selection.SponsorBlock ||
                        SponsorBlock.NormalizeCategories(settings.SponsorBlockCategories)!=SponsorBlock.NormalizeCategories(dialog.Selection.SponsorBlockCategories);
                    bool windowOnly=!audioLangChanged && PlayerTuning.Signature(settings)==PlayerTuning.Signature(dialog.Selection) && settings.Height==dialog.Selection.Height && settings.H264==dialog.Selection.H264 && settings.Fps30==dialog.Selection.Fps30 && settings.Decoder==dialog.Selection.Decoder && settings.Renderer==dialog.Selection.Renderer && settings.SafeSeeking==dialog.Selection.SafeSeeking && Rules.CacheSeconds(settings)==Rules.CacheSeconds(dialog.Selection) && Rules.CacheMiB(settings)==Rules.CacheMiB(dialog.Selection) && Rules.BackCacheMiB(settings)==Rules.BackCacheMiB(dialog.Selection) && Rules.StartCacheSeconds(settings)==Rules.StartCacheSeconds(dialog.Selection);
                    await InvalidatePrepared();preloadAttempt="";var previousSettings=settings;AccountForm.CopyAccount(settings,dialog.Selection);settings=dialog.Selection;SyncResourceProfile(previousSettings);if(miniPlayer!=null)miniPlayer.SetOnTop(settings.PlayerOnTop);quality.SelectedItem=settings.Height.ToString();avc.Checked=settings.H264;fps.Checked=settings.Fps30;decoder.SelectedItem=settings.Decoder;renderer.SelectedItem=settings.Renderer;SaveSettings();
                    if(windowOnly){
                        await player.Command("set_property","border",!settings.PlayerBorderless);
                        await player.Command("set_property","ontop",settings.PlayerOnTop);
                        await player.Command("set_property","speed",dialog.Speed);
                        if(subtitleChanged){
                            var sub=TrackSelection.SelectSubtitle(mediaSubtitleTracks,settings.SubtitleLanguage);
                            await player.SetSubtitle(own,sub);
                        }
                        if(sponsorChanged){
                            if(settings.SponsorBlock)StartSponsorBlockForCurrent(own);
                            else{CancelSponsorBlock();await player.ApplySponsorSegments(own,null);}
                        }
                        return;
                    }
                    await Work(L.T("Applying video settings…"),async delegate(CancellationToken ct){
                        var trace=StartupTrace.StartAttempt("quality/settings change",settings,false);try{
                        var backend=new Backend(settings,trace);var info=await backend.ResolvePlayback(mediaUrl,false,ct,Append,false,!mediaLive,mediaLive);ct.ThrowIfCancellationRequested();
                        if(player.Session!=own || !player.Running){trace.Event("CANCELLED: player session changed");return;}
                        double position;bool paused;
                        if(TryPlaybackSnapshot(own,out snapshot) && new[]{"time-pos","pause"}.All(snapshot.ContainsKey)){
                            position=Number(Json.Str(snapshot,"time-pos"),0);
                            paused=PausedByUser(snapshot);
                        }else{
                            var currentPause=player.PausedByUser();
                            position=Number(await player.Command("get_property","time-pos"),0);paused=await currentPause;
                        }
                        if(player.Session!=own){trace.Event("CANCELLED: player session changed");return;}ct.ThrowIfCancellationRequested();
                        resumeSession="";info=await StreamOpenRecovery.Open(info,settings.AutoRecover,current=>backend.AlternatePlayback(current,false),backend.CanRefreshPlayback?(Func<Dictionary<string,object>,Task<Dictionary<string,object>>>)(current=>backend.RefreshPlayback(mediaUrl,false,current,ct,Append)):null,async refreshed=>{var next=Media.From(refreshed,false,settings);await player.Start(settings,next,false,Append,next.IsLive?0:position,paused,dialog.Speed,trace,ct);if(ct.IsCancellationRequested){player.Stop();ct.ThrowIfCancellationRequested();}},()=>backend.InvalidateStreamCache(mediaUrl),ct,()=>{trace.Event("stream open failed after settings change; trying alternate playback");Append(L.T("Stream opening failed. Trying another stream…"));},Backend.IsGuestFast,Backend.RecordStreamOpenResult);resumeSession=player.Session;latestPlayback.Clear();statusVisibleSent=false;SyncStatusVisibility();
                        if(ct.IsCancellationRequested){player.Stop();ct.ThrowIfCancellationRequested();}
                        backend.RememberOpenedPlayback(mediaUrl,false,info);
                        var updatedMedia=Media.From(info,false,settings);
                        mediaTracksUrl=mediaUrl;mediaSubtitleTracks=updatedMedia.SubtitleTracks;mediaAudioTracks=updatedMedia.AudioTracks;
                        if(!mediaLive && settings.SponsorBlock)StartSponsorBlockForCurrent(player.Session);
                        playbackDetails=PlaybackDetails(info);Append(playbackDetails);
                        Append(L.T("Video settings applied at {0}.",Ui.Time(position)));
                        }catch(Exception e){trace.Failure(e);throw;}finally{HideIdleMiniPlayer();StartupTrace.Flush();}
                    });
                }
            }catch(Exception e){Error(e);}finally{videoSettingsOpen=false;SyncPlayerMenu();if(!mediaAudio)player.FocusWindow();}
        }
        Task SyncPlayerMenuAsync(bool busy){
            RefreshCachedTracksForCurrentMedia();
            var activeSub=TrackSelection.SelectSubtitle(mediaSubtitleTracks,settings.SubtitleLanguage);
            return player.SyncMenu(settings,busy,mediaSubtitleTracks,mediaAudioTracks,activeSub!=null?activeSub.Language:TrackSelection.Off);
        }
        async void SyncPlayerMenu(){try{if(player.Running)await SyncPlayerMenuAsync(false);}catch(Exception){}}
        void CancelSponsorBlock(){
            CancellationTokenSource cts;
            lock(sponsorGate){cts=sponsorCancel;sponsorCancel=null;}
            if(cts!=null){try{cts.Cancel();}catch(ObjectDisposedException){}}
        }
        void StartSponsorBlockForCurrent(string ownerSession){
            if(closing || IsDisposed || mediaAudio || mediaLive || !settings.SponsorBlock)return;
            if(String.IsNullOrEmpty(ownerSession) || !player.Running || player.Session!=ownerSession)return;
            string videoId=SponsorBlock.ExtractVideoId(mediaId,mediaUrl);
            if(videoId.Length==0)return;
            string categories=SponsorBlock.NormalizeCategories(settings.SponsorBlockCategories);
            CancelSponsorBlock();
            var own=new CancellationTokenSource();
            lock(sponsorGate){sponsorCancel=own;}
            FetchAndApplySponsorBlock(ownerSession,videoId,categories,own);
        }
        async void FetchAndApplySponsorBlock(string ownerSession,string videoId,string categories,CancellationTokenSource own){
            try{
                var segments=await SponsorBlockClient.Shared.FetchAsync(videoId,categories,own.Token).ConfigureAwait(false);
                if(own.IsCancellationRequested || closing || IsDisposed || !settings.SponsorBlock)return;
                if(!player.Running || player.Session!=ownerSession)return;
                await player.ApplySponsorSegments(ownerSession,segments).ConfigureAwait(false);
            }catch(OperationCanceledException){}
            catch(Exception){}
            finally{
                lock(sponsorGate){if(sponsorCancel==own)sponsorCancel=null;}
                own.Dispose();
            }
        }
        // The writes are only queued before Stop: a slow disk must not keep the video playing.
        async void StopPlayer(){if(stoppingPlayer)return;stoppingPlayer=true;try{CancelPlaybackWork();CancelSponsorBlock();await CapturePosition();FlushWatched();player.CaptureWindowSize(settings);SaveSettings();resumeSession="";statusVisibleSent=false;mediaTracksUrl="";mediaSubtitleTracks=new List<SubtitleTrack>();mediaAudioTracks=new List<AudioTrackOption>();player.Stop();SetMiniPlayerVisible(false);LeaveQueueItem();await playbackWrites.Flush();await InvalidatePrepared();if(recovering)await recoveryTask;}finally{stoppingPlayer=false;}}
        async Task Download(Video requested=null) {
            var selected=requested??SelectedVideo();if(selected!=null && (selected.Kind=="playlist" || ContentFeeds.IsPlaylist(selected.Url))){DownloadPlaylist(selected,currentAccount);return;}
            await Work(L.T("Loading download options…"),async delegate(CancellationToken ct){
                string url=selected==null?SelectedUrl():selected.Url;var info=await new Backend(settings).Resolve(url,false,ct,Append,true);ct.ThrowIfCancellationRequested();
                using(var dialog=new DownloadForm(settings,info)) {
                    if(dialog.ShowDialog(this)!=DialogResult.OK)return;
                    ct.ThrowIfCancellationRequested();var selection=dialog.Selection;
                    settings.DownloadEmbed=dialog.Embed;settings.DownloadFps30=dialog.LimitFps;settings.DownloadH264=dialog.H264Only;
                    if(selection.AudioOnly)settings.AudioDownloadFormat=selection.Kind;
                    else{settings.DownloadFormat=selection.Kind;settings.DownloadHeight=selection.Height;}
                    settings.AudioBitrate=selection.Bitrate;SaveSettings();status.Text=L.T("Downloading file…");
                    Append(L.T("Selected format: {0}; file type: {1}",selection.FormatId,selection.Kind));
                    downloads.Add(url,Json.Str(info,"title",url),settings.DownloadFolder,selection);
                    SetFinalStatus(L.T("Download queued. Open Downloads to manage it."));OpenDownloads();
                }
            });
        }
        async Task Formats() {
            await Work(L.T("Checking available formats…"),async delegate(CancellationToken ct){
                var root=await new Backend(settings).Resolve(SelectedUrl(),false,ct,Append,true);
                var b=new System.Text.StringBuilder(L.T("Size = actual width × height. Label = source quality name.\r\nThe playback height cap does not upscale or stretch video. Downloads select a native format in a separate dialog.\r\nPlayback: ")+(settings.Fps30?"≤30 FPS":L.T("any FPS"))+L.T(". Download default: ")+(settings.DownloadFps30?"≤30 FPS":L.T("any FPS"))+L.T(".\r\n\r\nID       Size           FPS    Video codec       Audio codec   Container  Label\r\n"));
                foreach(var f in Json.Items(root,"formats"))b.AppendLine(String.Format("{0,-8} {1,-14} {2,-6} {3,-17} {4,-13} {5,-9} {6}",Json.Str(f,"format_id"),Rules.Dimensions(f),Json.Str(f,"fps"),Json.Str(f,"vcodec"),Json.Str(f,"acodec"),Json.Str(f,"ext"),Json.Str(f,"format_note")));
                ShowReport(L.T("Available formats — ")+Json.Str(root,"title"),b.ToString());
            });
        }
        async Task Control(params object[] command){try{await player.Command(command);}catch(Exception e){Error(e);}}
        async Task<string> PlayerSnapshot(){
            var b=new System.Text.StringBuilder(L.T("Snapshot at ")+DateTime.Now.ToString("HH:mm:ss")+"\r\n");
            foreach(string property in new[]{"seeking","video-pts","audio-pts","video-sync","initial-audio-sync","hwdec-current","video-codec","video-params/w","video-params/h","estimated-vf-fps",
                "time-pos","duration","pause","paused-for-cache","cache-buffering-state","demuxer-cache-duration","cache-speed","video-bitrate","audio-bitrate","speed",
                "demuxer-cache-state","decoder-frame-drop-count","frame-drop-count","avsync"}) {
                try{b.AppendLine(property+": "+Json.Serializer().Serialize(await player.Command("get_property",property)));}
                catch(InvalidOperationException){if(!player.Running)throw;b.AppendLine(property+L.T(": unavailable"));}
            }
            return b.ToString();
        }
        async Task Diagnose(){
            if(diagnosing)return;diagnosing=true;
            try{
                if(!player.Running)throw new InvalidOperationException(L.T("Start playback first. To diagnose stutters, click this button while the problem is happening."));
                string details=playbackDetails;
                string first=await PlayerSnapshot();await Task.Delay(2000);string second=await PlayerSnapshot();
                if(!closing)ShowReport(L.T("mpv diagnostics — two snapshots"),details+"\r\n"+first+"\r\n"+second+
                    L.T("\r\nhwdec-current = no: software decoding.\r\npaused-for-cache = true: waiting for data.\r\nIncreasing frame-drop-count with a filled buffer may indicate decoding/output trouble.\r\nDrop counters accumulate; compare both snapshots.\r\nraw-input-rate: bytes/s; cache-duration: seconds. Zero input rate with a full buffer is normal.\r\nCopy this report during a stall; it contains no cookies or signed URLs."));
            }catch(Exception e){Error(e);}finally{diagnosing=false;}
        }
        void ShowReport(string title,string text){
            using(var form=new Form{Text=title,Size=new Size(980,590),StartPosition=FormStartPosition.CenterParent}){
                var box=new TextBox{Dock=DockStyle.Fill,Multiline=true,ReadOnly=true,ScrollBars=ScrollBars.Both,WordWrap=false,Font=new Font("Consolas",9F),Text=text};
                var copy=new Button{Text=L.T("Copy report"),Dock=DockStyle.Bottom,Height=36};
                copy.Click+=delegate{try{Clipboard.SetText(box.Text);}catch(Exception e){MessageBox.Show(form,e.Message);}};
                form.Controls.Add(box);form.Controls.Add(copy);Ui.Attach(form);form.ShowDialog(this);
            }
        }
        void OpenFolder(){Directory.CreateDirectory(settings.DownloadFolder);Process.Start(new ProcessStartInfo(settings.DownloadFolder){UseShellExecute=true});}
        void UpdateAccountLabel(){accountLabel.Text=L.T(settings.Auth=="saved" && SavedSession.Exists?"Saved YouTube session":"Account: disconnected");}
        internal Action<AccountForm> AccountDialogOverride;
        async void Account(){
            feedModal=true;CancelSelectedPreload();await CancelStartupRefresh();
            string oldStamp=SavedSession.Stamp,oldScope=FeedScope(true);await PauseFeeds();var keepLists=KeepListsOfSameAccount();
            // A player quick setting may replace settings while the dialog is open.
            try{var edited=settings;using(var dialog=new AccountForm(edited)){if(AccountDialogOverride!=null)AccountDialogOverride(dialog);else dialog.ShowDialog(this);AccountForm.CopyAccount(edited,settings);if(oldScope!=FeedScope(true))ForgetAccountViews();Backend.ClearMetadataCache();SaveSettings();UpdateAccountLabel();}}finally{feedModal=false;recommendationCache.Clear();QueueFeedRefresh();}
            if(settings.Auth!="none" && SavedSession.Exists && oldStamp!=SavedSession.Stamp)await Work(L.T("Synchronizing..."),async ct=>{await keepLists();ReportLists(await SyncFeeds(ct));});
        }
        void OpenEqualizer(){
            feedModal=true;if(feedRequest!=null)feedRequest.Cancel();
            try{using(var form=new EqualizerForm(settings.Equalizer,async value=>{
                var before=AudioEqualizer.Copy(settings.Equalizer);await player.ApplyEqualizer(value);settings.Equalizer=AudioEqualizer.Copy(value);
                Exception failure=null;try{SaveSettings();}catch(Exception e){failure=e;settings.Equalizer=before;}
                if(failure!=null){try{await player.ApplyEqualizer(before);}catch(Exception){}throw failure;}
            }))form.ShowDialog(this);}finally{feedModal=false;}
        }
        void Preferences(){
            int previousSize=PageSize;
            feedModal=true;if(feedRequest!=null)feedRequest.Cancel();try{
            using(var form=new Form{Text=L.T("LowTube settings"),Size=new Size(690,690),StartPosition=FormStartPosition.CenterParent,Font=Font,FormBorderStyle=FormBorderStyle.FixedDialog,MaximizeBox=false,MinimizeBox=false}){
                form.SuspendLayout();
                var flow=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,Padding=new Padding(16),WrapContents=false,AutoScroll=true};form.Controls.Add(flow);
                flow.Controls.Add(Ui.Label("Language",620));
                string[] codes={"en","uk","ru"};
                var language=Ui.Combo(new[]{"English","Українська","Русский"},"English",280);language.SelectedIndex=Math.Max(0,Array.IndexOf(codes,L.Language));flow.Controls.Add(language);
                flow.Controls.Add(Ui.Label("Videos per page (1–250)",620));
                var pageSizeInput=new NumericUpDown{Minimum=1,Maximum=250,Value=PageSize,DecimalPlaces=0,Increment=1,Width=160};flow.Controls.Add(pageSizeInput);
                flow.Controls.Add(Ui.Label("Background feed updates",620));
                var feedPreset=Ui.Combo(FeedPreset.Names.Select(x=>L.T(x)).ToArray(),L.T(FeedPreset.Names[Math.Max(0,Math.Min(2,settings.FeedPreset))]),350);flow.Controls.Add(feedPreset);
                flow.Controls.Add(Ui.Label("Slow: 2 channels, 30 min. Balanced: 4 channels, 15 min. Fast: 6 channels, 5 min. One background request at a time; playback starts take priority.",620));
                flow.Controls.Add(Ui.Label("Background work: up to 4 requests per interval, with 120/60/30-second pauses. Date lookup: at most 1 per interval, visible videos only.",620));
                var resumePlayback=new CheckBox{Text=L.T("Resume from last position"),Checked=settings.ResumePlayback,AutoSize=true};flow.Controls.Add(resumePlayback);
                var autoRecover=new CheckBox{Text=L.T("Automatically restore interrupted streams (up to 2 attempts)"),Checked=settings.AutoRecover,AutoSize=true};flow.Controls.Add(autoRecover);
                var preload=new CheckBox{Text=L.T("Prepare selected and upcoming videos"),Checked=settings.PreloadNext,AutoSize=true};flow.Controls.Add(preload);
                var mediaKeysBox=new CheckBox{Text=L.T("Keyboard media keys control sound-only playback"),Checked=settings.MediaKeys,AutoSize=true};flow.Controls.Add(mediaKeysBox);
                flow.Controls.Add(Ui.Label("While LowTube plays only sound, other programs do not receive these keys.",620));
                flow.Controls.Add(Ui.Label("Theme",620));
                var theme=Ui.Combo(new[]{L.T("Light"),L.T("Dark")},L.T(settings.Theme=="dark"?"Dark":"Light"),280);flow.Controls.Add(theme);
                flow.Controls.Add(Ui.Label("Guest recommendations topic",620));
                var topic=new TextBox{Text=settings.DiscoveryTopic,MaxLength=200,Width=580};flow.Controls.Add(topic);
                flow.Controls.Add(Ui.Label("Recommendations language",620));
                var recommendationNames=(string[])LocalFeeds.LanguageNames.Clone();recommendationNames[0]=L.T("Any language");
                var recommendationLanguage=Ui.Combo(recommendationNames,recommendationNames[Array.IndexOf(LocalFeeds.LanguageCodes,LocalFeeds.LanguageCode(settings.DiscoveryLanguage))],280);
                recommendationLanguage.Tag="data";flow.Controls.Add(recommendationLanguage);
                flow.Controls.Add(Ui.Label("Language is a search preference, not a strict spoken-language filter. It does not change the interface language.",620));
                flow.Controls.Add(Ui.Label("Recommendations use public search for this topic. Local subscriptions do not sync with Google.",620));
                flow.Controls.Add(new Label{Text=L.T("Download folder"),AutoSize=true});var folder=new TextBox{Text=settings.DownloadFolder,Width=580};flow.Controls.Add(folder);
                var browse=new Button{Text=L.T("Choose folder"),AutoSize=true};browse.Click+=delegate{using(var d=new FolderBrowserDialog{SelectedPath=folder.Text})if(d.ShowDialog(form)==DialogResult.OK)folder.Text=d.SelectedPath;};flow.Controls.Add(browse);
                flow.Controls.Add(Ui.Label("Download limit (KiB/s; 0 = unlimited)",620));var downloadRate=DownloadRateInput();flow.Controls.Add(downloadRate);
                flow.Controls.Add(Ui.Label("Applies to new or retried jobs. Cancel and retry an active download to apply the limit.",620));
                flow.Controls.Add(Ui.Button("Export diagnostics",ExportDiagnostics));
                flow.Controls.Add(new Label{Text=L.T("Playback buffer (applies to the next playback session)"),AutoSize=true});
                var buffer=new BufferEditor(settings);flow.Controls.Add(buffer);
                flow.Controls.Add(Ui.Label("Video and separate audio each have a buffer. The memory cap can limit the requested seconds. A larger buffer does not increase the startup threshold.",620));
                var report=Ui.Button("Startup report",delegate{ShowReport(L.T("Startup report"),StartupTrace.Report());});flow.Controls.Add(report);
                var fresh=Ui.Button("Clear stream cache",delegate{Backend.ClearMetadataCache();ExtractorRuntime.ClearPlayerCache();MessageBox.Show(form,L.T("Stream cache cleared. The next playback will fetch fresh metadata."));});flow.Controls.Add(fresh);
                var update=new Button{Text=L.T("Update components (after closing LowTube)"),AutoSize=true};update.Click+=delegate{MessageBox.Show(form,L.T("Close LowTube and run SETUP.cmd again to update yt-dlp, mpv, FFmpeg, Node.js. Internet access is required."));};flow.Controls.Add(update);
                flow.Controls.Add(new ExtractorPanel(()=>downloads.Busy));
                flow.Controls.Add(new UpdatePanel());
                var clear=new Button{Text=L.T("Clear local history"),AutoSize=true};clear.Click+=delegate{foreach(string file in new[]{Path.Combine(Paths.Data,"history.json"),WatchedPath,ResumePath})UserData.Forget(file);history.Clear();if(watched.Count>0){watched.Clear();checkpoints.MarkWatchedDirty();}resumePoints.Clear();SaveResume();FlushWatched();SaveHistory();ForgetViews(v=>v.Target==":local-history");ShowVideos(history,L.T("Local history cleared"));};flow.Controls.Add(clear);
                var help=new Button{Text=L.T("Open instructions"),AutoSize=true};help.Click+=delegate{Instructions.Open(form);};flow.Controls.Add(help);
                var save=new Button{Text=L.T("Save"),AutoSize=true};save.Click+=delegate{try{string full=Path.GetFullPath(folder.Text.Trim());Directory.CreateDirectory(full);settings.DownloadFolder=full;buffer.Write(settings);settings.ResumePlayback=resumePlayback.Checked;settings.AutoRecover=autoRecover.Checked;settings.PreloadNext=preload.Checked;settings.MediaKeys=mediaKeysBox.Checked;UpdateMediaKeys();if(!settings.PreloadNext)CancelSelectedPreload();settings.DownloadLimitKiB=(int)downloadRate.Value;QueueChanged();settings.PageSize=(int)pageSizeInput.Value;settings.FeedPreset=feedPreset.SelectedIndex;nextFeedRefresh=DateTime.UtcNow.AddMinutes(FeedPreset.Get(settings.FeedPreset).Minutes);ResourceProfiles.Normalize(settings);if(cards!=null)cards.ThumbnailConcurrency=VideoGrid.ThumbnailConcurrencyFor(settings);settings.Language=codes[language.SelectedIndex];settings.Theme=theme.SelectedIndex==1?"dark":"light";settings.DiscoveryTopic=topic.Text.Trim();settings.DiscoveryLanguage=LocalFeeds.LanguageCodes[recommendationLanguage.SelectedIndex];L.Set(settings.Language);Theme.Set(settings.Theme);SaveSettings();form.Close();}catch(Exception e){MessageBox.Show(form,e.Message);}};var footer=new FlowLayoutPanel{Dock=DockStyle.Bottom,Height=45,Padding=new Padding(16,0,0,0)};footer.Controls.Add(save);form.Controls.Add(footer);form.AcceptButton=save;Ui.Attach(form);form.AutoScaleDimensions=new SizeF(96F,96F);form.AutoScaleMode=AutoScaleMode.Dpi;form.ResumeLayout(false);form.PerformLayout();form.ShowDialog(this);
            }
            }finally{feedModal=false;}
            if(PageSize!=previousSize){
                ForgetViews(v=>true); // Their page numbers count pages of the old size.
                recommendationCache.Clear();feedJobs.RemoveAll(x=>x.Key.StartsWith("rec:",StringComparison.Ordinal));page=0;
                BeginInvoke(new Action(async delegate{try{if(currentTarget.Length>0)await ChangePage(0);else ShowVideos(history.Take(PageSize),L.T("Local playback history"));}catch(Exception e){Error(e);}}));
            }
        }
        protected override bool ProcessCmdKey(ref Message msg, Keys keyData) {
            bool modalOpen = !Enabled || feedModal || videoSettingsOpen || (Form.ActiveForm != null && Form.ActiveForm != this);
            var shortcut = MiniPlayerBar.ShortcutFor(keyData, miniPlayer != null && miniPlayerVisible && player.Alive, ActiveControl, modalOpen);
            if (shortcut != PlayerShortcut.None && miniPlayer.ExecuteShortcut(shortcut)) return true;
            if (!modalOpen && ExecuteListKey(ListKeys.For(keyData, ActiveControl), ((long)msg.LParam & 0x40000000) != 0)) return true;
            return base.ProcessCmdKey(ref msg, keyData);
        }
    }
    public sealed class AccountForm : Form {
        // An imported cookies.txt session has no browser profile to refresh it from.
        // A blank profile alone is not enough: it also means the automatic browser profile.
        // An expired import cannot synchronize, so it is replaced from a browser like any other session.
        internal static bool UsesCookiesFile(Settings s){
            return s.Auth=="saved"?String.IsNullOrWhiteSpace(BrowserSessions.Profile(s)) && SavedSession.Imported && SavedSession.Usable:s.Auth=="file" && File.Exists(s.CookiesFile);
        }
        internal static void CopyAccount(Settings from,Settings to){
            to.Auth=from.Auth;to.BrowserName=from.BrowserName;to.BrowserProfile=from.BrowserProfile;to.FirefoxProfile=from.FirefoxProfile;to.CookiesFile=from.CookiesFile;to.KeptSession=from.KeptSession;to.AuthMedia=from.AuthMedia;
        }
        internal Func<string> SessionFileOverride;
        static string ChooseSessionFile(IWin32Window owner){using(var d=new OpenFileDialog{Filter=L.T("Cookies (*.txt)|*.txt|All files|*.*")})return d.ShowDialog(owner)==DialogResult.OK?d.FileName:null;}
        public static void ApplySavedSession(Settings s,string browser,string profile) {
            s.Auth="saved";
            if(!String.IsNullOrWhiteSpace(browser)){
                s.BrowserName=browser;
                s.BrowserProfile=(profile??"").Trim();
                if(browser=="firefox")s.FirefoxProfile=s.BrowserProfile;
            }else s.BrowserProfile=s.FirefoxProfile="";
        }
        public AccountForm(Settings s,bool autoConnectOnShow=false,bool showAdvanced=false) {
            Text=L.T("YouTube account — local browser session");Size=new Size(690,680);StartPosition=FormStartPosition.CenterParent;Font=new Font("Segoe UI",9F);FormBorderStyle=FormBorderStyle.FixedDialog;MaximizeBox=false;MinimizeBox=false;
            var outer=new FlowLayoutPanel{Dock=DockStyle.Fill,FlowDirection=FlowDirection.TopDown,WrapContents=false,AutoScroll=true,Padding=new Padding(16)};Controls.Add(outer);
            outer.Controls.Add(Ui.Label("Open YouTube, sign in with your Google account in the browser, then return here and connect your browser session.",630));
            var googleSignIn=new Button{Text=L.T("Sign in with Google in browser"),AutoSize=true};
            googleSignIn.Click+=delegate{try{Process.Start(new ProcessStartInfo("https://www.youtube.com/"){UseShellExecute=true});}catch(Exception e){MessageBox.Show(this,e.Message);}};outer.Controls.Add(googleSignIn);
            var autoConnect=new Button{Text=L.T("Connect YouTube"),AutoSize=true};outer.Controls.Add(autoConnect);
            var autoStatus=Ui.Label(SavedSession.Exists?"A saved session is available.":"The browser can be closed after a successful import.",630);autoStatus.UseMnemonic=false;outer.Controls.Add(autoStatus);
            var advancedToggle=new CheckBox{Text=L.T("Show advanced session settings"),AutoSize=true};outer.Controls.Add(advancedToggle);
            var p=new FlowLayoutPanel{AutoSize=true,FlowDirection=FlowDirection.TopDown,WrapContents=false,Width=640,Visible=false};outer.Controls.Add(p);
            advancedToggle.CheckedChanged+=delegate{p.Visible=advancedToggle.Checked;};advancedToggle.Checked=showAdvanced;
            if(autoConnectOnShow)Shown+=delegate{autoConnect.PerformClick();};
            p.Controls.Add(new Label{Text=L.T("Sign in to YouTube in your browser, select its profile and save the session. Passwords are entered only on Google's website. Google history is experimental and read-only."),AutoSize=true,MaximumSize=new Size(640,0)});
            var open=new Button{Text=L.T("Open YouTube in Firefox"),AutoSize=true};open.Click+=delegate{
                string[] candidates={Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),"Mozilla Firefox","firefox.exe"),Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86),"Mozilla Firefox","firefox.exe")};
                string exe=candidates.FirstOrDefault(File.Exists);
                if(exe==null){MessageBox.Show(this,L.T("Open Firefox manually and go to https://www.youtube.com/ ."));return;}
                Process.Start(new ProcessStartInfo(exe,Rules.Quote("https://www.youtube.com/")){UseShellExecute=false});
            };p.Controls.Add(open);
            var mode=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList,Width=330};mode.Items.AddRange(new[]{L.T("No account"),L.T("Browser session"),L.T("cookies.txt — separate file"),L.T("Saved YouTube session")});mode.SelectedIndex=s.Auth=="saved"?3:(s.Auth=="firefox" || s.Auth=="browser")?1:s.Auth=="file"?2:0;p.Controls.Add(mode);
            p.Controls.Add(Ui.Label("Browser",630));
            var browser=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList,Width=330};browser.Items.AddRange(BrowserSessions.Names);browser.SelectedItem=BrowserSessions.Browser(s);p.Controls.Add(browser);
            p.Controls.Add(Ui.Label("Profile folder (blank = automatic). Other compatible browsers: select their engine and profile folder.",630));
            var profile=new ComboBox{DropDownStyle=ComboBoxStyle.DropDown,Width=630,Text=BrowserSessions.Profile(s)??""};p.Controls.Add(profile);
            var profiles=new Dictionary<string,string>();string previousBrowser=browser.Text;
            Action refresh=delegate{string current=profile.Text;profile.Items.Clear();profile.Items.Add("");profile.Items.AddRange(BrowserSessions.Discover(browser.Text,Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData)));profile.Text=current;};
            refresh();
            browser.SelectedIndexChanged+=delegate{profiles[previousBrowser]=profile.Text;previousBrowser=browser.Text;string remembered;profile.Text=profiles.TryGetValue(previousBrowser,out remembered)?remembered:"";refresh();};
            var profileButtons=new FlowLayoutPanel{AutoSize=true,Width=630};p.Controls.Add(profileButtons);
            var browseProfile=new Button{Text=L.T("Choose profile folder"),AutoSize=true};browseProfile.Click+=delegate{using(var d=new FolderBrowserDialog())if(d.ShowDialog(this)==DialogResult.OK)profile.Text=d.SelectedPath;};profileButtons.Controls.Add(browseProfile);
            var refreshProfiles=new Button{Text=L.T("Refresh profiles"),AutoSize=true};refreshProfiles.Click+=delegate{refresh();};profileButtons.Controls.Add(refreshProfiles);
            var openDefault=new Button{Text=L.T("Open YouTube in default browser"),AutoSize=true};openDefault.Click+=delegate{try{Process.Start(new ProcessStartInfo("https://www.youtube.com/"){UseShellExecute=true});}catch(Exception e){MessageBox.Show(this,e.Message);}};profileButtons.Controls.Add(openDefault);
            p.Controls.Add(Ui.Label("Some browsers lock or encrypt cookies. If import fails, use cookies.txt. After saving, the browser can be closed.",630));
            p.Controls.Add(new Label{Text=L.T("Netscape cookies.txt file (only for file mode)"),AutoSize=true});
            var cookie=new TextBox{Text=s.CookiesFile,Width=630};p.Controls.Add(cookie);
            var pick=new Button{Text=L.T("Choose cookies.txt"),AutoSize=true};pick.Click+=delegate{using(var d=new OpenFileDialog{Filter=L.T("Cookies (*.txt)|*.txt|All files|*.*")})if(d.ShowDialog(this)==DialogResult.OK)cookie.Text=d.FileName;};p.Controls.Add(pick);
            var media=new CheckBox{Text=L.T("Use this session for search, playback and downloads too"),Checked=s.AuthMedia,AutoSize=true};p.Controls.Add(media);
            p.Controls.Add(new Label{Text=L.T("By default, the session is used for YouTube history, recommendations and subscriptions. A saved session is also used to play a video when YouTube requires sign-in.\nDo not share cookies.txt. No account disconnects LowTube only.\nLocal recommendations and local subscriptions never use this session."),AutoSize=true,MaximumSize=new Size(640,0)});
            var sessionButtons=new FlowLayoutPanel{AutoSize=true,Width=630};p.Controls.Add(sessionButtons);
            var copySession=new Button{Text=L.T("Save browser session"),AutoSize=true};
            var importSession=new Button{Text=L.T("Import saved session"),AutoSize=true};
            var removeSession=new Button{Text=L.T("Delete saved session"),AutoSize=true};
            sessionButtons.Controls.AddRange(new Control[]{copySession,importSession,removeSession});
            var save=new Button{Text=L.T("Save"),AutoSize=true};
            var capture=new CancellationTokenSource();FormClosed+=delegate{capture.Cancel();};
            autoConnect.Click+=async delegate{
                autoConnect.Enabled=advancedToggle.Enabled=p.Enabled=false;autoStatus.Text=L.T("Looking for browsers and profiles...");
                try{
                    var detected=await Task.Run(()=>BrowserDiscovery.Detect(capture.Token),capture.Token);
                    if(IsDisposed)return;
                    if(detected.Profiles.Count==0){autoStatus.Text=L.T("No compatible profile found. Open your browser, sign in to YouTube, then try again.");return;}
                    BrowserProfileChoice selected=detected.Profiles.Count==1 && !detected.Limited?detected.Profiles[0]:ChooseDetectedProfile(detected);
                    if(selected==null){autoStatus.Text=L.T("Import cancelled. Your saved session was not changed.");return;}
                    autoStatus.Text=L.T("Importing YouTube session...");
                    await SavedSession.CaptureBrowser(selected.Browser,selected.Profile,capture.Token);
                    if(IsDisposed)return;
                    browser.SelectedItem=selected.Browser;profile.Text=selected.Profile;mode.SelectedIndex=3;
                    ApplySavedSession(s,selected.Browser,selected.Profile);
                    Backend.ClearMetadataCache();
                    autoStatus.Text=L.T("YouTube session saved. The browser is no longer needed for playback.");
                }catch(OperationCanceledException){}catch(Exception e){if(!IsDisposed)autoStatus.Text=e.Message;}
                finally{if(!IsDisposed)autoConnect.Enabled=advancedToggle.Enabled=p.Enabled=true;}
            };
            copySession.Click+=async delegate{
                autoConnect.Enabled=advancedToggle.Enabled=browser.Enabled=profile.Enabled=profileButtons.Enabled=mode.Enabled=copySession.Enabled=importSession.Enabled=removeSession.Enabled=save.Enabled=false;
                try{await SavedSession.CaptureBrowser(browser.Text,profile.Text,capture.Token);if(!IsDisposed){mode.SelectedIndex=3;ApplySavedSession(s,browser.Text,profile.Text);MessageBox.Show(this,L.T("YouTube session saved. The browser is no longer needed for playback."));}}
                catch(OperationCanceledException){}catch(Exception e){if(!IsDisposed)MessageBox.Show(this,e.Message);}
                finally{if(!IsDisposed)autoConnect.Enabled=advancedToggle.Enabled=browser.Enabled=profile.Enabled=profileButtons.Enabled=mode.Enabled=copySession.Enabled=importSession.Enabled=removeSession.Enabled=save.Enabled=true;}
            };
            importSession.Click+=delegate{string file=SessionFileOverride!=null?SessionFileOverride():ChooseSessionFile(this);if(file!=null)try{SavedSession.Import(file);mode.SelectedIndex=3;ApplySavedSession(s,null,null);profiles.Clear();profile.Text="";}catch(Exception e){MessageBox.Show(this,e.Message);}};
            removeSession.Click+=delegate{try{SavedSession.Remove();if(s.Auth=="saved")s.Auth="none";if(mode.SelectedIndex==3)mode.SelectedIndex=0;}catch(Exception e){MessageBox.Show(this,e.Message);}};
            save.Click+=delegate{
                if(mode.SelectedIndex==3 && !SavedSession.Exists){MessageBox.Show(this,L.T("Save a YouTube session in Account first."));return;}
                if(mode.SelectedIndex==2 && !File.Exists(cookie.Text)){MessageBox.Show(this,L.T("Choose an existing cookies.txt file."));return;}
                if(mode.SelectedIndex==1 && profile.Text.Trim().Length>0 && !Directory.Exists(profile.Text.Trim())){MessageBox.Show(this,L.T("Profile folder not found."));return;}
                try{BrowserSessions.Argument(browser.Text,profile.Text);}catch(Exception e){MessageBox.Show(this,e.Message);return;}
                s.Auth=mode.SelectedIndex==3?"saved":mode.SelectedIndex==1?"browser":mode.SelectedIndex==2?"file":"none";s.BrowserName=browser.Text;s.BrowserProfile=profile.Text.Trim();if(browser.Text=="firefox")s.FirefoxProfile=s.BrowserProfile;s.CookiesFile=cookie.Text.Trim();s.AuthMedia=media.Checked;DialogResult=DialogResult.OK;Close();
            };p.Controls.Add(save);Ui.Attach(this);
        }
        internal static BrowserProfileChoice ChooseDetectedProfile(BrowserDiscoveryResult found){
            using(var dialog=new Form{Text=L.T("Choose a browser profile"),Size=new Size(570,350),StartPosition=FormStartPosition.CenterParent,MinimizeBox=false,MaximizeBox=false}){
                var label=Ui.Label(found.Limited?"Search was limited. Choose a found profile or cancel and open the desired browser before retrying.":"Choose the browser profile where you signed in to YouTube.",530);label.Dock=DockStyle.Top;dialog.Controls.Add(label);
                var list=new ListBox{Dock=DockStyle.Fill};foreach(var item in found.Profiles)list.Items.Add(item);dialog.Controls.Add(list);list.BringToFront();
                var buttons=new FlowLayoutPanel{Dock=DockStyle.Bottom,Height=45};var ok=new Button{Text=L.T("Connect YouTube"),AutoSize=true,DialogResult=DialogResult.OK,Enabled=false};
                var cancel=new Button{Text=L.T("Cancel"),AutoSize=true,DialogResult=DialogResult.Cancel};buttons.Controls.AddRange(new Control[]{ok,cancel});dialog.Controls.Add(buttons);buttons.BringToFront();
                list.SelectedIndexChanged+=delegate{ok.Enabled=list.SelectedItem!=null;};dialog.AcceptButton=ok;dialog.CancelButton=cancel;Ui.Attach(dialog);
                return dialog.ShowDialog()==DialogResult.OK?list.SelectedItem as BrowserProfileChoice:null;
            }
        }
    }
    public static class Program {
        internal static bool NodeFirst { get; private set; }
        static void LogFatal(Exception error){
            try{StartupTrace.RecordFatal(error);}catch(Exception){}
        }
        static void ShowFatal(Exception error){
            LogFatal(error);
            Environment.ExitCode=1;
            try{MessageBox.Show(error.Message,L.T("LowTube — startup error"));}catch(Exception){}
        }
        static string SavedLanguage(){
            try{return Json.Str(Json.Object(UserData.Read(Path.Combine(Paths.Data,"settings.json"))),"Language");}catch(Exception){return "";}
        }
        // False: another copy is in front, or the user decided to wait for it.
        static bool MayStart(SingleInstance instance){
            var entry=instance.Enter(10000);
            if(entry!=InstanceEntry.NoAnswer)return entry==InstanceEntry.Acquired;
            Application.EnableVisualStyles();L.Set(SavedLanguage());
            if(MessageBox.Show(L.T("LowTube is already running but does not respond. It may still be starting or closing. Open another window anyway? The two windows can overwrite each other's changes."),"LowTube",MessageBoxButtons.YesNo,MessageBoxIcon.Warning,MessageBoxDefaultButton.Button2)!=DialogResult.Yes)return false;
            return instance.Enter(1000)!=InstanceEntry.Shown;
        }
        // The idle mpv and extractor pipe readers block three pool threads for good. On a
        // 2-CPU PC that exceeds the default minimum, so other work would wait for slow injection.
        internal static void ReserveWorkerThreads(){
            int workers,io;ThreadPool.GetMinThreads(out workers,out io);
            ThreadPool.SetMinThreads(Math.Max(workers,16),io);
        }
        [STAThread] public static void Main(string[] args) {
            SingleInstance instance=null;
            try{
                AppDomain.CurrentDomain.UnhandledException+=delegate(object sender,UnhandledExceptionEventArgs e){LogFatal(e.ExceptionObject as Exception);};
                Application.ThreadException+=delegate(object sender,ThreadExceptionEventArgs e){
                    ShowFatal(e.Exception);
                    try{Application.ExitThread();}catch(Exception){}
                };
                Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
                instance=SingleInstance.Open(Paths.Data);
                if(instance!=null && !MayStart(instance))return;
                NodeFirst=args.Contains("--node-first",StringComparer.Ordinal);
                StartupTrace.Begin();
                ReserveWorkerThreads();
                InnerTubeClient.ConfigureHttpDefaults();
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                StartupTrace.Mark("Windows styles ready");
                var form=new MainForm();
                if(instance!=null)form.Shown+=delegate{instance.Listen(form.ShowForSecondLaunch);};
                Application.Run(form);
            }catch(Exception e){ShowFatal(e);}
            finally{
                try{GuestExtractor.Shared.Shutdown();}catch(Exception e){LogFatal(e);Environment.ExitCode=1;}
                if(instance!=null)instance.Dispose();
            }
        }
    }
}
