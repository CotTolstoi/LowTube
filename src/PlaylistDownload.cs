using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace LowTube {
    // Which videos of a playlist to save, and how. The list appears while its pages are still being loaded.
    internal sealed class PlaylistDownloadForm : Form {
        public const int Limit=1000; // of the downloads list
        static readonly int[] heights={360,480,720,1080,1440,2160};
        readonly Settings settings;
        readonly Func<int,CancellationToken,Task<PlaylistBatch>> load;
        readonly Func<string,HashSet<string>> saved;
        HashSet<string> present=new HashSet<string>();
        readonly CheckedListBox list;
        readonly ComboBox kind,height;
        readonly CheckBox fps,h264,embed,folder;
        readonly Label status;
        readonly Button download,retry;
        readonly CancellationTokenSource closing=new CancellationTokenSource();
        readonly HashSet<string> seen=new HashSet<string>(StringComparer.Ordinal);
        readonly HashSet<Row> touched=new HashSet<Row>(); // the user decided about these
        int page;bool updating;
        internal Task Loading=Task.FromResult(0);
        public List<Video> Chosen=new List<Video>();
        public DownloadSelection Selection;
        public bool OwnFolder {get{return folder.Checked;}}
        sealed class Row {
            public Video Video;public int Number;public bool Saved;
            public override string ToString(){
                return Number+". "+Video.Title+(Video.Duration.Length>0 && Video.Duration!="—"?"  ·  "+Video.Duration:"")+(Video.IsKnownLive?"  ·  "+L.T("LIVE"):"")+(Saved?"  ·  "+L.T("already downloaded"):"");
            }
        }
        // saved: the IDs of the videos that already are in the downloads list in this format.
        public PlaylistDownloadForm(Settings s,string title,Font font,Func<int,CancellationToken,Task<PlaylistBatch>> load,Func<string,HashSet<string>> saved){
            settings=s;this.load=load;this.saved=saved;
            SuspendLayout();
            Text=L.T("Download playlist");Font=font;ClientSize=new Size(720,600);MinimumSize=new Size(560,440);StartPosition=FormStartPosition.CenterParent;MinimizeBox=false;ShowInTaskbar=false;
            var layout=new TableLayoutPanel{Dock=DockStyle.Fill,ColumnCount=1,RowCount=6,Padding=new Padding(14,12,14,10)};
            layout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent,100));
            for(int i=0;i<6;i++)layout.RowStyles.Add(i==2?new RowStyle(SizeType.Percent,100):new RowStyle(SizeType.AutoSize));
            layout.Controls.Add(new Label{Text=title,Tag="data",UseMnemonic=false,AutoSize=true,Anchor=AnchorStyles.Left|AnchorStyles.Right,Font=new Font(font,FontStyle.Bold),Margin=new Padding(0,0,0,6)},0,0);
            var top=Panel();
            top.Controls.Add(Ui.Button("Select all",delegate{CheckAll(true);}));top.Controls.Add(Ui.Button("Select none",delegate{CheckAll(false);}));
            retry=Ui.Button("Try again",delegate{BeginLoad();});retry.Visible=false;top.Controls.Add(retry);
            status=new Label{AutoSize=true,UseMnemonic=false,Tag="data",Margin=new Padding(4,10,0,0)};top.Controls.Add(status);layout.Controls.Add(top,0,1);
            list=new CheckedListBox{Dock=DockStyle.Fill,CheckOnClick=true,IntegralHeight=false,HorizontalScrollbar=true,FormattingEnabled=false,AccessibleName=L.T("Video")};layout.Controls.Add(list,0,2);
            var format=Panel();
            kind=Ui.Combo(new[]{"MP4","MKV","WebM","M4A","MP3","Opus"},Rules.KindCode(s.DownloadFormat),90);format.Controls.Add(kind);
            height=Ui.Combo(heights.Select(x=>L.T("Up to {0}p",x)).ToArray(),L.T("Up to {0}p",heights.LastOrDefault(x=>x<=Math.Max(360,s.DownloadHeight))),150);height.Tag="data";format.Controls.Add(height);
            fps=Check("Up to 30 FPS",s.DownloadFps30);h264=Check("H.264 only",s.DownloadH264);format.Controls.Add(fps);format.Controls.Add(h264);layout.Controls.Add(format,0,3);
            var extra=Panel();embed=Check("Save title, chapters and cover in the file",s.DownloadEmbed);folder=Check("Separate folder for this playlist",true);extra.Controls.Add(embed);extra.Controls.Add(folder);layout.Controls.Add(extra,0,4);
            var bottom=Panel();download=Ui.Button("Download",Confirm);bottom.Controls.Add(download);var cancel=Ui.Button("Cancel",delegate{DialogResult=DialogResult.Cancel;Close();});bottom.Controls.Add(cancel);layout.Controls.Add(bottom,0,5);
            Controls.Add(layout);CancelButton=cancel;
            list.ItemCheck+=delegate(object sender,ItemCheckEventArgs e){
                if(!updating)touched.Add((Row)list.Items[e.Index]);
                if(!updating && IsHandleCreated)BeginInvoke(new Action(Count)); // the count changes after this event
            };
            kind.SelectedIndexChanged+=delegate{ChangeKind();};
            Shown+=delegate{BeginLoad();};FormClosed+=delegate{closing.Cancel();};
            Ui.Attach(this);AutoScaleDimensions=new SizeF(96F,96F);AutoScaleMode=AutoScaleMode.Dpi;ResumeLayout(false);PerformLayout();ChangeKind();
        }
        static FlowLayoutPanel Panel(){return new FlowLayoutPanel{Dock=DockStyle.Fill,AutoSize=true,AutoSizeMode=AutoSizeMode.GrowAndShrink,Margin=new Padding(0,2,0,2)};}
        static CheckBox Check(string caption,bool on){return new CheckBox{Text=L.T(caption),Checked=on,AutoSize=true,Margin=new Padding(0,7,16,4)};}
        string Kind {get{return (string)kind.SelectedItem;}}
        void ChangeKind(){
            bool audio=new DownloadSelection{Kind=Kind}.AudioOnly;height.Enabled=fps.Enabled=!audio;h264.Enabled=Kind=="MKV";
            embed.Text=L.T(DownloadFiles.CanHoldCover(Kind)?"Save title, chapters and cover in the file":"Save title and chapters in the file");
            present=saved(Kind);updating=true;list.BeginUpdate();
            try{for(int i=0;i<list.Items.Count;i++){
                var row=(Row)list.Items[i];bool before=row.Saved;row.Saved=present.Contains(ResumeRules.Key(row.Video.Url));if(before==row.Saved)continue;
                bool on=touched.Contains(row)?list.GetItemChecked(i):Wanted(row);
                list.Items[i]=row;list.SetItemChecked(i,on); // the text is read again
            }}finally{list.EndUpdate();updating=false;}
            Count();
        }
        static bool Wanted(Row row){return !row.Saved && !row.Video.IsKnownLive;}
        void CheckAll(bool on){
            updating=true;list.BeginUpdate();
            try{for(int i=0;i<list.Items.Count;i++){var row=(Row)list.Items[i];list.SetItemChecked(i,on && !row.Video.IsKnownLive);touched.Add(row);}}
            finally{list.EndUpdate();updating=false;}
            Count();
        }
        void Count(){int n=list.CheckedItems.Count;download.Enabled=n>0;download.Text=n>0?L.T("Download")+" ("+n+")":L.T("Download");}
        void BeginLoad(){if(Loading.IsCompleted)Loading=ReadPages();}
        async Task ReadPages(){
            retry.Visible=false;
            try{
                while(true){
                    status.Text=L.T("Loading… {0}",list.Items.Count);
                    var batch=await load(page,closing.Token);if(IsDisposed || closing.IsCancellationRequested)return;
                    page++;Add(batch.Items);
                    if(!batch.HasMore || list.Items.Count>=Limit)break;
                }
                status.Text=list.Items.Count==0?L.T("Playlist page has no playable videos."):list.Items.Count>=Limit?L.T("Only the first {0} videos are shown.",Limit):L.T("Videos: {0}",list.Items.Count);
            }catch(OperationCanceledException){if(!closing.IsCancellationRequested){status.Text=L.T("Cancelled");retry.Visible=true;}}
            catch(Exception e){if(!IsDisposed && !closing.IsCancellationRequested){status.Text=e.Message;retry.Visible=true;}}
        }
        void Add(IEnumerable<Video> videos){
            updating=true;list.BeginUpdate();
            try{foreach(var v in videos){
                string id=v==null?"":ResumeRules.Key(v.Url);
                if(list.Items.Count>=Limit || id.Length==0 || !seen.Add(id))continue; // the same file twice
                var row=new Row{Video=v,Number=list.Items.Count+1};row.Saved=present.Contains(id);list.Items.Add(row,Wanted(row));
            }}finally{list.EndUpdate();updating=false;}
            Count();
        }
        void Confirm(){
            Chosen=list.CheckedItems.Cast<Row>().Select(x=>x.Video).ToList();if(Chosen.Count==0)return;
            Selection=new DownloadSelection{Kind=Kind,Best=true,Height=heights[Math.Max(0,height.SelectedIndex)],Fps30=fps.Checked,H264=h264.Checked,Embed=embed.Checked,
                Bitrate=new[]{96,128,192,256,320}.Contains(settings.AudioBitrate)?settings.AudioBitrate:192};
            DialogResult=DialogResult.OK;Close();
        }
        // The name of a playlist as a folder name that Windows accepts.
        internal static string FolderName(string title){
            string name=Regex.Replace(title??"","[\\x00-\\x1F<>:\"/\\\\|?*]+"," ");name=Regex.Replace(name,@"\s+"," ").Trim(' ','.');
            if(name.Length>80){name=name.Substring(0,Char.IsHighSurrogate(name[79])?79:80).TrimEnd(' ','.');}
            if(Regex.IsMatch(name,@"^(?:con|prn|aux|nul|com[0-9]|lpt[0-9])(?:\..*)?$",RegexOptions.IgnoreCase))name="_"+name;
            return name.Length==0?"Playlist":name;
        }
        protected override void Dispose(bool disposing){if(disposing)closing.Cancel();base.Dispose(disposing);}
    }
    public sealed partial class MainForm {
        internal Func<PlaylistDownloadForm,bool> PlaylistDialogOverride;
        void DownloadPlaylist(Video playlist,bool account){
            string url=playlist.Url;var config=settings;
            DownloadPlaylist(String.IsNullOrWhiteSpace(playlist.Title)?L.T("Playlist"):playlist.Title,(page,ct)=>Task.Run(()=>new Backend(config).PlaylistPage(url,page,100,account,ct,null),ct));
        }
        void DownloadPlaylist(LocalPlaylist playlist){
            var items=playlist.Items.ToList();DownloadPlaylist(playlist.Name,(page,ct)=>Task.FromResult(new PlaylistBatch{Items=items}));
        }
        void DownloadPlaylist(string title,Func<int,CancellationToken,Task<PlaylistBatch>> load){
            using(var dialog=new PlaylistDownloadForm(settings,title,Font,load,downloads.Present)){
                if(!(PlaylistDialogOverride!=null?PlaylistDialogOverride(dialog):dialog.ShowDialog(this)==DialogResult.OK))return;
                string folder=dialog.OwnFolder?Path.Combine(settings.DownloadFolder,PlaylistDownloadForm.FolderName(title)):settings.DownloadFolder;
                var s=dialog.Selection;settings.DownloadEmbed=s.Embed;
                if(s.AudioOnly)settings.AudioDownloadFormat=s.Kind;else{settings.DownloadFormat=s.Kind;settings.DownloadHeight=s.Height;settings.DownloadFps30=s.Fps30;if(s.Kind=="MKV")settings.DownloadH264=s.H264;}
                SaveSettings();
                int added=downloads.AddAll(dialog.Chosen,folder,s);
                Notify(added<dialog.Chosen.Count?L.T("The downloads list is full. Added {0} of {1}.",added,dialog.Chosen.Count):L.T("Added to downloads: {0}",added));OpenDownloads();
            }
        }
        // Called once, when the start of the program is complete.
        void OfferInterruptedDownloads(){
            var waiting=downloads.Jobs.Where(x=>x.State=="Interrupted").ToList();if(waiting.Count==0)return;
            if(settings.ResumeDownloads){downloads.RetryAll("Interrupted");Append(L.T("Interrupted downloads continue: {0}",waiting.Count));}
            else Append(L.T("Interrupted downloads: {0}. Open Downloads to continue them.",waiting.Count));
        }
    }
}
