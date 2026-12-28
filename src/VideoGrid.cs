using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Linq;
using System.Net;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
namespace LowTube {
    public sealed class ChannelAvatarCache : IDisposable {
        sealed class Entry {
            public string Key;
            public Bitmap Bitmap;
        }
        static readonly Color[] Palette = {
            Color.FromArgb(198, 40, 40),
            Color.FromArgb(173, 20, 87),
            Color.FromArgb(106, 27, 154),
            Color.FromArgb(69, 39, 160),
            Color.FromArgb(40, 53, 147),
            Color.FromArgb(21, 101, 192),
            Color.FromArgb(0, 105, 92),
            Color.FromArgb(46, 125, 50),
            Color.FromArgb(191, 54, 12),
            Color.FromArgb(78, 52, 46)
        };
        readonly int capacity;
        readonly Dictionary<string, LinkedListNode<Entry>> map = new Dictionary<string, LinkedListNode<Entry>>(StringComparer.Ordinal);
        readonly LinkedList<Entry> order = new LinkedList<Entry>();
        bool disposed;

        public ChannelAvatarCache(int capacity = 128) {
            this.capacity = Math.Max(1, capacity);
        }

        public int Count { get { return map.Count; } }

        public Bitmap Get(string key) {
            if (disposed || String.IsNullOrEmpty(key)) return null;
            LinkedListNode<Entry> node;
            if (!map.TryGetValue(key, out node)) return null;
            order.Remove(node);
            order.AddLast(node);
            return node.Value.Bitmap;
        }

        public void Put(string key, Bitmap bitmap) {
            if (disposed) {
                if (bitmap != null) bitmap.Dispose();
                return;
            }
            if (String.IsNullOrEmpty(key) || bitmap == null) {
                if (bitmap != null) bitmap.Dispose();
                return;
            }
            LinkedListNode<Entry> existing;
            if (map.TryGetValue(key, out existing)) {
                order.Remove(existing);
                if (!Object.ReferenceEquals(existing.Value.Bitmap, bitmap) && existing.Value.Bitmap != null)
                    existing.Value.Bitmap.Dispose();
                existing.Value.Bitmap = bitmap;
                order.AddLast(existing);
                return;
            }
            while (map.Count >= capacity && order.First != null) {
                var oldest = order.First;
                order.RemoveFirst();
                map.Remove(oldest.Value.Key);
                if (oldest.Value.Bitmap != null) oldest.Value.Bitmap.Dispose();
            }
            var node = new LinkedListNode<Entry>(new Entry { Key = key, Bitmap = bitmap });
            map.Add(key, node);
            order.AddLast(node);
        }

        public void Clear() {
            foreach (var entry in order) {
                if (entry.Bitmap != null) entry.Bitmap.Dispose();
            }
            order.Clear();
            map.Clear();
        }

        public void Dispose() {
            if (disposed) return;
            disposed = true;
            Clear();
        }

        public static Color MonogramColor(string channelName) {
            string name = (channelName ?? "").Trim();
            uint hash = 2166136261u;
            for (int i = 0; i < name.Length; i++) {
                hash ^= Char.ToUpperInvariant(name[i]);
                hash *= 16777619u;
            }
            return Palette[(int)(hash % (uint)Palette.Length)];
        }

        public static string MonogramInitial(string channelName) {
            string name = (channelName ?? "").Trim();
            for (int i = 0; i < name.Length; i++) {
                char c = name[i];
                if (Char.IsLetterOrDigit(c)) return Char.ToUpperInvariant(c).ToString();
            }
            return "?";
        }

        public static Bitmap CreateCircularBitmap(Image source, int size) {
            if (source == null || size <= 0) return null;
            var bmp = new Bitmap(size, size, PixelFormat.Format32bppArgb);
            try {
                using (var g = Graphics.FromImage(bmp)) {
                    g.Clear(Color.Transparent);
                    g.SmoothingMode = SmoothingMode.AntiAlias;
                    g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                    g.PixelOffsetMode = PixelOffsetMode.HighQuality;
                    int crop = Math.Max(1, Math.Min(source.Width, source.Height));
                    int sx = Math.Max(0, (source.Width - crop) / 2);
                    int sy = Math.Max(0, (source.Height - crop) / 2);
                    using (var path = new GraphicsPath()) {
                        path.AddEllipse(0f, 0f, size - 1f, size - 1f);
                        g.SetClip(path);
                        g.DrawImage(source, new Rectangle(0, 0, size, size), sx, sy, crop, crop, GraphicsUnit.Pixel);
                    }
                }
                return bmp;
            } catch {
                bmp.Dispose();
                throw;
            }
        }

        public static void DrawMonogram(Graphics g, Rectangle bounds, string channelName, Font baseFont) {
            if (g == null || bounds.Width <= 0 || bounds.Height <= 0) return;
            var prevMode = g.SmoothingMode;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            try {
                using (var brush = new SolidBrush(MonogramColor(channelName)))
                    g.FillEllipse(brush, bounds.X, bounds.Y, bounds.Width - 1, bounds.Height - 1);
                string initial = MonogramInitial(channelName);
                float px = Math.Max(9f, bounds.Height * 0.45f);
                FontFamily family = baseFont != null ? baseFont.FontFamily : SystemFonts.DefaultFont.FontFamily;
                using (var letterFont = new Font(family, px, FontStyle.Bold, GraphicsUnit.Pixel))
                    TextRenderer.DrawText(g, initial, letterFont, bounds, Color.White,
                        TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine | TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding);
            } finally {
                g.SmoothingMode = prevMode;
            }
        }

