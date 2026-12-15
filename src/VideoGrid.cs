using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Linq;
using System.Net;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
namespace LowTube {
    // One painted surface instead of hundreds of child controls. Only visible thumbnails load.
    public sealed class VideoGrid : ScrollableControl {
        List<Video> items=new List<Video>();
        readonly Dictionary<string,Image> images=new Dictionary<string,Image>();
        readonly LinkedList<string> order=new LinkedList<string>();
        HashSet<string> pending=new HashSet<string>();
        readonly HashSet<string> failed=new HashSet<string>();
        readonly SemaphoreSlim slots=new SemaphoreSlim(2);
        CancellationTokenSource pageRequests=new CancellationTokenSource();
        int selected=-1, columns=1, cellWidth=280, cellHeight=235;
        int hoverCard=-1, hoverAction=-1;
        bool suppressDoubleClick, disposed;
        readonly ToolTip actionTip=new ToolTip{InitialDelay=250,ReshowDelay=120,ShowAlways=false};
        public enum QuickAction { Audio=0, Queue=1, Download=2 }
        public event Action Activated;
        public event Action SelectionChanged;
        public event Action<Video,Point> ContextRequested;
        public event Action<Video,QuickAction> QuickActionRequested;
        public Func<Video,double> WatchProgress;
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
        public VideoGrid(){DoubleBuffered=true;AutoScroll=true;TabStop=true;SetStyle(ControlStyles.Selectable,true);}
        public void SetVideos(IEnumerable<Video> source){
            CancelPageRequests();
            ClearHoverState(false);
            items=source.Where(v=>v!=null).ToList();selected=-1;failed.Clear();
            AutoScrollPosition=Point.Empty;Arrange();
        }
        void CancelPageRequests(){
            pageRequests.Cancel();pageRequests.Dispose();
            pageRequests=new CancellationTokenSource();
            pending=new HashSet<string>();
        }
        protected override void OnVisibleChanged(EventArgs e){
            base.OnVisibleChanged(e);
            if(!Visible && !disposed)CancelPageRequests();
        }
        public void SelectVideo(Video video){ChangeSelection(items.IndexOf(video));Invalidate();}
        void ChangeSelection(int index){
            if(selected==index)return;
            selected=index;
            if(SelectionChanged!=null)SelectionChanged();
        }
        void Arrange(){
            int width=Math.Max(230,ClientSize.Width-SystemInformation.VerticalScrollBarWidth-12);
            columns=Math.Max(1,width/260);cellWidth=width/columns;cellHeight=(cellWidth-20)*9/16+91;
            AutoScrollMinSize=new Size(0,((items.Count+columns-1)/columns)*cellHeight+12);Invalidate();
        }
        protected override void OnResize(EventArgs e){base.OnResize(e);Arrange();}
        protected override void OnScroll(ScrollEventArgs e){base.OnScroll(e);ClearHoverState(false);Invalidate();}
        Rectangle Card(int i){return new Rectangle(8+(i%columns)*cellWidth,8+(i/columns)*cellHeight+AutoScrollPosition.Y,cellWidth-16,cellHeight-12);}
        static bool IsPlaylist(Video video){return video!=null && (video.Kind=="playlist" || ContentFeeds.IsPlaylist(video.Url));}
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
            hoverCard=-1;hoverAction=-1;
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
                if(progress>0){var bar=new Rectangle(picture.X,picture.Bottom-4,picture.Width,4);e.Graphics.FillRectangle(Brushes.DimGray,bar);bar.Width=(int)Math.Round(bar.Width*Math.Min(1,progress));e.Graphics.FillRectangle(Brushes.Red,bar);}
                var title=new Rectangle(card.X,picture.Bottom+7,card.Width,37);
                TextRenderer.DrawText(e.Graphics,video.Title,Font,title,Theme.Text,TextFormatFlags.WordBreak|TextFormatFlags.EndEllipsis|TextFormatFlags.NoPrefix);
                var meta=new Rectangle(card.X,picture.Bottom+46,card.Width,30);
                TextRenderer.DrawText(e.Graphics,video.Channel+(String.IsNullOrEmpty(video.Date)?"":" · "+video.Date),Font,meta,Color.Gray,TextFormatFlags.WordBreak|TextFormatFlags.EndEllipsis|TextFormatFlags.NoPrefix);
                if(i==hoverCard)PaintQuickActions(e.Graphics,i);
                if(i==selected)using(var pen=new Pen(Color.FromArgb(220,30,40),2)){var outline=card;outline.Inflate(3,3);e.Graphics.DrawRectangle(pen,outline);}
            }
        }
        void CardRange(Rectangle area,out int first,out int end){
            int offset=AutoScrollPosition.Y+8;
            first=Math.Min(items.Count,Math.Max(0,(area.Top-offset-5)/cellHeight)*columns);
            end=Math.Min(items.Count,(Math.Max(0,area.Bottom-offset+5)/cellHeight+1)*columns);
        }
        async void Queue(string id){
            if(disposed || !Regex.IsMatch(id??"",@"^[A-Za-z0-9_-]{11}$") || failed.Contains(id) || !pending.Add(id))return;
            var requests=pending;var ct=pageRequests.Token;Image image=null;
            try{
                await slots.WaitAsync(ct);
                try{
                    ct.ThrowIfCancellationRequested();
                    int first,end;CardRange(ClientRectangle,out first,out end);
                    if(!items.Skip(first).Take(end-first).Any(v=>v.Id==id))return;
                    image=await Task.Run(()=>Fetch(id,ct),ct);
                }finally{slots.Release();}
                if(disposed || ct.IsCancellationRequested)return;
                if(image==null){failed.Add(id);return;}
                if(images.Count>=64){
                    string old=order.First.Value;order.RemoveFirst();
                    images[old].Dispose();images.Remove(old);
                }
                images[id]=image;order.AddLast(id);image=null;
                int start,stop;CardRange(ClientRectangle,out start,out stop);
                for(int i=start;i<stop;i++)if(items[i].Id==id)Invalidate(Card(i));
            }catch(Exception){
                if(!disposed && !ct.IsCancellationRequested)failed.Add(id);
            }finally{
                requests.Remove(id);
                if(image!=null)image.Dispose();
            }
        }
        static Image Fetch(string id,CancellationToken ct){
            var req=(HttpWebRequest)WebRequest.Create("https://i.ytimg.com/vi/"+id+"/mqdefault.jpg");req.Timeout=8000;req.ReadWriteTimeout=8000;req.AllowAutoRedirect=false;
            using(ct.Register(req.Abort))using(var response=(HttpWebResponse)req.GetResponse())using(var input=response.GetResponseStream())using(var data=new MemoryStream()){
                byte[] b=new byte[8192];int n;while((n=input.Read(b,0,b.Length))>0){ct.ThrowIfCancellationRequested();if(data.Length+n>512*1024)return null;data.Write(b,0,n);}
                data.Position=0;using(var original=Image.FromStream(data)){if(original.Width>1920 || original.Height>1080)return null;return new Bitmap(original,new Size(320,180));}
            }
        }
        protected override void OnMouseMove(MouseEventArgs e){
            base.OnMouseMove(e);
            int nextCard,nextAction=HitTestQuickAction(e.Location,out nextCard);
            if(nextCard==hoverCard && nextAction==hoverAction)return;
            int oldCard=hoverCard;
            hoverCard=nextCard;hoverAction=nextAction;
            Cursor=hoverAction>=0?Cursors.Hand:Cursors.Default;
            actionTip.SetToolTip(this,hoverAction>=0?QuickActionTip((QuickAction)hoverAction):"");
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
            suppressDoubleClick=false;
            int hit=-1;for(int i=0;i<items.Count;i++)if(Card(i).Contains(e.Location)){hit=i;break;}
            ChangeSelection(hit);Invalidate();base.OnMouseDown(e);
        }
        protected override void OnMouseUp(MouseEventArgs e){base.OnMouseUp(e);if(e.Button==MouseButtons.Right && Selected!=null && ContextRequested!=null)ContextRequested(Selected,e.Location);}

        protected override void OnMouseDoubleClick(MouseEventArgs e){
            base.OnMouseDoubleClick(e);
            int dummy;
            if(suppressDoubleClick || HitTestQuickAction(e.Location,out dummy)>=0){suppressDoubleClick=false;return;}
            if(e.Button==MouseButtons.Left && Selected!=null && Activated!=null)Activated();
        }
        protected override bool IsInputKey(Keys key){return key==Keys.Left || key==Keys.Right || key==Keys.Up || key==Keys.Down || key==Keys.Enter || base.IsInputKey(key);}
        protected override void OnKeyDown(KeyEventArgs e){
            base.OnKeyDown(e);if(items.Count==0)return;
            if(e.KeyCode==Keys.Enter){if(Selected!=null && Activated!=null)Activated();e.Handled=true;return;}
            int change=e.KeyCode==Keys.Left?-1:e.KeyCode==Keys.Right?1:e.KeyCode==Keys.Up?-columns:e.KeyCode==Keys.Down?columns:0;
            if(change==0)return;ChangeSelection(selected<0?0:Math.Max(0,Math.Min(items.Count-1,selected+change)));
            var card=Card(selected);int scroll=-AutoScrollPosition.Y;if(card.Top<0)scroll+=card.Top-8;else if(card.Bottom>ClientSize.Height)scroll+=card.Bottom-ClientSize.Height+8;
            AutoScrollPosition=new Point(0,Math.Max(0,scroll));Invalidate();e.Handled=true;
        }
        protected override void Dispose(bool disposing){
            if(disposing && !disposed){
                disposed=true;pageRequests.Cancel();pageRequests.Dispose();
                actionTip.Dispose();
                foreach(var img in images.Values)img.Dispose();
                images.Clear();order.Clear();
            }
            base.Dispose(disposing);
        }
    }
}
