using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace LowTube {
    // Read-only text with links. The control's own link search would not know times, channels and hidden addresses.
    internal sealed class LinkTextBox : RichTextBox {
        readonly List<TextLink> links=new List<TextLink>(); // in the order of the text
        Font bold,emoji;
        static readonly Regex Emoji=new Regex("(?:[\uD800-\uDBFF][\uDC00-\uDFFF]|[\u2190-\u21FF\u2300-\u23FF\u2460-\u24FF\u25A0-\u27BF\u2900-\u297F\u2B00-\u2BFF]|[\u200D\u20E3\uFE0E\uFE0F])+");
        public event Action<TextLink> LinkOpened;
        [StructLayout(LayoutKind.Sequential)]struct ScrollPoint{public int X,Y;}
        [DllImport("user32.dll")]static extern IntPtr SendMessage(IntPtr window,int message,IntPtr w,IntPtr l);
        [DllImport("user32.dll",EntryPoint="SendMessageW")]static extern IntPtr ScrollMessage(IntPtr window,int message,IntPtr w,ref ScrollPoint point);
        [DllImport("kernel32.dll",CharSet=CharSet.Unicode)]static extern IntPtr LoadLibraryEx(string file,IntPtr reserved,uint flags);
        // The older edit control that .NET uses here cannot draw characters outside the basic plane, which most emoji are.
        static readonly bool modern=LoadLibraryEx("msftedit.dll",IntPtr.Zero,0x800)!=IntPtr.Zero; // from System32 only
        protected override CreateParams CreateParams {get{var p=base.CreateParams;if(modern)p.ClassName="RICHEDIT50W";return p;}}
        const int SetRedraw=0x0B,SetCursor=0x20,GetScroll=0x4DD,SetScroll=0x4DE;
        public LinkTextBox(){ReadOnly=true;DetectUrls=false;BorderStyle=BorderStyle.None;ScrollBars=RichTextBoxScrollBars.Vertical;Dock=DockStyle.Fill;}
        internal IList<TextLink> Links {get{return links;}}
        // Changes the text without moving what is being read.
        void Quietly(Action change){
            // Switching the painting of a hidden control back on would show it.
            var handle=Handle;bool painted=Visible;var scroll=new ScrollPoint();int start=SelectionStart,length=SelectionLength;
            ScrollMessage(handle,GetScroll,IntPtr.Zero,ref scroll);if(painted)SendMessage(handle,SetRedraw,IntPtr.Zero,IntPtr.Zero);
            try{change();}
            finally{
                Select(Math.Min(start,TextLength),length);ScrollMessage(handle,SetScroll,IntPtr.Zero,ref scroll);
                if(painted){SendMessage(handle,SetRedraw,(IntPtr)1,IntPtr.Zero);Invalidate();}
            }
        }
        public void Reset(){links.Clear();Clear();Select(0,0);}
        public void Append(IEnumerable<KeyValuePair<LinkedText,bool>> parts){
            if(bold==null){bold=new Font(Font,FontStyle.Bold);emoji=new Font("Segoe UI Emoji",Font.SizeInPoints);}
            Quietly(delegate{
                foreach(var part in parts){
                    int offset=TextLength;Select(offset,0);SelectionFont=part.Value?bold:Font;SelectionColor=ForeColor;SelectedText=part.Key.Text;
                    // An explicit font switches off the choice of another one for characters it does not have.
                    foreach(Match mark in Emoji.Matches(part.Key.Text)){Select(offset+mark.Index,mark.Length);SelectionFont=emoji;}
                    foreach(var link in part.Key.Links){
                        links.Add(new TextLink{Start=offset+link.Start,Length=link.Length,Url=link.Url,Seconds=link.Seconds});
                        Select(offset+link.Start,link.Length);SelectionColor=Theme.Link;
                    }
                }
            });
        }
        public static KeyValuePair<LinkedText,bool> Part(LinkedText text){return new KeyValuePair<LinkedText,bool>(text,false);}
        public static KeyValuePair<LinkedText,bool> Part(string text,bool strong){return new KeyValuePair<LinkedText,bool>(new LinkedText{Text=text},strong);}
        // A new text colour is applied to everything, links included.
        protected override void OnForeColorChanged(EventArgs e){
            base.OnForeColorChanged(e);if(links==null || links.Count==0 || !IsHandleCreated)return;
            Quietly(delegate{foreach(var link in links){Select(link.Start,link.Length);SelectionColor=Theme.Link;}});
        }
        internal TextLink LinkAtCharacter(int index){return links.FirstOrDefault(x=>index>=x.Start && index<x.Start+x.Length);}
        internal TextLink LinkAt(Point point){
            if(links.Count==0 || TextLength==0)return null;
            int index=GetCharIndexFromPosition(point);var link=LinkAtCharacter(index);if(link==null)return null;
            // The nearest character is returned also for the empty space beside and below a line.
            var place=GetPositionFromCharIndex(index);int height=Math.Max(Font.Height,8);
            if(point.Y<place.Y || point.Y>place.Y+height*3/2)return null;
            var next=GetPositionFromCharIndex(index+1);int right=next.Y==place.Y && next.X>place.X?next.X:place.X+height;
            return point.X<=right?link:null;
        }
        void Open(TextLink link){var opened=LinkOpened;if(link!=null && opened!=null)opened(link);}
        protected override void OnMouseUp(MouseEventArgs e){
            base.OnMouseUp(e);if(e.Button==MouseButtons.Left && SelectionLength==0)Open(LinkAt(e.Location));
        }
        protected override void OnKeyDown(KeyEventArgs e){
            base.OnKeyDown(e);if(e.KeyData!=Keys.Enter)return;
            e.Handled=true;Open(LinkAtCharacter(SelectionStart));
        }
        protected override void WndProc(ref Message m){
            if(m.Msg==SetCursor && ((long)m.LParam&0xFFFF)==1 && LinkAt(PointToClient(MousePosition))!=null){Cursor.Current=Cursors.Hand;m.Result=(IntPtr)1;return;}
            base.WndProc(ref m);
        }
        protected override void Dispose(bool disposing){if(disposing && bold!=null){bold.Dispose();emoji.Dispose();}base.Dispose(disposing);}
    }
    // "About video". Everything it shows is requested here, with its own cancellation, so that playback never waits for it.
    internal sealed class VideoInfoForm : Form {
        public Func<Video,CancellationToken,Task<VideoDetails>> LoadDetails;
        public Func<string,string,CancellationToken,Task<CommentPage>> LoadComments;
        public event Action<Video> PlayRequested,SimilarRequested,ChannelRequested;
        public event Action<Video,double> TimeRequested;
        public event Action<Video,TextLink> LinkRequested;
        readonly Label title,facts,commentNote;
        readonly Button retry,channel,more;
        readonly Button[] tabs;
        readonly Panel commentPanel;
        readonly LinkTextBox description,comments;
        readonly ListView chapters;
        CancellationTokenSource request;
        Video video;
        VideoDetails details;
        string nextComments="",commentCount="";
        bool commentsStarted,commentsLoading;
        int shownComments;
        internal Video Current {get{return video;}}
        public VideoInfoForm(Font font){
            SuspendLayout();
            Text=L.T("About video");Font=font;ClientSize=new Size(760,560);MinimumSize=new Size(520,360);StartPosition=FormStartPosition.CenterParent;KeyPreview=true;ShowInTaskbar=false;
            var layout=new TableLayoutPanel{Dock=DockStyle.Fill,ColumnCount=1,RowCount=5,Padding=new Padding(12,10,12,10)};
            layout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));
            for(int i=0;i<4;i++)layout.RowStyles.Add(new RowStyle(SizeType.AutoSize));layout.RowStyles.Add(new RowStyle(SizeType.Percent,100));
            title=new Label{AutoSize=true,UseMnemonic=false,Anchor=AnchorStyles.Left|AnchorStyles.Right,Font=new Font(font.FontFamily,font.Size*1.25F,FontStyle.Bold),Margin=new Padding(0,0,0,4),Tag="data"};
            facts=new Label{AutoSize=true,UseMnemonic=false,Anchor=AnchorStyles.Left|AnchorStyles.Right,Margin=new Padding(0,0,0,6),Tag="data"};
            var actions=new FlowLayoutPanel{Dock=DockStyle.Fill,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,Margin=Padding.Empty};
            actions.Controls.Add(Ui.Button("Play video",delegate{Raise(PlayRequested);}));
            actions.Controls.Add(Ui.Button("Similar videos",delegate{Raise(SimilarRequested);}));
            channel=Ui.Button("Open channel",delegate{Raise(ChannelRequested);});actions.Controls.Add(channel);
            retry=Ui.Button("Try again",delegate{BeginLoad();});retry.Visible=false;actions.Controls.Add(retry);
            var bar=new FlowLayoutPanel{Dock=DockStyle.Fill,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,Margin=new Padding(0,6,0,6)};
            tabs=new[]{Ui.Button("Description",delegate{ShowTab(0);}),Ui.Button("Chapters",delegate{ShowTab(1);}),Ui.Button("Comments",delegate{ShowTab(2);})};
            foreach(var tab in tabs){tab.Tag="nav";bar.Controls.Add(tab);}
            var body=new Panel{Dock=DockStyle.Fill,Margin=Padding.Empty};
            description=new LinkTextBox{AccessibleName=L.T("Description")};
            chapters=new ListView{Dock=DockStyle.Fill,View=View.Details,FullRowSelect=true,HideSelection=false,MultiSelect=false,BorderStyle=BorderStyle.None,AccessibleName=L.T("Chapters")};
            chapters.Columns.Add(L.T("Time"),90);chapters.Columns.Add(L.T("Chapter"),580);
            commentPanel=new Panel{Dock=DockStyle.Fill,Margin=Padding.Empty};
            comments=new LinkTextBox{AccessibleName=L.T("Comments")};
            var bottom=new FlowLayoutPanel{Dock=DockStyle.Bottom,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,WrapContents=false};
            more=Ui.Button("Load more",delegate{BeginComments();});commentNote=new Label{AutoSize=true,UseMnemonic=false,Margin=new Padding(4,11,0,0),Tag="data"};
            bottom.Controls.Add(more);bottom.Controls.Add(commentNote);commentPanel.Controls.Add(comments);commentPanel.Controls.Add(bottom);
            body.Controls.Add(description);body.Controls.Add(chapters);body.Controls.Add(commentPanel);
            layout.Controls.Add(title,0,0);layout.Controls.Add(facts,0,1);layout.Controls.Add(actions,0,2);layout.Controls.Add(bar,0,3);layout.Controls.Add(body,0,4);Controls.Add(layout);
            description.LinkOpened+=Follow;comments.LinkOpened+=Follow;
            chapters.ItemActivate+=delegate{if(chapters.SelectedItems.Count>0 && TimeRequested!=null)TimeRequested(video,((ChapterEntry)chapters.SelectedItems[0].Tag).Start);};
            // Column widths are not scaled with the window.
            chapters.Resize+=delegate{chapters.Columns[0].Width=TextRenderer.MeasureText("00:00:00",chapters.Font).Width+24;chapters.Columns[1].Width=Math.Max(120,chapters.ClientSize.Width-chapters.Columns[0].Width);};
            KeyDown+=delegate(object sender,KeyEventArgs e){if(e.KeyData==Keys.Escape){e.Handled=true;Close();}};
            FormClosed+=delegate{Stop();};
            Ui.Attach(this);AutoScaleDimensions=new SizeF(96F,96F);AutoScaleMode=AutoScaleMode.Dpi;ShowTab(0);ResumeLayout(false);PerformLayout();
        }
        void Raise(Action<Video> action){if(action!=null && video!=null)action(video);}
        void Follow(TextLink link){
            if(link.Seconds>=0 && ResumeRules.Key(link.Url)==ResumeRules.Key(video.Url)){if(TimeRequested!=null)TimeRequested(video,link.Seconds);}
            else if(LinkRequested!=null)LinkRequested(video,link);
        }
        void Stop(){var old=request;request=null;if(old!=null){old.Cancel();old.Dispose();}}
        // Repeating the request for the video on screen keeps what is already loaded.
        public void Open(Video next){
            if(video!=null && details!=null && ResumeRules.Key(video.Url)==ResumeRules.Key(next.Url))return;
            video=next.Copy();BeginLoad();
        }
        internal Task Loading=Task.FromResult(0);
        void BeginLoad(){Loading=LoadVideo();}
        async Task LoadVideo(){
            Stop();var own=request=new CancellationTokenSource();var token=own.Token;
            details=null;nextComments=commentCount="";commentsStarted=commentsLoading=false;shownComments=0;retry.Visible=false;
            description.Reset();comments.Reset();chapters.Items.Clear();commentNote.Text="";more.Visible=false;
            tabs[1].Visible=tabs[2].Visible=false;ShowTab(0);
            title.Text=video.Title;facts.Text=L.T("Loading…");channel.Visible=MainForm.ChannelTargetFor(video).Length>0;
            VideoDetails loaded;
            try{loaded=await LoadDetails(video,token);}
            catch(Exception e){if(request==own){facts.Text=e.Message;retry.Visible=true;}return;}
            if(request!=own || IsDisposed)return;
            details=loaded;
            if(video.Title.Length==0 || video.Title==video.Url){video.Title=loaded.Title;title.Text=loaded.Title;}
            if(video.Channel.Length==0)video.Channel=loaded.Channel;if(video.ChannelId.Length==0)video.ChannelId=loaded.ChannelId;if(video.ChannelUrl.Length==0)video.ChannelUrl=loaded.ChannelUrl;
            facts.Text=String.Join("  ·  ",new[]{loaded.Channel,loaded.Views,loaded.Date,video.Duration=="—"?"":video.Duration}.Where(x=>!String.IsNullOrWhiteSpace(x)));
            channel.Visible=MainForm.ChannelTargetFor(video).Length>0;
            description.Append(new[]{loaded.Description.Text.Length>0?LinkTextBox.Part(loaded.Description):LinkTextBox.Part(L.T("This video has no description."),false)});
            foreach(var chapter in loaded.Chapters)chapters.Items.Add(new ListViewItem(new[]{Ui.Time(chapter.Start),chapter.Title}){Tag=chapter});
            tabs[1].Visible=loaded.Chapters.Count>0;tabs[2].Visible=true;
        }
        internal void ShowTab(int index){
            description.Visible=index==0;chapters.Visible=index==1;commentPanel.Visible=index==2;
            for(int i=0;i<tabs.Length;i++){tabs[i].Tag=i==index?"nav-active":"nav";Theme.StyleButton(tabs[i]);}
            // Comments are requested only when their tab is opened.
            if(index==2 && !commentsStarted && details!=null){commentsStarted=true;nextComments=details.CommentsToken;BeginComments();}
        }
        void BeginComments(){if(!commentsLoading)Loading=ReadComments();}
        async Task ReadComments(){
            if(nextComments.Length==0){commentNote.Text=L.T("Comments are turned off or unavailable.");more.Visible=false;return;}
            var own=request;if(own==null)return;
            commentsLoading=true;more.Visible=true;more.Enabled=false;commentNote.Text=L.T("Loading…");CommentPage page;
            try{page=await LoadComments(details.Id,nextComments,own.Token);}
            catch(Exception e){if(request==own){commentsLoading=false;more.Enabled=true;commentNote.Text=e.Message;}return;}
            if(request!=own || IsDisposed)return;
            commentsLoading=false;more.Enabled=true;
            var parts=new List<KeyValuePair<LinkedText,bool>>();
            foreach(var comment in page.Items){
                parts.Add(LinkTextBox.Part((shownComments++>0?"\n\n":"")+comment.Author,true));
                string line=String.Join("  ·  ",new[]{comment.Time,comment.Likes.Length>0?"♥ "+comment.Likes:"",comment.Replies.Length>0?L.T("Replies: {0}",comment.Replies):"",comment.Pinned}.Where(x=>x.Length>0));
                parts.Add(LinkTextBox.Part((line.Length>0?"  ·  "+line:"")+"\n",false));parts.Add(LinkTextBox.Part(comment.Text));
            }
            if(parts.Count>0)comments.Append(parts);
            nextComments=page.Continuation==nextComments?"":page.Continuation;more.Visible=nextComments.Length>0;
            if(page.Count.Length>0)commentCount=page.Count;
            commentNote.Text=shownComments==0?L.T("There are no comments yet."):commentCount.Length>0?commentCount:nextComments.Length>0?"":L.T("All comments are shown.");
        }
    }
    public sealed partial class MainForm {
        VideoInfoForm videoInfoWindow;
        static bool HasVideoPage(Video video){return video!=null && video.Kind!="playlist" && ResumeRules.Key(video.Url).Length>0;}
        void OpenVideoInfo(Video video){
            if(!HasVideoPage(video) || closing)return;
            if(videoInfoWindow==null){
                var f=videoInfoWindow=new VideoInfoForm(Font);
                f.LoadDetails=(v,ct)=>{var config=settings;return Task.Run(()=>new Backend(config).VideoDetails(v.Url,ct),ct);};
                f.LoadComments=(id,continuation,ct)=>{var config=settings;return Task.Run(()=>new Backend(config).VideoComments(id,continuation,ct),ct);};
                f.PlayRequested+=async v=>{try{await Play(false,v);}catch(Exception e){Error(e);}};
                f.TimeRequested+=async (v,seconds)=>{try{await PlayAt(v,seconds);}catch(Exception e){Error(e);}};
                f.SimilarRequested+=async v=>{try{await OpenSimilar(v);}catch(Exception e){Error(e);}};
                f.ChannelRequested+=async v=>{try{if(LeaveVideoInfo())await OpenChannel(v);}catch(Exception e){Error(e);}};
                f.LinkRequested+=async (v,link)=>{try{await FollowLink(link);}catch(Exception e){Error(e);}};
                f.FormClosed+=delegate{videoInfoWindow=null;};
                f.Show(this);
            }else videoInfoWindow.Activate();
            videoInfoWindow.Open(video);
        }
        // The list opens in the main window, which the information window would cover.
        bool LeaveVideoInfo(){
            if(operation!=null || initializing || closePending){Notify(L.T("Wait for the current operation to finish, then try again."));return false;}
            if(videoInfoWindow!=null)videoInfoWindow.Close();return true;
        }
        void ShowAllKinds(){changingFilters=true;contentType.SelectedIndex=0;changingFilters=false;}
        async Task OpenSimilar(Video video){
            string id=video==null?"":ResumeRules.Key(video.Url);if(id.Length==0 || !LeaveVideoInfo())return;
            ShowAllKinds();await Browse(VideoPageJson.RelatedPrefix+id,String.IsNullOrWhiteSpace(video.Title)?L.T("Similar videos"):L.T("Similar videos: {0}",video.Title),false,0);
        }
        // The playing video only moves to the time; another one is opened there.
        async Task PlayAt(Video video,double seconds){
            if(player.Running && !playbackStarting && !recovering && !mediaLive && player.Session==resumeSession && ResumeRules.Key(mediaUrl)==ResumeRules.Key(video.Url))await Control("seek",seconds,"absolute");
            else await PlayFrom(false,video,false,1,seconds);
        }
        async Task FollowLink(TextLink link){
            string key=ResumeRules.Key(link.Url),playlist=key.Length>0?"":QueueRules.PlaylistUrl(link.Url),channel=InnerTubeJson.NormalizeChannelUrl(link.Url),hashtag=VideoPageJson.Hashtag(link.Url);
            if(key.Length>0){
                var video=new Video{Id=key,Url="https://www.youtube.com/watch?v="+key};
                if(link.Seconds>0)await PlayAt(video,link.Seconds);else await Play(false,video);
            }
            else if(playlist.Length>0){if(LeaveVideoInfo()){ShowAllKinds();await Browse(playlist,L.T("Playlist"),false,0);}}
            else if(channel.Length>0){if(LeaveVideoInfo())await OpenChannel(new Video{ChannelUrl=channel});}
            else if(hashtag.Length>0){if(LeaveVideoInfo()){ShowAllKinds();search.Text=hashtag;await Search();}}
            else if(VideoPageJson.Address(link.Url).Length>0)Process.Start(new ProcessStartInfo(link.Url){UseShellExecute=true});
        }
    }
}
