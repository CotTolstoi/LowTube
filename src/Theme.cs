using System;
using System.Drawing;
using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using System.Windows.Forms;
using CheckBoxState = System.Windows.Forms.VisualStyles.CheckBoxState;

namespace LowTube {
    public static class Theme {
        static bool dark;
        internal static event Action Changed;
        static readonly ConditionalWeakTable<Control,object> hooked=new ConditionalWeakTable<Control,object>();
        public static Color Window { get { return dark?Color.FromArgb(15,15,15):Color.White; } }
        public static Color Surface { get { return dark?Color.FromArgb(32,32,32):Color.White; } }
        public static Color Text { get { return dark?Color.FromArgb(241,241,241):Color.FromArgb(15,15,15); } }
        public static Color Border { get { return dark?Color.FromArgb(74,81,94):Color.FromArgb(183,191,203); } }
        public static Color Divider { get { return dark?Color.FromArgb(46,46,46):Color.FromArgb(228,232,238); } }
        public static Color NavHover { get { return dark?Color.FromArgb(39,39,39):Color.FromArgb(236,239,244); } }
        public static Color NavActive { get { return dark?Color.FromArgb(52,52,52):Color.FromArgb(224,232,245); } }
        public static Color NavAccent { get { return Color.FromArgb(220,30,40); } }
        public static Color EnabledButtonFill { get { return dark?Color.FromArgb(42,42,42):Color.FromArgb(243,245,248); } }
        public static Color DisabledButtonText { get { return dark?Color.FromArgb(138,138,138):Color.FromArgb(95,102,112); } }
        public static Color DisabledButtonFill { get { return dark?Color.FromArgb(22,22,22):Color.FromArgb(247,248,250); } }
        public static Color DisabledCheckBoxText { get { return DisabledButtonText; } }
        static readonly Color DarkButtonBorder=Color.FromArgb(62,62,62);
        static readonly Color DarkDisabledButtonBorder=Color.FromArgb(36,36,36);
        public static Color EnabledButtonBorder { get { return dark?DarkButtonBorder:Border; } }
        public static Color DisabledButtonBorder { get { return dark?DarkDisabledButtonBorder:Color.FromArgb(213,219,227); } }
        static Color Selected { get { return dark?Color.FromArgb(39,79,125):SystemColors.Highlight; } }
        public static void Set(string value){bool next=value=="dark";if(next==dark)return;dark=next;if(Changed!=null)Changed();}
        public static void Attach(Form form){
            Action update=delegate{if(!form.IsDisposed){Apply(form);TitleBar(form);}};
            Changed+=update;form.Disposed+=delegate{Changed-=update;};form.HandleCreated+=delegate{TitleBar(form);};update();
        }
        [DllImport("dwmapi.dll")]static extern int DwmSetWindowAttribute(IntPtr hwnd,int attribute,ref int value,int size);
        static void TitleBar(Form form){
            if(!form.IsHandleCreated)return;
            try{int value=dark?1:0;if(DwmSetWindowAttribute(form.Handle,20,ref value,4)!=0)DwmSetWindowAttribute(form.Handle,19,ref value,4);}
            catch(DllNotFoundException){}catch(EntryPointNotFoundException){}
        }
        static bool IsNavButton(Button button) {
            string tag = button == null ? null : button.Tag as string;
            return tag == "nav" || tag == "nav-active";
        }
        internal static void StyleButton(Button button) {
            if (button == null) return;
            button.UseVisualStyleBackColor = false;
            button.FlatStyle = FlatStyle.Flat;
            if (IsNavButton(button)) {
                bool active = (button.Tag as string) == "nav-active";
                button.BackColor = active ? NavActive : Window;
                button.FlatAppearance.BorderColor = Window;
                button.FlatAppearance.BorderSize = 0;
                button.FlatAppearance.MouseOverBackColor = NavHover;
                button.FlatAppearance.MouseDownBackColor = NavActive;
                button.Invalidate();
                return;
            }
            button.BackColor = EnabledButtonFill;
            button.FlatAppearance.BorderColor = EnabledButtonBorder;
            button.FlatAppearance.BorderSize = 1;
            button.FlatAppearance.MouseOverBackColor = dark ? Color.FromArgb(53,61,74) : Color.FromArgb(225,234,246);
        }
        static void PaintNavAccent(object sender, PaintEventArgs e) {
            var button = sender as Button;
            if (button == null || !button.Enabled || (button.Tag as string) != "nav-active") return;
            int h = Math.Max(4, button.ClientSize.Height - 8);
            int y = (button.ClientSize.Height - h) / 2;
            using (var accent = new SolidBrush(NavAccent))
                e.Graphics.FillRectangle(accent, 0, y, 3, h);
        }
        static void PaintDisabledButton(object sender, PaintEventArgs e) {
            var button = (Button)sender;
            if (button.Enabled || SystemInformation.HighContrast) return;

            bool nav = IsNavButton(button);
            using (var fill = new SolidBrush(nav ? Window : DisabledButtonFill))
                e.Graphics.FillRectangle(fill, button.ClientRectangle);
            if (!nav && button.ClientSize.Width > 1 && button.ClientSize.Height > 1)
                using (var border = new Pen(DisabledButtonBorder))
                    e.Graphics.DrawRectangle(border, 0, 0, button.ClientSize.Width - 1, button.ClientSize.Height - 1);
            var padding = button.Padding;
            var bounds = Rectangle.FromLTRB(padding.Left, padding.Top,
                button.ClientSize.Width - padding.Right, button.ClientSize.Height - padding.Bottom);
            if (bounds.Width <= 0 || bounds.Height <= 0) return;

            TextRenderer.DrawText(e.Graphics, button.Text, button.Font, bounds, DisabledButtonText,
                CaptionFlags(button, button.UseMnemonic));
        }

