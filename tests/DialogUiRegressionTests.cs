using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

// Shows real LowTube windows on a separate desktop, so nothing appears on the user's screen or takes the focus.
static class DialogUiRegressionTests {
    const BindingFlags Hidden = BindingFlags.Instance | BindingFlags.NonPublic;
    const int WM_KEYDOWN = 0x0100, WM_MOUSEWHEEL = 0x020A;

    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)] static extern IntPtr CreateDesktop(string name, IntPtr device, IntPtr mode, int flags, uint access, IntPtr security);
    [DllImport("user32.dll", SetLastError = true)] static extern bool SetThreadDesktop(IntPtr desktop);
    [DllImport("user32.dll")] static extern bool CloseDesktop(IntPtr desktop);
    [DllImport("user32.dll")] static extern IntPtr SendMessage(IntPtr window, int message, IntPtr wParam, IntPtr lParam);

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        Console.WriteLine("PASS: " + name);
    }

    static T Field<T>(object owner, string name) { return (T)owner.GetType().GetField(name, Hidden).GetValue(owner); }
    static void Set(MainForm form, string name, object value) { typeof(MainForm).GetField(name, Hidden).SetValue(form, value); }
    static object Call(MainForm form, string name, params object[] args) { return typeof(MainForm).GetMethod(name, Hidden).Invoke(form, args); }
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern IntPtr FindWindow(string type, string title);
    [DllImport("user32.dll")] static extern IntPtr GetDlgItem(IntPtr dialog, int id);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr window, System.Text.StringBuilder text, int size);
    [DllImport("user32.dll")] static extern bool PostMessage(IntPtr window, int message, IntPtr wParam, IntPtr lParam);
    // Presses OK in the message box that the action opens on this desktop and returns its text.
    static string MessageOf(string title, Action open) {
        var text = new System.Text.StringBuilder(4096);
        using (var timer = new System.Windows.Forms.Timer { Interval = 50 }) {
            timer.Tick += delegate {
                var box = FindWindow("#32770", title);
                if (box == IntPtr.Zero) return;
                timer.Stop();
                GetWindowText(GetDlgItem(box, 0xFFFF), text, text.Capacity);
                PostMessage(box, 0x0010, IntPtr.Zero, IntPtr.Zero); // WM_CLOSE
            };
            timer.Start();
            open();
        }
        return text.ToString();
    }

    static IEnumerable<Control> All(Control parent) { return parent.Controls.Cast<Control>().SelectMany(c => new[] { c }.Concat(All(c))); }
    static Button Button(Form form, string key) { return All(form).OfType<Button>().Single(b => b.Text == L.T(key)); }

    static MainForm Create(Settings settings) {
        Json.Save(Path.Combine(Paths.Data, "settings.json"), settings);
        return new MainForm();
    }

    static void WaitFor(Func<bool> done, string what) {
        var limit = DateTime.UtcNow.AddSeconds(20);
        while (!done()) {
            if (DateTime.UtcNow > limit) throw new Exception("FAIL: timed out: " + what);
            Application.DoEvents();
            Thread.Sleep(5);
        }
    }

    // Runs a method that opens a modal window, inspects the window and closes it.
    static void Modal(Action open, Action<Form> inspect) {
        var before = Application.OpenForms.Cast<Form>().ToList();
        Exception failure = null;
        bool shown = false;
        using (var timer = new System.Windows.Forms.Timer { Interval = 50 }) {
            timer.Tick += delegate {
                var dialog = Application.OpenForms.Cast<Form>().FirstOrDefault(f => !before.Contains(f) && f.Visible);
                if (dialog == null) return;
                timer.Stop();
                shown = true;
                try { inspect(dialog); } catch (Exception e) { failure = e; }
                dialog.Close();
            };
            timer.Start();
            open();
        }
        if (failure != null) throw new Exception(failure.Message, failure);
        if (!shown) throw new Exception("FAIL: no window was opened");
    }

    static void ExternalTextKeepsAmpersands() {
        Action<Label> check = delegate(Label label) {
            string name = label.Name.Length > 0 ? label.Name : label.FindForm().GetType().Name + " '" + label.Text + "'";
            label.Text = "R&B";
            int full = label.PreferredWidth;
            label.Text = "RB";
            Check(full > label.PreferredWidth, "the ampersand is drawn: " + name);
        };
        using (var form = Create(new Settings { Language = "en" })) {
            check(Field<Label>(form, "feedTitle"));
            check(Field<Label>(form, "status"));
            var player = Field<MiniPlayerBar>(form, "miniPlayer");
            check(Field<Label>(player, "titleLabel"));
            check(Field<Label>(player, "channelLabel"));
        }
        using (var form = new DownloadForm(new Settings(), new Dictionary<string, object> { { "title", "Q&A" } }))
            check(All(form).OfType<Label>().Single(l => l.Text == "Q&A"));
        using (var form = new ChannelsForm(new Settings())) check(Field<Label>(form, "status"));
        using (var form = new EqualizerForm(new EqualizerSettings(), _ => Task.FromResult(0))) check(Field<Label>(form, "result"));
        using (var form = new AccountForm(new Settings()))
            check(All(form).OfType<Label>().Single(l => l.Text == L.T("The browser can be closed after a successful import.")));

        // Lists of playlist and channel names are drawn by the theme.
        using (var form = new Form())
        using (var combo = new ComboBox { DropDownStyle = ComboBoxStyle.DropDownList }) {
            combo.Items.AddRange(new object[] { "R&B", "RB" });
            form.Controls.Add(combo);
            Theme.Attach(form);
            Func<int, int> end = delegate(int item) {
                using (var pixels = new Bitmap(100, 20)) using (var graphics = Graphics.FromImage(pixels)) {
                    typeof(ComboBox).GetMethod("OnDrawItem", Hidden).Invoke(combo, new object[] {
                        new DrawItemEventArgs(graphics, combo.Font, new Rectangle(0, 0, 100, 20), item, DrawItemState.NoFocusRect) });
                    return Enumerable.Range(0, 100).Last(x => Enumerable.Range(0, 20).Any(y => pixels.GetPixel(x, y).ToArgb() != Theme.Surface.ToArgb()));
                }
            };
            Check(end(0) > end(1), "the ampersand is drawn in a list of names");
        }
    }

    static void FeatureWindowsFollowTheTheme() {
        using (var form = Create(new Settings { Language = "en", Theme = "dark" })) {
            Field<List<LocalPlaylist>>(form, "localPlaylists").Add(new LocalPlaylist { Name = "Mix" });
            Action<Form> check = delegate(Form window) {
                var plain = All(window).Where(c => c.BackColor != (c is TextBoxBase || c is NumericUpDown || c is ListControl || c is ListView ? Theme.Surface : c is Button ? Theme.EnabledButtonFill : Theme.Window) &&
                    !(c.Parent is NumericUpDown)).Select(c => c.GetType().Name + " " + c.BackColor).ToList();
                Check(plain.Count == 0 && All(window).OfType<ListView>().All(l => l.OwnerDraw), window.Text + " is dark" + String.Concat(plain.Select(x => ", but " + x)));
            };
            foreach (var window in new[] { "OpenQueue:queueWindow", "OpenDownloads:downloadsWindow", "OpenLocalPlaylists:localPlaylistWindow", "OpenPlaybackStatus:playbackWindow" }) {
                var names = window.Split(':');
                Call(form, names[0]);
                var opened = Field<Form>(form, names[1]);
                check(opened);
                opened.Close();
            }
            Modal(() => Call(form, "ChooseLocalPlaylist", new Video { Title = "Video" }), check);

            // The queue list creates its rows on demand and is now drawn by the theme.
            Field<List<WatchEntry>>(form, "watchQueue").Add(new WatchEntry { Video = new Video { Title = "Queued video" } });
            Call(form, "OpenQueue");
            var list = Field<ListView>(form, "queueList");
            using (var pixels = new Bitmap(list.Width, list.Height)) {
                list.DrawToBitmap(pixels, new Rectangle(Point.Empty, list.Size));
                var row = list.GetItemRect(0);
                int text = 0, white = 0;
                for (int x = row.Left; x < Math.Min(row.Right, 200); x++) for (int y = row.Top; y < row.Bottom; y++) {
                    float light = pixels.GetPixel(x, y).GetBrightness();
                    if (light > 0.7f) text++;
                }
                for (int x = 5; x < list.ClientSize.Width - 5; x++) if (pixels.GetPixel(x, list.ClientSize.Height - 5).GetBrightness() > 0.5f) white++;
                Check(text > 20 && text < 2000 && white == 0, "a queued title is light on a dark list");
            }
            Field<Form>(form, "queueWindow").Close();
        }
        Theme.Set("light");
    }

    static void QueueOrderControls() {
        foreach (string language in new[] { "en", "uk", "ru" }) foreach (float size in new[] { 9F, 18F }) using (var form = Create(new Settings { Language = language }))
        using (var font = new Font("Segoe UI", size)) { // 18 points is the text size of a 200% screen.
            form.Font = font;
            var queue = Field<List<WatchEntry>>(form, "watchQueue");
            queue.Clear();
            for (int i = 0; i < 40; i++) queue.Add(new WatchEntry { Video = new Video { Title = "Video " + i, Url = "https://www.youtube.com/watch?v=synth0000" + i.ToString("00") } });
            Call(form, "OpenQueue");
            var window = Field<Form>(form, "queueWindow");
            if (size > 9) { window.MinimumSize = new Size(1200, 700); window.Size = window.MinimumSize; } else window.Size = window.MinimumSize;
            window.PerformLayout();
            string name = language + ", " + size + " pt: ";
            var repeat = All(window).OfType<ComboBox>().Single();
            var controls = All(window).Where(c => c is Button || c is CheckBox || c is ComboBox || c is Label).ToList();
            Func<Control, Rectangle> place = c => window.RectangleToClient(c.RectangleToScreen(c.ClientRectangle));
            Check(controls.All(c => window.ClientRectangle.Contains(place(c))) && Field<ListView>(form, "queueList").Height > window.ClientSize.Height / 3, name + "every option of a small queue window is visible");
            Check(repeat.Items.Count == 3 && Enumerable.Range(0, 3).All(i => TextRenderer.MeasureText(repeat.GetItemText(repeat.Items[i]), repeat.Font).Width <= repeat.Width - SystemInformation.VerticalScrollBarWidth) &&
                repeat.Text == L.T("Off") && repeat.GetItemText("one") == L.T("One video") && repeat.GetItemText("all") == L.T("Whole queue"), name + "the repeat choices fit their list");
            Check(Math.Abs(place(All(window).OfType<Label>().Single(l => l.Text == L.T("Repeat"))).Top - place(repeat).Top) < repeat.Height, name + "the repeat caption stays beside its list");
            if (size > 9) { window.Close(); continue; }

            var before = queue.ToList();
            Call(form, "SelectQueue", queue[7]); Button(window, "Shuffle").PerformClick();
            Check(!queue.SequenceEqual(before) && queue.Count == 40 && queue.Intersect(before).Count() == 40 && Call(form, "ChosenQueueEntry") == before[7], name + "Shuffle reorders the queue once and keeps the selection");
            Check(Json.Load(Path.Combine(Paths.Data, "watch-queue.json"), new List<WatchEntry>()).Select(x => x.Id).SequenceEqual(queue.Select(x => x.Id)), name + "the new order is saved");
            Wheel(repeat, -1);
            Check((string)repeat.SelectedItem == "off", name + "the wheel does not change the repeat choice");
            repeat.SelectedItem = "all";
            Func<string> saved = () => Json.Load(Path.Combine(Paths.Data, "settings.json"), new Settings()).QueueRepeat;
            WaitFor(() => saved() == "all", "the settings are written");
            Check(Field<Settings>(form, "settings").QueueRepeat == "all", name + "the repeat choice is saved");
            L.Set(language == "uk" ? "en" : "uk");
            Check((string)repeat.SelectedItem == "all" && repeat.GetItemText("all") == L.T("Whole queue") && saved() == "all", name + "a language change keeps the repeat choice");
            L.Set(language);
            WaitFor(() => ((Task)Field<object>(form, "playbackWrites").GetType().GetMethod("Flush", Hidden | BindingFlags.Public).Invoke(Field<object>(form, "playbackWrites"), null)).IsCompleted, "the last write");
            window.Close();
            Call(form, "OpenQueue");
            window = Field<Form>(form, "queueWindow");
            Check((string)All(window).OfType<ComboBox>().Single().SelectedItem == "all", name + "a reopened queue window shows the saved choice");
            window.Close();
            queue.Clear();
        }
    }

    static string Values(Form form) {
        return String.Join("|", All(form).Where(c => c is ComboBox || c is NumericUpDown).Select(c => c.Text));
    }

    // Windows sends the wheel to the control under the pointer, with or without focus.
    static void Wheel(Control target, int notches) {
        SendMessage(target.Handle, WM_MOUSEWHEEL, new IntPtr(notches * 120 << 16), IntPtr.Zero);
    }

    static void WheelScrollsInsteadOfChanging(Form form, string name) {
        var panel = form.Controls.OfType<FlowLayoutPanel>().Single(p => p.AutoScroll);
        string before = Values(form);
        foreach (var input in All(panel).Where(c => (c is ComboBox || c is NumericUpDown) && c.Visible && c.Enabled).ToList()) {
            string label = name + ": " + input.GetType().Name + " '" + input.Text + "'";
            // A number field has an inner edit box, which is the control under the pointer.
            var target = input is NumericUpDown ? input.Controls[1] : input;
            panel.AutoScrollPosition = Point.Empty;
            Wheel(target, -1);
            int down = -panel.AutoScrollPosition.Y;
            if (Values(form) != before) throw new Exception("FAIL: the wheel changed " + label);
            Wheel(target, 1);
            if (down <= 0 || panel.AutoScrollPosition.Y != 0) throw new Exception("FAIL: the wheel did not scroll over " + label);
        }
        for (int i = 0; i < 100; i++) Wheel(All(panel).OfType<ComboBox>().First(), -1);
        int end = panel.AutoScrollPosition.Y;
        panel.AutoScrollPosition = new Point(0, 100000);
        Check(end < 0 && panel.AutoScrollPosition.Y == end && Values(form) == before,
            name + ": the wheel scrolls to the end over every option and changes none");
    }

    static void WheelKeepsOptions() {
        L.Set("en");
        using (var video = new VideoSettingsForm(new Settings(), 1.0)) {
            video.Show();
            WheelScrollsInsteadOfChanging(video, "Video settings");
            var combo = All(video).OfType<ComboBox>().First();
            combo.DroppedDown = true;
            int scroll = video.Controls.OfType<FlowLayoutPanel>().First().AutoScrollPosition.Y;
            Wheel(combo, 1);
            Check(video.Controls.OfType<FlowLayoutPanel>().First().AutoScrollPosition.Y == scroll, "an open list keeps the wheel");
            combo.DroppedDown = false;
        }
        using (var form = Create(new Settings { Language = "en" }))
            Modal(() => Call(form, "Preferences"), dialog => WheelScrollsInsteadOfChanging(dialog, "Preferences"));
    }

    static void WindowsFitTheWorkingArea() {
        L.Set("uk");
        // Doubled sizes stand in for a 200% screen.
        foreach (var form in new Form[] { new VideoSettingsForm(new Settings(), 1.0), new AccountForm(new Settings()) }) using (form) {
            string name = form.GetType().Name;
            form.Scale(new SizeF(2F, 2F));
            form.Show();
            var area = Screen.FromControl(form).WorkingArea;
            Check(area.Contains(form.Bounds), name + " fits the working area: " + form.Bounds + " in " + area);
            var accept = form.AcceptButton as Control;
            if (accept != null) Check(area.Contains(accept.RectangleToScreen(accept.ClientRectangle)), name + ": the button that saves is visible");
        }
        using (var form = Create(new Settings { Language = "uk" })) Modal(() => Call(form, "Preferences"), delegate(Form dialog) {
            // A small second screen to the left.
            var area = new Rectangle(-1366, 100, 640, 600);
            Ui.FitWorkingArea(dialog, area);
            var save = Button(dialog, "Save");
            Check(area.Contains(dialog.Bounds) && area.Contains(save.RectangleToScreen(save.ClientRectangle)), "Preferences shows Save on a small screen");
            var before = dialog.Bounds;
            Ui.FitWorkingArea(dialog, new Rectangle(-1400, 0, 1400, 1000));
            Check(dialog.Bounds == before, "a window that fits is not moved or resized");
        });
    }

    static void EnterPlaysTheSelectedRow() {
        // With another start in progress Play only cancels it and waits, so this needs no network.
        using (var form = Create(new Settings { Language = "en", CardView = false, AuthMedia = true, Auth = "file" })) {
            Set(form, "initializing", false); // Cleared by Shown, which never fires here.
            Action<ListView, string> check = delegate(ListView list, string name) {
                Set(form, "activePlay", new TaskCompletionSource<bool>().Task);
                Set(form, "playbackStarting", true);
                Set(form, "operation", new CancellationTokenSource());
                int before = Field<int>(form, "playRequest");
                var handle = list.Handle;
                SendMessage(handle, WM_KEYDOWN, new IntPtr((int)Keys.Enter), IntPtr.Zero);
                Check(Field<int>(form, "playRequest") == before, name + ": Enter without a selected row starts nothing");
                list.Items[0].Selected = list.Items[0].Focused = true;
                SendMessage(handle, WM_KEYDOWN, new IntPtr((int)Keys.Enter), IntPtr.Zero);
                Check(Field<int>(form, "playRequest") == before + 1, name + ": Enter plays the selected row once");
            };
            var video = new Video { Id = "synth000001", Title = "Synthetic", Kind = "video", Url = "https://www.youtube.com/watch?v=synth000001" };
            Call(form, "ShowVideos", new List<Video> { video }, "Test");
            check(Field<ListView>(form, "videos"), "List view");

            var playlist = new LocalPlaylist { Name = "Mix" };
            playlist.Items.Add(video);
            Field<List<LocalPlaylist>>(form, "localPlaylists").Add(playlist);
            Call(form, "OpenLocalPlaylists");
            check(Field<ListView>(form, "localPlaylistItems"), "Local playlists");
            Field<Form>(form, "localPlaylistWindow").Close();
            Set(form, "operation", null);
        }
    }

    static void DownloadsWindow() {
        using (var form = Create(new Settings { Language = "en" })) {
            var gate = new TaskCompletionSource<bool>();
            var started = new List<string>();
            Json.Save(Path.Combine(Paths.Data, "jobs.json"), new List<DownloadJob> {
                new DownloadJob { Title = "Cancelled one", Folder = "D:\\Video", State = "Cancelled" },
                new DownloadJob { Title = "Interrupted one", Folder = "D:\\Video", State = "Interrupted" }
            });
            var manager = new DownloadManager(Path.Combine(Paths.Data, "jobs.json"), () => new Settings(), e => { throw e; },
                async (settings, job, cancel, progress) => { started.Add(job.Title); progress("10%"); await gate.Task; });
            Set(form, "downloads", manager);
            Call(form, "OpenDownloads");
            var window = Field<Form>(form, "downloadsWindow");
            var list = Field<ListView>(form, "downloadList");
            var detail = All(window).OfType<TextBox>().Single(b => b.Multiline);

            Button(window, "Resume pending").PerformClick();
            WaitFor(() => started.Count > 0, "the interrupted job starts");
            Check(started.SequenceEqual(new[] { "Interrupted one" }) && manager.Jobs[0].State == "Cancelled", "Resume pending leaves a cancelled download alone");

            list.Items[1].Selected = true;
            string running = "Interrupted one\r\nD:\\Video\r\n";
            Check(detail.Text == running, "the details of a running job show its title and folder");
            detail.Select(3, 4);
            Call(form, "RefreshDownloadRows");
            Check(detail.SelectionStart == 3 && detail.SelectionLength == 4, "an unchanged refresh keeps the selected text");
            gate.SetException(new IOException("No space left on device"));
            WaitFor(() => !manager.Busy, "the job fails");
            Call(form, "RefreshDownloadRows");
            Check(manager.Jobs[1].State == "Failed" && detail.Text == running + "No space left on device", "the details show the error when the selected job fails");

            gate = new TaskCompletionSource<bool>();
            gate.SetResult(true);
            list.Items[0].Selected = true;
            Button(window, "Retry / resume").PerformClick();
            WaitFor(() => manager.Jobs[0].State == "Completed", "a cancelled job can be retried");
            Call(form, "RefreshDownloadRows");
            Check(detail.Text == "Cancelled one\r\nD:\\Video\r\n" + L.T("Saved to: {0}", "D:\\Video"), "Retry / resume restarts a cancelled job and the details show where it was saved");
            Button(window, "Remove").PerformClick();
            Check(detail.Text == "" && list.Items.Count == 1, "removing the selected job clears its details");
            window.Close();
            Call(form, "RefreshDownloadRows");
        }
    }

    static void DownloadedFiles() {
        foreach (string language in new[] { "en", "uk", "ru" }) using (var form = Create(new Settings { Language = language })) {
            string file = Path.Combine(Paths.Data, "Video [id] [137].mp4");
            File.WriteAllText(file, "video");
            Json.Save(Path.Combine(Paths.Data, "files.json"), new List<DownloadJob> {
                new DownloadJob { Title = "Finished", Folder = Paths.Data, State = "Completed", FilePath = file, Detail = "No subtitles\r\nSaved to: X", Selection = new DownloadSelection { Kind = "MP4" } },
                new DownloadJob { Title = "Failed", Folder = Paths.Data, State = "Failed", Selection = new DownloadSelection { Kind = "MP4" } }
            });
            var manager = new DownloadManager(Path.Combine(Paths.Data, "files.json"), () => new Settings(), e => { throw e; }, (s, j, c, p) => Task.FromResult(0));
            string opened = "";
            Set(form, "downloads", manager);
            Set(form, "OpenDownloadOverride", new Action<string>(path => opened = path));
            Call(form, "OpenDownloads");
            var window = Field<Form>(form, "downloadsWindow");
            var list = Field<ListView>(form, "downloadList");
            var open = Button(window, "Open file");
            Check(!open.Enabled && list.Items[0].SubItems[3].Text == "No subtitles", language + ": the row starts with the problem, and Open file waits for a selected job");
            list.Items[1].Selected = true;
            Check(!open.Enabled, language + ": Open file is off for a failed job");
            list.Items[0].Selected = true;
            open.PerformClick();
            Check(open.Enabled && opened == file, language + ": Open file opens the finished file");
            opened = "";
            File.Delete(file);
            string message = MessageOf(L.T("Open file"), open.PerformClick);
            Check(opened == "" && message.Contains(L.T("The file was moved, renamed or deleted:")) && message.Contains(file), language + ": a deleted file is explained");

            var panel = (ScrollableControl)open.Parent;
            var last = panel.Controls.Cast<Control>().Max(c => c.Bottom);
            Check(last <= panel.ClientSize.Height && !panel.VerticalScroll.Visible, language + ": every button of the downloads window is visible: " + last + " of " + panel.ClientSize.Height);

            Button(window, "Clear completed").PerformClick();
            Check(manager.Jobs.Count == 1 && list.Items.Count == 1 && list.Items[0].Text == "Failed" && !open.Enabled, language + ": Clear completed leaves the failed job");
            window.Close();
        }
    }

    static void UpdateCheckButton() {
        foreach (string language in new[] { "en", "uk", "ru" }) using (var form = Create(new Settings { Language = language })) {
            TaskCompletionSource<UpdateResult> answer = null;
            CancellationToken token = CancellationToken.None;
            int asked = 0;
            Func<CancellationToken, Task<UpdateResult>> run = ct => { asked++; token = ct; answer = new TaskCompletionSource<UpdateResult>(); return answer.Task; };
            string opened = "";
            Modal(() => Call(form, "Preferences"), delegate(Form dialog) {
                var panel = All(dialog).OfType<UpdatePanel>().Single();
                typeof(UpdatePanel).GetField("run", Hidden).SetValue(panel, run);
                typeof(UpdatePanel).GetField("open", Hidden).SetValue(panel, new Action<string>(url => opened = url));
                var check = Button(dialog, "Check for updates");
                var page = Field<Button>(panel, "page");
                var result = Field<Label>(panel, "result");
                Check(asked == 0 && !page.Visible && !result.Visible, language + ": opening the settings checks nothing");
                check.PerformClick();
                check.PerformClick();
                Check(asked == 1 && result.Text == L.T("Checking…") && result.Visible, language + ": one request at a time, and the window stays usable");
                answer.SetResult(new UpdateResult { Text = "Newer", Page = "https://example.invalid/" });
                WaitFor(() => result.Text == "Newer", "the answer");
                Check(page.Visible && opened == "" && panel.Width <= panel.Parent.ClientSize.Width && page.Right <= panel.Width && result.Bottom <= panel.Height, language + ": a newer version offers its page and opens nothing by itself");
                page.PerformClick();
                Check(opened == "https://example.invalid/", language + ": the button opens the release page");
                check.PerformClick();
                Check(asked == 2 && !page.Visible, language + ": a new check hides the old offer");
            });
            Check(token.IsCancellationRequested, language + ": closing the settings cancels the check");
            answer.SetResult(new UpdateResult { Text = "Late", Page = "https://example.invalid/" });
            for (int i = 0; i < 5; i++) { Application.DoEvents(); Thread.Sleep(5); }
            Check(!form.IsDisposed, language + ": a late answer after closing is ignored");
        }
    }

    static void NamePromptButtonsDoNotOverlap() {
        foreach (string language in new[] { "en", "uk", "ru" }) using (var form = Create(new Settings { Language = language }))
        using (var font = new Font("Segoe UI", 13.5F)) {
            form.Font = font; // The text size of a 150% screen.
            foreach (string caption in new[] { "New playlist", "Rename" }) Modal(() => Call(form, "AskText", caption, "Mix"), delegate(Form dialog) {
                Func<Control, Rectangle> place = c => dialog.RectangleToClient(c.RectangleToScreen(c.ClientRectangle));
                var text = place(All(dialog).OfType<TextBox>().Single());
                var save = place(Button(dialog, "Save"));
                var cancel = place(Button(dialog, "Cancel"));
                Check(!save.IntersectsWith(cancel) && !text.IntersectsWith(save) && !text.IntersectsWith(cancel) && save.Right < cancel.Left &&
                    dialog.ClientRectangle.Contains(save) && dialog.ClientRectangle.Contains(cancel), language + ": " + caption + " shows both buttons");
                Check(dialog.GetNextControl(Button(dialog, "Save"), true) == Button(dialog, "Cancel") && dialog.AcceptButton == Button(dialog, "Save") && dialog.CancelButton == Button(dialog, "Cancel"),
                    language + ": " + caption + " keeps the Tab order, Enter and Esc");
            });
        }
    }

    static void PlaylistFilterKeepsActionsOnTheShownVideos() {
        using (var form = Create(new Settings { Language = "en", AuthMedia = true, Auth = "file" })) {
            Set(form, "initializing", false);
            Func<string, string, Video> video = (id, title) => new Video { Id = id, Title = title, Channel = "Channel", Url = "https://www.youtube.com/watch?v=" + id };
            var other = video("synth000002", "Other");
            var playlist = new LocalPlaylist { Name = "Mix", Items = new List<Video> { video("synth000001", "Queen one"), other, video("synth000003", "Queen two"), other, video("synth000004", "Queen three") } };
            Field<List<LocalPlaylist>>(form, "localPlaylists").Add(playlist);
            Call(form, "OpenLocalPlaylists");
            var window = Field<Form>(form, "localPlaylistWindow");
            var list = Field<ListView>(form, "localPlaylistItems");
            var filter = All(window).OfType<TextBox>().SingleOrDefault(t => t.AccessibleName == L.T("Find in playlist"));
            Check(filter != null && list.Items.Count == 5, "the playlist window has a filter field and shows every video without a filter");
            Func<string> shown = () => String.Join(",", list.Items.Cast<ListViewItem>().Select(i => i.Text));
            Func<string> stored = () => String.Join(",", playlist.Items.Select(v => v.Title));
            Action<int> select = row => { list.SelectedItems.Clear(); list.Items[row].Selected = list.Items[row].Focused = true; };
            var up = Button(window, "Move up"); var down = Button(window, "Move down");

            filter.Text = "queen";
            Check(shown() == "Queen one,Queen two,Queen three", "the filter shows the matching videos in their order");
            Check(!up.Enabled && !down.Enabled, "Move up and Move down are off while videos are hidden");
            select(1);
            Button(window, "Remove").PerformClick();
            Check(stored() == "Queen one,Other,Other,Queen three", "Remove deletes the selected video, not the one with the same row number: " + stored());
            Check(shown() == "Queen one,Queen three" && list.SelectedItems.Count == 1 && list.SelectedItems[0].Tag == playlist.Items[3], "the next shown video is selected after Remove");
            var hit = list.GetItemAt(20, list.Items[1].Bounds.Top + 3);
            Check(hit != null && hit.Tag == playlist.Items[3], "the context menu and Enter get the video that the row shows");
            Set(form, "activePlay", new TaskCompletionSource<bool>().Task);
            Set(form, "playbackStarting", true);
            Set(form, "operation", new CancellationTokenSource());
            int before = Field<int>(form, "playRequest");
            SendMessage(list.Handle, WM_KEYDOWN, new IntPtr((int)Keys.Enter), IntPtr.Zero);
            Check(Field<int>(form, "playRequest") == before + 1, "Enter plays from a filtered list");
            Set(form, "operation", null);

            filter.Text = "other";
            select(1);
            Button(window, "Remove").PerformClick();
            Check(stored() == "Queen one,Other,Queen three" && list.SelectedIndices.Cast<int>().Single() == 0, "one of two equal videos is removed");
            Button(window, "Remove").PerformClick();
            Button(window, "Remove").PerformClick();
            Check(stored() == "Queen one,Queen three" && list.Items.Count == 0, "Remove does nothing when the filter shows no video");

            filter.Text = " ";
            Check(list.Items.Count == 2 && up.Enabled && down.Enabled, "a blank filter is no filter");
            select(1);
            up.PerformClick();
            Check(stored() == "Queen three,Queen one" && list.SelectedIndices.Cast<int>().Single() == 0, "Move up works again without a filter");
            filter.Text = "queen three";
            All(window).OfType<TextBox>().Single(t => t != filter).Text = "https://youtu.be/synth000005";
            Button(window, "Add video URL").PerformClick();
            Check(filter.Text == "" && list.Items.Count == 3 && playlist.Items.Count == 3, "a video added in the window is not hidden by the filter");
            window.Close();
        }
    }

    static void PlaylistControlsStayVisible() {
        foreach (string language in new[] { "en", "uk", "ru" }) foreach (float size in new[] { 9F, 13.5F, 18F }) using (var form = Create(new Settings { Language = language }))
        using (var font = new Font("Segoe UI", size)) {
            form.Font = font; // The text sizes of 100%, 150% and 200% screens.
            Call(form, "OpenLocalPlaylists");
            var window = Field<Form>(form, "localPlaylistWindow");
            foreach (int width in new[] { window.Width, window.MinimumSize.Width }) {
                window.Width = width;
                var top = All(window).OfType<TextBox>().Single(t => t.AccessibleName == L.T("Find in playlist")).Parent;
                var controls = top.Controls.Cast<Control>().ToList();
                Check(controls.All(c => top.ClientRectangle.Contains(c.Bounds)) && !controls.Any(a => controls.Any(b => a != b && a.Bounds.IntersectsWith(b.Bounds))) &&
                    Field<ListView>(form, "localPlaylistItems").Top >= top.Bottom, language + ", " + size + " pt, " + width + " px: every playlist control is visible");
            }
            window.Close();
        }
    }

    static void Run(string[] args) {
        // Otherwise the first DoEvents drops the context and the form's continuations run on pool threads.
        WindowsFormsSynchronizationContext.AutoInstall = false;
        SynchronizationContext.SetSynchronizationContext(new WindowsFormsSynchronizationContext());
        Application.EnableVisualStyles();
        string profile = Path.Combine(Path.GetTempPath(), "LowTube dialogs " + Guid.NewGuid().ToString("N"));
        typeof(Paths).GetField("Data").SetValue(null, profile);
        if (Paths.Data != profile) throw new Exception("FAIL: the test needs a disposable profile");
        Directory.CreateDirectory(profile);
        try {
            var cases = new Dictionary<string, Action> {
                { "amp", ExternalTextKeepsAmpersands },
                { "theme", FeatureWindowsFollowTheTheme },
                { "queue", QueueOrderControls },
                { "wheel", WheelKeepsOptions },
                { "fit", WindowsFitTheWorkingArea },
                { "enter", EnterPlaysTheSelectedRow },
                { "downloads", DownloadsWindow },
                { "prompt", NamePromptButtonsDoNotOverlap },
                { "filter", PlaylistFilterKeepsActionsOnTheShownVideos },
                { "playlists", PlaylistControlsStayVisible },
                { "files", DownloadedFiles },
                { "updates", UpdateCheckButton }
            };
            foreach (var item in cases) if (args.Length == 0 || args.Contains(item.Key)) item.Value();
        } finally { try { Directory.Delete(profile, true); } catch (IOException) { } }
    }

    static int Main(string[] args) {
        IntPtr desktop = CreateDesktop("LowTube tests " + Guid.NewGuid().ToString("N"), IntPtr.Zero, IntPtr.Zero, 0, 0x10000000, IntPtr.Zero);
        if (desktop == IntPtr.Zero) throw new Exception("FAIL: no separate desktop, error " + Marshal.GetLastWin32Error());
        Exception failure = null;
        // Not STA: COM would give the thread a window, and such a thread cannot change its desktop.
        var thread = new Thread(delegate() {
            try {
                if (!SetThreadDesktop(desktop)) throw new Exception("FAIL: the separate desktop is not usable, error " + Marshal.GetLastWin32Error());
                Run(args);
            } catch (Exception e) { failure = e; }
        });
        thread.Start();
        thread.Join();
        CloseDesktop(desktop);
        if (failure != null) Console.WriteLine(failure);
        return failure == null ? 0 : 1;
    }
}
