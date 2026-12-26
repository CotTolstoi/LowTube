using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

// Drives a real MainForm that is never shown, with a disposable profile and no network.
static class MainFormUiRegressionTests {
    const BindingFlags Hidden = BindingFlags.Instance | BindingFlags.NonPublic;

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        Console.WriteLine("PASS: " + name);
    }

    static T Field<T>(MainForm form, string name) { return (T)typeof(MainForm).GetField(name, Hidden).GetValue(form); }
    static void Set(MainForm form, string name, object value) { typeof(MainForm).GetField(name, Hidden).SetValue(form, value); }
    static object Call(MainForm form, string name, params object[] args) { return typeof(MainForm).GetMethod(name, Hidden).Invoke(form, args); }

    static List<Video> Videos(int count) {
        return Enumerable.Range(0, count).Select(i => new Video {
            Id = "synth" + i.ToString("D6"), Title = "Synthetic " + i, Channel = "Channel", Duration = "1:00", Kind = "video",
            Url = "https://www.youtube.com/watch?v=synth" + i.ToString("D6")
        }).ToList();
    }

    static void ProgressRepaintsOnlyItsBar() {
        Json.Save(Path.Combine(Paths.Data, "settings.json"), new Settings { Language = "en", CardView = true });
        using (var form = new MainForm())
        using (var grid = Field<VideoGrid>(form, "cards")) {
            grid.Parent = null; // A control inside a hidden form does not scroll.
            grid.Dock = DockStyle.None;
            grid.Size = new Size(1900, 600);
            var handle = grid.Handle;
            var rows = Videos(25);
            rows.Insert(3, Videos(2)[1]); // The same video can be listed twice.
            Call(form, "ShowVideos", rows, "Test");
            var regions = new List<Rectangle>();
            grid.Invalidated += (sender, e) => regions.Add(e.InvalidRect);
            Func<string, double, bool, List<Rectangle>> record = delegate(string url, double position, bool complete) {
                regions.Clear();
                Set(form, "mediaUrl", url);
                Call(form, "RecordWatched", position, 600.0, complete);
                return regions.ToList();
            };
            Func<int, Rectangle, bool> onBar = delegate(int card, Rectangle area) {
                var bounds = (Rectangle)typeof(VideoGrid).GetMethod("Card", Hidden).Invoke(grid, new object[] { card });
                return area.Width == bounds.Width && area.X == bounds.X && area.Height <= 4 && area.Bottom == bounds.Y + bounds.Width * 9 / 16;
            };

            Check(record("https://www.youtube.com/watch?v=unlisted000", 30, false).Count == 0, "progress of a video outside the page repaints nothing");
            var first = record(rows[1].Url, 1, false);
            Check(first.Count == 2 && onBar(1, first[0]) && onBar(3, first[1]), "the first sample paints the bar on both cards of the video and nothing else");
            Check(record(rows[1].Url, 1.1, false).Count == 0, "a change below one pixel repaints nothing");
            Check(record(rows[1].Url, 300, false).Count == 2, "a visible change repaints the bars");
            Check(record(rows[1].Url, 300, true).Count == 2, "completing the video repaints the bars");
            grid.AutoScrollPosition = new Point(0, 100000);
            Check(record(rows[1].Url, 1, false).Count == 0, "progress of a card scrolled out of view repaints nothing");
            grid.AutoScrollPosition = Point.Empty;
            regions.Clear();
            Call(form, "ClearWatched", rows[1]);
            Check(regions.Contains(grid.ClientRectangle), "clearing the watched mark still repaints the grid");
        }
    }

    static string Columns(MainForm form) {
        return String.Join("|", Field<ListView>(form, "videos").Columns.Cast<ColumnHeader>().Select(c => c.Text));
    }

    static void LanguageSwitchUpdatesOpenList() {
        Json.Save(Path.Combine(Paths.Data, "settings.json"), new Settings { Language = "uk", CardView = false });
        using (var form = new MainForm()) {
            var list = Field<ListView>(form, "videos");
            var title = Field<Label>(form, "feedTitle");
            Check(title.Text == L.Get("Local playback history", "uk") + L.Get(" — page ", "uk") + "1", "the history title starts in Ukrainian");

            var rows = Videos(40);
            rows[1].Kind = "playlist";
            rows[2].LiveStatus = "is_live";
            // A subscription list does not set currentLabel; it still belongs to the previous list.
            Call(form, "ShowVideos", rows, L.T("Subscription videos") + L.T(" — page ") + 3);
            list.Items[1].Selected = true;
            var handle = list.Handle;
            string previous = "uk";
            foreach (string language in new[] { "en", "ru", "uk", "ru", "en" }) {
                L.Set(language);
                string step = previous + " to " + language;
                Check(title.Text == L.Get("Subscription videos", language) + L.Get(" — page ", language) + "3", step + ": the title of the open list follows, page included");
                Check(list.Items[1].SubItems[2].Text == L.Get("Playlist", language) && list.Items[2].SubItems[2].Text == L.Get("LIVE", language) &&
                    list.Items[3].SubItems[2].Text == "1:00", step + ": playlist and live rows follow");
                Check(list.SelectedItems.Count == 1 && list.Items[1].Selected, step + ": the selected row stays selected");
                previous = language;
            }

            Call(form, "ShowVideos", rows, L.T("Local history cleared"));
            L.Set("ru");
            Check(title.Text == L.Get("Local history cleared", "ru"), "a title without a page number is translated too");
            Call(form, "ShowVideos", rows, "Канал — страница обзоров" + L.T(" — page ") + 2);
            L.Set("en");
            Check(title.Text == "Канал — страница обзоров — page 2", "a channel name in the title is kept");
        }
    }

    static void LanguageSwitchUpdatesFilters() {
        Json.Save(Path.Combine(Paths.Data, "settings.json"), new Settings { Language = "en" });
        L.Set("en");
        using (var form = new MainForm()) {
            var channels = Field<ComboBox>(form, "channelFilter");
            var types = Field<ComboBox>(form, "contentType");
            channels.Items.Add(new LocalChannel { Id = "UC0000000000000000000000", Title = "All channels" });
            Check(channels.Items.Cast<object>().All(x => channels.GetItemText(x) == "All channels"), "the channel filter shows titles without channel IDs");
            foreach (int selected in new[] { 0, 1 }) foreach (string language in new[] { "ru", "uk", "en" }) {
                channels.SelectedIndex = selected;
                L.Set(language);
                Check(((LocalChannel)channels.Items[0]).Title == L.Get("All channels", language) && types.GetItemText(types.Items[0]) == L.Get("All content", language),
                    "both feed filters follow the language to " + language + " with channel " + selected + " selected");
                Check(channels.SelectedIndex == selected && channels.Items.Count == 2 && ((LocalChannel)channels.Items[1]).Title == "All channels", "the channel choice and channel names stay in " + language);
            }
        }
    }

    static void ColumnHeadersKeepTheirKey() {
        // "Video" and "Videos" share both translations.
        Json.Save(Path.Combine(Paths.Data, "settings.json"), new Settings { Language = "en" });
        using (var form = new MainForm()) {
            foreach (string language in new[] { "uk", "ru" }) {
                L.Set(language);
                L.Set("en");
                Check(Columns(form) == "Video|Channel|Duration|Date", "column headers return from " + language + " as " + Columns(form));
            }
        }
    }

    static string StatusAfterWork(MainForm form, Action action) {
        var task = (Task)Call(form, "Work", "Loading", (Func<CancellationToken, Task>)(ct => { action(); return Task.FromResult(0); }), false);
        var limit = DateTime.UtcNow.AddSeconds(20);
        while (!task.IsCompleted) {
            if (DateTime.UtcNow > limit) throw new Exception("FAIL: Work did not finish");
            Application.DoEvents();
            Thread.Sleep(5);
        }
        task.GetAwaiter().GetResult();
        return Field<Label>(form, "status").Text;
    }

    static void FinishedWorkKeepsItsNotice() {
        Json.Save(Path.Combine(Paths.Data, "settings.json"), new Settings { Language = "en" });
        L.Set("en");
        using (var form = new MainForm()) {
            Set(form, "initializing", false); // Cleared by Shown, which never fires here.
            string noMatch = L.T("No matching content on this page. Try the next page or another filter.");
            Field<ComboBox>(form, "contentType").SelectedIndex = Array.IndexOf(ContentFeeds.Kinds, "shorts");
            var shorts = Videos(3);
            foreach (var video in shorts) video.Kind = "shorts";

            Check(StatusAfterWork(form, () => Call(form, "ShowVideos", Videos(3), "Search results")) == noMatch, "the empty-filter hint stays after the search finished");
            Check(StatusAfterWork(form, () => Call(form, "ShowVideos", shorts, "Search results")) == L.T("Done"), "a list with matching rows still ends with Done");
            Check(StatusAfterWork(form, delegate {
                Call(form, "ShowVideos", Videos(3), "Search results");
                Call(form, "ShowVideos", shorts, "Search results");
            }) == L.T("Done"), "a hint from a partial list is dropped when the full list has matches");
            Check(StatusAfterWork(form, delegate {
                Field<Label>(form, "status").Text = "Starting mpv…";
                Call(form, "SetFinalStatus", "Resumed at 1:00.");
                Call(form, "Append", "log line");
            }) == "Resumed at 1:00.", "a final notice replaces Done");
            Check(StatusAfterWork(form, () => Field<Label>(form, "status").Text = "Starting mpv…") == L.T("Done"), "progress text and earlier notices do not stay after the work");
        }
    }

    [STAThread]
    static void Main(string[] args) {
        // Otherwise the first DoEvents drops the context and the form's continuations run on pool threads.
        WindowsFormsSynchronizationContext.AutoInstall = false;
        SynchronizationContext.SetSynchronizationContext(new WindowsFormsSynchronizationContext());
        string profile = Path.Combine(Path.GetTempPath(), "LowTube ui " + Guid.NewGuid().ToString("N"));
        typeof(Paths).GetField("Data").SetValue(null, profile);
        if (Paths.Data != profile) throw new Exception("FAIL: the test needs a disposable profile");
        Directory.CreateDirectory(profile);
        try {
            var cases = new Dictionary<string, Action> {
                { "progress", ProgressRepaintsOnlyItsBar },
                { "language", LanguageSwitchUpdatesOpenList },
                { "filters", LanguageSwitchUpdatesFilters },
                { "columns", ColumnHeadersKeepTheirKey },
                { "status", FinishedWorkKeepsItsNotice }
            };
            foreach (var item in cases) if (args.Length == 0 || args.Contains(item.Key)) item.Value();
        } finally { try { Directory.Delete(profile, true); } catch (IOException) { } }
    }
}
