using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

// Runs the real download path of LowTube against a stand-in for yt-dlp: a copy of this program named yt-dlp.exe. No network.
public static class DownloadFilesRegressionTests {
    const string Url = "https://www.youtube.com/watch?v=CdEpmU9pRaE", VideoName = "Тест 100% \u201Cquoted\u201D \uD83C\uDFB5 [CdEpmU9pRaE] [137].mp4";

    static int Main(string[] args) {
        string self = Process.GetCurrentProcess().MainModule.FileName;
        return Path.GetFileName(self) == "yt-dlp.exe" ? YtDlp(Path.GetDirectoryName(self), args) : Tests.Run(self);
    }

    // Uses no LowTube type: LowTube.exe is not beside the copy.
    static int YtDlp(string folder, string[] args) {
        string target = args[Array.IndexOf(args, "--paths") + 1], mode = File.ReadAllText(Path.Combine(folder, "mode.txt"));
        File.AppendAllText(Path.Combine(folder, "calls.txt"), String.Join(" ", args) + "\n", new UTF8Encoding(false));
        if (args.Contains("--write-subs")) {
            if (mode == "hang") { File.WriteAllText(Path.Combine(folder, "hanging"), ""); Thread.Sleep(60000); }
            if (mode == "429") { Console.Error.WriteLine("ERROR: Unable to download video subtitles for 'en-GB': HTTP Error 429: Too Many Requests"); return 1; }
            if (mode == "ok") File.WriteAllText(Path.Combine(target, "subtitles.en-GB.srt"), "1\n00:00:00,000 --> 00:00:01,000\nHello\n");
            return 0;
        }
        File.WriteAllText(Path.Combine(target, VideoName), "video");
        Console.WriteLine("Selected: 137 | 1920x1080");
        string print = args.LastOrDefault(a => a.StartsWith("after_move:"));
        if (print != null) {
            string file = String.Concat(Path.Combine(target, VideoName).Select(c => c == '\\' || c == '"' ? "\\" + c : c < 128 ? c.ToString() : "\\u" + ((int)c).ToString("x4")));
            Console.WriteLine(print.Substring("after_move:".Length).Replace("%(filepath)j", "\"" + file + "\""));
        }
        return 0;
    }

    static class Tests {
        static int count;
        static string root, folder;
        static readonly List<string> reports = new List<string>();

        static void Check(bool ok, string name) {
            if (!ok) throw new Exception("FAIL: " + name);
            count++;
            Console.WriteLine("PASS: " + name);
        }

        // DownloadManager belongs to one UI context.
        sealed class TestContext : SynchronizationContext {
            readonly BlockingCollection<Action> callbacks = new BlockingCollection<Action>();
            public override void Post(SendOrPostCallback callback, object state) { callbacks.Add(() => callback(state)); }
            public void Pump(Task task) { while (!task.IsCompleted) { Action next; if (callbacks.TryTake(out next, 100)) next(); } task.GetAwaiter().GetResult(); }
        }

        internal static int Run(string self) {
            root = Path.Combine(Path.GetTempPath(), "LowTube download files " + Guid.NewGuid().ToString("N"));
            folder = Path.Combine(root, "Відео 1");
            try {
                foreach (string file in new[] { @"tools\js\node22\node.exe", @"tools\ffmpeg\ffmpeg.exe" }) {
                    Directory.CreateDirectory(Path.GetDirectoryName(Path.Combine(root, file)));
                    File.WriteAllText(Path.Combine(root, file), "");
                }
                Directory.CreateDirectory(folder);
                Directory.CreateDirectory(Path.Combine(root, "temp"));
                Environment.SetEnvironmentVariable("TMP", Path.Combine(root, "temp"));
                File.Copy(self, Path.Combine(root, @"tools\yt-dlp.exe"));
                typeof(Paths).GetField("Root").SetValue(null, root);
                if (Paths.Root != root) throw new Exception("FAIL: the test needs its own tools folder");
                L.Set("en");
                Dialog();
                OnlyOwnFiles();
                var context = new TestContext();
                SynchronizationContext.SetSynchronizationContext(context);
                context.Pump(Downloads());
                Console.WriteLine("TOTAL: " + count + " download file checks passed");
                return 0;
            } catch (Exception e) {
                Console.Error.WriteLine(e);
                return 1;
            } finally { try { Directory.Delete(root, true); } catch (IOException) { } catch (UnauthorizedAccessException) { } }
        }

