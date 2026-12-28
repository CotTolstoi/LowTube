using System;
using System.Collections;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Windows.Forms;
using LowTube;

// Export and import of local playlists and channels, with a disposable profile, no network and no window.
static class LibraryBackupRegressionTests {
    const BindingFlags Hidden = BindingFlags.Instance | BindingFlags.NonPublic;
    static string data;

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        Console.WriteLine("PASS: " + name);
    }

    static string Key(int i) { return "synth" + i.ToString("D6"); }
    static string ChannelId(int i) { return "UC" + i.ToString("D22"); }
    static Video Item(int i) { return new Video { Id = Key(i), Title = "Відео " + i, Channel = "Channel " + i % 3, Url = "https://www.youtube.com/watch?v=" + Key(i) }; }
    static LocalPlaylist List(string id, string name, params int[] items) { return new LocalPlaylist { Id = id, Name = name, Items = items.Select(Item).ToList() }; }
    static LocalChannel Channel(int i) { return new LocalChannel { Id = ChannelId(i), Title = "Channel " + i }; }
    static List<LocalPlaylist> Lists(params LocalPlaylist[] items) { return items.ToList(); }
    static List<LocalChannel> Channels(int from, int count) { return Enumerable.Range(from, count).Select(Channel).ToList(); }
    static string Show(IEnumerable<LocalPlaylist> lists) { return String.Join(";", lists.Select(p => p.Id + "/" + p.Name + ":" + String.Join(",", p.Items.Select(v => Int32.Parse(v.Id.Substring(5)))))); }
    static string Counts(LibraryImport p) {
        return String.Join(" ", new[] { p.NewPlaylists, p.NewVideos, p.NewChannels.Count, p.KnownPlaylists, p.KnownVideos, p.KnownChannels, p.ExtraPlaylists, p.ExtraVideos, p.ExtraChannels, p.Invalid });
    }
    static LibraryImport Merge(LibraryBackup file, List<LocalPlaylist> lists, List<LocalChannel> channels = null) { return file.Merge(lists, channels ?? new List<LocalChannel>()); }
    static LibraryBackup Exported(params LocalPlaylist[] lists) { return LibraryBackup.Read(LibraryBackup.Write(lists, new List<LocalChannel>())); }
    static string Rejected(string text) {
        try { LibraryBackup.Read(text); return ""; } catch (FormatException) { return "damaged"; } catch (NotSupportedException) { return "newer"; }
    }

    static void RoundTrip() {
        var music = List("a", "Музика & «R\"B»", 3, 1, 3, 2);
        music.Items[0].Url += "&list=PLsynthetic&t=30";
        music.Items[1].Kind = "live"; music.Items[1].LiveStatus = "was_live"; music.Items[1].Duration = "1:00"; music.Items[1].Date = "01.02.2026"; music.Items[1].ChannelId = ChannelId(7);
        string text = LibraryBackup.Write(new[] { music, List("b", "Empty") }, Channels(1, 2));
        var plan = LibraryBackup.Read(text).Merge(new List<LocalPlaylist>(), new List<LocalChannel>());
        Check(Show(plan.Playlists) == "a/Музика & «R\"B»:3,1,3,2;b/Empty:", "an empty library gets the same names, order and repeated videos back");
        var live = plan.Playlists[0].Items[1];
        Check(plan.Playlists[0].Items[0].Url == music.Items[0].Url && live.Title == "Відео 1" && live.Channel == "Channel 1" && live.Kind == "live" && live.LiveStatus == "was_live" &&
            live.Duration == "1:00" && live.Date == "01.02.2026" && live.ChannelId == ChannelId(7), "the details of a video survive the round trip");
        Check(String.Join(",", plan.Channels.Select(c => c.ToString())) == String.Join(",", Channels(1, 2).Select(c => c.ToString())), "channels survive the round trip");
        Check(Json.Object(text).Keys.OrderBy(x => x).SequenceEqual(new[] { "Channels", "Format", "Playlists", "Version" }), "the file holds playlists, channels and its version only");
        var again = LibraryBackup.Read(text).Merge(plan.Playlists, plan.Channels);
        Check(!again.ChangesPlaylists && !again.ChangesChannels && Show(again.Playlists) == Show(plan.Playlists) && again.Channels.Count == 2, "the same file adds nothing the second time");
    }

    static void MergeOnlyAdds() {
        var mine = Lists(List("a", "Renamed here", 5, 1), List("x", "Mix", 9), List("y", "mix", 8));
        string before = Show(mine);
        var plan = Merge(Exported(List("a", "Old name", 2, 1, 3, 2), List("b", "Mix", 4, 9), List("c", "New", 6)), mine);
        Check(Show(plan.Playlists) == "a/Renamed here:5,1,2,3;x/Mix:9,4;y/mix:8;c/New:6", "a playlist is found by ID, then by exact name, and missing videos go to its end in file order");
        Check(Show(mine) == before, "the merge does not touch the current playlists");
        Check(Counts(plan) == "1 4 0 2 3 0 0 0 0 0", "the merge counts what is new and what is already here: " + Counts(plan));

        var file = Exported(List("a", "Mix", 1), List("b", "Mix", 2));
        plan = Merge(file, Lists(List("b", "Mix", 2)));
        Check(Show(plan.Playlists) == "b/Mix:2;a/Mix:1", "a playlist found by its ID does not also take in another one with the same name");
        plan = Merge(file, new List<LocalPlaylist>());
        Check(Show(plan.Playlists) == "a/Mix:1;b/Mix:2" && !Merge(file, plan.Playlists).ChangesPlaylists, "two playlists with one name stay two");
    }

    static void LimitsAreReported() {
        var full = List("a", "Full", Enumerable.Range(0, 999).ToArray());
        var file = Exported(List("a", "Full", 5, 2001, 2002, 2003), List("n1", "One", 1), List("n2", "Two", 1, 2));
        var mine = Lists(full);
        mine.AddRange(Enumerable.Range(0, 198).Select(i => List("p" + i, "Playlist " + i)));
        var plan = Merge(file, mine);
        Check(plan.Playlists.Count == 200 && plan.Playlists[0].Items.Count == 1000 && plan.Playlists[0].Items[999].Id == Key(2001) && Counts(plan) == "1 2 0 1 1 0 1 4 0 0", "full playlists and a full list of playlists stay within the limits: " + Counts(plan));
        plan = Merge(file, plan.Playlists);
        Check(!plan.ChangesPlaylists && plan.ExtraVideos == 4, "what did not fit is not half added by a second import");
        file = LibraryBackup.Read(LibraryBackup.Write(new LocalPlaylist[0], Channels(0, 5)));
        var channels = file.Merge(new List<LocalPlaylist>(), Channels(3, 98));
        Check(channels.Channels.Count == 100 && String.Join(",", channels.NewChannels.Select(c => c.Id)) == ChannelId(0) + "," + ChannelId(1) && channels.KnownChannels == 2 && channels.ExtraChannels == 1, "channels stay within the limit of 100");
        Check(channels.Summary().Contains(L.T("Will be added — playlists: {0}, videos: {1}, channels: {2}.", 0, 0, 2)) && channels.Summary().Split('\n').Length == 5, "the summary shows what is added, known and left out");
        var twice = LibraryBackup.Read(LibraryBackup.Write(new[] { List("big", "Big", Enumerable.Range(0, 1200).ToArray()) }, new LocalChannel[0]));
        plan = Merge(twice, new List<LocalPlaylist>());
        Check(plan.Playlists[0].Items.Count == 1000 && plan.ExtraVideos == 200, "a playlist from the file is limited to 1000 videos");
    }

    static void ForeignFilesAreRefused() {
        string good = LibraryBackup.Write(new[] { List("a", "Mix", 1) }, Channels(1, 1));
        Check(Rejected(good) == "", "an exported file is accepted");
        foreach (string text in new[] { null, "", "null", "[]", "5", "{}", good.Substring(0, good.Length - 1), good + "}", new string('\0', 40), good.Replace("LowTube library", "Other"),
            good.Replace("\"Version\":1", "\"Version\":0"), good.Replace("\"Playlists\"", "\"Lists\""), good.Replace("\"Channels\":[", "\"Channels\":[5,"), good.Replace("\"Name\":\"Mix\"", "\"Name\":[]"), good.Replace("\"Name\":\"Mix\"", "\"Name\":{}"), "{\"Format\":{\"Name\":\"other\"}}" })
            if (Rejected(text) != "damaged") throw new Exception("FAIL: accepted " + text);
        Check(true, "damaged and foreign files are refused");
        Check(Rejected("{\"Format\":\"LowTube library\",\"Version\":2,\"Playlists\":{\"other\":\"layout\"}}") == "newer", "a file of a newer version is recognized even when its contents changed");
    }

    static void EntriesAreValidated() {
        var bad = List("../a", "Mix", 1, 2);
        bad.Items[0].Title = " "; bad.Items[0].ChannelId = "../secret"; bad.Items[0].ChannelUrl = "https://evil.test/@name"; bad.Items[0].ChannelAvatarUrl = "https://evil.test/a.png";
        bad.Items[0].Kind = "playlist"; bad.Items[0].LiveStatus = "odd"; bad.Items[0].Id = "../../x";
        foreach (string url in new[] { "https://evil.test/watch?v=" + Key(5), "ftp://youtu.be/" + Key(5), "https://me:pass@youtu.be/" + Key(5), "https://www.youtube.com/playlist?list=PL1", "", null, "https://youtu.be/" + Key(5) + "?x=" + new string('a', 3000) })
            bad.Items.Add(new Video { Url = url });
        bad.Items.Add(null);
        string text = Json.Serializer().Serialize(new LibraryBackup { Format = "LowTube library", Version = 1,
            Playlists = Lists(bad, null, List("b", "\r\n", 1, 2), List("c", new string('n', 101)), List("d", "Same ID", 3), List("d", "Same ID", 4)),
            Channels = new List<LocalChannel> { Channel(1), Channel(1), null, new LocalChannel { Id = "../bad" }, new LocalChannel { Id = ChannelId(3) + "\n" }, new LocalChannel { Id = ChannelId(2), Title = new string('t', 300) } } });
        var file = LibraryBackup.Read(text);
        var video = file.Playlists[0].Items[0];
        Check(file.Playlists.Count == 3 && file.Playlists[0].Items.Count == 2 && file.Playlists[0].Id.Length == 32 && file.Playlists[1].Id == "d" && file.Playlists[2].Id != "d", "bad names, URLs and IDs are left out or replaced");
        Check(video.Id == Key(1) && video.Title == video.Url && video.ChannelId == "" && video.ChannelUrl == "" && video.ChannelAvatarUrl == "" && video.Kind == "video" && video.LiveStatus == "", "the details of a video are checked too");
        Check(file.Channels.Count == 2 && file.Channels[1].Title.Length == 250, "channels follow the rules of local subscriptions");
        var plan = Merge(file, new List<LocalPlaylist>());
        Check(plan.Invalid == 8 + 1 + 3 + 1 + 3 && plan.Summary().Contains(L.T("Invalid entries that are skipped: {0}.", 16)), "skipped entries are counted: " + plan.Invalid);
        Check(!Merge(LibraryBackup.Read(text), plan.Playlists).ChangesPlaylists, "a file with bad IDs still adds nothing the second time");
    }

    static T Field<T>(MainForm form, string name) { return (T)typeof(MainForm).GetField(name, Hidden).GetValue(form); }
    static void Call(MainForm form, string name, params object[] args) { typeof(MainForm).GetMethods(Hidden).Single(m => m.Name == name && m.GetParameters().Length == args.Length && m.GetParameters()[0].ParameterType == typeof(string)).Invoke(form, args); }
    static string At(string name) { return Path.Combine(data, name); }
    static List<LocalPlaylist> Stored() { return Json.Load(At("local-playlists.json"), new List<LocalPlaylist>()); }

    static MainForm Start(params LocalPlaylist[] lists) {
        foreach (string file in Directory.GetFiles(data)) File.Delete(file);
        Json.Save(At("settings.json"), new Settings { Language = "en" });
        Json.Save(At("local-playlists.json"), lists.ToList());
        LocalFeeds.Save(Channels(1, 1));
        return new MainForm();
    }
    // Returns what the user was asked and told.
    static string Import(MainForm form, string path, bool answer, Action whileAsking = null) {
        string asked = "", told = "";
        Call(form, "ImportLibrary", path, new Func<string, bool>(text => { asked = text; if (whileAsking != null) whileAsking(); return answer; }), new Action<string>(text => told += text));
        return (asked.Length > 0 ? "asked;" : "") + told;
    }
    static string State(MainForm form) {
        return Show(Field<List<LocalPlaylist>>(form, "localPlaylists")) + "|" + Convert.ToBase64String(File.ReadAllBytes(At("local-playlists.json"))) + "|" + Convert.ToBase64String(File.ReadAllBytes(LocalFeeds.StorePath));
    }

    static void ImportInTheApplication() {
        string file = At("library.json"), wrong = At("wrong.json");
        const string refused = "The library was not imported. Nothing was changed.\n\n";
        string text = LibraryBackup.Write(new[] { List("a", "Old", 2, 1), List("b", "New", 3) }, Channels(1, 3));
        using (var form = Start(List("a", "Mine", 1))) {
            File.WriteAllText(file, text); File.WriteAllText(wrong, text.Substring(9));
            var jobs = Field<IList>(form, "feedJobs"); int queued = jobs.Count;
            string before = State(form);
            Check(Import(form, file, false) == "asked;" && State(form) == before && jobs.Count == queued, "answering No changes nothing");
            Check(Import(form, wrong, true).StartsWith(refused, StringComparison.Ordinal) && State(form) == before, "a damaged file is reported without a question and changes nothing");
            File.WriteAllText(wrong, text.Replace("\"Version\":1", "\"Version\":2"));
            Check(Import(form, wrong, true) == refused + L.T("This file was made by a newer version of LowTube. Update LowTube to import it.") && State(form) == before, "a file of a newer version changes nothing");
            using (var big = File.Create(wrong)) big.SetLength(32 * 1024 * 1024 + 1);
            Check(Import(form, wrong, true) == refused + L.T("This is not a LowTube library file, or it is damaged.") && State(form) == before, "a file over 32 MB is refused");
            Check(Import(form, At("missing.json"), true).StartsWith(refused, StringComparison.Ordinal) && State(form) == before, "a missing file changes nothing");

            Check(Import(form, file, true, () => LocalFeeds.Save(Channels(1, 1).Concat(Channels(9, 1)).ToList())) == "asked;", "the user is asked once and no error is shown");
            Check(Show(Field<List<LocalPlaylist>>(form, "localPlaylists")) == "a/Mine:1,2;b/New:3" && Show(Stored()) == "a/Mine:1,2;b/New:3", "the imported playlists are in memory and on the disk");
            Check(String.Join(",", LocalFeeds.Load().Select(c => c.Id)) == String.Join(",", new[] { 1, 9, 2, 3 }.Select(ChannelId)), "a channel that was added while the question was open is kept");
            var added = jobs.Cast<object>().Skip(queued).Select(j => ((LocalChannel)j.GetType().GetField("Channel").GetValue(j)).Id).Distinct().ToList();
            Check(added.SequenceEqual(new[] { ChannelId(2), ChannelId(3) }), "the new channels are queued for the background feeds");
            before = State(form);
            Check(Import(form, file, true) == "There is nothing to add.\n\nAlready here — playlists: 2, videos: 3, channels: 3." && State(form) == before, "importing the file again says there is nothing to add");
        }
    }

    static void FailedSavesStayConsistent() {
        string file = At("library.json");
        string text = LibraryBackup.Write(new[] { List("a", "Old", 2, 1) }, Channels(1, 3));
        using (var form = Start(List("a", "Mine", 1))) {
            File.WriteAllText(file, text);
            string before = State(form);
            using (new FileStream(At("local-playlists.json"), FileMode.Open, FileAccess.Read, FileShare.Read))
                Check(Import(form, file, true).Contains("Nothing was changed.") && State(form) == before, "when the playlists cannot be saved, neither they nor the channels change");
            using (new FileStream(LocalFeeds.StorePath, FileMode.Open, FileAccess.Read, FileShare.Read))
                Check(Import(form, file, true).Contains("the channels were not saved") && Show(Field<List<LocalPlaylist>>(form, "localPlaylists")) == "a/Mine:1,2" && Show(Stored()) == "a/Mine:1,2" && LocalFeeds.Load().Count == 1,
                    "when only the channels cannot be saved, the user is told and the playlists match the disk");
            Check(Import(form, file, true) == "asked;" && LocalFeeds.Load().Count == 3 && Show(Stored()) == "a/Mine:1,2", "a second import completes the first one");
        }
    }

    static void ExportFromTheApplication() {
        using (var form = Start(List("a", "Mine", 2, 1))) {
            string told = "", path = At("backup.json");
            Action<string> failed = text => told += text;
            Call(form, "ExportLibrary", path, failed);
            var file = LibraryBackup.Read(File.ReadAllText(path));
            Check(told == "" && Show(file.Playlists) == "a/Mine:2,1" && file.Channels.Count == 1, "the file has the playlists and channels of the application");
            byte[] first = File.ReadAllBytes(path);
            using (new FileStream(LocalFeeds.StorePath, FileMode.Open, FileAccess.ReadWrite, FileShare.None)) Call(form, "ExportLibrary", path, failed);
            Check(told.StartsWith("The library was not exported.", StringComparison.Ordinal) && File.ReadAllBytes(path).SequenceEqual(first), "channels that cannot be read do not end in a backup without them");
        }
        byte[] original = File.ReadAllBytes(At("local-playlists.json"));
        MainForm unread;
        using (new FileStream(At("local-playlists.json"), FileMode.Open, FileAccess.ReadWrite, FileShare.None)) unread = new MainForm();
        using (unread) {
            string told = "";
            File.Copy(At("backup.json"), At("library.json"), true);
            Call(unread, "ExportLibrary", At("empty.json"), new Action<string>(text => told += text));
            Check(told.Length > 0 && !File.Exists(At("empty.json")), "playlists that could not be read at startup are not exported as an empty list");
            Check(Import(unread, At("library.json"), true).Contains("Nothing was changed.") && File.ReadAllBytes(At("local-playlists.json")).SequenceEqual(original), "an import does not replace playlists that could not be read");
        }
        UserData.TakeIssues();
    }

    static void Find() {
        var items = new List<Video> { new Video { Title = "Queen - Live Aid", Channel = "Музика" }, new Video { Title = "Aid", Channel = "Queen" }, new Video { Title = null, Channel = null } };
        Func<string, string> find = text => String.Join(",", LocalPlaylistRules.Find(items, text));
        Check(find("") == "0,1,2" && find("  ") == "0,1,2" && find(null) == "0,1,2", "an empty filter shows every video");
        Check(find("queen") == "0,1" && find("МУЗИКА aid") == "0" && find("queen zz") == "", "the filter finds words in the title or channel in any case");
    }

    [STAThread] static int Main() {
        data = Path.Combine(Path.GetTempPath(), "lowtube-library-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(data);
        typeof(Paths).GetField("Data").SetValue(null, data);
        try {
            if (Paths.Data != data) throw new Exception("FAIL: the test needs a disposable profile");
            // Otherwise the first DoEvents drops the context and the form's continuations run on pool threads.
            WindowsFormsSynchronizationContext.AutoInstall = false;
            SynchronizationContext.SetSynchronizationContext(new WindowsFormsSynchronizationContext());
            L.Set("en");
            RoundTrip(); MergeOnlyAdds(); LimitsAreReported(); ForeignFilesAreRefused(); EntriesAreValidated(); Find();
            ImportInTheApplication(); FailedSavesStayConsistent(); ExportFromTheApplication();
            return 0;
        } catch (Exception e) { Console.WriteLine(e); return 1; }
        finally { Directory.Delete(data, true); }
    }
}