        static TextFormatFlags CaptionFlags(ButtonBase button, bool useMnemonic) {
            const ContentAlignment left = ContentAlignment.TopLeft | ContentAlignment.MiddleLeft | ContentAlignment.BottomLeft;
            const ContentAlignment right = ContentAlignment.TopRight | ContentAlignment.MiddleRight | ContentAlignment.BottomRight;
            const ContentAlignment top = ContentAlignment.TopLeft | ContentAlignment.TopCenter | ContentAlignment.TopRight;
            const ContentAlignment bottom = ContentAlignment.BottomLeft | ContentAlignment.BottomCenter | ContentAlignment.BottomRight;
            bool rtl = button.RightToLeft == RightToLeft.Yes;
            TextFormatFlags flags = TextFormatFlags.SingleLine | TextFormatFlags.PreserveGraphicsClipping;
            if ((button.TextAlign & (left | right)) == 0) flags |= TextFormatFlags.HorizontalCenter;
            else if (((button.TextAlign & right) != 0) != rtl) flags |= TextFormatFlags.Right;
            if ((button.TextAlign & bottom) != 0) flags |= TextFormatFlags.Bottom;
            else if ((button.TextAlign & top) == 0) flags |= TextFormatFlags.VerticalCenter;
            if (rtl) flags |= TextFormatFlags.RightToLeft;
            if (button.AutoEllipsis) flags |= TextFormatFlags.EndEllipsis;
            if (!useMnemonic) flags |= TextFormatFlags.NoPrefix;
            return flags;
        }

        static void PaintDisabledCheckBox(object sender, PaintEventArgs e) {
            var check = (CheckBox)sender;
            if (check.Enabled || SystemInformation.HighContrast || check.Appearance != Appearance.Normal) return;

            bool rtl = check.RightToLeft == RightToLeft.Yes;
            var state = check.CheckState == CheckState.Indeterminate ? CheckBoxState.MixedDisabled :
                check.Checked ? CheckBoxState.CheckedDisabled : CheckBoxState.UncheckedDisabled;
            var size = CheckBoxRenderer.GetGlyphSize(e.Graphics, state);
            var padding = check.Padding;
            var bounds = Rectangle.FromLTRB(padding.Left, padding.Top,
                check.ClientSize.Width - padding.Right, check.ClientSize.Height - padding.Bottom);
            if (bounds.Width < size.Width || bounds.Height < size.Height) return;
            // All themed checkboxes use the standard leading, vertically centered glyph.
            var glyph = new Point(rtl ? bounds.Right - size.Width : bounds.Left,
                bounds.Top + (bounds.Height - size.Height) / 2);
            using (var fill = new SolidBrush(check.BackColor))
                e.Graphics.FillRectangle(fill, check.ClientRectangle);
            CheckBoxRenderer.DrawCheckBox(e.Graphics, glyph, state);

            int reserved = size.Width + 2;
            if (!rtl) bounds.X += reserved;
            bounds.Width -= reserved;
            if (bounds.Width > 0)
                TextRenderer.DrawText(e.Graphics, check.Text, check.Font, bounds, DisabledCheckBoxText,
                    CaptionFlags(check, true));
        }

