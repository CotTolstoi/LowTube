using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.ComponentModel;
using System.IO;
using System.Runtime.CompilerServices;
using System.Threading;
using System.Windows.Forms;

namespace LowTube {
    internal static class BrandAssets {
        static readonly ConditionalWeakTable<Form, object> attachedIcons = new ConditionalWeakTable<Form, object>();

        internal static Icon CreateAppIcon() {
            using (var stream = typeof(BrandAssets).Assembly.GetManifestResourceStream("LowTube.lowtube.ico")) {
                if (stream == null) return null;
                return new Icon(stream);
            }
        }

        internal static void ApplyIcon(Form form) {
            if (form == null || form.IsDisposed) return;
            object existing;
            if (attachedIcons.TryGetValue(form, out existing)) return;
            attachedIcons.Add(form, new object());
            var icon = CreateAppIcon();
            if (icon == null) return;
            form.Icon = icon;
            form.Disposed += delegate { icon.Dispose(); };
        }

        internal static Bitmap CreateTintedMark(Color color, int size) {
            if (size <= 0) return null;
            using (var stream = typeof(BrandAssets).Assembly.GetManifestResourceStream("LowTube.lowtube-mark.png")) {
                if (stream == null) return null;
                using (var src = new Bitmap(stream)) {
                    var dest = new Bitmap(size, size, PixelFormat.Format32bppArgb);
                    using (var g = Graphics.FromImage(dest)) {
                        g.Clear(Color.Transparent);
                        g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                        g.SmoothingMode = SmoothingMode.HighQuality;
                        g.PixelOffsetMode = PixelOffsetMode.HighQuality;
                        g.DrawImage(src, new Rectangle(0, 0, size, size), 0, 0, src.Width, src.Height, GraphicsUnit.Pixel);
                    }
                    var rect = new Rectangle(0, 0, size, size);
                    var data = dest.LockBits(rect, ImageLockMode.ReadWrite, PixelFormat.Format32bppArgb);
                    try {
                        byte[] buf = new byte[Math.Abs(data.Stride) * size];
                        System.Runtime.InteropServices.Marshal.Copy(data.Scan0, buf, 0, buf.Length);
                        for (int y = 0; y < size; y++) {
                            int row = y * data.Stride;
                            for (int x = 0; x < size; x++) {
                                int i = row + x * 4;
                                byte a = buf[i + 3];
                                if (a == 0) {
                                    buf[i] = 0; buf[i + 1] = 0; buf[i + 2] = 0;
                                } else {
                                    buf[i] = color.B;
                                    buf[i + 1] = color.G;
                                    buf[i + 2] = color.R;
                                }
                            }
                        }
                        System.Runtime.InteropServices.Marshal.Copy(buf, 0, data.Scan0, buf.Length);
                    } finally {
                        dest.UnlockBits(data);
                    }
                    return dest;
                }
            }
        }
    }

    internal sealed class UiPoster {
        readonly Control owner;
        readonly WindowsFormsSynchronizationContext context;
        readonly int uiThread;
        volatile bool disposed;

        internal UiPoster(Control owner){
            this.owner=owner;
            uiThread=Thread.CurrentThread.ManagedThreadId;
            context=SynchronizationContext.Current as WindowsFormsSynchronizationContext
                ?? new WindowsFormsSynchronizationContext();
            owner.HandleDestroyed+=delegate{if(owner.Disposing)disposed=true;};
            owner.Disposed+=delegate{disposed=true;};
        }

        internal void Post(Action action){
            if(disposed)return;
            if(Thread.CurrentThread.ManagedThreadId==uiThread){Deliver(action);return;}
            try{context.Post(delegate{Deliver(action);},null);}
            catch(InvalidAsynchronousStateException){/* UI thread has exited. */}
            catch(InvalidOperationException){if(!disposed)throw;}
        }

        void Deliver(Action action){
            if(disposed || owner.Disposing || owner.IsDisposed || !owner.IsHandleCreated)return;
            action();
        }
    }

