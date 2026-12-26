using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;
using LowTube;

// Uses the real mini-player inside a MainForm that is never shown, with a disposable profile.
static class MiniPlayerRegressionTests {
    const BindingFlags Hidden = BindingFlags.Instance | BindingFlags.NonPublic;
    static readonly MethodInfo GetState = typeof(Control).GetMethod("GetState", Hidden);

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        Console.WriteLine("PASS: " + name);
    }

    static void Require(bool ok, string name) { if (!ok) throw new Exception("FAIL: " + name); }

    static T Field<T>(object target, string name) { return (T)target.GetType().GetField(name, Hidden).GetValue(target); }

    // The local visibility flag; Control.Visible is false inside a hidden form.
    static bool Shown(Control control) { return (bool)GetState.Invoke(control, new object[] { 2 }); }
    static bool Shown(MiniPlayerBar bar, string name) { return Shown(bar.Controls.Find("MiniPlayer" + name, false).Single()); }

    static string Overlaps(MiniPlayerBar bar) {
        var shown = bar.Controls.Cast<Control>().Where(Shown).ToList();
        var bad = new List<string>();
        foreach (var a in shown) {
            if (!bar.ClientRectangle.Contains(a.Bounds)) bad.Add(a.Name + " outside " + a.Bounds);
            foreach (var b in shown.Skip(shown.IndexOf(a) + 1))
                if (a.Bounds.IntersectsWith(b.Bounds)) bad.Add(a.Name + "x" + b.Name);
        }
        return String.Join(", ", bad);
    }

    static void NarrowScaledWindow(string language, float scale) {
        Json.Save(Path.Combine(Paths.Data, "settings.json"), new Settings { Language = language });
        using (var form = new MainForm())
        using (var bar = Field<MiniPlayerBar>(form, "miniPlayer")) {
            form.AutoScaleMode = AutoScaleMode.None;
            form.Scale(new SizeF(scale, scale));
            using (var font = new Font(form.Font.FontFamily, form.Font.Size * scale)) {
                form.Font = font;
                form.Size = new Size(960, 640);
                typeof(MainForm).GetMethod("SetMiniPlayerVisible", Hidden).Invoke(form, new object[] { true });
                form.PerformLayout();
                string label = language + " " + (int)(scale * 100) + "%";
                int narrow = bar.Width;
                // Detach it, so that the test can resize it freely.
                bar.Font = font;
                bar.Dock = DockStyle.None;
                bar.Parent = null;
                foreach (bool audio in new[] { false, true }) {
                    bar.Width = narrow;
                    bar.SetTrack("dQw4w9WgXcQ", new string('W', 60), "Channel", audio, false, null);
                    foreach (string time in new[] { "0:05", "10:05", "1:10:05" }) {
                        bar.Width = narrow;
                        bar.Controls.Find("MiniPlayerCurrentTime", false).Single().Text = time;
                        bar.Controls.Find("MiniPlayerTotalTime", false).Single().Text = time;
                        typeof(MiniPlayerBar).GetMethod("ArrangeControls", Hidden).Invoke(bar, null);
                        string where = label + (audio ? " audio " : " video ") + time + " in " + bar.Width + " px";
                        string overlaps = Overlaps(bar);
                        Check(overlaps.Length == 0, where + " has no overlapping controls" + (overlaps.Length == 0 ? "" : ": " + overlaps));
                        Require(new[] { "PlayPause", "Next", "Stop", "Mute", audio ? "Video" : "Focus" }.All(n => Shown(bar, n)), where + " keeps the essential buttons");
                        Require(Shown(bar, "Seek"), where + " keeps the seek bar");
                        // Fixed order: "on top" goes before +/-10 s, which goes before the times.
                        Require(audio || !Shown(bar, "OnTop") || Shown(bar, "Back10"), where + " hides On top first");
                        Require(!Shown(bar, "Back10") || Shown(bar, "TotalTime"), where + " hides -10 s before the times");
                        if (scale <= 1.25f) Require(Shown(bar, "Back10") && Shown(bar, "TotalTime") && (audio || Shown(bar, "OnTop")), where + " hides nothing that fits");
                        bar.Width = 2400;
                        Require(Overlaps(bar).Length == 0 && new[] { "Back10", "Forward10", "CurrentTime", "TotalTime", "Volume", "Title" }.All(n => Shown(bar, n)) &&
                            Shown(bar, "OnTop") == !audio, where + " restores every control in a wide window");
                    }
                }
            }
        }
    }

    [DllImport("user32.dll")] static extern IntPtr SendMessage(IntPtr window, int message, IntPtr wParam, IntPtr lParam);
    const int WM_CANCELMODE = 0x1F, WM_MOUSEMOVE = 0x200, WM_LBUTTONDOWN = 0x201, WM_LBUTTONUP = 0x202;
    static void Mouse(Control control, int message, int x) {
        bool pressed = message == WM_LBUTTONDOWN;
        SendMessage(control.Handle, message, (IntPtr)(pressed ? 1 : 0), (IntPtr)((control.Height / 2 << 16) | x));
    }

    static void LostCaptureEndsDrag() {
        using (var bar = new MiniPlayerBar()) {
            bar.Size = new Size(1200, 60);
            var handle = bar.Handle;
            bar.SetTrack("dQw4w9WgXcQ", "Title", "Channel", true, false, null);
            var volume = bar.Controls.Find("MiniPlayerVolume", false).Single();
            var seek = bar.Controls.Find("MiniPlayerSeek", false).Single();
            var time = bar.Controls.Find("MiniPlayerCurrentTime", false).Single();
            var volumes = new List<int>();
            var seeks = new List<double>();
            bar.VolumeChanged += volumes.Add;
            bar.SeekAbsoluteRequested += seeks.Add;

            bar.UpdateAudio(80, false);
            Mouse(volume, WM_LBUTTONDOWN, volume.Width / 2);
            Check(volumes.Count == 1 && volume.Capture, "pressing the volume slider starts a drag");
            SendMessage(volume.Handle, WM_CANCELMODE, IntPtr.Zero, IntPtr.Zero);
            Mouse(volume, WM_MOUSEMOVE, 2);
            Check(!volume.Capture && volumes.Count == 1, "hovering after the capture was lost does not change the volume");
            bar.UpdateAudio(77, false);
            Check(Field<int>(volume, "volume") == 77, "the slider follows the player volume again");
            Mouse(volume, WM_LBUTTONDOWN, volume.Width / 2);
            Mouse(volume, WM_MOUSEMOVE, volume.Width - 1);
            Mouse(volume, WM_LBUTTONUP, volume.Width - 1);
            Check(volumes.Last() == 100 && volumes.Count == 3 && !Field<bool>(volume, "dragging"), "a normal volume drag still works");

            // UpdateProgress ignores a hidden bar, so set the state the way it does.
            typeof(MiniPlayerBar).GetField("currentPos", Hidden).SetValue(bar, 10.0);
            typeof(MiniPlayerBar).GetField("currentDuration", Hidden).SetValue(bar, 100.0);
            var setState = seek.GetType().GetMethod("SetState");
            setState.Invoke(seek, new object[] { 10.0, 100.0, false });
            Mouse(seek, WM_LBUTTONDOWN, seek.Width / 2);
            Check(time.Text == "0:50" && seek.Capture, "dragging the seek bar previews the time");
            SendMessage(seek.Handle, WM_CANCELMODE, IntPtr.Zero, IntPtr.Zero);
            Check(time.Text == "0:10" && seeks.Count == 0, "losing the capture drops the preview without seeking");
            setState.Invoke(seek, new object[] { 20.0, 100.0, false });
            Check(Math.Abs(Field<double>(seek, "ratio") - 0.2) < 0.001 && !Field<bool>(seek, "dragging"), "the seek bar follows playback again");
            Mouse(seek, WM_LBUTTONDOWN, seek.Width / 2);
            Mouse(seek, WM_LBUTTONUP, seek.Width / 2);
            Check(seeks.Count == 1 && Math.Abs(seeks[0] - 50) < 1, "a normal seek is committed exactly once");
        }
    }

    // Presses the seek bar, lets one progress sample arrive and releases at the same screen point.
    static string HeldSeekErrors(float scale, double position, double duration) {
        var wrong = new List<string>();
        using (var font = new Font("Segoe UI", 9f * scale))
        using (var bar = new MiniPlayerBar()) {
            var handle = bar.Handle;
            bar.ApplyFontMetrics(font);
            var seek = bar.Controls.Find("MiniPlayerSeek", false).Single();
            var time = bar.Controls.Find("MiniPlayerCurrentTime", false).Single();
            double committed = -1;
            bar.SeekAbsoluteRequested += delegate(double target) { committed = target; };
            for (int width = (int)(400 * scale); width <= 1300 * scale; width += (int)(12 * scale)) {
                bar.Size = new Size(width, bar.PreferredHeight(font));
                bar.SetTrack("dQw4w9WgXcQ", "Title", "Channel", false, false, null);
                bar.UpdateProgress(0, 0, false);
                bar.UpdateProgress(position, duration, false);
                if (!Shown(seek)) continue;
                int pressed = seek.Left + seek.Width * 62 / 100;
                committed = -1;
                Mouse(seek, WM_LBUTTONDOWN, pressed - seek.Left);
                string preview = time.Text;
                bar.UpdateProgress(position + 1, duration, false);
                Mouse(seek, WM_LBUTTONUP, pressed - seek.Left);
                if (Ui.Time(committed) != preview) wrong.Add(width + " px: " + preview + " became " + Ui.Time(committed));
            }
        }
        return wrong.Count == 0 ? "" : " (" + wrong.Count + " widths, " + wrong[0] + ")";
    }

    static void HeldSeekKeepsItsPosition() {
        foreach (float scale in new[] { 1f, 1.5f, 2f }) {
            string errors = HeldSeekErrors(scale, 600, 7200);
            Check(errors.Length == 0, "a seek held past 1:00:00 commits the previewed time at " + (int)(scale * 100) + "%" + errors);
            errors = HeldSeekErrors(scale, 5, 1800);
            Check(errors.Length == 0, "a seek held past 10:00 in a new video commits the previewed time at " + (int)(scale * 100) + "%" + errors);
        }
        using (var bar = new MiniPlayerBar()) {
            bar.Size = new Size(1200, 60);
            var handle = bar.Handle;
            bar.SetTrack("dQw4w9WgXcQ", "Title", "Channel", false, false, null);
            var seek = bar.Controls.Find("MiniPlayerSeek", false).Single();
            var time = bar.Controls.Find("MiniPlayerCurrentTime", false).Single();
            bar.UpdateProgress(6100, 7200, false);
            Mouse(seek, WM_LBUTTONDOWN, seek.Width / 20);
            bar.UpdateProgress(6101, 7200, false);
            SendMessage(seek.Handle, WM_CANCELMODE, IntPtr.Zero, IntPtr.Zero);
            Check(time.Text == "1:41:41" && time.Width >= TextRenderer.MeasureText(time.Text, bar.Font).Width, "the time label fits its text again after a cancelled drag");
        }
    }

    [STAThread]
    static void Main(string[] args) {
        SynchronizationContext.SetSynchronizationContext(new WindowsFormsSynchronizationContext());
        string profile = Path.Combine(Path.GetTempPath(), "LowTube mini " + Guid.NewGuid().ToString("N"));
        typeof(Paths).GetField("Data").SetValue(null, profile);
        if (Paths.Data != profile) throw new Exception("FAIL: the test needs a disposable profile");
        Directory.CreateDirectory(profile);
        try {
            if (args.Length == 0 || args.Contains("capture")) LostCaptureEndsDrag();
            if (args.Length == 0 || args.Contains("drag")) HeldSeekKeepsItsPosition();
            if (args.Length == 0 || args.Contains("layout")) foreach (string language in new[] { "en", "uk", "ru" })
                foreach (float scale in new[] { 1.25f, 1.5f, 1.75f, 2f }) NarrowScaledWindow(language, scale);
        } finally { try { Directory.Delete(profile, true); } catch (IOException) { } }
    }
}
