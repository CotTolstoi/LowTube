using System;
using System.Drawing;
using System.ComponentModel;
using System.Threading;
using System.Windows.Forms;

namespace LowTube {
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
            Theme.Attach(form);
            Action update=delegate { if(!form.IsDisposed)Relocalize(form); };
            L.Changed+=update;
            form.Disposed+=delegate { L.Changed-=update; };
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