    public static class Ui {
        public static void Attach(Form form) {
            BrandAssets.ApplyIcon(form);
            Theme.Attach(form);
            ScrollWithWheel(form);
            Action update=delegate { if(!form.IsDisposed)Relocalize(form); };
            form.Load+=delegate { FitWorkingArea(form,Screen.FromControl(form).WorkingArea); };
            L.Changed+=update;
            form.Disposed+=delegate { L.Changed-=update; };
        }
        // The wheel over an option of a scrolling window scrolls the window; it must not change the option.
        static void ScrollWithWheel(Control parent) {
            foreach(Control child in parent.Controls){
                var input=child;
                if(input is ComboBox || input is NumericUpDown)input.MouseWheel+=delegate(object sender,MouseEventArgs e){
                    var combo=input as ComboBox;if(combo!=null && combo.DroppedDown)return;
                    var panel=input.Parent as ScrollableControl;
                    while(panel!=null && !panel.AutoScroll)panel=panel.Parent as ScrollableControl;
                    if(panel==null)return;
                    ((HandledMouseEventArgs)e).Handled=true;
                    panel.AutoScrollPosition=new Point(-panel.AutoScrollPosition.X,-panel.AutoScrollPosition.Y-e.Delta);
                };
                else ScrollWithWheel(child);
            }
        }
        // A scaled window can be larger than the screen, with its buttons below the visible part.
        public static void FitWorkingArea(Form form,Rectangle area) {
            form.MinimumSize=new Size(Math.Min(form.MinimumSize.Width,area.Width),Math.Min(form.MinimumSize.Height,area.Height));
            int width=Math.Min(form.Width,area.Width),height=Math.Min(form.Height,area.Height);
            form.Bounds=new Rectangle(Math.Max(area.Left,Math.Min(form.Left,area.Right-width)),Math.Max(area.Top,Math.Min(form.Top,area.Bottom-height)),width,height);
        }
        public static void Relocalize(Control control) {
            // Only application captions are translated. User input, titles and reports are data.
            if(!(control is TextBoxBase) && !(control is ComboBox) && !Object.Equals(control.Tag,"data"))
                control.Text=L.Relocalize(control.Text);
            if(!String.IsNullOrEmpty(control.AccessibleName))control.AccessibleName=L.Relocalize(control.AccessibleName);
            var combo=control as ComboBox;
            if(combo!=null && combo.FormattingEnabled){object chosen=combo.SelectedItem;combo.SelectedIndex=-1;combo.SelectedItem=chosen;}
            var list=control as ListView;
            if(list!=null)foreach(ColumnHeader column in list.Columns)column.Text=L.Relocalize(column.Text);
            foreach(Control child in control.Controls)Relocalize(child);
        }
        public static Button Button(string key,Action action) {
            var b=new Button { Text=L.T(key),AutoSize=true,MinimumSize=new Size(0,30),Margin=new Padding(0,3,8,3),Padding=new Padding(6,0,6,0) };
            b.Click+=delegate { action(); };return b;
        }
        public static Label Label(string key,int width) { return new Label { Text=L.T(key),AutoSize=true,MaximumSize=new Size(width,0),Margin=new Padding(0,6,0,6) }; }
        public static ComboBox Combo(string[] values,string selected,int width) {
            var c=new ComboBox{DropDownStyle=ComboBoxStyle.DropDownList,Width=width,Margin=new Padding(0,4,8,4)};
            c.Items.AddRange(values);c.SelectedItem=selected;if(c.SelectedIndex<0)c.SelectedIndex=0;return c;
        }
        public static string Time(double seconds) {
            if(Double.IsNaN(seconds) || Double.IsInfinity(seconds) || seconds<0)return "--:--";
            var t=TimeSpan.FromSeconds(Math.Min(seconds,Int32.MaxValue));
            return t.TotalHours>=1?((int)t.TotalHours)+t.ToString(@"\:mm\:ss"):t.ToString(@"m\:ss");
        }
    }
}
