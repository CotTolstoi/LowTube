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
                { "amp", ExternalTextKeepsAmpersands }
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