        static void Mode(string value) { File.WriteAllText(Path.Combine(root, @"tools\mode.txt"), value); File.Delete(Calls); }
        static string Calls { get { return Path.Combine(root, @"tools\calls.txt"); } }
        static DownloadManager Manager() {
            return new DownloadManager(Path.Combine(root, "downloads.json"), () => new Settings { DownloadFolder = folder }, e => reports.Add(e.Message));
        }
        static async Task Wait(Func<bool> done, string what) {
            for (int i = 0; i < 2000; i++) { if (done()) return; await Task.Delay(10); }
            throw new Exception("FAIL: timed out: " + what);
        }

        static async Task Downloads() {
            string video = Path.Combine(folder, VideoName), subtitle = Path.Combine(folder, Path.GetFileNameWithoutExtension(VideoName) + ".en-gb.srt");

            // As saved by 1.3.3, without the new fields.
            File.WriteAllText(Path.Combine(root, "downloads.json"), "[{\"Id\":\"old\",\"Url\":\"" + Url + "\",\"Title\":\"Old\",\"Folder\":" + Json.Serializer().Serialize(folder) +
                ",\"State\":\"Completed\",\"Detail\":\"Saved\",\"LastOutput\":\"\",\"Selection\":{\"Kind\":\"MP4\",\"FormatId\":\"137\",\"Combined\":false,\"Height\":1080,\"Bitrate\":192,\"AudioOnly\":false}}]");
            var manager = Manager();
            Check(manager.Jobs.Count == 1 && manager.Jobs[0].State == "Completed" && manager.Jobs[0].Selection.FormatId == "137" && manager.Jobs[0].FilePath == "" && manager.Jobs[0].Selection.Subtitle == "",
                "an entry of an older version loads without a file name and without subtitles");

            Mode("ok");
            manager.Add(Url, "Plain", folder, new DownloadSelection { Kind = "MP4", FormatId = "137", Height = 1080 });
            await Wait(() => !manager.Busy && manager.Jobs[1].State != "Queued", "a plain download");
            var plain = manager.Jobs[1];
            Check(plain.State == "Completed" && plain.FilePath == video && plain.Detail == L.T("Saved to: {0}", video), "the exact file name comes from yt-dlp");
            Check(!plain.LastOutput.Contains("LowTube file"), "the file name line is not shown as progress");
            Check(File.ReadAllLines(Calls).Length == 1 && !File.ReadAllText(Calls).Contains("sub"), "without the option yt-dlp is asked for no subtitles");
            Check(DownloadFiles.Existing(plain) == video, "the finished file can be opened");

            var pick = new DownloadSelection { Kind = "MP4", FormatId = "137", Height = 1080, Subtitle = "en-GB" };
            foreach (string mode in new[] { "429", "none" }) {
                Mode(mode);
                reports.Clear();
                manager.Add(Url, "Sub " + mode, folder, pick);
                var job = manager.Jobs.Last();
                await Wait(() => !manager.Busy && job.State != "Queued", "subtitles " + mode);
                string reason = mode == "429" ? "HTTP Error 429" : L.T("YouTube did not provide them.");
                Check(job.State == "Completed" && job.FilePath == video && File.Exists(video) && !File.Exists(subtitle), "failed subtitles keep the video and complete the job: " + mode);
                Check(job.Detail.Split('\r')[0].Contains(reason) && job.Detail.EndsWith(L.T("Saved to: {0}", video)) && reports.Count == 1 && reports[0].Contains(reason),
                    "the first line of the details and one message explain the missing subtitles: " + mode);
            }

            Mode("ok");
            var retried = manager.Jobs.Last();
            manager.Retry(retried);
            await Wait(() => !manager.Busy && retried.State != "Queued", "retry");
            Check(retried.State == "Completed" && File.ReadAllText(subtitle).Contains("Hello") && !retried.Detail.Contains("ubtitles"), "Retry fetches the subtitles that failed and names them after the video");
            string[] calls = File.ReadAllLines(Calls);
            Check(calls.Length == 2 && !calls[0].Contains("-sub") && calls[1].Contains("--sub-langs en-GB") && calls[1].Contains("--skip-download") && !calls[1].Contains("auto"),
                "subtitles are a separate run for the chosen human track");
            File.WriteAllText(subtitle, "edited");
            manager.Retry(retried);
            await Wait(() => !manager.Busy && retried.State != "Queued", "second retry");
            Check(File.ReadAllText(subtitle) == "edited" && retried.State == "Completed", "an existing subtitle file is not overwritten");
            File.Delete(subtitle);

            Mode("hang");
            manager.Retry(retried);
            string hanging = Path.Combine(root, @"tools\hanging");
            await Wait(() => File.Exists(hanging), "hanging subtitles");
            manager.Cancel(retried);
            await Wait(() => !manager.Busy, "cancelled subtitles");
            Check(retried.State == "Completed" && retried.FilePath == video && retried.Detail.StartsWith(L.T("Subtitles were not saved: {0}", L.T("Cancelled"))), "cancelling the subtitles keeps the finished video");

            File.Delete(hanging);
            manager.Retry(retried);
            await Wait(() => File.Exists(hanging), "hanging subtitles before the exit");
            await manager.Shutdown();
            manager = Manager();
            var resumed = manager.Jobs.Last();
            Check(resumed.State == "Interrupted" && resumed.Selection.Subtitle == "en-GB", "a job interrupted by the exit keeps the subtitle choice");
            Mode("ok");
            manager.Retry(resumed);
            await Wait(() => !manager.Busy && resumed.State != "Queued", "resumed job");
            Check(resumed.State == "Completed" && File.Exists(subtitle), "the resumed job saves the subtitles");

            manager.Jobs[0].State = "Failed";
            manager.Jobs[1].State = "Interrupted";
            manager.ClearCompleted();
            Check(manager.Jobs.Select(j => j.State).SequenceEqual(new[] { "Failed", "Interrupted" }) && File.Exists(video) && File.Exists(subtitle), "Clear completed removes only completed entries and no files");
            Check(Manager().Jobs.Count == 2, "the cleared list is saved");
            Check(Directory.GetDirectories(Path.Combine(root, "temp"), "LowTube*").Length == 0 && calls[1].Contains(Path.Combine(root, "temp")), "no temporary subtitle folder is left");
        }

