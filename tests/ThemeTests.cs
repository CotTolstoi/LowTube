using System;
using System.Collections.Generic;
using System.Drawing;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

static class ThemeTests {
    [DllImport("user32.dll")] static extern int GetWindowLong(IntPtr hwnd, int index);
    [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr hwnd, IntPtr after, int x, int y, int cx, int cy, uint flags);

    sealed class MinMaxUnlock : NativeWindow, IDisposable {
        const int WM_GETMINMAXINFO = 0x0024;
        const uint SWP_NOSIZE = 0x0001, SWP_NOMOVE = 0x0002, SWP_NOZORDER = 0x0004, SWP_NOACTIVATE = 0x0010;
        readonly int minMaxW, minMaxH;
        [StructLayout(LayoutKind.Sequential)] struct POINT { public int X, Y; }
        [StructLayout(LayoutKind.Sequential)] struct MINMAXINFO { public POINT ptReserved, ptMaxSize, ptMaxPosition, ptMinTrackSize, ptMaxTrackSize; }

        public MinMaxUnlock(Form form, int width, int height) {
            minMaxW = width;
            minMaxH = height;
            AssignHandle(form.Handle);
            SetWindowPos(form.Handle, IntPtr.Zero, 0, 0, width, height, SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE);
        }

        protected override void WndProc(ref Message m) {
            base.WndProc(ref m);
            if (m.Msg == WM_GETMINMAXINFO) {
                var info = (MINMAXINFO)Marshal.PtrToStructure(m.LParam, typeof(MINMAXINFO));
                if (info.ptMaxTrackSize.X < minMaxW) info.ptMaxTrackSize.X = minMaxW;
                if (info.ptMaxTrackSize.Y < minMaxH) info.ptMaxTrackSize.Y = minMaxH;
                Marshal.StructureToPtr(info, m.LParam, true);
            }
        }