        public static Bitmap CreateMonogramBitmap(string channelName, int size) {
            if (size <= 0) return null;
            var bmp = new Bitmap(size, size, PixelFormat.Format32bppArgb);
            try {
                using (var g = Graphics.FromImage(bmp)) {
                    g.Clear(Color.Transparent);
                    DrawMonogram(g, new Rectangle(0, 0, size, size), channelName, null);
                }
                return bmp;
            } catch {
                bmp.Dispose();
                throw;
            }
        }
    }

    // One painted surface instead of hundreds of child controls. Only visible thumbnails load.
    public sealed class VideoGrid : ScrollableControl {
        List<Video> items=new List<Video>();
        readonly Dictionary<string,Image> images=new Dictionary<string,Image>();
        readonly LinkedList<string> order=new LinkedList<string>();
        HashSet<string> pending=new HashSet<string>();
        // When a failed request may be repeated: MaxValue for a definitive answer, soon for a network error.
        readonly Dictionary<string,DateTime> failed=new Dictionary<string,DateTime>();
        readonly Dictionary<string,int> attempts=new Dictionary<string,int>();
        // One-shot: nothing else repaints a card whose image failed. Off while no visible card waits for a retry.
        readonly System.Windows.Forms.Timer retryTimer=new System.Windows.Forms.Timer();
        DateTime retryDue;
        readonly object thumbnailSlotGate=new object();
        readonly Queue<TaskCompletionSource<bool>> thumbnailWaiters=new Queue<TaskCompletionSource<bool>>();
        int maxThumbnailSlots=4, activeThumbnailSlots;
        readonly ChannelAvatarCache avatarCache=new ChannelAvatarCache(128);
        HashSet<string> avatarPending=new HashSet<string>();
        readonly Dictionary<string,DateTime> avatarFailed=new Dictionary<string,DateTime>();
        readonly SemaphoreSlim avatarSlots=new SemaphoreSlim(4);
        CancellationTokenSource pageRequests=new CancellationTokenSource();
        int selected=-1, columns=1, cellWidth=280, cellHeight=235, cachedAvatarSize;
        int hoverCard=-1, hoverAction=-1;
        bool hoverChannel, suppressDoubleClick, disposed;
        readonly ToolTip actionTip=new ToolTip{InitialDelay=250,ReshowDelay=120,ShowAlways=false};
        public enum QuickAction { Audio=0, Queue=1, Download=2 }
        public event Action Activated;
        public event Action SelectionChanged;
        public event Action<Video,Point> ContextRequested;
        public event Action<Video,QuickAction> QuickActionRequested;
        public event Action<Video> ChannelRequested;
        public Func<Video,double> WatchProgress;
        public static int ThumbnailConcurrencyFor(Settings s){
            if(s==null)return 4;
            string profile=(s.ResourceProfile??"").Trim().ToLowerInvariant();
            if(profile==ResourceProfiles.Eco)return 2;
            if(profile==ResourceProfiles.Balanced || profile==ResourceProfiles.Performance)return 4;
            return s.FeedPreset<=0?2:4;
        }
        public int ThumbnailConcurrency {
            get{lock(thumbnailSlotGate)return maxThumbnailSlots;}
            set{
                int clamped=Math.Max(1,Math.Min(8,value));
                if(clamped>2)InnerTubeClient.ConfigureHttpDefaults();
                lock(thumbnailSlotGate)maxThumbnailSlots=clamped;
                PumpThumbnailWaiters();
            }
        }
        Task AcquireThumbnailSlot(CancellationToken ct){
            if(ct.IsCancellationRequested){
                var cancelled=new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
                cancelled.TrySetCanceled();
                return cancelled.Task;
            }
            TaskCompletionSource<bool> waiter=null;
            bool isDisposed=false;
            lock(thumbnailSlotGate){
                if(disposed)isDisposed=true;
                else if(activeThumbnailSlots<maxThumbnailSlots){activeThumbnailSlots++;return Task.FromResult(true);}
                else{waiter=new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);thumbnailWaiters.Enqueue(waiter);}
            }
            if(isDisposed){
                var cancelled=new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
                cancelled.TrySetCanceled();
                return cancelled.Task;
            }
            var registration=ct.Register(delegate{waiter.TrySetCanceled();});
            return AwaitThumbnailWaiter(waiter,registration);
        }
        static async Task AwaitThumbnailWaiter(TaskCompletionSource<bool> waiter,CancellationTokenRegistration registration){
            using(registration)await waiter.Task.ConfigureAwait(false);
        }
        void ReleaseThumbnailSlot(){
            lock(thumbnailSlotGate){if(activeThumbnailSlots>0)activeThumbnailSlots--;}
            PumpThumbnailWaiters();
        }
        void PumpThumbnailWaiters(){
            while(true){
                TaskCompletionSource<bool> next;
                lock(thumbnailSlotGate){
                    if(disposed || activeThumbnailSlots>=maxThumbnailSlots || thumbnailWaiters.Count==0)return;
                    next=thumbnailWaiters.Dequeue();
                    activeThumbnailSlots++;
                }
                if(!next.TrySetResult(true)){
                    lock(thumbnailSlotGate){if(activeThumbnailSlots>0)activeThumbnailSlots--;}
                }
            }
        }
        public Video Selected {get{return selected>=0 && selected<items.Count?items[selected]:null;}}
        public Bitmap TryCloneThumbnail(string id,Size size){
            if(disposed || String.IsNullOrEmpty(id) || size.Width<=0 || size.Height<=0)return null;
            Image source;
            if(!images.TryGetValue(id,out source) || source==null)return null;
            var copy=new Bitmap(size.Width,size.Height);
            try{
                using(var g=Graphics.FromImage(copy)){
                    g.InterpolationMode=InterpolationMode.HighQualityBicubic;
                    g.PixelOffsetMode=PixelOffsetMode.HighQuality;
                    g.DrawImage(source,new Rectangle(0,0,size.Width,size.Height));
                }
                return copy;
            }catch{
                copy.Dispose();
                throw;
            }
        }
        public VideoGrid(){DoubleBuffered=true;AutoScroll=true;TabStop=true;SetStyle(ControlStyles.Selectable,true);retryTimer.Tick+=delegate{RetryVisible();};}
        public void SetVideos(IEnumerable<Video> source){
            CancelPageRequests();
            ClearHoverState(false);
            items=source.Where(v=>v!=null).ToList();selected=-1;failed.Clear();avatarFailed.Clear();attempts.Clear();
            AutoScrollPosition=Point.Empty;Arrange();
        }
        void CancelPageRequests(){
            retryTimer.Stop();
            pageRequests.Cancel();pageRequests.Dispose();
            pageRequests=new CancellationTokenSource();
            pending=new HashSet<string>();
            avatarPending=new HashSet<string>();
        }
        protected override void OnVisibleChanged(EventArgs e){
            base.OnVisibleChanged(e);
            if(!Visible && !disposed)CancelPageRequests();
        }
        // The first visible card and the pixels above it, so that the place is found again with another column count.
        internal void GetScroll(out int index,out int offset){int y=-AutoScrollPosition.Y;index=y/cellHeight*columns;offset=y%cellHeight;}
        internal void SetScroll(int index,int offset){AutoScrollPosition=new Point(0,index/columns*cellHeight+offset);Invalidate();}
        public void SelectVideo(Video video){ChangeSelection(items.IndexOf(video));Invalidate();}
        void ChangeSelection(int index){
            if(selected==index)return;
            selected=index;
            if(SelectionChanged!=null)SelectionChanged();
        }
        int AvatarSize(){return Math.Max(28,Math.Min(42,Font.Height*2));}
        static bool HasChannelVisual(Video video){return video!=null && (!String.IsNullOrWhiteSpace(video.Channel) || !String.IsNullOrWhiteSpace(video.ChannelAvatarUrl));}
        void CardFooterMetrics(out int avatarSize,out int titleH,out int chH,out int dateH){
            int lineH=Math.Max(13,Font.Height);
            avatarSize=AvatarSize();
            titleH=lineH*2+2;
            chH=Math.Max(15,lineH+2);
            dateH=Math.Max(14,lineH+2);
        }
        void Arrange(){
            int avatarSize,titleH,chH,dateH;
            CardFooterMetrics(out avatarSize,out titleH,out chH,out dateH);
            int width=Math.Max(230,ClientSize.Width-SystemInformation.VerticalScrollBarWidth-12);
            // Pixels are physical: scale the 260 px column with the font (15.96 px line at 9 pt, 96 DPI).
            // A narrow scaled window still keeps two columns while each has 260 px.
            int target=Math.Max(260,(int)(260*Font.GetHeight()/15.96f));
            columns=Math.Max(1,Math.Max(Math.Min(2,width/260),width/target));cellWidth=width/columns;
            int footerH=Math.Max(92,6+titleH+2+chH+dateH+18);
            cellHeight=(cellWidth-20)*9/16+footerH;
            AutoScrollMinSize=new Size(0,((items.Count+columns-1)/columns)*cellHeight+12);Invalidate();
        }
        protected override void OnFontChanged(EventArgs e){
            base.OnFontChanged(e);
            int nextSize=AvatarSize();
            if(nextSize!=cachedAvatarSize){cachedAvatarSize=nextSize;avatarCache.Clear();}
            Arrange();
        }
        protected override void OnResize(EventArgs e){base.OnResize(e);Arrange();}
        protected override void OnScroll(ScrollEventArgs e){base.OnScroll(e);ClearHoverState(false);Invalidate();}
        Rectangle Card(int i){return new Rectangle(8+(i%columns)*cellWidth,8+(i/columns)*cellHeight+AutoScrollPosition.Y,cellWidth-16,cellHeight-12);}
        static bool IsPlaylist(Video video){return video!=null && (video.Kind=="playlist" || ContentFeeds.IsPlaylist(video.Url));}
        public Rectangle AvatarBounds(int i){
            if(i<0 || i>=items.Count || !HasChannelVisual(items[i]))return Rectangle.Empty;
            Rectangle card=Card(i);var picture=new Rectangle(card.X,card.Y,card.Width,card.Width*9/16);
            int avatarSize=AvatarSize();
            return new Rectangle(card.X,picture.Bottom+8,avatarSize,avatarSize);
        }
        public Rectangle TitleBounds(int i){
            if(i<0 || i>=items.Count)return Rectangle.Empty;
            Rectangle card=Card(i);var picture=new Rectangle(card.X,card.Y,card.Width,card.Width*9/16);
            int avatarSize,titleH,chH,dateH;
            CardFooterMetrics(out avatarSize,out titleH,out chH,out dateH);
            bool showChannel=HasChannelVisual(items[i]);
            int textX=showChannel?card.X+avatarSize+8:card.X;
            int textW=showChannel?Math.Max(20,card.Width-avatarSize-8):Math.Max(20,card.Width);
            return new Rectangle(textX,picture.Bottom+6,textW,titleH);
        }
        public Rectangle ChannelNameBounds(int i){
            if(i<0 || i>=items.Count)return Rectangle.Empty;
            var video=items[i];
            string chText=video==null?"":(video.Channel??"").Trim();
            if(chText.Length==0)return Rectangle.Empty;
            Rectangle title=TitleBounds(i);
            int avatarSize,titleH,chH,dateH;
            CardFooterMetrics(out avatarSize,out titleH,out chH,out dateH);
            int channelY=title.Bottom+2;
            var sz=TextRenderer.MeasureText(chText,Font,new Size(title.Width,chH),TextFormatFlags.SingleLine|TextFormatFlags.NoPrefix|TextFormatFlags.EndEllipsis|TextFormatFlags.NoPadding);
            int w=Math.Max(8,Math.Min(title.Width,sz.Width+2));
            return new Rectangle(title.X,channelY,w,chH);
        }
        public bool HitTestChannel(Point location,out int cardIndex){
            cardIndex=-1;
            for(int i=0;i<items.Count;i++){
                if(!Card(i).Contains(location))continue;
                if(MainForm.ChannelTargetFor(items[i]).Length==0)return false;
                var avRect=AvatarBounds(i);
                if(!avRect.IsEmpty && avRect.Contains(location)){cardIndex=i;return true;}
                var chRect=ChannelNameBounds(i);
                if(!chRect.IsEmpty && chRect.Contains(location)){cardIndex=i;return true;}
                return false;
            }
            return false;
        }
        public Rectangle DurationBadgeBounds(int i){
            if(i<0 || i>=items.Count)return Rectangle.Empty;
            Rectangle card=Card(i);var picture=new Rectangle(card.X,card.Y,card.Width,card.Width*9/16);
            var video=items[i];
            string badgeText=video.Kind=="playlist"?L.T("Playlist"):video.LiveStatus=="is_live"?L.T("LIVE"):video.Kind=="shorts"?L.T("Shorts"):video.Duration;
            if(String.IsNullOrWhiteSpace(badgeText) || badgeText=="—")return Rectangle.Empty;
            var size=TextRenderer.MeasureText(badgeText,Font);
            return new Rectangle(picture.Right-size.Width-9,picture.Bottom-size.Height-7,size.Width+4,size.Height+2);
        }
        public Rectangle[] QuickActionBounds(int i){
            var result=new[]{Rectangle.Empty,Rectangle.Empty,Rectangle.Empty};
            if(i<0 || i>=items.Count)return result;
            Rectangle card=Card(i);var picture=new Rectangle(card.X,card.Y,card.Width,card.Width*9/16);
            int btnH=Math.Max(22,Font.Height+7),btnW=Math.Max(24,btnH+2),gap=4,margin=6;
            bool allowDownload=!IsPlaylist(items[i]);
            int count=allowDownload?3:2;
            if(picture.Width<count*(btnW+gap)+margin || picture.Height<btnH+margin*2)return result;
            int right=picture.Right-margin,y=picture.Top+margin;
            if(allowDownload){
                result[(int)QuickAction.Download]=new Rectangle(right-btnW,y,btnW,btnH);
                right-=btnW+gap;
            }
            result[(int)QuickAction.Queue]=new Rectangle(right-btnW,y,btnW,btnH);
            right-=btnW+gap;
            result[(int)QuickAction.Audio]=new Rectangle(right-btnW,y,btnW,btnH);
            return result;
        }
        public int HitTestQuickAction(Point location,out int cardIndex){
            cardIndex=-1;
            for(int i=0;i<items.Count;i++){
                if(!Card(i).Contains(location))continue;
                cardIndex=i;
                var rects=QuickActionBounds(i);
                for(int a=0;a<rects.Length;a++)if(!rects[a].IsEmpty && rects[a].Contains(location))return a;
                return -1;
            }
            return -1;
        }
        static string QuickActionTip(QuickAction action){
            if(action==QuickAction.Audio)return L.T("Audio only");
            if(action==QuickAction.Queue)return L.T("Add to queue");
            return L.T("Download");
        }
        void ClearHoverState(bool invalidatePrevious){
            int oldCard=hoverCard;
            hoverCard=-1;hoverAction=-1;hoverChannel=false;
            Cursor=Cursors.Default;
            if(!disposed)actionTip.SetToolTip(this,"");
            if(invalidatePrevious && oldCard>=0 && oldCard<items.Count)Invalidate(Card(oldCard));
        }
        static void DrawQuickActionIcon(Graphics g,Rectangle rect,QuickAction action,Pen pen,Brush brush){
            float s=Math.Min(rect.Width,rect.Height)*0.56f;
            float x=rect.X+(rect.Width-s)/2f,y=rect.Y+(rect.Height-s)/2f;
            float cx=rect.X+rect.Width/2f,cy=rect.Y+rect.Height/2f;
            if(action==QuickAction.Audio){
                g.DrawArc(pen,x+s*0.1f,y+s*0.1f,s*0.8f,s*0.8f,180f,180f);
                float cupW=Math.Max(2.2f,s*0.22f),cupH=s*0.42f;
                g.FillRectangle(brush,x+s*0.04f,cy-s*0.02f,cupW,cupH);
                g.FillRectangle(brush,x+s*0.96f-cupW,cy-s*0.02f,cupW,cupH);
            }else if(action==QuickAction.Queue){
                g.DrawLine(pen,x+s*0.14f,cy,x+s*0.86f,cy);
                g.DrawLine(pen,cx,y+s*0.14f,cx,y+s*0.86f);
            }else{
                g.DrawLine(pen,cx,y+s*0.08f,cx,y+s*0.68f);
                g.DrawLine(pen,cx-s*0.24f,y+s*0.44f,cx,y+s*0.68f);
                g.DrawLine(pen,cx+s*0.24f,y+s*0.44f,cx,y+s*0.68f);
                g.DrawLine(pen,x+s*0.14f,y+s*0.88f,x+s*0.86f,y+s*0.88f);
            }
        }
        void PaintQuickActions(Graphics g,int cardIndex){
            var rects=QuickActionBounds(cardIndex);
            var previous=g.SmoothingMode;
            g.SmoothingMode=SmoothingMode.AntiAlias;
            try{
                float stroke=Math.Max(1.6f,Math.Min(2.4f,Font.Height/9f));
                using(var pillFill=new SolidBrush(Color.FromArgb(196,18,18,18)))
                using(var pillHover=new SolidBrush(Color.FromArgb(236,52,52,52)))
                using(var pillBorder=new Pen(Color.FromArgb(110,255,255,255),1f))
                using(var hoverBorder=new Pen(Color.FromArgb(215,255,255,255),1f))
                using(var iconPen=new Pen(Color.White,stroke){StartCap=LineCap.Round,EndCap=LineCap.Round})
                for(int a=0;a<rects.Length;a++){
                    Rectangle r=rects[a];if(r.IsEmpty)continue;
                    bool hot=a==hoverAction;
                    g.FillRectangle(hot?pillHover:pillFill,r);
                    g.DrawRectangle(hot?hoverBorder:pillBorder,r.X,r.Y,r.Width-1,r.Height-1);
                    DrawQuickActionIcon(g,r,(QuickAction)a,iconPen,Brushes.White);
                }
            }finally{g.SmoothingMode=previous;}
        }
        protected override void OnPaint(PaintEventArgs e){
            base.OnPaint(e);
            using(var background=new SolidBrush(Theme.Window))e.Graphics.FillRectangle(background,e.ClipRectangle);
            if(items.Count==0){TextRenderer.DrawText(e.Graphics,L.T("Search for videos or open Recommendations"),Font,ClientRectangle,Theme.Text,TextFormatFlags.HorizontalCenter|TextFormatFlags.VerticalCenter);return;}
            var clip=e.ClipRectangle;
            int first,end;
            CardRange(clip,out first,out end);
            using(var surface=new SolidBrush(Theme.Surface))
            using(var titleBrush=new SolidBrush(Theme.Text))
            using(var titleFormat=new StringFormat(StringFormatFlags.LineLimit){Trimming=StringTrimming.EllipsisWord,Alignment=StringAlignment.Near,LineAlignment=StringAlignment.Near,HotkeyPrefix=System.Drawing.Text.HotkeyPrefix.None})
            for(int i=first;i<end;i++){
                Rectangle card=Card(i);var outlineBounds=card;outlineBounds.Inflate(5,5);
                if(!outlineBounds.IntersectsWith(clip))continue;
                var video=items[i];var picture=new Rectangle(card.X,card.Y,card.Width,card.Width*9/16);
                e.Graphics.FillRectangle(surface,picture);
                Image img;
                if(images.TryGetValue(video.Id,out img)){
                    e.Graphics.DrawImage(img,picture);
                    order.Remove(video.Id);order.AddLast(video.Id);
                }
                else {TextRenderer.DrawText(e.Graphics,"▶",Font,picture,Theme.Text,TextFormatFlags.HorizontalCenter|TextFormatFlags.VerticalCenter);Queue(video.Id);}
                string badgeText=video.Kind=="playlist"?L.T("Playlist"):video.LiveStatus=="is_live"?L.T("LIVE"):video.Kind=="shorts"?L.T("Shorts"):video.Duration;
                if(!String.IsNullOrWhiteSpace(badgeText) && badgeText!="—"){
                    var size=TextRenderer.MeasureText(badgeText,Font);var badge=new Rectangle(picture.Right-size.Width-9,picture.Bottom-size.Height-7,size.Width+4,size.Height+2);
                    e.Graphics.FillRectangle(Brushes.Black,badge);TextRenderer.DrawText(e.Graphics,badgeText,Font,badge,Color.White,TextFormatFlags.HorizontalCenter|TextFormatFlags.VerticalCenter);
                }
                double progress=WatchProgress==null?0:WatchProgress(video);
                if(progress>0){var bar=new Rectangle(picture.X,picture.Bottom-4,picture.Width,4);e.Graphics.FillRectangle(Brushes.DimGray,bar);bar.Width=ProgressWidth(bar.Width,progress);e.Graphics.FillRectangle(Brushes.Red,bar);}
                int avatarSize,titleH,chH,dateH;
                CardFooterMetrics(out avatarSize,out titleH,out chH,out dateH);
                bool showChannel=HasChannelVisual(video);
                bool hasChannelTarget=MainForm.ChannelTargetFor(video).Length>0;
                bool hotChannel=i==hoverCard && hoverChannel && hasChannelTarget;
                if(showChannel){
                    var avatarRect=new Rectangle(card.X,picture.Bottom+8,avatarSize,avatarSize);
                    Bitmap avatar=String.IsNullOrEmpty(video.ChannelAvatarUrl)?null:avatarCache.Get(video.ChannelAvatarUrl);
                    if(avatar!=null)e.Graphics.DrawImage(avatar,avatarRect);
                    else{
                        ChannelAvatarCache.DrawMonogram(e.Graphics,avatarRect,video.Channel,Font);
                        if(!String.IsNullOrEmpty(video.ChannelAvatarUrl))QueueAvatar(video.ChannelAvatarUrl,avatarSize);
                    }
                    if(hotChannel){
                        var prevSmooth=e.Graphics.SmoothingMode;e.Graphics.SmoothingMode=SmoothingMode.AntiAlias;
                        try{using(var ring=new Pen(Theme.Text,1.5f))e.Graphics.DrawEllipse(ring,avatarRect.X,avatarRect.Y,avatarRect.Width-1,avatarRect.Height-1);}
                        finally{e.Graphics.SmoothingMode=prevSmooth;}
                    }
                }
                var title=TitleBounds(i);
                e.Graphics.DrawString(video.Title,Font,titleBrush,title,titleFormat);
                int metaY=title.Bottom+2;
                if(showChannel){
                    string chName=(video.Channel??"").Trim();
                    var chRect=new Rectangle(title.X,metaY,title.Width,chH);
                    if(chName.Length>0){
                        if(hotChannel){
                            using(var underFont=new Font(Font,FontStyle.Underline))
                                TextRenderer.DrawText(e.Graphics,chName,underFont,chRect,Theme.Text,TextFormatFlags.SingleLine|TextFormatFlags.EndEllipsis|TextFormatFlags.NoPrefix|TextFormatFlags.NoPadding);
                        }else{
                            TextRenderer.DrawText(e.Graphics,chName,Font,chRect,Theme.DisabledButtonText,TextFormatFlags.SingleLine|TextFormatFlags.EndEllipsis|TextFormatFlags.NoPrefix|TextFormatFlags.NoPadding);
                        }
                    }
                    metaY+=chH;
                }
                if(!String.IsNullOrEmpty(video.Date)){
                    var dateRect=new Rectangle(title.X,metaY,title.Width,dateH);
                    TextRenderer.DrawText(e.Graphics,video.Date,Font,dateRect,Theme.DisabledButtonText,TextFormatFlags.SingleLine|TextFormatFlags.EndEllipsis|TextFormatFlags.NoPrefix|TextFormatFlags.NoPadding);
                }
                if(i==hoverCard)PaintQuickActions(e.Graphics,i);
                if(i==selected)using(var pen=new Pen(Color.FromArgb(220,30,40),2)){var outline=card;outline.Inflate(3,3);e.Graphics.DrawRectangle(pen,outline);}
            }
        }
        static int ProgressWidth(int width,double progress){return (int)Math.Round(width*Math.Min(1,progress));}
        // Playback reports progress every second: repaint only a bar whose drawn pixels change.
        internal void ProgressChanged(string url,double before){
            string key=ResumeRules.Key(url);
            if(key.Length==0 || WatchProgress==null)return;
            int first,end;CardRange(ClientRectangle,out first,out end);
            for(int i=first;i<end;i++){
                if(ResumeRules.Key(items[i].Url)!=key)continue;
                double after=WatchProgress(items[i]);
                var card=Card(i);
                if(before>0==after>0 && ProgressWidth(card.Width,before)==ProgressWidth(card.Width,after))continue;
                Invalidate(new Rectangle(card.X,card.Y+card.Width*9/16-4,card.Width,4));
            }
        }
        void CardRange(Rectangle area,out int first,out int end){
            int offset=AutoScrollPosition.Y+8;
            first=Math.Min(items.Count,Math.Max(0,(area.Top-offset-5)/cellHeight)*columns);
            end=Math.Min(items.Count,(Math.Max(0,area.Bottom-offset+5)/cellHeight+1)*columns);
        }
        static bool Blocked(Dictionary<string,DateTime> failures,string key){
            DateTime until;return failures.TryGetValue(key,out until) && DateTime.UtcNow<until;
        }
        static DateTime RetryTime(Exception e){
            // Only a missing or undecodable image is final. Everything else may be the connection.
            bool final=e is ArgumentException;
            var web=e as WebException;
            if(web!=null && web.Response!=null)using(web.Response){
                var response=web.Response as HttpWebResponse;
                final=response!=null && (response.StatusCode==HttpStatusCode.NotFound || response.StatusCode==HttpStatusCode.Gone);
            }
            return final?DateTime.MaxValue:DateTime.UtcNow.AddSeconds(30);
        }
        void RecordFailure(Dictionary<string,DateTime> failures,string key,DateTime until){
            int count;attempts.TryGetValue(key,out count);
            attempts[key]=count+1;failures[key]=until;
            ScheduleRetry(RetryDue(failures,key));
        }
        // Any repaint may retry after 30 seconds. The automatic one waits up to 4 minutes when requests keep failing.
        DateTime RetryDue(Dictionary<string,DateTime> failures,string key){
            DateTime until;int count;
            if(String.IsNullOrEmpty(key) || !failures.TryGetValue(key,out until) || until==DateTime.MaxValue)return DateTime.MaxValue;
            attempts.TryGetValue(key,out count);
            return until.AddSeconds(30*((1<<Math.Max(0,Math.Min(3,count-1)))-1));
        }
        void ScheduleRetry(DateTime due){
            if(disposed || due==DateTime.MaxValue || (retryTimer.Enabled && retryDue<=due))return;
            retryTimer.Stop();retryDue=due;
            // The margin keeps a slightly early tick from repainting while the image is still blocked.
            retryTimer.Interval=(int)Math.Max(1,Math.Min(300000,(due-DateTime.UtcNow).TotalMilliseconds+500));
            retryTimer.Start();
        }
        void RetryVisible(){
            retryTimer.Stop();
            DateTime now=DateTime.UtcNow,next=DateTime.MaxValue;
            int first,end;CardRange(ClientRectangle,out first,out end);
            for(int i=first;i<end;i++){
                string id=items[i].Id,url=items[i].ChannelAvatarUrl;
                foreach(var due in new[]{images.ContainsKey(id)?DateTime.MaxValue:RetryDue(failed,id),
                    String.IsNullOrEmpty(url) || avatarCache.Get(url)!=null?DateTime.MaxValue:RetryDue(avatarFailed,url)}){
                    if(due<=now)Invalidate(Card(i));else if(due<next)next=due;
                }
            }
            ScheduleRetry(next);
        }
        async void Queue(string id){
            if(disposed || !Regex.IsMatch(id??"",@"^[A-Za-z0-9_-]{11}$"))return;
            if(Blocked(failed,id)){ScheduleRetry(RetryDue(failed,id));return;}
            if(!pending.Add(id))return;
            var requests=pending;var ct=pageRequests.Token;Image image=null;
            try{
                await AcquireThumbnailSlot(ct);
                try{
                    ct.ThrowIfCancellationRequested();
                    int first,end;CardRange(ClientRectangle,out first,out end);
                    if(!items.Skip(first).Take(end-first).Any(v=>v.Id==id))return;
                    image=await Task.Run(()=>Fetch(id,ct),ct);
                }finally{ReleaseThumbnailSlot();}
                if(disposed || ct.IsCancellationRequested)return;
                if(image==null){failed[id]=DateTime.MaxValue;return;}
                int start,stop;CardRange(ClientRectangle,out start,out stop);
                TrimThumbnails(start,stop);
                images[id]=image;order.AddLast(id);image=null;attempts.Remove(id);
                for(int i=start;i<stop;i++)if(items[i].Id==id)Invalidate(Card(i));
            }catch(Exception e){
                var retry=RetryTime(e);
                if(!disposed && !ct.IsCancellationRequested)RecordFailure(failed,id,retry);
            }finally{
                requests.Remove(id);
                if(image!=null)image.Dispose();
            }
        }
        // 64 images normally; a window showing more cards than that keeps every visible one plus a row.
        void TrimThumbnails(int start,int stop){
            int capacity=Math.Max(64,stop-start+columns);
            if(images.Count<capacity)return;
            var visible=new HashSet<string>(items.Skip(start).Take(stop-start).Select(v=>v.Id));
            for(var node=order.First;node!=null && images.Count>=capacity;){
                var next=node.Next;
                if(!visible.Contains(node.Value)){
                    images[node.Value].Dispose();images.Remove(node.Value);order.Remove(node);
                }
                node=next;
            }
        }
        static Image Fetch(string id,CancellationToken ct){
            var req=(HttpWebRequest)WebRequest.Create("https://i.ytimg.com/vi/"+id+"/mqdefault.jpg");req.Timeout=8000;req.ReadWriteTimeout=8000;req.AllowAutoRedirect=false;
            using(ct.Register(req.Abort))using(var response=(HttpWebResponse)req.GetResponse())using(var input=response.GetResponseStream())using(var data=new MemoryStream()){
                byte[] b=new byte[8192];int n;while((n=input.Read(b,0,b.Length))>0){ct.ThrowIfCancellationRequested();if(data.Length+n>512*1024)return null;data.Write(b,0,n);}
                data.Position=0;using(var original=Image.FromStream(data)){if(original.Width>1920 || original.Height>1080)return null;return new Bitmap(original,new Size(320,180));}
            }
        }
        async void QueueAvatar(string url,int size){
            if(disposed || String.IsNullOrEmpty(url) || avatarCache.Get(url)!=null)return;
            if(Blocked(avatarFailed,url)){ScheduleRetry(RetryDue(avatarFailed,url));return;}
            Uri uri;
            if(!Uri.TryCreate(url,UriKind.Absolute,out uri) || !uri.Scheme.Equals("https",StringComparison.OrdinalIgnoreCase) || !String.IsNullOrEmpty(uri.UserInfo))return;
            if(!avatarPending.Add(url))return;
            var requests=avatarPending;var ct=pageRequests.Token;Bitmap avatar=null;
            try{
                await avatarSlots.WaitAsync(ct);
                try{
                    ct.ThrowIfCancellationRequested();
                    int first,end;CardRange(ClientRectangle,out first,out end);
                    if(!items.Skip(first).Take(end-first).Any(v=>v.ChannelAvatarUrl==url))return;
                    avatar=await Task.Run(()=>FetchAvatar(url,size,ct),ct);
                }finally{avatarSlots.Release();}
                if(disposed || ct.IsCancellationRequested || size!=AvatarSize()){
                    if(avatar!=null){avatar.Dispose();avatar=null;}
                    return;
                }
                if(avatar==null){avatarFailed[url]=DateTime.MaxValue;return;}
                avatarCache.Put(url,avatar);avatar=null;attempts.Remove(url);
                int start,stop;CardRange(ClientRectangle,out start,out stop);
                for(int i=start;i<stop;i++)if(items[i].ChannelAvatarUrl==url)Invalidate(Card(i));
            }catch(Exception e){
                var retry=RetryTime(e);
                if(!disposed && !ct.IsCancellationRequested)RecordFailure(avatarFailed,url,retry);
            }finally{
                requests.Remove(url);
                if(avatar!=null)avatar.Dispose();
            }
        }
        static Bitmap FetchAvatar(string url,int size,CancellationToken ct){
            var req=(HttpWebRequest)WebRequest.Create(url);req.Timeout=8000;req.ReadWriteTimeout=8000;req.AllowAutoRedirect=false;
            using(ct.Register(req.Abort))using(var response=(HttpWebResponse)req.GetResponse())using(var input=response.GetResponseStream())using(var data=new MemoryStream()){
                byte[] b=new byte[8192];int n;while((n=input.Read(b,0,b.Length))>0){ct.ThrowIfCancellationRequested();if(data.Length+n>256*1024)return null;data.Write(b,0,n);}
                data.Position=0;using(var original=Image.FromStream(data)){if(original.Width>1024 || original.Height>1024)return null;return ChannelAvatarCache.CreateCircularBitmap(original,size);}
            }
        }
        protected override void OnMouseMove(MouseEventArgs e){
            base.OnMouseMove(e);
            UpdateHover(e.Location);
        }
        // Wheel scrolling moves the cards under a still pointer and raises no Scroll event.
        protected override void OnMouseWheel(MouseEventArgs e){
            base.OnMouseWheel(e);
            if(ClientRectangle.Contains(e.Location))UpdateHover(e.Location);else ClearHoverState(true);
        }
        void UpdateHover(Point location){
            int nextCard,nextAction=HitTestQuickAction(location,out nextCard);
            int chanCard=-1;
            bool nextChannel=nextAction<0 && HitTestChannel(location,out chanCard);
            if(nextChannel)nextCard=chanCard;
            if(nextCard==hoverCard && nextAction==hoverAction && nextChannel==hoverChannel)return;
            int oldCard=hoverCard;
            hoverCard=nextCard;hoverAction=nextAction;hoverChannel=nextChannel;
            Cursor=(hoverAction>=0 || hoverChannel)?Cursors.Hand:Cursors.Default;
            string tip=hoverAction>=0?QuickActionTip((QuickAction)hoverAction):(hoverChannel?L.T("Open channel"):"");
            actionTip.SetToolTip(this,tip);
            if(oldCard>=0 && oldCard<items.Count && oldCard!=hoverCard)Invalidate(Card(oldCard));
            if(hoverCard>=0 && hoverCard<items.Count)Invalidate(Card(hoverCard));
        }
        protected override void OnMouseLeave(EventArgs e){base.OnMouseLeave(e);ClearHoverState(true);}
        protected override void OnMouseDown(MouseEventArgs e){
            Focus();
            int hitCard=-1;
            int action=e.Button==MouseButtons.Left?HitTestQuickAction(e.Location,out hitCard):-1;
            if(action>=0){
                suppressDoubleClick=true;
                ChangeSelection(hitCard);Invalidate();
                if(QuickActionRequested!=null)QuickActionRequested(items[hitCard],(QuickAction)action);
                return;
            }
            int chanCard=-1;
            if(e.Button==MouseButtons.Left && HitTestChannel(e.Location,out chanCard)){
                suppressDoubleClick=true;
                ChangeSelection(chanCard);Invalidate();
                if(ChannelRequested!=null)ChannelRequested(items[chanCard]);
                return;
            }
            suppressDoubleClick=false;
            int hit=-1;for(int i=0;i<items.Count;i++)if(Card(i).Contains(e.Location)){hit=i;break;}
            ChangeSelection(hit);Invalidate();base.OnMouseDown(e);
        }
        protected override void OnMouseUp(MouseEventArgs e){base.OnMouseUp(e);if(e.Button==MouseButtons.Right && Selected!=null && ContextRequested!=null)ContextRequested(Selected,e.Location);}

