using System;
using System.Drawing;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Windows.Forms;
using LowTube;

static class ThemeTests {
    [DllImport("user32.dll")] static extern int GetWindowLong(IntPtr hwnd, int index);

    static void Require(bool condition, string label) {
        if (!condition) throw new Exception(label);
    }

    static double Linear(byte channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.Pow((value + 0.055) / 1.055, 2.4);
    }

    static double Luminance(Color color) {
        return 0.2126 * Linear(color.R) + 0.7152 * Linear(color.G) + 0.0722 * Linear(color.B);
    }

    static double Contrast(Color foreground, Color background) {
        return (Luminance(foreground) + 0.05) / (Luminance(background) + 0.05);
    }

    static void VerifyPalette() {
        Require(Luminance(Theme.DisabledButtonFill) < Luminance(Theme.EnabledButtonFill), "disabled fill must be darker");
        Require(Luminance(Theme.DisabledButtonText) < Luminance(Theme.Text) &&
                Luminance(Theme.DisabledCheckBoxText) < Luminance(Theme.Text), "disabled text must be dimmer");
        double buttonContrast = Contrast(Theme.DisabledButtonText, Theme.DisabledButtonFill);
        double checkContrast = Contrast(Theme.DisabledCheckBoxText, Theme.Surface);
        Require(buttonContrast >= 4.5 && checkContrast >= 4.5 &&
                Contrast(Theme.DisabledCheckBoxText, Theme.Window) >= 4.5, "disabled contrast below 4.5:1");
        Console.WriteLine(String.Format(CultureInfo.InvariantCulture,
            "PASS: dark disabled contrast {0:F2}:1 button / {1:F2}:1 checkbox on surface", buttonContrast, checkContrast));
        if (SystemInformation.HighContrast) return;
        using (var form = new Form())
        using (var button = new Button { Text = "Cancel", Enabled = false, Size = new Size(120, 32) })
        using (var pixels = new Bitmap(120, 32)) {
            form.Controls.Add(button);
            Theme.Attach(form);
            button.DrawToBitmap(pixels, button.ClientRectangle);
            Require(pixels.GetPixel(2, 2).ToArgb() == Theme.DisabledButtonFill.ToArgb(), "disabled fill must be painted");
            var colors = Enumerable.Range(0, pixels.Width).SelectMany(x =>
                Enumerable.Range(0, pixels.Height).Select(y => pixels.GetPixel(x, y)));
            Require(colors.Any(c => c.ToArgb() == Theme.DisabledButtonText.ToArgb()), "disabled caption must be painted");
            button.Enabled = true;
            button.DrawToBitmap(pixels, button.ClientRectangle);
            Require(pixels.GetPixel(2, 2).ToArgb() == Theme.EnabledButtonFill.ToArgb(), "enabling restores regular fill");
            Console.WriteLine("PASS: offscreen disabled paint and enable transition");
        }
        using (var form = new Form())
        using (var check = new CheckBox { Text = "H.264 only", Checked = true, Enabled = false, Size = new Size(130, 30) })
        using (var pixels = new Bitmap(130, 30)) {
            form.Controls.Add(check);
            Theme.Attach(form);
            check.DrawToBitmap(pixels, check.ClientRectangle);
            Require(Enumerable.Range(20, 100).Any(x => Enumerable.Range(0, 30).Any(y =>
                pixels.GetPixel(x, y).ToArgb() == Theme.DisabledCheckBoxText.ToArgb())), "disabled checkbox caption must be painted");
            Console.WriteLine("PASS: offscreen disabled checkbox caption");
        }
    }

    static T Field<T>(MainForm form, string name) {
        return (T)typeof(MainForm).GetField(name, BindingFlags.Instance | BindingFlags.NonPublic).GetValue(form);
    }

    // Control.Visible includes parent visibility. Read the local WinForms visibility flag
    // so the same layout checks run with the top-level form hidden.
    static readonly MethodInfo GetState = typeof(Control).GetMethod("GetState", BindingFlags.Instance | BindingFlags.NonPublic);
    static bool LocallyVisible(Control control) { return (bool)GetState.Invoke(control, new object[] { 2 }); }

