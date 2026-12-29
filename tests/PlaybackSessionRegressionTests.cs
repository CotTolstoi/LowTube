using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Pipes;
using System.Linq;
using System.Net;
using System.Reflection;
using System.Runtime.CompilerServices;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

// Hidden MainForm and the real Player state machine against a scripted mpv IPC peer.
// No network, no mpv, no window: the extractor is this executable copied as yt-dlp.exe.
public static class PlaybackSessionRegressionTests {
    const BindingFlags Hidden = BindingFlags.Instance | BindingFlags.NonPublic;
    const string A = "AAAAAAAAAAA", B = "BBBBBBBBBBB", C = "CCCCCCCCCCC", Live = "LLLLLLLLLLL", Unavailable = "UUUUUUUUUUU";
    static int count;

    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }

    static string Url(string id) { return "https://www.youtube.com/watch?v=" + id; }
    static T Get<T>(object owner, string name) { return (T)owner.GetType().GetField(name, Hidden).GetValue(owner); }
    static void Set(object owner, string name, object value) { owner.GetType().GetField(name, Hidden).SetValue(owner, value); }
    static object Call(object owner, string name, params object[] args) { return owner.GetType().GetMethod(name, Hidden).Invoke(owner, args); }

    static void Pump(Func<bool> done, string what) {
        var clock = Stopwatch.StartNew();
        while (!done()) {
            if (clock.Elapsed.TotalSeconds > 15) throw new TimeoutException("Fixture timed out: " + what);
            Application.DoEvents();
            Thread.Sleep(5);
        }
    }

    static void Settle() {
        var clock = Stopwatch.StartNew();
        while (clock.ElapsedMilliseconds < 400) { Application.DoEvents(); Thread.Sleep(5); }
    }

    // Replies like mpv and announces loads and staged transitions like lowtube.lua.
    sealed class FakeMpv : IDisposable {
        readonly NamedPipeServerStream pipe;
        int entry;
        public readonly List<string> Segments = new List<string>(), Commands = new List<string>();
        public readonly List<Dictionary<string, object>> Payloads = new List<Dictionary<string, object>>(), Staged = new List<Dictionary<string, object>>();
        public readonly Dictionary<string, object> Properties = new Dictionary<string, object> { { "time-pos", 100 }, { "speed", 1 }, { "pause", false } };
        public int Loads, MenuStates;
        public volatile bool RejectLoads, FailPlayNext;

        public FakeMpv(string name) {
            pipe = new NamedPipeServerStream(name, PipeDirection.InOut, 1, PipeTransmissionMode.Byte, PipeOptions.Asynchronous, 65536, 65536);
            new Thread(Serve) { IsBackground = true }.Start();
        }

        void Write(object message) {
            var bytes = Encoding.UTF8.GetBytes(Json.Serializer().Serialize(message) + "\n");
            lock (pipe) pipe.Write(bytes, 0, bytes.Length);
        }

        void Host(params string[] args) { Write(new Dictionary<string, object> { { "event", "client-message" }, { "args", args } }); }

        void Opened() {
            int id = ++entry;
            foreach (string kind in new[] { "start-file", "file-loaded", "playback-restart" })
                Write(new Dictionary<string, object> { { "event", kind }, { "playlist_entry_id", id } });
        }

        public void StartNext(string ticket) { Host("lowtube-next-start", ticket); Opened(); }

        // The current file ends (optionally unannounced) and the prepared one cannot be opened.
        public void FailNext(string ticket, bool announceEnd, string reason = "eof") {
            if (announceEnd) Write(new Dictionary<string, object> { { "event", "end-file" }, { "playlist_entry_id", entry }, { "reason", reason } });
            Host("lowtube-next-start", ticket);
            Failed();
        }

        void Failed() {
            int id = ++entry;
            Write(new Dictionary<string, object> { { "event", "start-file" }, { "playlist_entry_id", id } });
            Write(new Dictionary<string, object> { { "event", "end-file" }, { "playlist_entry_id", id }, { "reason", "error" }, { "file_error", "loading failed" } });
        }

        public volatile bool CloseOnLoad; // The user closed the empty window just before this load arrived.
        public void WindowClosed() { Host("lowtube-closed"); }

        public void SeekReload(string session) { Host("lowtube-seek-reload", session); Opened(); }

        void Serve() {
            try {
                pipe.WaitForConnection();
                using (var reader = new StreamReader(pipe, Encoding.UTF8)) {
                    string line;
                    while ((line = reader.ReadLine()) != null) {
                        var message = Json.Object(line);
                        var command = ((System.Collections.IEnumerable)message["command"]).Cast<object>().Select(Convert.ToString).ToArray();
                        string name = command.Length > 1 ? command[1] : "";
                        object data = null;
                        lock (Commands) Commands.Add(String.Join(" ", command.Take(command[0] == "script-message" && name != "lowtube-stop" ? 2 : 3)));
                        if (command[0] == "get_property") lock (Properties) Properties.TryGetValue(name, out data);
                        Write(new Dictionary<string, object> { { "request_id", message["request_id"] }, { "error", "success" }, { "data", data } });
                        if (command[0] != "script-message") continue;
                        if (name == "lowtube-sponsorblock") lock (Segments) Segments.Add(command[2]);
                        else if (name == "lowtube-load") { Loads++; lock (Payloads) Payloads.Add(Json.Object(command[2])); if (CloseOnLoad) { CloseOnLoad = false; Host("lowtube-stopped", ""); WindowClosed(); } else if (RejectLoads) Failed(); else Opened(); }
                        else if (name == "lowtube-menu-state") MenuStates++;
                        else if (name == "lowtube-stage") { var staged = Json.Object(command[2]); lock (Staged) Staged.Add(staged); Host("lowtube-stage-ready", Json.Str(staged, "session")); }
                        else if (name == "lowtube-play-next") { if (FailPlayNext) FailNext(command[3], true, "stop"); else StartNext(command[3]); }
                        else if (name == "lowtube-cancel-next") Host("lowtube-next-cancelled", command[2]);
                    }
                }
            } catch (IOException) { } catch (ObjectDisposedException) { }
        }

        public void Dispose() { pipe.Dispose(); }
    }

    static Dictionary<string, object> Info(string id) {
        return new Dictionary<string, object> { { "id", id }, { "title", "Video " + id[0] }, { "channel", "Channel" }, { "duration", 600 } };
    }

    static WatchEntry Stage(MainForm form, Player player, string id, string ticket) {
        var entry = new WatchEntry { Video = new Video { Id = id, Url = Url(id), Title = "Video " + id[0] } };
        Get<List<WatchEntry>>(form, "watchQueue").Add(entry);
        var type = typeof(MainForm).GetNestedType("PreparedItem", BindingFlags.NonPublic);
        var item = Activator.CreateInstance(type, true);
        foreach (var pair in new Dictionary<string, object> {
            { "Owner", player.Session }, { "Ticket", ticket }, { "Entry", entry }, { "Info", Info(id) }, { "Audio", false }, { "ExpiresAt", DateTime.UtcNow.AddHours(1) },
            { "Media", new Media { Title = "Video " + id[0], VideoUrl = "https://example.invalid/" + id } } })
            type.GetField(pair.Key).SetValue(item, pair.Value);
        Set(form, "prepared", item);
        var staged = new TaskCompletionSource<bool>(); staged.SetResult(true);
        Set(player, "nextOwner", player.Session); Set(player, "nextTicket", ticket); Set(player, "staged", staged);
        return entry;
    }

    // Runs from the message loop, where WinForms keeps its synchronization context installed for awaits.
    static void OnUi(MainForm form, Action action) {
        bool started = false;
        form.BeginInvoke(new Action(delegate { action(); started = true; }));
        Pump(() => started, "UI call");
    }

    static Dictionary<string, object> Sample(Player player, double position, params object[] extra) {
        var sample = new Dictionary<string, object> { { "session", player.Session }, { "time-pos", position }, { "duration", 600 }, { "pause", false }, { "seeking", false }, { "paused-for-cache", false } };
        for (int i = 0; i < extra.Length; i += 2) sample[(string)extra[i]] = extra[i + 1];
        return sample;
    }

    static string LoadOption(FakeMpv mpv, string name) { return Json.Str((Dictionary<string, object>)mpv.Payloads.Last()["options"], name); }

    static void Recover(MainForm form, string what) {
        Get<RecoveryBudget>(form, "recoveryBudget").Reset();
        OnUi(form, () => Call(form, "RequestRecovery", "test"));
        Pump(() => !Get<bool>(form, "recovering"), what);
    }

    static void QueueListChecks(MainForm form) {
        var queue = Get<List<WatchEntry>>(form, "watchQueue");
        Func<int, List<WatchEntry>> entries = n => Enumerable.Range(0, n).Select(i => new WatchEntry { Video = new Video { Id = "q" + i, Url = Url(A), Title = "Title " + i } }).ToList();
        queue.Clear(); queue.AddRange(entries(5000));
        using (var host = new Form { ShowInTaskbar = false }) {
            var list = (ListView)Call(form, "QueueList"); Set(form, "queueList", list); host.Controls.Add(list);
            var handles = new[] { host.Handle, list.Handle };
            Action refresh = () => Call(form, "RefreshQueueRows"); Func<WatchEntry> chosen = () => (WatchEntry)Call(form, "ChosenQueueEntry");
            try {
                refresh();
                Check(list.VirtualMode && list.VirtualListSize == 5000 && list.Items[4999].Text == "Title 4999" && chosen() == null, "a long queue is shown without creating its rows");
                var item = queue[2500]; Call(form, "SelectQueue", item);
                QueueRules.Move(queue, 2500, 2501); refresh();
                Check(chosen() == item && list.SelectedIndices.Count == 1 && list.SelectedIndices[0] == 2501, "the selection follows an entry that was moved");
                queue.RemoveAt(0); Check(chosen() == item, "a queue change does not change the chosen entry before the refresh");
                refresh(); Check(chosen() == item && list.SelectedIndices[0] == 2500, "the selection stays on its entry when another one is removed");
                item.Error = "failed"; refresh(); Check(list.Items[2500].SubItems[1].Text == "failed", "the state of an entry is updated");
                queue.Remove(item); refresh(); Check(chosen() == null && list.SelectedIndices.Count == 0, "removing the chosen entry selects nothing");
                Call(form, "SelectQueue", queue[4000]); queue.RemoveRange(3, queue.Count - 3); refresh();
                Check(list.VirtualListSize == 3 && chosen() == null, "a shorter queue keeps no row beyond its end");
                queue.Clear(); refresh(); Check(list.VirtualListSize == 0 && chosen() == null, "an empty queue has no rows");
            } finally { Set(form, "queueList", null); }
        }
    }

    static void PauseIntentChecks(MainForm form, Player player, FakeMpv mpv) {
        mpv.Properties["pause"] = true; mpv.Properties["user-data/lowtube-seek-hold"] = true;
        Recover(form, "recovery during a seek");
        Check(LoadOption(mpv, "pause") == "no", "recovery during a guarded seek resumes playing");
        Set(player, "playing", false); // The stream already failed; only the last sample is left.
        Set(form, "latestPlayback", Sample(player, 100, "pause", true, "pause-intent", false));
        Recover(form, "recovery after a failed seek");
        Check(LoadOption(mpv, "pause") == "no", "recovery after a seek that failed resumes playing");
        int loads = mpv.Loads;
        Set(form, "initializing", false); // Normally cleared once the window is shown.
        OnUi(form, () => Call(form, "VideoSettings", "height", "480"));
        Pump(() => !Get<bool>(form, "videoSettingsOpen"), "quality change during a seek");
        Check(Get<Settings>(form, "settings").Height == 480 && mpv.Loads == loads + 1 && LoadOption(mpv, "pause") == "no", "a quality change during a guarded seek keeps playing");
        mpv.Properties["user-data/lowtube-seek-hold"] = false;
        Recover(form, "recovery of a paused video");
        Check(LoadOption(mpv, "pause") == "yes", "recovery keeps a pause the user asked for");
        mpv.Properties["pause"] = false;
    }

    static void DroppedPrefetchChecks(MainForm form, Player player, FakeMpv mpv) {
        string owner = player.Session;
        Get<List<WatchEntry>>(form, "watchQueue").Clear();
        Stage(form, player, B, "dropped"); Set(form, "preloadAttempt", owner);
        mpv.SeekReload("another-session"); Settle();
        Check(player.HasPrepared(owner) && Get<object>(form, "prepared") != null, "a late reload notice of another session keeps the prepared video");
        mpv.SeekReload(owner); Settle();
        Check(!player.HasPrepared(owner) && player.Running && player.Session == owner, "a backward-seek reload drops the prepared video that mpv has removed");
        Check(Get<object>(form, "prepared") == null && Get<string>(form, "preloadAttempt") == "", "the next video can be prepared again after a backward-seek reload");
        Get<List<WatchEntry>>(form, "watchQueue").Clear();
    }

    static int Extractions(string id) {
        string calls = Path.Combine(Paths.Root, "tools", "calls.txt");
        return File.Exists(calls) ? File.ReadAllLines(calls).Count(x => x == id) : 0;
    }

    static void FailedPrefetchChecks(MainForm form, Player player, FakeMpv mpv) {
        var queue = Get<List<WatchEntry>>(form, "watchQueue");
        foreach (bool announced in new[] { true, false }) {
            string kind = announced ? "after the end of the current video" : "before the host saw the end of the current video";
            string id = announced ? B : A, previous = Get<string>(form, "mediaUrl");
            var primed = (Task)Call(new Backend(Get<Settings>(form, "settings")), "ResolvePlayback", Url(id), false, CancellationToken.None, new Action<string>(delegate { }), false, true, false);
            Pump(() => primed.IsCompleted, "stream preparation");
            int loads = mpv.Loads, extractions = Extractions(id);
            OnUi(form, () => Call(form, "OnPlaybackProgress", Sample(player, 585, "ending", true)));
            Stage(form, player, id, "broken-" + id);
            mpv.FailNext("broken-" + id, announced);
            Pump(() => mpv.Loads > loads && Get<object>(form, "operation") == null && !Get<bool>(form, "advancingQueue"), "regular open after a failed prefetch");
            Check(player.Running && Get<string>(form, "mediaId") == id && queue.Count == 0, "a prepared video that fails to open " + kind + " is opened regularly");
            Check(Extractions(id) > extractions, "the failed link is not reused " + kind);
            Check(Get<string>(form, "waitingPrepared") == "" && Get<object>(form, "prepared") == null, "no transition stays pending " + kind);
            Check(Get<Dictionary<string, WatchedVideo>>(form, "watched")[ResumeRules.Key(previous)].Complete, "the finished video is still marked watched " + kind);
        }
        // The failure notice was not handled (a request was running): the transition deadline does the same.
        int before = mpv.Loads;
        Stage(form, player, C, "broken-late");
        Set(form, "waitingPrepared", player.Session); Set(form, "resumeSession", ""); Set(form, "preparedDeadline", DateTime.MinValue);
        Set(player, "playing", false); Set(player, "nextTicket", null); Set(player, "session", "broken-late");
        OnUi(form, () => Call(form, "CheckPreparedTransition"));
        Pump(() => mpv.Loads > before && Get<object>(form, "operation") == null && !Get<bool>(form, "advancingQueue"), "transition deadline");
        Check(Get<string>(form, "mediaId") == C && queue.Count == 0, "the transition deadline reopens a prepared video that is not running");
    }

    static void PlaylistModeChecks(MainForm form, Player player, FakeMpv mpv) {
        var queue = Get<List<WatchEntry>>(form, "watchQueue");
        var playlist = new Video { Url = "https://www.youtube.com/playlist?list=PLtest0000000000000", Title = "Playlist", Kind = "playlist" };
        string session = player.Session;
        Func<bool> idle = () => queue.Count == 1 && queue[0].Error.Length > 0 && Get<object>(form, "operation") == null && !Get<bool>(form, "advancingQueue");
        OnUi(form, () => Call(form, "Play", true, playlist, false));
        Pump(idle, "failing audio playlist");
        Check(player.Running && player.Session == session && !Get<bool>(form, "mediaAudio"), "an audio playlist that fails to load leaves the playing video in video mode");
        // The stream breaks while the audio playlist is still loading; recovery waits for that request.
        queue.Clear(); Get<RecoveryBudget>(form, "recoveryBudget").Reset();
        OnUi(form, () => Call(form, "Play", true, playlist, false));
        Pump(() => Get<object>(form, "operation") != null, "audio playlist request");
        OnUi(form, delegate { Set(player, "playing", false); Call(form, "RequestRecovery", "test"); });
        Pump(() => idle() && !Get<bool>(form, "recovering"), "recovery after a failing audio playlist");
        Check(player.Running && LoadOption(mpv, "vid") == "auto" && !Get<bool>(form, "mediaAudio"), "a video recovered after a failed audio playlist stays in video mode");
        Recover(form, "second recovery");
        Check(LoadOption(mpv, "vid") == "auto", "the next recovery keeps the picture");
        queue.Clear(); queue.Add(new WatchEntry { Video = new Video { Id = B, Url = Url(B), Title = "Video B" } });
        OnUi(form, () => Call(form, "AdvanceQueue", true, true));
        Pump(() => queue.Count == 0 && !Get<bool>(form, "advancingQueue"), "audio queue");
        Check(Get<bool>(form, "mediaAudio") && LoadOption(mpv, "vid") == "no", "a requested audio queue opens as audio");
        int menus = mpv.MenuStates;
        OnUi(form, () => Call(form, "VideoSettings", "height", "720")); Settle();
        Check(mpv.MenuStates == menus + 1, "a quick setting refused during audio playback releases the in-player menu");
        Set(player, "playing", false); Set(form, "mediaAudio", false); Set(form, "resumeSession", "");
        OnUi(form, () => Call(form, "Play", true, playlist, false));
        Pump(idle, "failing audio playlist without playback");
        Check(Get<bool>(form, "mediaAudio"), "retrying a failed audio playlist from the queue stays in audio mode when nothing is playing");
        queue.Clear();
    }

    static void FailedStartChecks(MainForm form, Player player, FakeMpv mpv) {
        Func<bool> idle = () => Get<object>(form, "operation") == null && !Get<bool>(form, "videoSettingsOpen");
        Func<string, Video> video = id => new Video { Id = id, Url = Url(id), Title = "Video " + id[0] };
        OnUi(form, () => Call(form, "Play", false, video(C), true)); Pump(idle, "playback");
        Check(player.Running && Get<bool>(form, "miniPlayerVisible"), "the mini-player shows the playing video");
        OnUi(form, () => Call(form, "Play", false, video(Unavailable), true)); Pump(idle, "unavailable video");
        Check(player.Running && Get<bool>(form, "miniPlayerVisible"), "a video that cannot be resolved leaves the playing one in the mini-player");
        mpv.RejectLoads = true;
        OnUi(form, () => Call(form, "Play", false, video(A), true)); Pump(idle, "failed start");
        Check(!player.Running && !Get<bool>(form, "miniPlayerVisible"), "a failed start does not leave the replaced video in the mini-player");
        mpv.RejectLoads = false;
        OnUi(form, () => Call(form, "Play", false, video(C), true)); Pump(idle, "playback");
        mpv.RejectLoads = true;
        OnUi(form, () => Call(form, "VideoSettings", "height", Get<Settings>(form, "settings").Height == 480 ? "720" : "480")); Pump(idle, "failed quality change");
        Check(!player.Running && !Get<bool>(form, "miniPlayerVisible"), "a failed quality change does not leave the closed video in the mini-player");
        mpv.RejectLoads = false;
        OnUi(form, () => Call(form, "Play", false, video(C), true)); Pump(idle, "playback");
        var queue = Get<List<WatchEntry>>(form, "watchQueue"); queue.Clear();
        var entry = Stage(form, player, Unavailable, "broken-manual");
        mpv.FailPlayNext = true;
        OnUi(form, () => Call(form, "AdvanceQueue", true, null));
        Pump(() => idle() && !Get<bool>(form, "advancingQueue"), "manual next onto a broken prepared video");
        Check(!player.Running && queue.Single() == entry && entry.Error.Length > 0, "a prepared video that can neither open nor be resolved again stays in the queue as failed");
        Check(!Get<bool>(form, "miniPlayerVisible"), "a failed manual next does not leave the closed video in the mini-player");
        mpv.FailPlayNext = false; queue.Clear();
        OnUi(form, () => Call(form, "Play", false, video(C), true)); Pump(idle, "playback");
        Stage(form, player, Unavailable, "broken-busy"); mpv.FailPlayNext = true;
        using (var other = new CancellationTokenSource()) {
            // A search started while the prepared video is still failing: Play returns at once.
            OnUi(form, delegate { Call(form, "AdvanceQueue", true, null); Set(form, "operation", other); });
            Pump(() => !Get<bool>(form, "advancingQueue"), "manual next while another operation runs");
            OnUi(form, () => Set(form, "operation", null));
        }
        Check(!player.Running && !Get<bool>(form, "miniPlayerVisible"), "a failed manual next hides the mini-player although another operation is running");
        mpv.FailPlayNext = false; queue.Clear();
        OnUi(form, () => Call(form, "Play", false, video(C), true)); Pump(idle, "playback");
        // Between recovery attempts nothing is running and the player has no session either.
        OnUi(form, delegate { Set(player, "playing", false); Set(player, "session", Get<string>(form, "resumeSession")); Call(form, "RequestRecovery", "test"); Set(player, "session", null); Call(form, "AdvanceQueue", true, null); });
        Pump(() => !Get<bool>(form, "recovering"), "recovery with an empty queue");
        Check(player.Running && Get<string>(form, "mediaId") == C && Get<bool>(form, "miniPlayerVisible"), "Next on an empty queue does not cancel the recovery of the current video");
        Set(player, "playing", false); // The next checks start with nothing playing.
    }

    // A window that closes and opens again looks like a restart of the player.
    static void WindowHoldChecks(MainForm form, Player player, FakeMpv mpv) {
        Func<bool> idle = () => Get<object>(form, "operation") == null && Get<Task>(form, "activePlay") == null;
        Func<List<string>> window = () => { lock (mpv.Commands) return mpv.Commands.Where(x => x.StartsWith("script-message lowtube-stop") || x == "script-message lowtube-close-window").ToList(); };
        Action clear = () => { lock (mpv.Commands) mpv.Commands.Clear(); };
        Open(form, C); Settle(); clear();
        int loads = mpv.Loads;
        OnUi(form, () => Call(form, "Play", false, VideoOf(B), false)); Pump(idle, "switch"); Settle();
        Check(mpv.Loads == loads + 1 && window().Count == 0, "another video replaces the playing one in the same window");
        loads = mpv.Loads;
        OnUi(form, delegate { Call(form, "Play", false, VideoOf(A), false); Call(form, "Play", false, VideoOf(A), false); Call(form, "Play", false, VideoOf(A), false); });
        Pump(idle, "repeated clicks"); Settle();
        Check(mpv.Loads == loads + 1 && window().Count == 0 && player.Running && Get<string>(form, "mediaId") == A, "repeated clicks on a video that is opening open it once");
        mpv.RejectLoads = true; loads = mpv.Loads;
        OnUi(form, () => Call(form, "Play", false, VideoOf(C), false)); Pump(idle, "failed start"); Settle();
        var sent = window();
        Check(mpv.Loads > loads + 1 && sent.Take(sent.Count - 1).All(x => x == "script-message lowtube-stop keep-window") && sent.Last() == "script-message lowtube-close-window", "all attempts use one window, which closes after the last one failed");
        Check(!player.WindowHeld, "no empty window is left behind");
        mpv.RejectLoads = false; Open(form, C); clear();
        Set(form, "playingEntry", null); Get<List<WatchEntry>>(form, "watchQueue").Clear(); Get<Settings>(form, "settings").AutoNext = true;
        Get<List<WatchEntry>>(form, "watchQueue").Add(new WatchEntry { Video = VideoOf(B) });
        End(form, player, 599.9);
        Check(player.Running && Get<string>(form, "mediaId") == B && window().Count == 0, "the next video of the queue opens in the window of the finished one");
        End(form, player, 599.9);
        Check(!player.Running && String.Join("|", window()) == "script-message lowtube-close-window", "the window closes when the queue has ended");
        Open(form, C); clear(); int stops = 0; Action stopped = () => stops++; player.Stopped += stopped;
        // The report is in the pipe before the UI thread goes on, so it is always read before the next video can open.
        OnUi(form, delegate { Call(player, "CancelPlayback"); Call(form, "Play", false, VideoOf(B), false); Task.Run(() => mpv.WindowClosed()).Wait(); });
        Pump(idle, "closed between two streams"); Settle();
        Check(stops == 1 && !player.Running, "closing the empty window cancels the video that is being opened");
        Open(form, C); stops = 0; mpv.CloseOnLoad = true;
        var clock = Stopwatch.StartNew();
        OnUi(form, () => Call(form, "Play", false, VideoOf(B), false)); Pump(idle, "closed while the video was being sent"); Settle(); player.Stopped -= stopped;
        Check(stops == 1 && !player.Running && !Get<bool>(form, "miniPlayerVisible") && clock.Elapsed.TotalSeconds < 10, "closing it while the next video is being sent cancels that video too");
        Set(player, "playing", false); // The next checks start with nothing playing.
    }

    static Video VideoOf(string id) { return new Video { Id = id, Url = Url(id), Title = "Video " + id[0], LiveStatus = id == Live ? "is_live" : "" }; }

    static void Open(MainForm form, string id, bool audio = false) {
        OnUi(form, () => Call(form, "Play", audio, VideoOf(id), true)); Pump(() => Get<object>(form, "operation") == null, "playback of " + id);
        if (Get<string>(form, "mediaId") != id || !Get<Player>(form, "player").Running) throw new Exception("fixture could not open " + id);
    }

    // What the extractor answers for the live stream, or "offline" for a missing connection.
    static void Extractor(string mode) { File.WriteAllText(Path.Combine(Paths.Root, "tools", "mode.txt"), mode); }

    static void OnAir(MainForm form) { Extractor("is_live"); new Backend(Get<Settings>(form, "settings")).InvalidateStreamCache(Url(Live)); }

    // mpv reports the end of the current stream, as after its last sample.
    static void End(MainForm form, Player player, double position, params object[] extra) {
        string session = player.Session; Task ended = null;
        OnUi(form, delegate { Call(form, "OnPlaybackProgress", Sample(player, position, extra)); Set(player, "playing", false); ended = (Task)Call(form, "OnEnded", session, false); });
        Pump(() => ended.IsCompleted && !Get<bool>(form, "recovering") && !Get<bool>(form, "advancingQueue") && Get<object>(form, "operation") == null, "end of the stream");
        Settle();
    }

    static void LiveEndChecks(MainForm form, Player player, FakeMpv mpv) {
        var queue = Get<List<WatchEntry>>(form, "watchQueue");
        Action<string> start = mode => { OnAir(form); Open(form, Live); queue.Clear(); queue.Add(new WatchEntry { Video = VideoOf(B) }); Extractor(mode); };
        start("is_live"); int loads = mpv.Loads;
        End(form, player, 200);
        Check(player.Running && Get<string>(form, "mediaId") == Live && Get<bool>(form, "mediaLive") && mpv.Loads == loads + 1 && queue.Count == 1, "a live stream that loses its connection is opened again instead of the next video");
        End(form, player, 15); End(form, player, 15);
        Check(player.Running && Get<string>(form, "mediaId") == B && queue.Count == 0 && mpv.Loads == loads + 3, "a live stream that keeps ending is left for the next video after two attempts");
        start("was_live"); loads = mpv.Loads;
        End(form, player, 200);
        Check(player.Running && Get<string>(form, "mediaId") == B && queue.Count == 0 && mpv.Loads == loads + 1, "a finished broadcast continues with the queue and does not open its recording");
        start("ended");
        End(form, player, 200);
        Check(player.Running && Get<string>(form, "mediaId") == B && queue.Count == 0, "the queue continues when a finished broadcast can no longer be resolved");
        start("is_live"); mpv.RejectLoads = true;
        string session = player.Session; Task ended = null;
        OnUi(form, delegate { Call(form, "OnPlaybackProgress", Sample(player, 200)); Set(player, "playing", false); ended = (Task)Call(form, "OnEnded", session, false); });
        Pump(() => Get<RecoveryBudget>(form, "recoveryBudget").Attempts == 2, "second live attempt"); Pump(() => !Get<bool>(form, "recovering"), "failed live recovery");
        mpv.RejectLoads = false;
        Pump(() => ended.IsCompleted, "queue after a failed live recovery");
        Check(queue.Count == 0 && Get<string>(form, "mediaId") == B, "the queue continues when a live stream cannot be opened again");
        start("is_live"); Get<Settings>(form, "settings").AutoRecover = false; loads = mpv.Loads;
        End(form, player, 200);
        Check(Get<string>(form, "mediaId") == B && queue.Count == 0 && mpv.Loads == loads + 1, "with automatic recovery off the end of a live stream continues the queue at once");
        Get<Settings>(form, "settings").AutoRecover = true;
        start("was_live"); queue.Clear();
        End(form, player, 200);
        Check(!player.Running && !Get<bool>(form, "miniPlayerVisible") && Get<string>(form, "resumeSession") == "", "a finished broadcast without a next video closes the mini-player");
        start("was_live"); Get<Settings>(form, "settings").AutoNext = false;
        End(form, player, 200);
        Check(!player.Running && queue.Count == 1 && Get<Control>(form, "status").Text == L.T("Player stopped"), "without automatic advance a finished broadcast does not look like it is still being restored");
        Get<Settings>(form, "settings").AutoNext = true;
    }

    static void SpeedChecks(MainForm form, Player player, FakeMpv mpv) {
        var queue = Get<List<WatchEntry>>(form, "watchQueue"); queue.Clear();
        Func<bool> idle = () => Get<object>(form, "operation") == null && !Get<bool>(form, "advancingQueue");
        Open(form, C); mpv.Properties["speed"] = 1.5;
        queue.Add(new WatchEntry { Video = VideoOf(B) });
        OnUi(form, () => Call(form, "AdvanceQueue", true, null)); Pump(idle, "manual next");
        Check(Get<string>(form, "mediaId") == B && LoadOption(mpv, "speed") == "1.5", "Next onto a video that was not prepared keeps the speed");
        queue.Add(new WatchEntry { Video = VideoOf(A) }); mpv.Properties["speed"] = 1; // Idle mpv is back at the default.
        End(form, player, 599, "speed", 1.5, "ending", true);
        Check(Get<string>(form, "mediaId") == A && LoadOption(mpv, "speed") == "1.5", "automatic advance keeps the speed of the video that ended");
        mpv.Properties["speed"] = 1.5; OnAir(form);
        queue.Add(new WatchEntry { Video = VideoOf(Live) });
        OnUi(form, () => Call(form, "AdvanceQueue", true, null)); Pump(idle, "next live");
        Check(Get<string>(form, "mediaId") == Live && LoadOption(mpv, "speed") == "1", "a live stream starts at normal speed");
        Open(form, C);
        Check(LoadOption(mpv, "speed") == "1", "a video the user opens starts at normal speed");
        queue.Add(new WatchEntry { Video = VideoOf(B) });
        OnUi(form, () => Call(form, "AdvanceQueue", true, false)); Pump(idle, "new list");
        Check(LoadOption(mpv, "speed") == "1", "a newly started list starts at normal speed");
        Open(form, C, true); mpv.Properties["pause"] = true;
        OnUi(form, Get<Action>(Get<MiniPlayerBar>(form, "miniPlayer"), "SwitchToVideoRequested")); Pump(idle, "switch to video");
        Check(!Get<bool>(form, "mediaAudio") && LoadOption(mpv, "speed") == "1.5" && LoadOption(mpv, "pause") == "yes", "switching the playing audio to video keeps its speed and pause");
        OnUi(form, () => Call(form, "Play", true, VideoOf(C), false)); Pump(idle, "audio of the paused video");
        Check(Get<bool>(form, "mediaAudio") && LoadOption(mpv, "speed") == "1.5" && LoadOption(mpv, "pause") == "no", "a Play command for the other mode starts a paused video");
        mpv.Properties["pause"] = false; mpv.Properties["speed"] = 1;
    }

    static void InterruptedPlayChecks(MainForm form, Player player, FakeMpv mpv) {
        var play = Get<Action>(Get<MiniPlayerBar>(form, "miniPlayer"), "PlayPauseRequested");
        var settings = Get<Settings>(form, "settings");
        Open(form, C); Extractor("offline"); int loads = mpv.Loads;
        End(form, player, 200, "speed", 1.5);
        Check(!player.Running && Get<bool>(form, "miniPlayerVisible") && mpv.Loads == loads, "a video that cannot be restored stays in the mini-player");
        OnUi(form, play); Pump(() => Get<object>(form, "operation") == null, "play while offline"); Settle();
        Check(!player.Running && Get<bool>(form, "miniPlayerVisible") && mpv.Loads == loads, "Play while still offline keeps the video in the mini-player");
        Extractor(""); settings.ResumePlayback = false;
        OnUi(form, delegate { play(); play(); }); Pump(() => Get<object>(form, "operation") == null, "play after the connection returned"); Settle();
        Check(player.Running && Get<string>(form, "mediaId") == C && mpv.Loads == loads + 1 && LoadOption(mpv, "start") == "200" && LoadOption(mpv, "speed") == "1.5" && LoadOption(mpv, "pause") == "no",
            "Play in the mini-player opens the interrupted video once, at its position and speed");
        settings.ResumePlayback = true; loads = mpv.Loads; lock (mpv.Commands) mpv.Commands.Clear();
        OnUi(form, play); Settle();
        lock (mpv.Commands) Check(mpv.Loads == loads && mpv.Commands.Contains("cycle pause"), "Play in the mini-player still pauses a running video");
    }

    static void RecoveryBudgetChecks(MainForm form, Player player, FakeMpv mpv) {
        Open(form, C);
        Func<double, bool> breaks = position => {
            string ended = player.Session; int loads = mpv.Loads;
            OnUi(form, delegate { Call(form, "OnPlaybackProgress", Sample(player, position)); Set(player, "playing", false); Call(form, "OnEnded", ended, false); });
            Pump(() => !Get<bool>(form, "recovering"), "recovery");
            return mpv.Loads == loads + 1 && player.Running && LoadOption(mpv, "start") == position.ToString();
        };
        Check(breaks(100) && breaks(110), "two breaks close together are both recovered");
        OnUi(form, delegate { for (int at = 110; at <= 180; at += 5) Call(form, "OnPlaybackProgress", Sample(player, at)); });
        Check(breaks(180) && breaks(190), "a break after a stretch of normal playback gets its own recovery attempts");
        Check(!breaks(200) && Get<string>(form, "resumeSession") == player.Session, "a stream that keeps breaking is still given up");
    }

    static void IdleVolumeChecks(MainForm form, Player player, FakeMpv mpv) {
        OnUi(form, delegate { Set(player, "playing", false); Call(form, "QueueVolumeUpdate", 20); });
        Settle();
        lock (mpv.Commands) Check(mpv.Commands.Contains("set_property volume 20"), "a volume changed while nothing is playing reaches the idle mpv");
        lock (mpv.Commands) mpv.Commands.Clear();
        OnUi(form, delegate { Set(player, "playing", true); Call(form, "QueueVolumeUpdate", 60); });
        Settle();
        lock (mpv.Commands) Check(mpv.Commands.Contains("set_property volume 60"), "the volume of a running video still changes");
    }

    static void Repeat(MainForm form, string mode) { OnUi(form, delegate { Get<Settings>(form, "settings").QueueRepeat = mode; Call(form, "QueueChanged"); }); }
    static bool Idle(MainForm form) { return Get<object>(form, "operation") == null && !Get<bool>(form, "advancingQueue") && !Get<bool>(form, "recovering") && !Get<bool>(form, "preparingNext"); }
    static void Next(MainForm form) { OnUi(form, () => Call(form, "AdvanceQueue", true, null)); Pump(() => Idle(form), "manual next"); Settle(); }
    // The queue as letters, "!" after an entry with an error.
    static string Order(MainForm form) { return String.Concat(Get<List<WatchEntry>>(form, "watchQueue").Select(x => (x.Playlist ? "P" : x.Video.Id.Substring(0, 1)) + (x.Error.Length > 0 ? "!" : ""))); }
    static void Queue(MainForm form, params string[] ids) {
        OnUi(form, delegate { var queue = Get<List<WatchEntry>>(form, "watchQueue"); queue.Clear(); queue.AddRange(ids.Select(id => new WatchEntry { Video = VideoOf(id) })); Set(form, "playingEntry", null); });
    }
    static bool Plays(MainForm form, string id) { return Get<Player>(form, "player").Running && Get<string>(form, "mediaId") == id; }

    static void RepeatOneChecks(MainForm form, Player player, FakeMpv mpv) {
        var settings = Get<Settings>(form, "settings");
        Repeat(form, "one"); Open(form, C); Queue(form, B); int loads = mpv.Loads;
        for (int i = 1; i <= 2; i++) {
            End(form, player, 599, "speed", 1.5);
            Check(Plays(form, C) && mpv.Loads == loads + i && LoadOption(mpv, "start") == "0" && LoadOption(mpv, "speed") == "1.5" && Order(form) == "B", "one repeated video starts again from the beginning at its speed, round " + i);
        }
        Check(Get<Dictionary<string, WatchedVideo>>(form, "watched")[C].Complete && Get<List<ResumePoint>>(form, "resumePoints").All(x => x.Key != C), "a repeated video is marked watched and leaves no resume point");
        Get<RecoveryBudget>(form, "recoveryBudget").Reset(); End(form, player, 200);
        bool restored = Plays(form, C) && LoadOption(mpv, "start") == "200"; End(form, player, 599);
        Check(restored && Plays(form, C) && LoadOption(mpv, "start") == "0" && Order(form) == "B", "a lost connection is restored in place and the end after it still repeats the video");
        settings.AutoNext = false; End(form, player, 599);
        Check(Plays(form, C) && Order(form) == "B", "one video is repeated with automatic advance off too");
        settings.AutoNext = true;
        Next(form); Check(Plays(form, B) && Order(form) == "", "Next leaves the repeated video");
        End(form, player, 599); Check(Plays(form, B) && Order(form) == "", "the video after Next is repeated in turn and stays out of the queue");
        Open(form, C); Queue(form, B); loads = mpv.Loads;
        OnUi(form, delegate { Call(form, "AdvanceQueue", true, null); Call(form, "OnPlaybackProgress", Sample(player, 599)); Set(player, "playing", false); Call(form, "OnEnded", player.Session, false); });
        Pump(() => mpv.Loads > loads && Idle(form), "Next at the end"); Settle();
        Check(Plays(form, B) && Order(form) == "" && mpv.Loads == loads + 1, "Next pressed at the very end of a repeated video opens the next one once and takes it out of the queue");
        Open(form, C, true); Queue(form, A); End(form, player, 599);
        Check(Plays(form, C) && Get<bool>(form, "mediaAudio") && LoadOption(mpv, "vid") == "no", "a repeated audio stays audio");
        Open(form, C); loads = mpv.Loads; mpv.RejectLoads = true; End(form, player, 599); int after = mpv.Loads; Settle();
        Check(!player.Running && Order(form) == "A" && mpv.Loads == after && after - loads <= 3 && !Get<bool>(form, "miniPlayerVisible"), "a repeat that cannot be opened stops and is not tried again and again");
        mpv.RejectLoads = false;
        Open(form, C); loads = mpv.Loads;
        OnUi(form, delegate { Set(form, "latestPlayback", new Dictionary<string, object>()); Set(player, "playing", false); Call(form, "OnEnded", player.Session, false); }); Pump(() => Idle(form) && mpv.Loads > loads, "an empty video"); Settle();
        Check(Plays(form, A) && mpv.Loads == loads + 1, "a video that ends without playing is not repeated");
        OnAir(form); Open(form, Live); Queue(form, B); Extractor("was_live"); End(form, player, 200);
        Check(Plays(form, B) && Order(form) == "", "a finished broadcast is not repeated"); Extractor("");
        Repeat(form, "off");
    }

    static void RepeatQueueChecks(MainForm form, Player player, FakeMpv mpv) {
        var settings = Get<Settings>(form, "settings"); var queue = Get<List<WatchEntry>>(form, "watchQueue");
        Repeat(form, "all"); Queue(form, A, B); var entries = queue.ToList();
        Next(form); Check(Plays(form, A) && Order(form) == "B", "the playing item is out of the queue");
        End(form, player, 599); Check(Plays(form, B) && Order(form) == "A", "a finished item goes back to the end of a repeated queue");
        End(form, player, 599); Check(Plays(form, A) && Order(form) == "B" && LoadOption(mpv, "start") == "0" && queue[0] == entries[1], "the repeated queue starts over with the same entries");
        Next(form); Check(Plays(form, B) && Order(form) == "A", "an item skipped with Next stays in the cycle");
        Open(form, C); Check(Order(form) == "AB", "an item interrupted by another video stays in the cycle");
        End(form, player, 599); Check(Plays(form, A) && Order(form) == "B", "a video opened outside the queue does not enter it");
        settings.AutoNext = false; End(form, player, 599); Check(!player.Running && Order(form) == "BA", "without automatic advance the finished item is put back and playback stops");
        settings.AutoNext = true; Queue(form, A); Next(form); Next(form);
        Check(Plays(form, A) && Order(form) == "", "Next with nothing else in the queue keeps the video playing");
        End(form, player, 599); Check(Plays(form, A) && Order(form) == "", "a queue of one item repeats it");
        OnUi(form, () => Call(form, "StopPlayer")); Pump(() => !Get<bool>(form, "stoppingPlayer"), "stop"); Check(Order(form) == "A", "Stop returns the item to a repeated queue");
        Queue(form, A, Unavailable, Unavailable, Unavailable, Unavailable); Next(form); int calls = Extractions(Unavailable), loads = mpv.Loads;
        End(form, player, 599); Settle(); int tried = Extractions(Unavailable) - calls;
        Check(!player.Running && Order(form) == "U!U!U!UA" && mpv.Loads == loads, "a repeated queue pauses after three failures and keeps every item");
        Settle(); Check(Extractions(Unavailable) - calls == tried, "a paused queue sends no more requests");
        Queue(form, A, Unavailable); Next(form);
        End(form, player, 599); Check(Plays(form, A) && Order(form) == "U!", "a failed item is skipped"); calls = Extractions(Unavailable);
        End(form, player, 599); Check(Plays(form, A) && Order(form) == "U!" && Extractions(Unavailable) == calls, "a failed item is not tried again in the next round");
        Queue(form, A); Next(form); loads = mpv.Loads;
        OnUi(form, delegate { Set(form, "latestPlayback", new Dictionary<string, object>()); Set(player, "playing", false); Call(form, "OnEnded", player.Session, false); }); Pump(() => Idle(form) && queue.Count > 0, "an empty item"); Settle();
        Check(!player.Running && Order(form) == "A!" && mpv.Loads == loads, "an item that ends without playing is kept as failed instead of looping");
        var paged = new WatchEntry { Video = new Video { Url = "https://www.youtube.com/playlist?list=PLtest0000000000000", Title = "Playlist", Kind = "playlist" }, Page = 3, PageSize = 25 };
        Queue(form, A); Next(form); OnUi(form, () => queue.Add(paged));
        End(form, player, 599); Check(Plays(form, A) && Order(form) == "P!" && queue[0] == paged && paged.Page == 3, "a playlist page that fails to load stays with its page number");
        OnAir(form); Queue(form, Live, B); Next(form); Extractor("was_live"); End(form, player, 200);
        Check(Plays(form, B) && Order(form) == "", "a finished broadcast does not return to the queue");
        OnAir(form); Queue(form, Live, B); Next(form); Extractor("ended"); End(form, player, 200);
        Check(Plays(form, B) && Order(form) == "L!", "a live stream that cannot be restored stays in a repeated queue as failed"); Extractor(""); queue.Clear();
        mpv.RejectLoads = true; OnUi(form, () => Call(form, "Play", false, VideoOf(C), true)); Pump(() => Idle(form), "failed start"); mpv.RejectLoads = false;
        Check(!player.Running && Order(form) == "B", "an item closed for a video that then fails stays in the cycle");
        // A video chosen in an opened playlist; the rest of that list follows it.
        string target = Get<string>(form, "currentTarget"); var rows = Get<List<Video>>(form, "displayRows");
        Set(form, "currentTarget", paged.Video.Url); Set(form, "displayRows", new[] { C, A, B }.Select(VideoOf).ToList()); queue.Clear(); Open(form, B);
        OnUi(form, () => Call(form, "Play", true, VideoOf(C), false)); Pump(() => Idle(form), "a video of a playlist");
        Check(Plays(form, C) && Order(form) == "ABP", "the rest of an opened playlist is queued");
        Next(form); Check(Plays(form, A) && Order(form) == "BPC", "the first video of a playlist belongs to its cycle");
        OnUi(form, delegate { QueueRules.Move(queue, 0, 2); }); OnUi(form, Get<Action>(Get<MiniPlayerBar>(form, "miniPlayer"), "SwitchToVideoRequested")); Pump(() => Idle(form), "switch to video");
        Check(Plays(form, A) && !Get<bool>(form, "mediaAudio") && Order(form) == "PCB", "switching from audio to video keeps the order of the queue");
        Set(form, "currentTarget", target); Set(form, "displayRows", rows);
        Repeat(form, "off"); Queue(form, A, B); Next(form); End(form, player, 599);
        Check(Plays(form, B) && Order(form) == "", "without repeat a finished item leaves the queue as before");
    }

    static string PreparedId(MainForm form) { var item = Get<object>(form, "prepared"); return item == null ? "" : ((WatchEntry)item.GetType().GetField("Entry").GetValue(item)).Video.Id; }
    static void Prepare(MainForm form, Player player) { OnUi(form, () => Call(form, "OnPlaybackProgress", Sample(player, 590))); Settle(); Pump(() => Idle(form), "preparation"); }

    static void PreparedOrderChecks(MainForm form, Player player, FakeMpv mpv) {
        var queue = Get<List<WatchEntry>>(form, "watchQueue");
        Action begin = delegate { Repeat(form, "off"); Open(form, C); Queue(form, A, B); Prepare(form, player); if (PreparedId(form) != A || !player.HasPrepared(player.Session)) throw new Exception("fixture did not prepare the next video"); };
        begin(); OnUi(form, () => Call(form, "PlayNext", VideoOf(B))); Settle();
        Check(Order(form) == "BAB" && PreparedId(form) == "" && !player.HasPrepared(player.Session), "Play next puts the video first and cancels the prepared one");
        Prepare(form, player); Check(PreparedId(form) == B && player.HasPrepared(player.Session), "the new next video is prepared instead");
        string ticket = Json.Str(mpv.Staged.Last(), "session");
        mpv.StartNext(ticket); Pump(() => player.Session == ticket && Get<string>(form, "resumeSession") == ticket, "automatic transition"); Settle();
        Check(Plays(form, B) && Order(form) == "AB", "the prepared transition plays the video that Play next chose");

        begin(); OnUi(form, delegate { QueueRules.Move(queue, 0, 1); Call(form, "SaveQueue", false); }); Settle();
        Check(PreparedId(form) == "" && !player.HasPrepared(player.Session), "a new order cancels a prepared video that is no longer first");
        begin(); Repeat(form, "one"); Settle();
        Check(PreparedId(form) == "" && !player.HasPrepared(player.Session), "repeating one video cancels the prepared next one");
        int loads = mpv.Loads; End(form, player, 599); Check(Plays(form, C) && mpv.Loads == loads + 1 && Order(form) == "AB", "the repeated video plays instead of the prepared one");
        // A repeated video is prepared too: mpv keeps its window (and fullscreen or minimized state) between the rounds.
        Queue(form, A, B); Next(form); loads = mpv.Loads;
        for (int i = 1; i <= 2; i++) {
            Prepare(form, player); ticket = Json.Str(mpv.Staged.Last(), "session");
            Check(PreparedId(form) == A && Json.Str((Dictionary<string, object>)mpv.Staged.Last()["options"], "start") == "0" && Order(form) == "B", "a repeated video prepares itself from the beginning, round " + i);
            OnUi(form, delegate { Call(form, "OnPlaybackProgress", Sample(player, 599, "ending", true)); Call(form, "OnEnded", player.Session, true); });
            mpv.StartNext(ticket); Pump(() => Get<string>(form, "resumeSession") == ticket, "prepared repeat"); Settle();
            Check(Plays(form, A) && mpv.Loads == loads && Order(form) == "B" && Get<WatchEntry>(form, "playingEntry").Video.Id == A && Get<Dictionary<string, WatchedVideo>>(form, "watched")[A].Complete, "a repeated video continues without another load and stays the queue item, round " + i);
        }
        Prepare(form, player); Repeat(form, "all"); Settle(); bool cancelled = PreparedId(form) == "" && !player.HasPrepared(player.Session);
        Prepare(form, player); Check(cancelled && PreparedId(form) == B && Order(form) == "B", "turning the repeat of one video off prepares the queue instead");
        Repeat(form, "one"); Settle(); Prepare(form, player); Next(form); Check(Plays(form, B) && PreparedId(form) == "" && !player.HasPrepared(player.Session), "Next does not play the prepared repeat");
        int staged = mpv.Staged.Count; OnUi(form, () => Call(form, "OnPlaybackProgress", Sample(player, 1, "duration", 15))); Settle();
        Check(PreparedId(form) == "" && mpv.Staged.Count == staged, "a short video is not prepared again before it has really played");
        begin(); Repeat(form, "all"); Settle(); Check(PreparedId(form) == A, "repeating the whole queue keeps the prepared video");

        // The cycle over prepared videos: C is outside the queue, A and B alternate.
        foreach (string id in new[] { A, B, A }) {
            Prepare(form, player); ticket = Json.Str(mpv.Staged.Last(), "session");
            if (PreparedId(form) != id) throw new Exception("FAIL: prepared " + PreparedId(form) + " instead of " + id);
            OnUi(form, delegate { Call(form, "OnPlaybackProgress", Sample(player, 599, "ending", true)); Call(form, "OnEnded", player.Session, true); });
            if (PreparedId(form) != id) throw new Exception("FAIL: the end of a video cancelled the prepared one");
            mpv.StartNext(ticket); Pump(() => Get<string>(form, "resumeSession") == ticket, "prepared transition"); Settle();
        }
        Check(Plays(form, A) && Order(form) == "B", "a repeated queue cycles through prepared videos");

        // The end came while the prepared video was being cancelled: the deadline decides.
        begin(); OnUi(form, delegate { Call(form, "OnPlaybackProgress", Sample(player, 599, "ending", true)); Set(player, "playing", false); Call(form, "OnEnded", player.Session, true); });
        loads = mpv.Loads; Repeat(form, "one"); OnUi(form, delegate { Set(form, "preparedDeadline", DateTime.MinValue); Call(form, "CheckPreparedTransition"); }); Pump(() => mpv.Loads > loads && Idle(form), "late repeat");
        Check(Plays(form, C) && Order(form) == "AB", "a repeat chosen at the very end still applies");

        Repeat(form, "off"); Open(form, C); Queue(form, C);
        OnUi(form, () => Call(form, "OnPlaybackProgress", Sample(player, 580))); Prepare(form, player);
        Check(PreparedId(form) == C && Json.Str((Dictionary<string, object>)mpv.Staged.Last()["options"], "start") == "0", "the same video queued again is prepared from its beginning");
        Queue(form); OnUi(form, () => Call(form, "InvalidatePrepared")); Settle();
    }

    // A disk that needs seconds to confirm a write must not keep the video playing after Stop.
    static void StopChecks(MainForm form, Player player, FakeMpv mpv) {
        var writes = Get<object>(form, "playbackWrites");
        string resume = Path.Combine(Paths.Data, "resume.json"), settingsFile = Path.Combine(Paths.Data, "settings.json");
        Pump(() => ((Task)writes.GetType().GetMethod("Flush").Invoke(writes, null)).IsCompleted, "earlier writes");
        File.Delete(settingsFile);
        mpv.Properties["time-pos"] = 250;
        using (var disk = new ManualResetEvent(false)) {
            try {
                writes.GetType().GetMethod("Queue").Invoke(writes, new object[] { "slow-disk", new Action(() => disk.WaitOne(10000)) });
                OnUi(form, () => Call(form, "StopPlayer"));
                Settle();
                Check(!player.Running && player.Session == null, "Stop reaches the player while earlier writes still wait for the disk");
                Check(!Get<bool>(form, "miniPlayerVisible") && Get<string>(form, "resumeSession") == "", "the mini-player closes without waiting for the disk");
                Check(Get<bool>(form, "stoppingPlayer") && !File.Exists(settingsFile), "Stop still waits for its own writes");
            } finally { disk.Set(); }
            Pump(() => !Get<bool>(form, "stoppingPlayer"), "stop");
        }
        Check(File.Exists(settingsFile) && Json.Load(resume, new List<ResumePoint>()).Any(x => x.Key == C && x.Position == 250), "the settings and the position at Stop are saved");
        mpv.Properties["time-pos"] = 100;
    }

    static void ModeSwitchChecks(MainForm form, Player player, FakeMpv mpv) {
        Func<bool> idle = () => Get<object>(form, "operation") == null;
        Get<Settings>(form, "settings").ResumePlayback = false;
        OnUi(form, () => Call(form, "Play", true, new Video { Id = C, Url = Url(C), Title = "Video C" }, true)); Pump(idle, "audio playback");
        Check(Get<bool>(form, "mediaAudio") && LoadOption(mpv, "start") == "0", "with resume turned off a new item starts from the beginning");
        OnUi(form, () => Call(form, "OnPlaybackProgress", Sample(player, 90))); // Supplies the duration.
        var switchToVideo = Get<Action>(Get<MiniPlayerBar>(form, "miniPlayer"), "SwitchToVideoRequested");
        OnUi(form, switchToVideo); Pump(idle, "switch to video");
        Check(!Get<bool>(form, "mediaAudio") && LoadOption(mpv, "start") == "100", "switching the playing audio to video continues from the live position with resume turned off");
        OnUi(form, () => Call(form, "Play", false, new Video { Id = C, Url = Url(C), Title = "Video C" }, true)); Pump(idle, "replay");
        Check(LoadOption(mpv, "start") == "0", "opening the same item again in the same mode still starts over with resume turned off");
        Get<Settings>(form, "settings").ResumePlayback = true;
    }

    [MethodImpl(MethodImplOptions.NoInlining)]
    // The two parts share only the fixture and run as separate processes at the same time.
    static void Run(string root, bool queue) {
        string data = Path.Combine(root, "data");
        typeof(Paths).GetField("Data").SetValue(null, data);
        typeof(Paths).GetField("Root").SetValue(null, root);
        if (Paths.Data != data || Paths.Root != root) throw new Exception("fixture requires a disposable profile");
        Directory.CreateDirectory(data);
        Json.Save(Path.Combine(data, "settings.json"), new Settings { SponsorBlock = true, SponsorBlockCategories = "sponsor" });
        foreach (string tool in new[] { JavaScriptRuntime.Executable, Path.Combine(root, "tools", "ffmpeg", "ffmpeg.exe"), Path.Combine(root, "tools", "yt-dlp.exe") })
            Directory.CreateDirectory(Path.GetDirectoryName(tool));
        File.WriteAllBytes(JavaScriptRuntime.Executable, new byte[0]);
        File.WriteAllBytes(Path.Combine(root, "tools", "ffmpeg", "ffmpeg.exe"), new byte[0]);
        File.Copy(Assembly.GetExecutingAssembly().Location, Path.Combine(root, "tools", "yt-dlp.exe"));
        WebRequest.DefaultWebProxy = new WebProxy("http://127.0.0.1:9");

        var starts = new Dictionary<string, int> { { A, 11 }, { B, 222 }, { C, 333 } };
        var requested = new List<string>();
        Func<SponsorBlockRequest, CancellationToken, Task<SponsorBlockResponse>> transport = (request, ct) => {
            string id = starts.Keys.Single(x => request.Url.Contains("/" + SponsorBlock.HashPrefix(x) + "?"));
            lock (requested) requested.Add(id);
            return Task.FromResult(new SponsorBlockResponse { StatusCode = 200, Body = "[{\"videoID\":\"" + id + "\",\"segments\":[{\"segment\":[" + starts[id] + "," + (starts[id] + 9) + "],\"UUID\":\"u\",\"category\":\"sponsor\",\"actionType\":\"skip\"}]}]" });
        };
        Set(SponsorBlockClient.Shared, "transport", transport);

        string pipe = "lowtube-session-" + Guid.NewGuid().ToString("N");
        var idle = new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, "cmd.exe"), "/d /q /k") { UseShellExecute = false, CreateNoWindow = true, RedirectStandardInput = true, RedirectStandardOutput = true };
        using (var job = new ProcessJob())
        using (var form = new MainForm())
        using (var mpv = new FakeMpv(pipe)) {
            var handle = form.Handle;
            if (form.Visible) throw new Exception("fixture must keep the form hidden");
            var settings = Get<Settings>(form, "settings");
            var player = Get<Player>(form, "player");
            var process = Process.Start(idle); job.Attach(process);
            try {
                var ready = new TaskCompletionSource<bool>();
                Set(player, "process", process); Set(player, "pipe", pipe); Set(player, "activeRenderer", PlayerTuning.ProcessKey(settings)); Set(player, "ready", ready);
                // Listen started on the UI thread is the normal case: startup awaits player.Prepare there.
                Call(player, "Listen", pipe, process, Stopwatch.StartNew(), new Action<string>(delegate { }));
                Pump(() => ready.Task.IsCompleted, "IPC connection");
                Set(player, "session", "session-a"); Set(player, "playing", true);
                Set(form, "mediaId", A); Set(form, "mediaUrl", Url(A)); Set(form, "mediaTitle", "Video A"); Set(form, "resumeSession", "session-a");

                if (!queue) {
                    Stage(form, player, B, "session-b");
                    Task.Run(() => mpv.StartNext("session-b")); // The UI thread reads the pipe, so it must not also write to it.
                    Pump(() => Get<string>(form, "mediaId") == B, "automatic transition"); Settle();
                    Check(String.Join(",", requested) == B, "automatic transition looks up SponsorBlock segments for the new video only");
                    Check(mpv.Segments.Count == 1 && mpv.Segments[0].Contains("222") && !mpv.Segments[0].Contains("11,"), "the new session never receives the previous video's segments");

                    var entry = Stage(form, player, C, "session-c");
                    requested.Clear(); mpv.Segments.Clear();
                    var advanced = (Task<bool>)Call(form, "AdvancePrepared", entry);
                    Pump(() => advanced.IsCompleted, "manual next"); Settle();
                    Check(advanced.Result && player.Session == "session-c", "manual next opens the prepared stream");
                    Check(String.Join(",", requested) == C && mpv.Segments.Count == 1 && mpv.Segments[0].Contains("333"), "manual next onto a prepared stream applies its SponsorBlock segments");

                    requested.Clear(); mpv.Segments.Clear();
                    Call(form, "RequestRecovery", "mpv error");
                    Pump(() => !Get<bool>(form, "recovering"), "stream recovery"); Settle();
                    Check(mpv.Loads == 1 && player.Session != "session-c" && Get<string>(form, "resumeSession") == player.Session, "a broken stream is still recovered in a new session");
                    string sent; lock (mpv.Commands) sent = String.Join("|", mpv.Commands);
                    Check(sent.Contains("set_property border True") && sent.Contains("set_property ontop False") && sent.IndexOf("set_property ontop", StringComparison.Ordinal) < sent.IndexOf("lowtube-load", StringComparison.Ordinal)
                        && LoadOption(mpv, "ontop") == "" && LoadOption(mpv, "border") == "", "window controls are set for the player before the load, not as options of one file");
                    Check(mpv.Segments.Count == 1 && mpv.Segments[0].Contains("333") && requested.Count == 0, "recovery re-applies the cached segments to the new session");

                    Get<List<WatchEntry>>(form, "watchQueue").Add(new WatchEntry { Video = new Video { Id = A, Url = Url(A), Title = "Video A" } });
                    Call(form, "OnPlaybackProgress", new Dictionary<string, object> { { "session", player.Session }, { "time-pos", 599.9 }, { "duration", 600 }, { "pause", false }, { "seeking", false }, { "paused-for-cache", false }, { "ending", true } });
                    Check(Get<string>(form, "preloadAttempt") == "" && !Get<bool>(form, "preparingNext"), "the final sample does not start a prefetch that the ending video can no longer use");
                    PauseIntentChecks(form, player, mpv);
                    DroppedPrefetchChecks(form, player, mpv);
                    FailedPrefetchChecks(form, player, mpv);
                    PlaylistModeChecks(form, player, mpv);
                    FailedStartChecks(form, player, mpv);
                    WindowHoldChecks(form, player, mpv);
                    ModeSwitchChecks(form, player, mpv);
                    IdleVolumeChecks(form, player, mpv);
                    RecoveryBudgetChecks(form, player, mpv);
                    LiveEndChecks(form, player, mpv);
                    SpeedChecks(form, player, mpv);
                    InterruptedPlayChecks(form, player, mpv);
                } else {
                    Set(form, "initializing", false); // Normally cleared once the window is shown.
                    RepeatOneChecks(form, player, mpv);
                    RepeatQueueChecks(form, player, mpv);
                    PreparedOrderChecks(form, player, mpv);
                    Open(form, C);
                    StopChecks(form, player, mpv);
                    QueueListChecks(form);
                }
            } finally {
                Set(form, "closing", true);
                player.Dispose(); job.Kill(); Settle();
            }
        }
    }

    static string Format(string id, string format, int height) {
        return "{\"format_id\":\"" + format + "\",\"ext\":\"mp4\",\"protocol\":\"https\",\"height\":" + height + ",\"width\":" + height * 16 / 9 + ",\"fps\":30,\"tbr\":500,\"vcodec\":\"avc1.42001E\",\"acodec\":\"mp4a.40.2\",\"url\":\"https://example.invalid/" + id + "\"}";
    }

    static int Extract(string[] args) {
        string url = args[args.Length - 1], id = url.Substring(url.LastIndexOf('=') + 1);
        File.AppendAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "calls.txt"), id + Environment.NewLine);
        string modeFile = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "mode.txt"), mode = File.Exists(modeFile) ? File.ReadAllText(modeFile) : "";
        if (mode == "offline" || (id == Live && mode == "ended")) { Console.Error.WriteLine("ERROR: [youtube] This live event has ended."); return 1; }
        if (id == Unavailable) { Console.Error.WriteLine("ERROR: [youtube] Video unavailable"); return 1; }
        Console.WriteLine("{\"id\":\"" + id + "\",\"title\":\"Video\"," + (id == Live ? "\"live_status\":\"" + mode + "\"," : "") + "\"duration\":600,\"availability\":\"public\",\"formats\":[" + Format(id, "18", 480) + "," + Format(id, "22", 720) + "]}");
        return 0;
    }

    [STAThread]
    static int Main(string[] args) {
        if (AppDomain.CurrentDomain.FriendlyName == "yt-dlp.exe") return Extract(args);
        bool queue = args.Length == 1 && args[0] == "--queue";
        if (args.Length > 0 && !queue) { Console.Error.WriteLine("Usage: [--queue]"); return 2; }
        string root = Path.Combine(Path.GetTempPath(), "lowtube-session-fixture-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(root);
        // Chapter files and other temporary output stay inside the fixture as well.
        Environment.SetEnvironmentVariable("TEMP", root); Environment.SetEnvironmentVariable("TMP", root);
        // Otherwise the first DoEvents drops the context and the form's continuations run on pool threads.
        WindowsFormsSynchronizationContext.AutoInstall = false;
        SynchronizationContext.SetSynchronizationContext(new WindowsFormsSynchronizationContext());
        try { Run(root, queue); Console.WriteLine("TOTAL: " + count + " playback session checks passed"); return 0; }
        catch (Exception e) { Console.Error.WriteLine(e); return 1; }
        finally { try { Directory.Delete(root, true); } catch (IOException) { } catch (UnauthorizedAccessException) { } }
    }
}