        static void OnlyOwnFiles() {
            Func<string, string, string> open = delegate(string file, string kind) {
                try { return DownloadFiles.Existing(new DownloadJob { State = "Completed", Folder = folder, FilePath = file, Selection = new DownloadSelection { Kind = kind } }); }
                catch (FileNotFoundException e) { return e.Message.StartsWith(L.T("The file was moved, renamed or deleted:")) ? "missing" : "?"; }
                catch (InvalidOperationException e) { return e.Message == L.T("LowTube does not know which file belongs to this download. Use “Open folder”.") ? "unknown" : "?"; }
            };
            string mine = Path.Combine(folder, "a.mp4"), program = Path.Combine(folder, "a.exe"), outside = Path.Combine(root, "b.mp4");
            foreach (string file in new[] { mine, program, outside }) File.WriteAllText(file, "x");
            Check(open(mine, "MP4") == mine, "a file of the job opens");
            Check(open(Path.Combine(folder, "gone.mp4"), "MP4") == "missing", "a moved or deleted file is explained");
            Check(open("", "MP4") == "unknown" && open(null, "MP4") == "unknown", "an entry without a file name is explained");
            Check(open(program, "MP4") == "unknown" && open(program, "exe") == "unknown" && open(mine, "MP3") == "unknown", "another file type is not opened");
            Check(open(outside, "MP4") == "unknown" && open(folder + @"\..\b.mp4", "MP4") == "unknown" && open("a.mp4", "MP4") == "unknown" && open("https://example.invalid/a.mp4", "MP4") == "unknown" && open(folder + "\\a|.mp4", "MP4") == "unknown",
                "a file outside the job's folder is not opened");
        }