        public void Dispose() {
            if (Handle != IntPtr.Zero) ReleaseHandle();
        }
    }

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
        double l1 = Luminance(foreground), l2 = Luminance(background);
        return (Math.Max(l1, l2) + 0.05) / (Math.Min(l1, l2) + 0.05);
    }

    static void VerifyPalette(string themeName) {
        Theme.Set(themeName);
        if (themeName == "dark") {
            Require(Theme.EnabledButtonFill.ToArgb() == Color.FromArgb(42, 42, 42).ToArgb(), "dark enabled fill invariant");
            Require(Theme.Text.ToArgb() == Color.FromArgb(241, 241, 241).ToArgb(), "dark text invariant");
            Require(Theme.EnabledButtonBorder.ToArgb() == Color.FromArgb(62, 62, 62).ToArgb(), "dark enabled border invariant");
            Require(Theme.DisabledButtonFill.ToArgb() == Color.FromArgb(22, 22, 22).ToArgb(), "dark disabled fill invariant");
            Require(Theme.DisabledButtonText.ToArgb() == Color.FromArgb(138, 138, 138).ToArgb(), "dark disabled text invariant");
            Require(Theme.DisabledButtonBorder.ToArgb() == Color.FromArgb(36, 36, 36).ToArgb(), "dark disabled border invariant");
            Require(Luminance(Theme.DisabledButtonFill) < Luminance(Theme.EnabledButtonFill), "dark disabled fill must be darker");
        }
        Require(Theme.EnabledButtonFill.ToArgb() != Theme.Window.ToArgb(), themeName + ": enabled button fill must differ from Window");
        Require(Theme.DisabledButtonFill.ToArgb() != Theme.Window.ToArgb(), themeName + ": disabled button fill must differ from Window");
        Require(Luminance(Theme.DisabledButtonText) < Luminance(Theme.Text) || themeName == "light", themeName + ": disabled text contrast check");
        double enabledButtonContrast = Contrast(Theme.Text, Theme.EnabledButtonFill);
        double disabledButtonContrast = Contrast(Theme.DisabledButtonText, Theme.DisabledButtonFill);
        double checkSurfaceContrast = Contrast(Theme.DisabledCheckBoxText, Theme.Surface);
        double checkWindowContrast = Contrast(Theme.DisabledCheckBoxText, Theme.Window);
        Require(enabledButtonContrast >= 4.5, themeName + ": enabled button contrast below 4.5:1");
        Require(disabledButtonContrast >= 4.5 && checkSurfaceContrast >= 4.5 && checkWindowContrast >= 4.5,
            themeName + ": disabled contrast below 4.5:1");
        Console.WriteLine(String.Format(CultureInfo.InvariantCulture,
            "PASS: {0} contrast enabled={1:F2}:1 disabledBtn={2:F2}:1 disabledCheck={3:F2}:1",
            themeName, enabledButtonContrast, disabledButtonContrast, Math.Min(checkSurfaceContrast, checkWindowContrast)));

        if (SystemInformation.HighContrast) return;
        using (var form = new Form())
        using (var button = new Button { Text = "Cancel", Enabled = false, Size = new Size(120, 32) })
        using (var pixels = new Bitmap(120, 32)) {
            form.Controls.Add(button);
            Theme.Attach(form);
            Require(button.FlatAppearance.BorderSize >= 1, themeName + ": button border size must be >= 1");
            Require(button.BackColor.ToArgb() == Theme.EnabledButtonFill.ToArgb(), themeName + ": button BackColor must match EnabledButtonFill");
            button.DrawToBitmap(pixels, button.ClientRectangle);
            Require(pixels.GetPixel(0, 0).ToArgb() == Theme.DisabledButtonBorder.ToArgb() &&
                    pixels.GetPixel(0, 0).ToArgb() != Theme.Window.ToArgb(), themeName + ": disabled border must be visible");
            Require(pixels.GetPixel(2, 2).ToArgb() == Theme.DisabledButtonFill.ToArgb(), themeName + ": disabled fill must be painted");
            var disabledColors = Enumerable.Range(0, pixels.Width).SelectMany(x =>
                Enumerable.Range(0, pixels.Height).Select(y => pixels.GetPixel(x, y)));
            Require(disabledColors.Any(c => c.ToArgb() == Theme.DisabledButtonText.ToArgb()), themeName + ": disabled caption must be painted");

            button.Enabled = true;
            button.DrawToBitmap(pixels, button.ClientRectangle);
            Require(pixels.GetPixel(0, 0).ToArgb() == Theme.EnabledButtonBorder.ToArgb() &&
                    pixels.GetPixel(0, 0).ToArgb() != Theme.Window.ToArgb(), themeName + ": enabled border must be visible");
            Require(pixels.GetPixel(2, 2).ToArgb() == Theme.EnabledButtonFill.ToArgb(), themeName + ": enabling restores regular fill");
            Console.WriteLine("PASS: " + themeName + " offscreen disabled/enabled button border & fill");
        }
        using (var form = new Form())
        using (var check = new CheckBox { Text = "H.264 only", Checked = true, Enabled = false, Size = new Size(130, 30) })
        using (var pixels = new Bitmap(130, 30)) {
            form.Controls.Add(check);
            Theme.Attach(form);
            check.DrawToBitmap(pixels, check.ClientRectangle);
            Require(Enumerable.Range(20, 100).Any(x => Enumerable.Range(0, 30).Any(y =>
                pixels.GetPixel(x, y).ToArgb() == Theme.DisabledCheckBoxText.ToArgb())), themeName + ": disabled checkbox caption must be painted");
            Console.WriteLine("PASS: " + themeName + " offscreen disabled checkbox caption");
        }
    }

    static void VerifyAutoScaleContract() {
        var forms = new Form[] {
            new MainForm(),
            new ChannelsForm(new Settings()),
            new EqualizerForm(new EqualizerSettings(), _ => Task.CompletedTask),
            new GoogleAccountForm(new Settings()),
            new VideoSettingsForm(new Settings(), 1.0)
        };
        foreach (var form in forms) {
            try {
                Require(!form.IsHandleCreated, form.GetType().Name + " must remain hidden");
                Require(form.AutoScaleMode == AutoScaleMode.Dpi, form.GetType().Name + " AutoScaleMode must be Dpi");
                Require(form.AutoScaleDimensions.Width >= 96F && form.AutoScaleDimensions.Height >= 96F,
                    form.GetType().Name + " AutoScaleDimensions must be initialized (>=96F)");
                Require(form.AutoScaleDimensions == form.CurrentAutoScaleDimensions,
                    form.GetType().Name + " AutoScaleDimensions must match CurrentAutoScaleDimensions");
            } finally {
                form.Dispose();
            }
        }
        Console.WriteLine("PASS: AutoScaleDimensions & Dpi mode contract on MainForm + 4 secondary Forms");
    }

    static void VerifyVideoSettingsProfileLayout() {
        foreach (string theme in new[] { "light", "dark" }) {
            foreach (string lang in new[] { "en", "uk", "ru" }) {
                Theme.Set(theme);
                L.Set(lang);
                using (var form = new VideoSettingsForm(new Settings(), 1.0)) {
                    Require(!form.IsHandleCreated, "VideoSettingsForm must remain hidden (" + lang + "/" + theme + ")");
                    Require(form.AutoScaleMode == AutoScaleMode.Dpi, "VideoSettingsForm AutoScaleMode must be Dpi");
                    var flow = form.Controls.OfType<FlowLayoutPanel>().First();
                    int maxContentWidth = 610;
                    foreach (Control c in flow.Controls) {
                        Require(c.Width <= maxContentWidth + 16, "VideoSettingsForm control exceeds panel width: " + c.GetType().Name + " width=" + c.Width + " (" + lang + "/" + theme + ")");
                    }
                    Require(flow.Controls.OfType<ComboBox>().Any(c => c.Items.Count == 4), "VideoSettingsForm missing 4-item Resource profile ComboBox");
                    Require(flow.Controls.OfType<ComboBox>().Any(c => c.Items.Count == 3 && c.Width == 350), "VideoSettingsForm missing FeedPreset ComboBox");
                    Require(flow.Controls.OfType<CheckBox>().Any(c => c.Text == L.T("Prepare selected and upcoming videos")), "VideoSettingsForm missing PreloadNext CheckBox");
                    Require(flow.Controls.OfType<BufferEditor>().Any(), "VideoSettingsForm missing BufferEditor");
                }
            }
        }
        Theme.Set("light");
        L.Set("en");
        Console.WriteLine("PASS: VideoSettingsForm Resource profile layout fits cleanly across EN/UK/RU x light/dark");
    }

    static T Field<T>(MainForm form, string name) {
        return (T)typeof(MainForm).GetField(name, BindingFlags.Instance | BindingFlags.NonPublic).GetValue(form);
    }

    // Control.Visible includes parent visibility. Read the local WinForms visibility flag
    // so the same layout checks run with the top-level form hidden.
    static readonly MethodInfo GetState = typeof(Control).GetMethod("GetState", BindingFlags.Instance | BindingFlags.NonPublic);
    static bool LocallyVisible(Control control) { return (bool)GetState.Invoke(control, new object[] { 2 }); }

    static void VerifyGroup(Control group, bool allowVerticalScroll = false) {
        var scrollable = group as ScrollableControl;
        int style = GetWindowLong(group.Handle, -16);
        Require((style & 0x00100000) == 0, "horizontal scrollbar in " + group.Name);
        if (!allowVerticalScroll) {
            Require((scrollable == null || !scrollable.AutoScroll) && (style & 0x00300000) == 0,
                    "extra scrollbar in " + group.Name);
        }
        var children = group.Controls.Cast<Control>().Where(LocallyVisible).ToArray();
        Require(children.Length > 0, "no layout children in " + group.Name);
        foreach (Control child in children) {
            string label = child.Name + "[" + child.GetType().Name + "] '" + child.Text + "' " + child.Bounds + " in " + group.Name + " " + group.ClientRectangle;
            bool inBounds = allowVerticalScroll
                ? (child.Left >= group.ClientRectangle.Left && child.Right <= group.ClientRectangle.Right)
                : group.ClientRectangle.Contains(child.Bounds);
            Require(child.Width > 0 && child.Height > 0 && inBounds, "clipped " + label);
            Require(!children.Any(other => other != child && child.Bounds.IntersectsWith(other.Bounds)), "overlap: " + label);
            if (child is Button) {
                var size = TextRenderer.MeasureText(child.Text, child.Font);
                Require(size.Width <= child.ClientSize.Width - child.Padding.Horizontal, "clipped button width: " + label);
                Require(size.Height + 4 <= child.ClientSize.Height - child.Padding.Vertical, "clipped button height (<4px clearance): " + label);
            }
            var combo = child as ComboBox;
            if (combo != null) {
                int maxItemWidth = 0;
                foreach (object item in combo.Items) {
                    string text = combo.GetItemText(item);
                    if (text.Length > 0) maxItemWidth = Math.Max(maxItemWidth, TextRenderer.MeasureText(text, combo.Font).Width);
                }
                Require(combo.Width >= maxItemWidth + SystemInformation.VerticalScrollBarWidth + 8,
                    "truncated ComboBox " + combo.Name + " (" + combo.Width + " < " + (maxItemWidth + SystemInformation.VerticalScrollBarWidth + 8) + ")");
            }
        }
    }

    static int VerifyLayout(string language, string theme, float controlScale, float fontScale, int formWidth, int formHeight) {
        Json.Save(Path.Combine(Paths.Data, "settings.json"), new Settings { Language = language, Theme = theme });
        using (var form = new MainForm()) {
            form.AutoScaleMode = AutoScaleMode.None;
            var brand = Field<Label>(form, "brand");
            var brandMark = Field<PictureBox>(form, "brandMark");
            var feedTitle = Field<Label>(form, "feedTitle");
            var search = Field<TextBox>(form, "search");
            var customFonts = new List<Font>();
            try {
                if (controlScale != 1f) form.Scale(new SizeF(controlScale, controlScale));
                if (fontScale != 1f) {
                    foreach (Control c in new Control[] { brand, feedTitle, search }) {
                        var scaledFont = new Font(c.Font.FontFamily, c.Font.Size * fontScale, c.Font.Style);
                        customFonts.Add(scaledFont);
                        c.Font = scaledFont;
                    }
                    var formFont = new Font(form.Font.FontFamily, form.Font.Size * fontScale, form.Font.Style);
                    customFonts.Add(formFont);
                    form.Font = formFont;
                }
                form.Size = new Size(formWidth, formHeight);
                Field<ComboBox>(form, "channelFilter").Visible = true;
                Field<Label>(form, "accountLabel").Text = L.T("Saved YouTube session");
                form.PerformLayout();
                Require(!form.IsHandleCreated, "layout probe must keep the form hidden");

                MinMaxUnlock unlock = null;
                if (form.Width < formWidth || form.Height < formHeight) {
                    int clampedW = form.Width, clampedH = form.Height;
                    unlock = new MinMaxUnlock(form, formWidth, formHeight);
                    form.PerformLayout();
                    Console.WriteLine("INFO: virtual monitor clamped " + formWidth + "x" + formHeight +
                        " to " + clampedW + "x" + clampedH + " (MaxWindowTrackSize=" +
                        SystemInformation.MaxWindowTrackSize.Width + "x" + SystemInformation.MaxWindowTrackSize.Height +
                        "); unlocked to " + form.Width + "x" + form.Height);
                    Require(!form.Visible, "layout probe must keep the form hidden after unlock");
                    Require(form.Width == formWidth && form.Height == formHeight,
                        "failed to unlock form size from " + clampedW + "x" + clampedH + " to " + formWidth + "x" + formHeight +
                        " (actual=" + form.Width + "x" + form.Height + ")");
                }
                using (unlock) {

                var shell = Field<TableLayoutPanel>(form, "shell");
                var top = Field<TableLayoutPanel>(form, "top");
                var main = Field<TableLayoutPanel>(form, "mainLayout");
                var sidebar = Field<Panel>(form, "sidebar");
                var nav = Field<FlowLayoutPanel>(form, "nav");
                var views = Field<FlowLayoutPanel>(form, "views");
                var decode = Field<FlowLayoutPanel>(form, "row2");
                var miniPlayer = Field<MiniPlayerBar>(form, "miniPlayer");
                var statusBar = Field<TableLayoutPanel>(form, "statusBar");
                var cancel = Field<Button>(form, "cancel");
                var consoleToggle = Field<Button>(form, "consoleToggle");
                var log = Field<TextBox>(form, "log");
                var videoHost = Field<Panel>(form, "videoHost");

                Require(!LocallyVisible(log) && log.Height == 0, "console must start collapsed at 0px");
                Require(!LocallyVisible(miniPlayer) && miniPlayer.Height == 0 && main.RowStyles[5].Height == 0, "miniPlayer must start collapsed at 0px");
                Require(!LocallyVisible(cancel) && LocallyVisible(consoleToggle), "cancel must hide when idle while console toggle remains visible");
                Require(statusBar.Controls.OfType<Label>().Count() == 1, "statusBar must hold only a single status label (no duplicate Done)");
                Require(brand.Left - brandMark.Right <= (int)Math.Ceiling(10 * controlScale), "brand header gap should remain tight");

                // Compact 4-group 1-column sidebar checks
                Require(!nav.Controls.OfType<TableLayoutPanel>().Any(), "sidebar must use 1-column layout without 2-column pair tables");
                var navButtons = nav.Controls.OfType<Button>().ToArray();
                var navHeaders = nav.Controls.OfType<Label>().Where(l => (l.Tag as string) == "nav-header").ToArray();
                Require(navButtons.Length == 15 && navHeaders.Length == 4 && nav.Controls.OfType<Panel>().Count(p => (p.Tag as string) == "divider") == 3,
                    "sidebar must contain 15 actions in 4 sections (4 nav-header labels + 3 dividers)");
                int expectedW = navButtons[0].Width;
                Require(navButtons.All(b => b.Width == expectedW && ((b.Tag as string) == "nav" || (b.Tag as string) == "nav-active")),
                    "all 1-column sidebar items must have uniform width and nav tag");
                Require(navButtons.Count(b => (b.Tag as string) == "nav-active") == 1,
                    "sidebar must highlight exactly one active feed destination");
                Require(navHeaders.All(h => Object.ReferenceEquals(h.Font, navHeaders[0].Font) && h.ForeColor.ToArgb() == Theme.DisabledButtonText.ToArgb() && h.Width == expectedW),
                    "all 4 nav-header labels must share one cached Font instance and Theme.DisabledButtonText color");
                foreach (Label hdr in navHeaders) {
                    var hsz = TextRenderer.MeasureText(hdr.Text, hdr.Font);
                    Require(hsz.Width <= hdr.ClientSize.Width - hdr.Padding.Horizontal && hsz.Height <= hdr.ClientSize.Height - hdr.Padding.Vertical,
                        "clipped nav-header label '" + hdr.Text + "': text=" + hsz + " client=" + hdr.ClientSize);
                }

                foreach (Control group in new Control[] {
                    shell, top, Field<TableLayoutPanel>(form, "brandHeader"), main, main.GetControlFromPosition(0, 0), main.GetControlFromPosition(0, 1), main.GetControlFromPosition(0, 2),
                    decode, sidebar, statusBar
                })
                    VerifyGroup(group, false);
                VerifyGroup(nav, true);

                Require(brand.BackColor.ToArgb() == Theme.Window.ToArgb() && brand.ForeColor.ToArgb() == Theme.Text.ToArgb(),
                    "brand label must use sidebar Window/Text colors instead of red fill");

                Require(feedTitle.Parent.Bottom <= views.Top && feedTitle.Bottom <= feedTitle.Parent.Height, "header overlaps views row: header bottom=" + feedTitle.Parent.Bottom + " views.Top=" + views.Top);
                foreach (Label lbl in new[] { feedTitle, brand }) {
                    var sz = TextRenderer.MeasureText(lbl.Text, lbl.Font);
                    Require(sz.Height <= lbl.ClientSize.Height, "vertical label clip on " + lbl.Text + ": text=" + sz.Height + " client=" + lbl.ClientSize.Height);
                }

                int row2Needed = decode.Controls.Cast<Control>().Sum(c => c.Width + c.Margin.Horizontal);
                Require(decode.Controls.Cast<Control>().Max(c => c.Top) < decode.Controls.Cast<Control>().Min(c => c.Bottom),
                        "decoder/renderer row wrapped (" + language + ", " + controlScale + "/" + fontScale +
                        ", form=" + form.Width + "/" + formWidth + ", row2Client=" + decode.ClientSize.Width +
                        ", row2Needed=" + row2Needed + ")");
                Require(videoHost.Height >= 20, "collapsed video viewport");

                // Verify console toggle expand -> collapse restores exact videoHost height
                int collapsedVideoH = videoHost.Height;
                var toggleMethod = typeof(MainForm).GetMethod("ToggleConsole", BindingFlags.Instance | BindingFlags.NonPublic);
                toggleMethod.Invoke(form, null);
                Require(LocallyVisible(log) && log.Height >= 90 && videoHost.Height < collapsedVideoH,
                    "expanding console must show log (>=90px) and reduce videoHost height cleanly");
                toggleMethod.Invoke(form, null);
                Require(!LocallyVisible(log) && log.Height == 0 && videoHost.Height == collapsedVideoH,
                    "collapsing console must restore log to 0px and exact original videoHost height");

                // Verify MiniPlayerBar active states (Audio-only & Video) and 0px idle collapse restore
                var setMiniVisible = typeof(MainForm).GetMethod("SetMiniPlayerVisible", BindingFlags.Instance | BindingFlags.NonPublic);
                var videoSwitchBtn = miniPlayer.Controls.Find("MiniPlayerVideo", false).Single();
                var focusBtn = miniPlayer.Controls.Find("MiniPlayerFocus", false).Single();
                var onTopCheck = miniPlayer.Controls.Find("MiniPlayerOnTop", false).Single();

                setMiniVisible.Invoke(form, new object[] { true });
                using (var dummyThumb = new Bitmap(64, 36)) {
                    miniPlayer.SetTrack("dQw4w9WgXcQ", new string('W', 120), "Channel Name", true, false, new Bitmap(dummyThumb));
                    Require(LocallyVisible(miniPlayer) && miniPlayer.Height >= 50 && main.RowStyles[5].Height > 0 && videoHost.Height < collapsedVideoH,
                        "activating audio mini-player must expand row 5 cleanly");
                    Require(LocallyVisible(videoSwitchBtn) && !LocallyVisible(focusBtn) && !LocallyVisible(onTopCheck),
                        "audio mode must show Video switch button and hide Player/On top controls");
                    VerifyGroup(miniPlayer, false);

                    miniPlayer.SetTrack("dQw4w9WgXcQ", new string('W', 120), "Channel Name", false, false, new Bitmap(dummyThumb));
                    Require(!LocallyVisible(videoSwitchBtn) && LocallyVisible(focusBtn) && LocallyVisible(onTopCheck),
                        "video mode must show Player/On top controls and hide Video switch button");
                    VerifyGroup(miniPlayer, false);
                }

                setMiniVisible.Invoke(form, new object[] { false });
                Require(!LocallyVisible(miniPlayer) && miniPlayer.Height == 0 && main.RowStyles[5].Height == 0 && videoHost.Height == collapsedVideoH,
                    "collapsing miniPlayer must restore row 5 to 0px and exact original videoHost height");

                return navButtons[0].Height;
                }
            } finally {
                foreach (var f in customFonts) f.Dispose();
            }
        }
    }

    static void VerifyBranding() {
        string repoRoot = Path.GetDirectoryName(typeof(MainForm).Assembly.Location);
        string icoPath = Path.Combine(repoRoot, "icons", "lowtube.ico");
        Require(File.Exists(icoPath), "icons/lowtube.ico must exist");
        byte[] icoBytes = File.ReadAllBytes(icoPath);
        Require(icoBytes.Length > 6 && BitConverter.ToUInt16(icoBytes, 0) == 0 && BitConverter.ToUInt16(icoBytes, 2) == 1,
            "icons/lowtube.ico header invalid");
        int count = BitConverter.ToUInt16(icoBytes, 4);
        var sizes = new HashSet<int>();
        for (int i = 0; i < count; i++) {
            int entryOff = 6 + i * 16;
            int w = icoBytes[entryOff] == 0 ? 256 : icoBytes[entryOff];
            sizes.Add(w);
            if (w == 256) {
                int imgOff = (int)BitConverter.ToUInt32(icoBytes, entryOff + 12);
                Require(icoBytes[imgOff] == 0x89 && icoBytes[imgOff + 1] == 0x50 && icoBytes[imgOff + 2] == 0x4E && icoBytes[imgOff + 3] == 0x47,
                    "256x256 entry must use PNG payload");
            }
        }
        foreach (int expected in new[] { 16, 24, 32, 48, 256 }) {
            Require(sizes.Contains(expected), "icons/lowtube.ico missing size " + expected);
            using (var sub = new Icon(icoPath, expected, expected)) {
                Require(sub.Width > 0 && sub.Height > 0, "Icon failed to load for size " + expected);
            }
        }
        using (var ico = new Icon(icoPath)) { Require(ico.Width > 0 && ico.Height > 0, "default lowtube.ico load"); }

        var names = typeof(MainForm).Assembly.GetManifestResourceNames();
        Require(names.Contains("LowTube.lowtube.ico") && names.Contains("LowTube.lowtube-mark.png"),
            "LowTube.exe must embed LowTube.lowtube.ico and LowTube.lowtube-mark.png");
        using (var assoc = Icon.ExtractAssociatedIcon(typeof(MainForm).Assembly.Location)) {
            Require(assoc != null && assoc.Width > 0 && assoc.Height > 0, "LowTube.exe Win32 icon extraction");
        }

        var brandAssets = typeof(MainForm).Assembly.GetType("LowTube.BrandAssets");
        var tintMethod = brandAssets.GetMethod("CreateTintedMark", BindingFlags.NonPublic | BindingFlags.Static);
        Theme.Set("dark");
        Color darkFg = Theme.Text;
        Theme.Set("light");
        Color lightFg = Theme.Text;
        using (var darkBmp = (Bitmap)tintMethod.Invoke(null, new object[] { darkFg, 28 }))
        using (var lightBmp = (Bitmap)tintMethod.Invoke(null, new object[] { lightFg, 28 })) {
            Require(darkBmp != null && lightBmp != null && darkBmp.Width == 28 && lightBmp.Width == 28, "CreateTintedMark dimensions");
            Require(darkBmp.GetPixel(0, 0).A == 0 && lightBmp.GetPixel(0, 0).A == 0, "CreateTintedMark preserves transparent corners");
            Color darkCore = Color.Empty, lightCore = Color.Empty;
            for (int y = 0; y < 28 && (darkCore.IsEmpty || lightCore.IsEmpty); y++) {
                for (int x = 0; x < 28; x++) {
                    Color dp = darkBmp.GetPixel(x, y);
                    if (darkCore.IsEmpty && dp.A >= 250) darkCore = dp;
                    Color lp = lightBmp.GetPixel(x, y);
                    if (lightCore.IsEmpty && lp.A >= 250) lightCore = lp;
                }
            }
            Require(!darkCore.IsEmpty && !lightCore.IsEmpty && darkCore.ToArgb() != lightCore.ToArgb(), "dark and light tinted marks must differ");
            Require(Math.Abs(darkCore.R - darkFg.R) <= 2 && Math.Abs(lightCore.R - lightFg.R) <= 2,
                "tinted mark RGB matches theme foreground (dark=" + darkCore + ", light=" + lightCore + ")");
        }

        using (var f = new Form()) {
            Ui.Attach(f);
            Ui.Attach(f);
            Require(f.Icon != null && f.Icon.Handle != IntPtr.Zero, "Ui.Attach(form) twice remains idempotent with valid icon");
        }
        Console.WriteLine("PASS: ico directory (16,24,32,48,256), embedded resources, Win32 icon, theme tinting, idempotent Ui.Attach");
    }

    static void VerifyAvatarCacheAndMonogram() {
        Bitmap b1 = new Bitmap(16, 16);
        Bitmap b2 = new Bitmap(16, 16);
        Bitmap b3 = new Bitmap(16, 16);
        using (var cache = new ChannelAvatarCache(2)) {
            cache.Put("u1", b1);
            cache.Put("u2", b2);
            Require(Object.ReferenceEquals(cache.Get("u1"), b1), "MRU Get returns b1 and promotes u1");
            cache.Put("u3", b3);
            Require(cache.Count == 2 && cache.Get("u2") == null && Object.ReferenceEquals(cache.Get("u1"), b1),
                "LRU eviction must evict least-recently-used u2 while keeping promoted u1");
            bool disposedEvicted = false;
            try { int unused = b2.Width; } catch (ArgumentException) { disposedEvicted = true; }
            Require(disposedEvicted, "LRU eviction must dispose evicted Bitmap deterministically");
        }
        bool disposedOnDispose = false;
        try { int unused = b1.Width; } catch (ArgumentException) { disposedOnDispose = true; }
        Require(disposedOnDispose, "ChannelAvatarCache.Dispose must dispose retained Bitmaps");

        using (var m1 = ChannelAvatarCache.CreateMonogramBitmap("Alpha Channel", 32))
        using (var m2 = ChannelAvatarCache.CreateMonogramBitmap("Alpha Channel", 32)) {
            Require(m1 != null && m1.Width == 32 && m1.Height == 32, "monogram dimensions");
            Require(m1.GetPixel(0, 0).A == 0, "monogram corners remain transparent");
            Require(m1.GetPixel(16, 16).ToArgb() == m2.GetPixel(16, 16).ToArgb(), "monogram fill color is deterministic");
        }
        Console.WriteLine("PASS: ChannelAvatarCache bounded LRU eviction + Dispose + deterministic monogram fallback");
    }

    static void VerifyCardsAndContextMenu() {
        L.Set("en");
        var normalVideo = new Video { Id = "dQw4w9WgXcQ", Title = "Normal Test Video", Channel = "Test Channel", ChannelId = "UCabcdefghijklmnopqrstuv", Duration = "04:15", Date = "2 days ago", Url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ" };
        var noChannelVideo = new Video { Id = "aaaaaaaaaaa", Title = "No Channel Video", Channel = "", Duration = "01:00", Url = "https://www.youtube.com/watch?v=aaaaaaaaaaa" };
        var playlistVideo = new Video { Id = "PL1234567890", Title = "Playlist Entry", Channel = "Playlist Channel", ChannelUrl = "/@playlistCreator", Kind = "playlist", Url = "https://www.youtube.com/playlist?list=PL1234567890" };

        foreach (float fontPt in new[] { 9f, 13.5f }) {
            using (var font = new Font("Segoe UI", fontPt))
            using (var grid = new VideoGrid { Size = new Size(920, 620), Font = font }) {
                Require(grid.Controls.Count == 0, "VideoGrid must create zero child WinForms controls");
                grid.SetVideos(new[] { normalVideo, playlistVideo, noChannelVideo });

                var quick = grid.QuickActionBounds(0);
                var badge = grid.DurationBadgeBounds(0);
                var avatarRect = grid.AvatarBounds(0);
                var titleRect = grid.TitleBounds(0);
                var chRect = grid.ChannelNameBounds(0);
                Require(!badge.IsEmpty, "duration badge bounds must exist on normal video card");
                Require(!titleRect.IsEmpty && titleRect.Height >= font.Height * 2 && titleRect.Height < font.Height * 3,
                    "title bounds must fit 2 full lines cleanly (<3 lines) at " + fontPt + "pt");
                Require(!avatarRect.IsEmpty && !chRect.IsEmpty && !avatarRect.IntersectsWith(chRect),
                    "channel avatar and name bounds must exist and not overlap at " + fontPt + "pt");
                Require(!titleRect.IntersectsWith(avatarRect) && !titleRect.IntersectsWith(chRect),
                    "title bounds must not overlap channel avatar or channel name at " + fontPt + "pt");
                Require(avatarRect.Top > badge.Bottom && chRect.Top > badge.Bottom && !avatarRect.IntersectsWith(badge) && !chRect.IntersectsWith(badge),
                    "channel avatar/name must sit cleanly below thumbnail & duration badge at " + fontPt + "pt");

                for (int a = 0; a < 3; a++) {
                    Require(!quick[a].IsEmpty, "quick action " + a + " bounds must exist at " + fontPt + "pt");
                    Require(!quick[a].IntersectsWith(badge), "quick action " + a + " must not overlap duration badge");
                    Require(!quick[a].IntersectsWith(avatarRect) && !quick[a].IntersectsWith(chRect),
                        "quick action " + a + " must not overlap channel avatar/name");
                    for (int b = a + 1; b < 3; b++) {
                        Require(!quick[a].IntersectsWith(quick[b]), "quick actions must not overlap each other");
                    }
                    int hitCard;
                    var center = new Point(quick[a].X + quick[a].Width / 2, quick[a].Y + quick[a].Height / 2);
                    Require(grid.HitTestQuickAction(center, out hitCard) == a && hitCard == 0,
                        "HitTestQuickAction must resolve action " + a + " on card 0 at " + fontPt + "pt");
                }

                int chanCard;
                var avCenter = new Point(avatarRect.X + avatarRect.Width / 2, avatarRect.Y + avatarRect.Height / 2);
                var chCenter = new Point(chRect.X + chRect.Width / 2, chRect.Y + chRect.Height / 2);
                Require(grid.HitTestChannel(avCenter, out chanCard) && chanCard == 0, "HitTestChannel hits avatar at " + fontPt + "pt");
                Require(grid.HitTestChannel(chCenter, out chanCard) && chanCard == 0, "HitTestChannel hits channel name at " + fontPt + "pt");

                var noChTitle = grid.TitleBounds(2);
                Require(grid.AvatarBounds(2).IsEmpty && grid.ChannelNameBounds(2).IsEmpty,
                    "channel-page cards without channel metadata omit avatar and channel name bounds at " + fontPt + "pt");
                Require(!noChTitle.IsEmpty && noChTitle.Width > titleRect.Width,
                    "channel-page card title expands to full card width when avatar is hidden at " + fontPt + "pt");
                Require(!grid.HitTestChannel(new Point(noChTitle.X + 8, noChTitle.Y + 8), out chanCard),
                    "HitTestChannel returns false when video has no channel target");

                int activatedCount = 0;
                Video requestedChannelVideo = null;
                grid.Activated += delegate { activatedCount++; };
                grid.ChannelRequested += v => { requestedChannelVideo = v; };
                var onDown = typeof(VideoGrid).GetMethod("OnMouseDown", BindingFlags.Instance | BindingFlags.NonPublic);
                var onDbl = typeof(VideoGrid).GetMethod("OnMouseDoubleClick", BindingFlags.Instance | BindingFlags.NonPublic);
                onDown.Invoke(grid, new object[] { new MouseEventArgs(MouseButtons.Left, 1, avCenter.X, avCenter.Y, 0) });
                onDbl.Invoke(grid, new object[] { new MouseEventArgs(MouseButtons.Left, 2, avCenter.X, avCenter.Y, 0) });
                Require(requestedChannelVideo == normalVideo && activatedCount == 0,
                    "clicking channel avatar fires ChannelRequested without firing Activated");

                requestedChannelVideo = null;
                onDown.Invoke(grid, new object[] { new MouseEventArgs(MouseButtons.Left, 1, chCenter.X, chCenter.Y, 0) });
                onDbl.Invoke(grid, new object[] { new MouseEventArgs(MouseButtons.Left, 2, chCenter.X, chCenter.Y, 0) });
                Require(requestedChannelVideo == normalVideo && activatedCount == 0,
                    "clicking channel name fires ChannelRequested without firing Activated");

                var plQuick = grid.QuickActionBounds(1);
                Require(!plQuick[(int)VideoGrid.QuickAction.Audio].IsEmpty && !plQuick[(int)VideoGrid.QuickAction.Queue].IsEmpty && plQuick[(int)VideoGrid.QuickAction.Download].IsEmpty,
                    "playlist card shows Audio & Queue quick actions and omits single-file Download");
            }
        }
        Console.WriteLine("PASS: VideoGrid zero-child-control circular avatar/channel layout, hit-testing, and 100%/150% DPI isolation");

        using (var form = new MainForm()) {
            var buildMenu = typeof(MainForm).GetMethod("BuildVideoContextMenu", BindingFlags.Instance | BindingFlags.NonPublic);
            using (var menu = (ContextMenuStrip)buildMenu.Invoke(form, new object[] { normalVideo })) {
                var labels = menu.Items.OfType<ToolStripMenuItem>().Select(i => i.Text).ToList();
                foreach (string expected in new[] { "Play video", "Audio only", "Copy video URL", "Open in browser", "Add to queue", "Play next", "Open channel", "Download", "Subscribe locally", "Add to local playlist", "Clear watched progress" }) {
                    Require(labels.Contains(L.T(expected)), "video context menu missing item: " + expected);
                }
            }
            using (var plMenu = (ContextMenuStrip)buildMenu.Invoke(form, new object[] { playlistVideo })) {
                var labels = plMenu.Items.OfType<ToolStripMenuItem>().Select(i => i.Text).ToList();
                Require(labels.Contains(L.T("Browse playlist")) && labels.Contains(L.T("Add to queue")) && labels.Contains(L.T("Open channel")) && !labels.Contains(L.T("Download")),
                    "playlist context menu exposes Browse playlist + Add to queue + Open channel and omits single-file Download");
            }
            using (var noChMenu = (ContextMenuStrip)buildMenu.Invoke(form, new object[] { noChannelVideo })) {
                var labels = noChMenu.Items.OfType<ToolStripMenuItem>().Select(i => i.Text).ToList();
                Require(!labels.Contains(L.T("Open channel")), "context menu omits Open channel when channel target is missing");
            }
        }
        Console.WriteLine("PASS: Card/List context menu preserves all video, playlist, and Open channel actions");
    }

    static void VerifyMiniPlayerMath() {
        Require(MiniPlayerBar.ClampSeekRatio(-0.5) == 0.0, "ClampSeekRatio clamps negative");
        Require(MiniPlayerBar.ClampSeekRatio(1.5) == 1.0, "ClampSeekRatio clamps >1");
        Require(MiniPlayerBar.ClampSeekRatio(Double.NaN) == 0.0, "ClampSeekRatio handles NaN");
        Require(MiniPlayerBar.ClampSeekRatio(Double.PositiveInfinity) == 0.0, "ClampSeekRatio handles Infinity");
        Require(Math.Abs(MiniPlayerBar.ClampSeekRatio(0.42) - 0.42) < 1e-9, "ClampSeekRatio preserves valid ratio");

        Require(Math.Abs(MiniPlayerBar.SeekPositionFromRatio(0.5, 120.0) - 60.0) < 1e-9, "SeekPositionFromRatio normal");
        Require(MiniPlayerBar.SeekPositionFromRatio(0.5, 0.0) == 0.0, "SeekPositionFromRatio live duration 0");
        Require(MiniPlayerBar.SeekPositionFromRatio(0.5, -10.0) == 0.0, "SeekPositionFromRatio negative duration");
        Require(MiniPlayerBar.SeekPositionFromRatio(0.5, Double.NaN) == 0.0, "SeekPositionFromRatio NaN duration");

        Require(MiniPlayerBar.ClampVolume(-5) == 0, "ClampVolume clamps <0");
        Require(MiniPlayerBar.ClampVolume(45) == 45, "ClampVolume preserves valid volume");
        Require(MiniPlayerBar.ClampVolume(150) == 100, "ClampVolume clamps >100");
        Console.WriteLine("PASS: MiniPlayerBar seek ratio, live-stream zero duration, and volume clamping math");
    }

    [STAThread]
    static void Main() {
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);

        string profile = Path.Combine(Path.GetTempPath(), "LowTube layout " + Guid.NewGuid().ToString("N"));
        typeof(Paths).GetField("Data").SetValue(null, profile);
        Require(Paths.Data == profile, "layout probe requires a disposable profile");
        Directory.CreateDirectory(profile);
        try {
            VerifyBranding();
            VerifyPalette("dark");
            VerifyPalette("light");
            VerifyAutoScaleContract();
            VerifyVideoSettingsProfileLayout();
            VerifyMiniPlayerMath();
            VerifyAvatarCacheAndMonogram();
            VerifyCardsAndContextMenu();

            int layoutCases = 0;
            foreach (string theme in new[] { "light", "dark" }) {
                foreach (string language in new[] { "en", "uk", "ru" }) {
                    int baseNavH = VerifyLayout(language, theme, 1.0f, 1.0f, 960, 640);
                    int nav125H = VerifyLayout(language, theme, 1.25f, 1.25f, 960, 640);
                    Require(nav125H < baseNavH * 1.5, "double-scaled nav height detected: base=" + baseNavH + " at125=" + nav125H);
                    VerifyLayout(language, theme, 1.5f, 1.5f, 1440, 960);
                    VerifyLayout(language, theme, 1.0f, 1.25f, 960, 640);
                    layoutCases += 4;
                }
            }
            foreach (string language in new[] { "en", "uk", "ru" }) {
                VerifyLayout(language, "dark", 1.25f, 1.25f, 1280, 720);
                layoutCases++;
            }
            Console.WriteLine("PASS: " + layoutCases + " layout matrix cases (en/uk/ru x light/dark x 100%/125%/150%/font-only-125% + 1280x720): zero clipping, zero overlap, zero horizontal sidebar scroll");
        } finally { Directory.Delete(profile, true); }
    }
}