        protected override void OnMouseDoubleClick(MouseEventArgs e){
            base.OnMouseDoubleClick(e);
            int dummy;
            if(suppressDoubleClick || HitTestQuickAction(e.Location,out dummy)>=0 || HitTestChannel(e.Location,out dummy)){suppressDoubleClick=false;return;}
            if(e.Button==MouseButtons.Left && Selected!=null && Activated!=null)Activated();
        }
        protected override bool IsInputKey(Keys key){return key==Keys.Left || key==Keys.Right || key==Keys.Up || key==Keys.Down || key==Keys.Enter || base.IsInputKey(key);}
        protected override void OnKeyDown(KeyEventArgs e){
            base.OnKeyDown(e);if(items.Count==0)return;
            if(e.KeyCode==Keys.Enter){if(Selected!=null && Activated!=null)Activated();e.Handled=true;return;}
            int change=e.KeyCode==Keys.Left?-1:e.KeyCode==Keys.Right?1:e.KeyCode==Keys.Up?-columns:e.KeyCode==Keys.Down?columns:0;
            if(change==0)return;ChangeSelection(selected<0?0:Math.Max(0,Math.Min(items.Count-1,selected+change)));
            var card=Card(selected);int scroll=-AutoScrollPosition.Y;if(card.Top<0)scroll+=card.Top-8;else if(card.Bottom>ClientSize.Height)scroll+=card.Bottom-ClientSize.Height+8;
            int previous=AutoScrollPosition.Y;AutoScrollPosition=new Point(0,Math.Max(0,scroll));
            if(AutoScrollPosition.Y!=previous)ClearHoverState(false);
            Invalidate();e.Handled=true;
        }
        protected override void Dispose(bool disposing){
            if(disposing && !disposed){
                List<TaskCompletionSource<bool>> pendingWaiters=null;
                lock(thumbnailSlotGate){
                    disposed=true;
                    if(thumbnailWaiters.Count>0){
                        pendingWaiters=new List<TaskCompletionSource<bool>>(thumbnailWaiters);
                        thumbnailWaiters.Clear();
                    }
                }
                if(pendingWaiters!=null){
                    for(int i=0;i<pendingWaiters.Count;i++)pendingWaiters[i].TrySetCanceled();
                }
                pageRequests.Cancel();pageRequests.Dispose();
                actionTip.Dispose();retryTimer.Dispose();
                avatarCache.Dispose();avatarSlots.Dispose();
                foreach(var img in images.Values)img.Dispose();
                images.Clear();order.Clear();
            }
            base.Dispose(disposing);
        }
    }
}