        static object Tracks(string name, string ext) { return new object[] { new Dictionary<string, object> { { "ext", ext }, { "name", name }, { "url", "https://www.youtube.com/api/timedtext?v=x&fmt=" + ext } } }; }
        static T Field<T>(DownloadForm form, string name) { return (T)typeof(DownloadForm).GetField(name, BindingFlags.Instance | BindingFlags.NonPublic).GetValue(form); }

        static void Dialog() {
            var info = Json.Object("{\"title\":\"T\",\"formats\":[{\"format_id\":\"137\",\"url\":\"u\",\"vcodec\":\"avc1\",\"acodec\":\"none\",\"ext\":\"mp4\",\"height\":1080},{\"format_id\":\"140\",\"url\":\"u\",\"vcodec\":\"none\",\"acodec\":\"mp4a.40.2\",\"ext\":\"m4a\"}]}");
            info["automatic_captions"] = new Dictionary<string, object> { { "de", Tracks("German", "vtt") } };
            using (var form = new DownloadForm(new Settings(), info))
                Check(!Field<ComboBox>(form, "subtitles").Enabled && Field<ComboBox>(form, "subtitles").Items.Count == 1, "automatic captions alone leave the subtitle option off");
            info["subtitles"] = new Dictionary<string, object> { { "en-GB", Tracks("English (UK)", "vtt") }, { "uk-abcdefghijk", Tracks("Ukrainian - named", "vtt") }, { "live_chat", Tracks("", "json") } };
            foreach (int choice in new[] { 0, 1, 2 }) using (var form = new DownloadForm(new Settings { SubtitleLanguage = "uk" }, info)) {
                var subtitles = Field<ComboBox>(form, "subtitles");
                if (choice == 0) Check(subtitles.Enabled && subtitles.SelectedIndex == 0 && subtitles.Items.Count == 3 && subtitles.Items[0].ToString() == L.T("Off"), "human subtitles are offered and off by default");
                subtitles.SelectedIndex = choice;
                typeof(DownloadForm).GetMethod("Confirm", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(form, null);
                Check(form.Selection.Subtitle == new[] { "", "uk-abcdefghijk", "en-GB" }[choice], "the choice keeps yt-dlp's name of the track: " + form.Selection.Subtitle);
            }
            using (var form = new DownloadForm(new Settings(), info)) {
                Field<ComboBox>(form, "subtitles").SelectedIndex = 1;
                Field<ComboBox>(form, "mode").SelectedIndex = 1;
                typeof(DownloadForm).GetMethod("Confirm", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(form, null);
                Check(!Field<ComboBox>(form, "subtitles").Enabled && form.Selection.AudioOnly && form.Selection.Subtitle == "", "an audio download has no subtitle option");
            }
            Check(DownloadFiles.SubtitlePath(@"D:\V\a.b [x].mp4", "uk-abcdefghijk") == @"D:\V\a.b [x].uk.srt", "a named track gets a plain language in its file name");
            bool rejected = false;
            try { DownloadFiles.SubtitleArgs(".*", "x"); } catch (ArgumentException) { rejected = true; }
            Check(rejected && !DownloadFiles.ValidSubtitle("-en") && !DownloadFiles.ValidSubtitle("en\n") && !DownloadFiles.ValidSubtitle("..\\a"), "a damaged subtitle choice is rejected");
        }
    }
}