    static void VerifyGroup(Control group) {
        var scrollable = group as ScrollableControl;
        Require((scrollable == null || !scrollable.AutoScroll) && (GetWindowLong(group.Handle, -16) & 0x00300000) == 0,
                "extra scrollbar in " + group.Name);
        var children = group.Controls.Cast<Control>().Where(LocallyVisible).ToArray();
        Require(children.Length > 0, "no layout children in " + group.Name);
        foreach (Control child in children) {
            string label = child.Text + " " + child.Bounds + " in " + group.Name + " " + group.ClientRectangle;
            Require(child.Width > 0 && child.Height > 0 && group.ClientRectangle.Contains(child.Bounds), "clipped " + label);
            Require(!children.Any(other => other != child && child.Bounds.IntersectsWith(other.Bounds)), "overlap: " + label);
            if (child is Button) {
                var size = TextRenderer.MeasureText(child.Text, child.Font);
                Require(size.Width <= child.ClientSize.Width - child.Padding.Horizontal &&
                        size.Height <= child.ClientSize.Height - child.Padding.Vertical, "clipped button text: " + label);
            }
        }
    }

    static void VerifyLayout(string language, float scale) {
        Json.Save(Path.Combine(Paths.Data, "settings.json"), new Settings { Language = language, Theme = "dark" });
        using (var form = new MainForm()) {
            form.AutoScaleMode = AutoScaleMode.None;
            using (var font = new Font(form.Font.FontFamily, form.Font.Size * scale)) {
                if (scale != 1f) form.Scale(new SizeF(scale, scale));
                form.Font = font;
                form.Size = new Size(960, 640);
                Field<ComboBox>(form, "channelFilter").Visible = true;
                Field<Label>(form, "accountLabel").Text = L.T("Saved YouTube session");
                Field<Label>(form, "now").Text = new string('W', 150);
                form.PerformLayout();
                Require(!form.IsHandleCreated, "layout probe must keep the form hidden");
                var actions = form.Controls.Find("Actions", true).Single();
                var main = (TableLayoutPanel)actions.Parent;
                var sidebar = form.Controls.Find("Sidebar", true).Single();
                var nav = sidebar.Controls.OfType<FlowLayoutPanel>().Single();
                var decode = main.GetControlFromPosition(0, 3);
                foreach (Control group in new[] { main.GetControlFromPosition(0, 1), main.GetControlFromPosition(0, 2),
                    decode, sidebar, nav, actions, form.Controls.Find("PlaybackButtons", true).Single(),
                    form.Controls.Find("PlaybackBar", true).Single() }.Concat(nav.Controls.OfType<TableLayoutPanel>()))
                    VerifyGroup(group);
                Require(decode.Controls.Cast<Control>().Max(c => c.Top) < decode.Controls.Cast<Control>().Min(c => c.Bottom),
                        "decoder/renderer row wrapped");
                Require(Field<Panel>(form, "videoHost").Height >= 20, "collapsed video viewport");
                var log = Field<TextBox>(form, "log");
                Require((GetWindowLong(log.Handle, -16) & 0x00300000) == 0 && log.ScrollBars == ScrollBars.None,
                        "extra log scrollbar");
                Console.WriteLine("PASS: 960x640 " + language + " at " + (scale * 100) + "%: zero clipping or extra scrollbars, one decoder/renderer row");
            }
        }
    }

    [STAThread]
    static void Main() {
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        Theme.Set("dark");
        VerifyPalette();

        string profile = Path.Combine(Path.GetTempPath(), "LowTube layout " + Guid.NewGuid().ToString("N"));
        typeof(Paths).GetField("Data").SetValue(null, profile);
        Require(Paths.Data == profile, "layout probe requires a disposable profile");
        Directory.CreateDirectory(profile);
        try {
            foreach (string language in new[] { "en", "uk", "ru" })
                foreach (float scale in new[] { 1f, 1.25f }) VerifyLayout(language, scale);
        } finally { Directory.Delete(profile, true); }
    }
}