        static void Apply(Control control){
            control.BackColor=control is TextBoxBase || control is ListControl || control is ListView?Surface:Window;control.ForeColor=Text;
            var button=control as Button;
            if(button!=null)StyleButton(button);
            else if(control is Panel && (control.Tag as string)=="divider")control.BackColor=Divider;
            else if(control is Label && (control.Tag as string)=="nav-header")control.ForeColor=DisabledButtonText;
            var link=control as LinkLabel;if(link!=null){link.LinkColor=dark?Color.LightSkyBlue:Color.RoyalBlue;link.VisitedLinkColor=link.LinkColor;}
            object unused;
            if(!hooked.TryGetValue(control,out unused)) {
                hooked.Add(control,new object());
                if(button!=null){button.Paint+=PaintDisabledButton;button.Paint+=PaintNavAccent;}
                var check=control as CheckBox;
                if(check!=null)check.Paint+=PaintDisabledCheckBox;
                var combo=control as ComboBox;
                if(combo!=null){combo.DrawMode=DrawMode.OwnerDrawFixed;combo.ItemHeight=Math.Max(15,TextRenderer.MeasureText("Agpq",combo.Font).Height+2);combo.FontChanged+=delegate{combo.ItemHeight=Math.Max(15,TextRenderer.MeasureText("Agpq",combo.Font).Height+2);};combo.DrawItem+=delegate(object sender,DrawItemEventArgs e){
                    bool selected=(e.State & DrawItemState.Selected)!=0;using(var brush=new SolidBrush(selected?Selected:Surface))e.Graphics.FillRectangle(brush,e.Bounds);
                    string label=e.Index>=0?combo.GetItemText(combo.Items[e.Index]):combo.Text;
                    TextRenderer.DrawText(e.Graphics,label,combo.Font,e.Bounds,combo.Enabled?(selected?Color.White:Text):SystemColors.GrayText,TextFormatFlags.Left|TextFormatFlags.VerticalCenter|TextFormatFlags.EndEllipsis);e.DrawFocusRectangle();
                };}
                var list=control as ListView;
                if(list!=null){list.OwnerDraw=true;list.DrawColumnHeader+=delegate(object sender,DrawListViewColumnHeaderEventArgs e){
                    using(var brush=new SolidBrush(Window))e.Graphics.FillRectangle(brush,e.Bounds);
                    using(var pen=new Pen(Border))e.Graphics.DrawLine(pen,e.Bounds.Right-1,e.Bounds.Top,e.Bounds.Right-1,e.Bounds.Bottom);
                    var bounds=e.Bounds;bounds.Inflate(-5,0);TextRenderer.DrawText(e.Graphics,e.Header.Text,list.Font,bounds,Text,TextFormatFlags.Left|TextFormatFlags.VerticalCenter|TextFormatFlags.EndEllipsis);
                };
                list.DrawItem+=delegate(object sender,DrawListViewItemEventArgs e){if(list.View!=View.Details)e.DrawDefault=true;};
                list.DrawSubItem+=delegate(object sender,DrawListViewSubItemEventArgs e){
                    bool selected=e.Item.Selected;using(var brush=new SolidBrush(selected?Selected:Surface))e.Graphics.FillRectangle(brush,e.Bounds);
                    var bounds=e.Bounds;bounds.Inflate(-5,0);TextRenderer.DrawText(e.Graphics,e.SubItem.Text,list.Font,bounds,selected?Color.White:Text,TextFormatFlags.Left|TextFormatFlags.VerticalCenter|TextFormatFlags.EndEllipsis|TextFormatFlags.NoPrefix);
                };}
            }
            foreach(Control child in control.Controls)Apply(child);control.Invalidate();
        }
    }
}
