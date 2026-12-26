using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

public static class AccountRegressionTests {
    static int count;
    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }
    static string Session(string value) {
        return ".youtube.com\tTRUE\t/\tTRUE\t4000000000\tSID\t" + value + "\n.youtube.com\tTRUE\t/\tTRUE\t4000000000\tSAPISID\t" + value + "\n";
    }
    static string Orphan() {
        string dir = Path.Combine(Paths.Data, "session-work", Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        File.WriteAllText(Path.Combine(dir, "active.lock"), "");
        File.WriteAllText(Path.Combine(dir, "cookies.txt"), Session("FAKE_PLAINTEXT"));
        return dir;
    }

    static void DeleteRemovesInterruptedLeases() {
        SavedSession.Save(Session("FAKE_A"));
        string orphan, foreign = Path.Combine(Paths.Data, "session-work", "keep-me");
        Directory.CreateDirectory(foreign);
        using (var live = new SavedSession.Lease(true)) {
            orphan = Orphan();
            SavedSession.Remove();
            Check(!SavedSession.Exists && !Directory.Exists(orphan), "deleting the session removes plaintext cookies of an interrupted run");
            Check(File.Exists(live.FilePath) && File.ReadAllText(live.FilePath).Contains("FAKE_A"), "deleting the session keeps a lease that is in use");
        }
        Check(Directory.Exists(foreign), "session cleanup ignores folders it did not create");
        // A failed store delete must still remove the plaintext copies.
        SavedSession.Save(Session("FAKE_A"));
        orphan = Orphan(); bool failed = false;
        using (File.Open(Path.Combine(Paths.Data, "youtube-session.bin"), FileMode.Open, FileAccess.Read, FileShare.Read))
            try { SavedSession.Remove(); } catch (IOException) { failed = true; }
        Check(failed && SavedSession.Exists && !Directory.Exists(orphan), "a locked session file still reports the error after plaintext cleanup");
        SavedSession.Remove();
    }
    static void CleanupDoesNotRaceLeases() {
        SavedSession.Save(Session("FAKE_A"));
        var cleanup = typeof(SavedSession.Lease).GetMethod("Cleanup", BindingFlags.Static | BindingFlags.NonPublic);
        bool stop = false; int created = 0;
        var sweeps = Enumerable.Range(0, 3).Select(x => Task.Run(delegate { while (!Volatile.Read(ref stop)) cleanup.Invoke(null, null); })).ToArray();
        try {
            for (; created < 150; created++) using (var lease = new SavedSession.Lease(true)) if (!File.Exists(lease.FilePath)) break;
        } catch (IOException) { } catch (UnauthorizedAccessException) { }
        finally { Volatile.Write(ref stop, true); Task.WaitAll(sweeps); }
        Check(created == 150, "concurrent cleanup never removes a lease that is being created");
        SavedSession.Remove();
    }

    static T Field<T>(object target, string name) {
        return (T)target.GetType().GetField(name, BindingFlags.Instance | BindingFlags.NonPublic).GetValue(target);
    }
    static void Set(object target, string name, object value) {
        target.GetType().GetField(name, BindingFlags.Instance | BindingFlags.NonPublic).SetValue(target, value);
    }
    static void Pump(Task task) {
        var clock = Stopwatch.StartNew();
        while (!task.IsCompleted) { if (clock.Elapsed.TotalSeconds > 60) throw new TimeoutException("account operation timed out"); Application.DoEvents(); Thread.Sleep(5); }
        task.GetAwaiter().GetResult();
    }
    static Task Call(object target, string name, params object[] args) {
        return (Task)target.GetType().GetMethod(name, BindingFlags.Instance | BindingFlags.NonPublic).Invoke(target, args);
    }
    static IEnumerable<Control> All(Control parent) { return parent.Controls.Cast<Control>().SelectMany(x => new[] { x }.Concat(All(x))); }
    // Raises the real handler without showing the dialog.
    static void Click(Form form, string text) {
        var button = All(form).OfType<Button>().Single(x => x.Text == L.T(text));
        typeof(Button).GetMethod("OnClick", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(button, new object[] { EventArgs.Empty });
    }
    static MainForm NewForm(Settings settings) {
        // Assigned directly: an earlier form may still be writing settings.json in the background.
        var form = new MainForm();
        Set(form, "settings", settings);
        Set(form, "initializing", false);
        return form;
    }
    static bool SessionIs(string value) {
        using (var lease = new SavedSession.Lease(true)) return File.ReadAllText(lease.FilePath).Contains("\t" + value);
    }
    static string ImportFile(string value) {
        string path = Path.Combine(Paths.Data, "import.txt");
        File.WriteAllText(path, Session(value));
        return path;
    }

    static void ImportForgetsTheBrowserProfile() {
        string old = Path.Combine(Paths.Data, "old-profile");
        var settings = new Settings { Auth = "saved", BrowserName = "firefox", BrowserProfile = old, FirefoxProfile = old };
        using (var dialog = new AccountForm(settings)) {
            Set(dialog, "SessionFileOverride", new Func<string>(() => ImportFile("ACCOUNT_B")));
            Click(dialog, "Import saved session");
            Check(settings.Auth == "saved" && SessionIs("ACCOUNT_B") && settings.BrowserProfile == "" && settings.FirefoxProfile == "", "importing cookies.txt forgets the earlier browser profile");
            Click(dialog, "Save");
            Check(dialog.DialogResult == DialogResult.OK && settings.Auth == "saved" && settings.BrowserProfile == "" && settings.FirefoxProfile == "", "saving the dialog after an import does not restore the earlier profile");
        }
    }
    static void DeleteDisconnectsTheAccount() {
        foreach (string auth in new[] { "saved", "file", "browser" }) {
            SavedSession.Save(Session("FAKE_A"));
            var settings = new Settings { Auth = auth, AuthMedia = true };
            using (var dialog = new AccountForm(settings)) Click(dialog, "Delete saved session");
            Check(!SavedSession.Exists && settings.Auth == (auth == "saved" ? "none" : auth), "deleting the saved session without Save leaves a usable account mode after " + auth);
        }
    }
    static void SynchronizeKeepsImportedSessions() {
        SavedSession.Import(ImportFile("ACCOUNT_B"));
        int detected = 0, asked = 0;
        // The detected folder does not exist, so a wrong capture fails without reading any browser data.
        Func<CancellationToken, BrowserDiscoveryResult> detect = ct => {
            detected++;
            var found = new BrowserDiscoveryResult();
            found.Profiles.Add(new BrowserProfileChoice { Browser = "firefox", Profile = Path.Combine(Paths.Data, "missing-profile"), Label = "Fixture" });
            return found;
        };
        Func<BrowserDiscoveryResult, BrowserProfileChoice> cancel = found => { asked++; return null; };
        foreach (var settings in new[] { new Settings { Auth = "saved" }, new Settings { Auth = "file", CookiesFile = ImportFile("ACCOUNT_B") } })
            using (var form = NewForm(settings)) {
                Set(form, "DetectProfilesOverride", detect); Set(form, "ChooseProfileOverride", cancel);
                Pump(Call(form, "Synchronize"));
                var live = Field<Settings>(form, "settings");
                Check(detected == 0 && SessionIs("ACCOUNT_B") && live.Auth == settings.Auth && live.BrowserProfile == "", "Synchronize keeps the cookies.txt session in mode " + settings.Auth);
                Check(Field<string>(form, "currentTarget") == ":youtube-subscriptions", "Synchronize still refreshes the lists in mode " + settings.Auth);
            }
        using (var form = NewForm(new Settings { Auth = "saved", BrowserProfile = Path.Combine(Paths.Data, "removed-profile") })) {
            Set(form, "DetectProfilesOverride", detect); Set(form, "ChooseProfileOverride", cancel);
            Pump(Call(form, "Synchronize"));
            // This used to expect no synchronization at all, which left a valid saved session unusable.
            Check(detected == 1 && asked == 1 && SessionIs("ACCOUNT_B") && Field<string>(form, "currentTarget") == ":youtube-subscriptions", "Synchronize asks before a detected profile replaces a saved session, and cancelling synchronizes with the saved one");
        }
        SavedSession.Remove();
    }

    static void SynchronizeReimportsAutomaticProfiles() {
        // "Save browser session" with a blank profile leaves the same settings as an import.
        var settings = new Settings { Auth = "saved" };
        AccountForm.ApplySavedSession(settings, "firefox", "");
        SavedSession.Import(ImportFile("ACCOUNT_B"));
        SavedSession.Save(Session("ACCOUNT_A"));
        int detected = 0, asked = 0;
        using (var form = NewForm(settings)) {
            Set(form, "DetectProfilesOverride", new Func<CancellationToken, BrowserDiscoveryResult>(ct => {
                detected++;
                var found = new BrowserDiscoveryResult();
                found.Profiles.Add(new BrowserProfileChoice { Browser = "firefox", Profile = Path.Combine(Paths.Data, "missing-profile"), Label = "Fixture" });
                return found;
            }));
            Set(form, "ChooseProfileOverride", new Func<BrowserDiscoveryResult, BrowserProfileChoice>(found => { asked++; return null; }));
            Pump(Call(form, "Synchronize"));
        }
        Check(detected == 1 && asked == 1 && SessionIs("ACCOUNT_A"), "Synchronize offers a new import for a browser session saved with the automatic profile");
        SavedSession.Remove();
    }

    // A local catalogue behind the real HTTP code. It answers with one channel and one video of that channel.
    sealed class Catalogue : IWebRequestCreate, IDisposable {
        readonly TcpListener listener = new TcpListener(IPAddress.Loopback, 0);
        public string Letter = "A", Failing = "";
        public static string Channel(string letter) { return "UC" + new string(letter[0], 22); }
        public Catalogue() {
            listener.Start(); Accept();
            if (!WebRequest.RegisterPrefix("https://www.youtube.com/", this)) throw new Exception("account tests require the local catalogue");
        }
        public WebRequest Create(Uri uri) {
            var request = (HttpWebRequest)WebRequest.Create("http://127.0.0.1:" + ((IPEndPoint)listener.LocalEndpoint).Port + uri.PathAndQuery);
            request.Proxy = null;
            return request;
        }
        async void Accept() {
            try { while (true) Serve(await listener.AcceptTcpClientAsync().ConfigureAwait(false)); } catch (ObjectDisposedException) { } catch (SocketException) { }
        }
        void Serve(TcpClient client) {
            Task.Run(delegate {
                using (client) using (var stream = client.GetStream()) {
                    var input = new StringBuilder(); var bytes = new byte[8192]; int read, head = -1, length = 0;
                    while ((head < 0 || input.Length < head + length) && (read = stream.Read(bytes, 0, bytes.Length)) > 0) {
                        input.Append(Encoding.ASCII.GetString(bytes, 0, read));
                        if (head >= 0 || (head = input.ToString().IndexOf("\r\n\r\n", StringComparison.Ordinal)) < 0) continue;
                        head += 4;
                        string size = input.ToString(0, head).Split('\n').FirstOrDefault(x => x.StartsWith("Content-Length:", StringComparison.OrdinalIgnoreCase));
                        if (size != null) length = Int32.Parse(size.Substring(15));
                    }
                    string request = input.ToString(), body;
                    bool fail = Failing.Split(',').Any(x => x.Length > 0 && request.Contains(x));
                    if (request.StartsWith("GET /?", StringComparison.Ordinal)) body = "ytcfg.set({\"INNERTUBE_CLIENT_VERSION\":\"x\",\"LOGGED_IN\":true});";
                    else {
                        string item = request.Contains("FEchannels") ? "{\"channelRenderer\":{\"channelId\":\"" + Channel(Letter) + "\",\"title\":{\"simpleText\":\"" + Letter + "\"}}}"
                            : "{\"videoRenderer\":{\"videoId\":\"video-of-" + Letter + "-\",\"title\":{\"simpleText\":\"v\"}}}";
                        body = "{\"contents\":{\"sectionListRenderer\":{\"contents\":[" + item + "]}}}";
                    }
                    var output = Encoding.ASCII.GetBytes("HTTP/1.1 " + (fail ? "404 Not Found" : "200 OK") + "\r\nConnection: close\r\nContent-Length: " + body.Length + "\r\n\r\n" + body);
                    stream.Write(output, 0, output.Length);
                }
            });
        }
        public void Dispose() { listener.Stop(); }
    }
    static Catalogue catalogue;
    static void PauseCatalogue(bool paused) {
        var backoff = typeof(InnerTubeClient).GetField("networkBackoff", BindingFlags.Static | BindingFlags.NonPublic).GetValue(null);
        if (paused) ((InnerTubeBackoff)backoff).Observe(InnerTubeException.Http(429, "3600"));
        else Set(backoff, "until", DateTime.MinValue);
    }
    static string Status(MainForm form) { return Field<Label>(form, "status").Text; }

    static void SynchronizeNeverReportsDoneAfterAFailure() {
        int chosen = 0;
        Func<BrowserDiscoveryResult, BrowserProfileChoice> cancel = found => { chosen++; return null; };
        Func<CancellationToken, BrowserDiscoveryResult> detect = ct => { var found = new BrowserDiscoveryResult(); found.Profiles.Add(new BrowserProfileChoice { Browser = "firefox", Profile = Path.Combine(Paths.Data, "missing-profile"), Label = "Fixture" }); return found; };
        File.WriteAllText(Path.Combine(Paths.Data, "import.txt"), Session("ACCOUNT_B").Replace("4000000000", "1000000000"));
        SavedSession.Import(Path.Combine(Paths.Data, "import.txt"));
        using (var form = NewForm(new Settings { Auth = "saved" })) {
            Set(form, "DetectProfilesOverride", detect); Set(form, "ChooseProfileOverride", cancel);
            Pump(Call(form, "Synchronize"));
            Check(chosen == 1 && Status(form) == L.T("Cancelled"), "Synchronize offers a browser import when an imported cookies.txt session has expired");
        }
        SavedSession.Import(ImportFile("ACCOUNT_B"));
        using (var form = NewForm(new Settings { Auth = "saved" })) {
            Pump(Call(form, "Synchronize"));
            string both = Status(form);
            Check(both.StartsWith("YouTube lists could not be refreshed.", StringComparison.Ordinal) && !Field<TextBox>(form, "log").Text.Contains("The session was saved"), "Synchronize says that the lists could not be refreshed instead of Done");
            PauseCatalogue(false);
            try {
                catalogue.Failing = "FEsubscriptions";
                Pump(Call(form, "Synchronize"));
                Check(Status(form).StartsWith("Some YouTube lists", StringComparison.Ordinal), "Synchronize says that one of the lists could not be refreshed");
                catalogue.Failing = "";
                Pump(Call(form, "Synchronize"));
                Check(Status(form) == L.T("Done") && ContentFeeds.Load().Channels.Single().Id == Catalogue.Channel("A"), "Synchronize reports Done after both lists were refreshed");
            } finally { PauseCatalogue(true); }
            // The Account window synchronizes a new session by itself.
            Set(form, "AccountDialogOverride", new Action<AccountForm>(dialog => SavedSession.Import(ImportFile("ACCOUNT_A"))));
            var account = typeof(MainForm).GetMethod("Account", BindingFlags.Instance | BindingFlags.NonPublic);
            account.Invoke(form, null);
            for (var clock = Stopwatch.StartNew(); Field<object>(form, "operation") != null && clock.Elapsed.TotalSeconds < 30; Thread.Sleep(5)) Application.DoEvents();
            Check(Status(form) == both, "a new session from the Account window does not report Done when its lists failed");
        }
        SavedSession.Remove();
    }

    static void ListsStayWithTheirAccount() {
        string fileA = Path.Combine(Paths.Data, "file-a.txt"), fileC = Path.Combine(Paths.Data, "file-c.txt");
        foreach (string file in new[] { fileA, fileC }) File.WriteAllText(file, Session("ACCOUNT_A"));
        SavedSession.Import(ImportFile("ACCOUNT_B"));
        using (var form = NewForm(new Settings { Auth = "saved" })) {
            Func<string, string, string> open = (auth, file) => {
                Field<Settings>(form, "settings").Auth = auth; Field<Settings>(form, "settings").CookiesFile = file;
                Pump(Call(form, "SubscriptionView", true, 0));
                return String.Join(",", Field<ComboBox>(form, "channelFilter").Items.Cast<LocalChannel>().Skip(1).Select(x => x.Title));
            };
            PauseCatalogue(false);
            try {
                catalogue.Letter = "B"; Pump(Call(form, "Synchronize"));
                Check(open("saved", "") == "B" && open("file", fileA) == "", "a cookies.txt account does not show the channels of the saved session");
                var jobs = (System.Collections.IList)Field<object>(form, "feedJobs");
                Set(form, "feedsReady", true); typeof(MainForm).GetMethod("QueueFeedRefresh", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(form, null); Set(form, "feedsReady", false);
                Check(jobs.Count == 0, "background updates do not request the channels of another account");
                PauseCatalogue(true); Pump(Call(form, "Synchronize")); PauseCatalogue(false);
                Check(open("saved", "") == "B" && open("file", fileA) == "", "a failed Synchronize of a cookies.txt account does not erase the channels of the saved session");
                catalogue.Letter = "A"; Pump(Call(form, "Synchronize"));
                File.SetLastWriteTimeUtc(fileA, DateTime.UtcNow.AddMinutes(1));
                Check(open("file", fileA) == "A", "channels of a cookies.txt account stay when yt-dlp updates the file");
                Check(open("saved", "") == "" && Status(form) == L.T("Synchronize to import the subscribed channel list."), "the saved session does not show the channels of a cookies.txt account");
                Check(open("file", fileC) == "", "another cookies.txt file does not show the channels of the first one");
            } finally { PauseCatalogue(true); }
        }
        SavedSession.Remove();
    }

    // Points LowTube at a folder where a copy of this test plays yt-dlp and no other tool exists.
    static void UseFakeTools() {
        string root = Path.Combine(Paths.Data, "root"), tools = Path.Combine(root, "tools", "yt-dlp");
        Directory.CreateDirectory(tools);
        File.Copy(Assembly.GetExecutingAssembly().Location, Path.Combine(tools, "yt-dlp.exe"));
        File.Copy(typeof(Paths).Assembly.Location, Path.Combine(tools, "LowTube.exe"));
        typeof(Paths).GetField("Root").SetValue(null, root);
        if (Paths.Tool("yt-dlp") != Path.Combine(tools, "yt-dlp.exe") || Paths.FindTool("mpv") != null) throw new Exception("account tests require fake tools");
    }
    // The "browser" is a folder with a ready cookies.txt.
    static int FakeExtractor(string[] args) {
        int from = Array.IndexOf(args, "--cookies-from-browser"), to = Array.IndexOf(args, "--cookies");
        if (from < 0 || to < 0) return 1;
        File.Copy(Path.Combine(args[from + 1].Substring("firefox:".Length), "cookies.txt"), args[to + 1], true);
        return 0;
    }
    static void SynchronizeAsksBeforeReplacingAnotherAccount() {
        // Settings of v1.3.0: account A was connected first, then account B was imported.
        string old = Path.Combine(Paths.Data, "account-a");
        Directory.CreateDirectory(old);
        File.WriteAllText(Path.Combine(old, "cookies.txt"), Session("ACCOUNT_A"));
        int asked = 0; bool answer = false; string auth = "saved";
        Action<string, string, int, string> run = (saved, expected, questions, name) => {
            if (saved != null) SavedSession.Save(Session(saved));
            asked = 0;
            using (var form = NewForm(new Settings { Auth = auth, BrowserName = "firefox", BrowserProfile = old, FirefoxProfile = old })) {
                Set(form, "ReplaceSessionOverride", new Func<bool>(() => { asked++; return answer; }));
                Pump(Call(form, "Synchronize"));
                Check(asked == questions && SessionIs(expected) && Field<Settings>(form, "settings").Auth == "saved" && Field<string>(form, "currentTarget") == ":youtube-subscriptions", name);
            }
        };
        run("ACCOUNT_B", "ACCOUNT_B", 1, "Synchronize keeps the saved session when its stored profile has another account and the user declines");
        auth = "browser";
        run("ACCOUNT_B", "ACCOUNT_B", 1, "Declining in browser mode synchronizes with the saved session");
        auth = "saved"; answer = true;
        run("ACCOUNT_B", "ACCOUNT_A", 1, "Synchronize replaces the saved session after the user confirms");
        answer = false;
        File.WriteAllText(Path.Combine(old, "cookies.txt"), Session("ACCOUNT_A") + ".youtube.com\tTRUE\t/\tTRUE\t4000000000\tPREF\tFRESH\n");
        run("ACCOUNT_A", "FRESH", 0, "Synchronize refreshes the same account without a question");
        File.WriteAllText(Path.Combine(Paths.Data, "youtube-session.bin"), "damaged");
        run(null, "FRESH", 0, "Synchronize replaces a session that can no longer be opened");
        foreach (string mode in new[] { "saved", "browser" }) {
            auth = mode;
            SavedSession.Save(Session("ACCOUNT_B").Replace("4000000000", "1000000000"));
            run(null, "ACCOUNT_A", 0, "Synchronize replaces an expired session without a question in mode " + mode);
        }
        SavedSession.Remove();
    }

    static void SignedOutProfilesNeverReplaceTheSession() {
        string signedOut = Path.Combine(Paths.Data, "account-signed-out");
        Directory.CreateDirectory(signedOut);
        File.WriteAllText(Path.Combine(signedOut, "cookies.txt"), "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t4000000000\tVISITOR_INFO1_LIVE\tguest\n");
        SavedSession.Save(Session("ACCOUNT_A"));
        string error = null;
        try { Pump(SavedSession.CaptureBrowser("firefox", signedOut, CancellationToken.None)); } catch (Exception e) { error = e.GetBaseException().Message; }
        Check(SessionIs("ACCOUNT_A"), "saving a browser session from a signed-out profile keeps the saved session");
        Check(error == L.T("No sign-in cookies could be read. Sign in to YouTube in this profile. Browser encryption may also prevent import. Your saved session was not changed."), "a signed-out profile is reported");
        File.WriteAllText(Path.Combine(signedOut, "cookies.txt"), Session("ACCOUNT_B"));
        Pump(SavedSession.CaptureBrowser("firefox", signedOut, CancellationToken.None));
        Check(SessionIs("ACCOUNT_B"), "a signed-in profile is saved");
        SavedSession.Remove();
    }

    static void SynchronizeRemembersTheDecision() {
        string stored = Path.Combine(Paths.Data, "account-kept"), second = Path.Combine(Paths.Data, "account-second");
        foreach (string folder in new[] { stored, second }) { Directory.CreateDirectory(folder); File.WriteAllText(Path.Combine(folder, "cookies.txt"), Session("ACCOUNT_A")); }
        int asked = 0, chosen = 0; string picked = null;
        Func<Settings, MainForm> open = settings => {
            var form = NewForm(settings);
            Set(form, "ReplaceSessionOverride", new Func<bool>(() => { asked++; return false; }));
            Set(form, "DetectProfilesOverride", new Func<CancellationToken, BrowserDiscoveryResult>(ct => { var found = new BrowserDiscoveryResult(); found.Profiles.Add(new BrowserProfileChoice { Browser = "firefox", Profile = second, Label = "Fixture" }); return found; }));
            Set(form, "ChooseProfileOverride", new Func<BrowserDiscoveryResult, BrowserProfileChoice>(found => { chosen++; return picked == null ? null : found.Profiles[0]; }));
            return form;
        };
        // What the next start reads from settings.json.
        Func<MainForm, Settings> restart = form => Json.Serializer().Deserialize<Settings>(Json.Serializer().Serialize(Field<Settings>(form, "settings")));
        Action<MainForm, int, int, string> run = (form, questions, choosers, name) => {
            asked = chosen = 0; Pump(Call(form, "Synchronize")); Pump(Call(form, "Synchronize"));
            Check(asked == questions && chosen == choosers && SessionIs("ACCOUNT_B") && Status(form) == L.T("Done"), name);
        };
        PauseCatalogue(false);
        try {
            SavedSession.Save(Session("ACCOUNT_B")); Settings next;
            using (var form = open(new Settings { Auth = "browser", BrowserName = "firefox", BrowserProfile = stored })) {
                run(form, 1, 0, "Synchronize does not ask again after No");
                next = restart(form);
                Field<Settings>(form, "settings").BrowserProfile = second;
                run(form, 1, 0, "Synchronize asks again after another profile was selected");
            }
            using (var form = open(next)) {
                run(form, 0, 0, "Synchronize does not ask again after a restart");
                InnerTubeClient.ClearCache(); PauseCatalogue(true); Pump(Call(form, "Synchronize")); PauseCatalogue(false);
                run(form, 1, 0, "Synchronize offers the import again after the kept session could not load any list");
                SavedSession.Save(Session("ACCOUNT_B").Replace("4000000000", "4000000001"));
                run(form, 1, 0, "Synchronize asks again after the saved session was replaced");
            }
            using (var form = open(new Settings { Auth = "saved" })) {
                picked = second; run(form, 1, 1, "No for a chosen profile is remembered without a stored profile");
                Check(Field<Settings>(form, "settings").BrowserProfile == "", "a declined profile is not stored");
            }
            using (var form = open(new Settings { Auth = "saved" })) {
                picked = null; run(form, 0, 1, "Synchronize does not open the profile list again after Cancel");
                next = restart(form);
            }
            using (var form = open(next)) {
                run(form, 0, 1, "a cancelled profile list is offered again after a restart");
                // Time passes: the same session file, but its cookies have expired.
                string store = Path.Combine(Paths.Data, "youtube-session.bin"); var written = File.GetLastWriteTimeUtc(store);
                SavedSession.Save(Session("ACCOUNT_B").Replace("4000000000", "1000000000")); File.SetLastWriteTimeUtc(store, written);
                asked = chosen = 0; Pump(Call(form, "Synchronize"));
                Check(chosen == 1 && Status(form) == L.T("Cancelled"), "Synchronize offers an import once the kept session has expired");
            }
        } finally { PauseCatalogue(true); }
        SavedSession.Remove();
    }

    static void RenewedSessionsKeepTheirLists() {
        string profile = Path.Combine(Paths.Data, "account-renewed"), renewed = "PREF_RENEWED";
        Directory.CreateDirectory(profile);
        Action<string> browser = value => File.WriteAllText(Path.Combine(profile, "cookies.txt"), Session(value) + ".youtube.com\tTRUE\t/\tTRUE\t4000000000\tPREF\t" + renewed + "\n");
        foreach (string mode in new[] { "saved", "browser" }) {
            SavedSession.Save(Session("ACCOUNT_A")); browser("ACCOUNT_A");
            using (var form = NewForm(new Settings { Auth = mode, BrowserName = "firefox", BrowserProfile = profile })) {
                Set(form, "feedsReady", true);
                var cache = Field<FeedCache>(form, "feedCache");
                Func<string> scope = () => (string)typeof(MainForm).GetMethod("FeedScope", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(form, new object[] { true });
                string channel = Catalogue.Channel("A");
                Func<string> kept = () => ContentFeeds.Load().Channels.Count + "|" + ContentFeeds.Load().Subscriptions.Count + "|" + cache.Read(scope(), new[] { channel }, "video").Count;
                Action store = delegate {
                    var row = new Video { Id = "abcdefghijk", Url = "https://www.youtube.com/watch?v=abcdefghijk", ChannelId = channel };
                    ContentFeeds.Save(new YouTubeSnapshot { SessionStamp = SavedSession.Stamp, Channels = new List<LocalChannel> { new LocalChannel { Id = channel, Title = "A" } }, Subscriptions = new List<Video> { row } });
                    cache.Add(scope(), channel, "video", 0, new List<Video> { row }, false);
                };
                store();
                Pump(Call(form, "Synchronize"));
                Check(SessionIs(renewed) && kept() == "1|1|1", "Synchronize keeps the lists of the same account when YouTube cannot be reached in mode " + mode);
                if (mode == "browser") continue;

                Set(form, "AccountDialogOverride", new Action<AccountForm>(dialog => { Thread.Sleep(20); SavedSession.Save(Session("ACCOUNT_A")); }));
                typeof(MainForm).GetMethod("Account", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(form, null);
                for (var clock = Stopwatch.StartNew(); Field<object>(form, "operation") != null && clock.Elapsed.TotalSeconds < 30; Thread.Sleep(5)) Application.DoEvents();
                Check(!SessionIs(renewed) && kept() == "1|1|1", "connecting the same account again keeps its lists");

                PauseCatalogue(false);
                try {
                    catalogue.Letter = "B";
                    catalogue.Failing = "FEsubscriptions"; Pump(Call(form, "Synchronize"));
                    Check(ContentFeeds.Load().Channels.Single().Title == "B" && ContentFeeds.Load().Subscriptions.Single().Id == "abcdefghijk", "a failed subscriptions request keeps the saved videos and stores the new channels");
                    store(); catalogue.Failing = "FEchannels"; Pump(Call(form, "Synchronize"));
                    Check(ContentFeeds.Load().Channels.Single().Title == "A" && ContentFeeds.Load().Subscriptions.Single().Id == "video-of-B-", "a failed channels request keeps the saved channels and stores the new videos");
                } finally { catalogue.Failing = ""; PauseCatalogue(true); }

                Thread.Sleep(20); browser("ACCOUNT_B"); Set(form, "ReplaceSessionOverride", new Func<bool>(() => true));
                Pump(Call(form, "Synchronize"));
                Check(SessionIs("ACCOUNT_B") && kept() == "0|0|0", "another account does not take over the saved lists");
            }
        }
        // The cache file is read in the background at startup; until then it must not be written.
        SavedSession.Save(Session("ACCOUNT_A")); browser("ACCOUNT_A");
        string file = Path.Combine(Paths.Data, "channel-cache-v1.json"); File.WriteAllText(file, "[]untouched");
        using (var form = NewForm(new Settings { Auth = "saved", BrowserName = "firefox", BrowserProfile = profile })) {
            ContentFeeds.Save(new YouTubeSnapshot { SessionStamp = SavedSession.Stamp });
            Pump(Call(form, "Synchronize"));
            Check(SessionIs(renewed) && File.ReadAllText(file) == "[]untouched", "Synchronize does not write a channel cache that is not loaded yet");
        }
        File.Delete(file);
        SavedSession.Remove();
    }

    static void SynchronizeKeepsUnmarkedImports() {
        // v1.3.0 stored an imported cookies.txt like a browser session: no marker and a blank profile.
        string other = Path.Combine(Paths.Data, "account-a"), signedOut = Path.Combine(Paths.Data, "signed-out");
        File.WriteAllText(Path.Combine(other, "cookies.txt"), Session("ACCOUNT_A"));
        Directory.CreateDirectory(signedOut);
        File.WriteAllText(Path.Combine(signedOut, "cookies.txt"), ".youtube.com\tTRUE\t/\tTRUE\t4000000000\tPREF\tGUEST\n");
        string expired = Session("ACCOUNT_B").Replace("4000000000", "1000000000");
        Action<string, string, string, string, bool, int, string, bool, string> run = (auth, saved, stored, picked, answer, questions, expected, synced, name) => {
            if (saved == null) SavedSession.Remove(); else SavedSession.Save(saved);
            int asked = 0;
            using (var form = NewForm(new Settings { Auth = auth, BrowserProfile = stored })) {
                Set(form, "DetectProfilesOverride", new Func<CancellationToken, BrowserDiscoveryResult>(ct => {
                    var found = new BrowserDiscoveryResult();
                    if (picked != null) found.Profiles.Add(new BrowserProfileChoice { Browser = "firefox", Profile = picked, Label = "Fixture" });
                    return found;
                }));
                Set(form, "ChooseProfileOverride", new Func<BrowserDiscoveryResult, BrowserProfileChoice>(found => picked == "" ? null : found.Profiles[0]));
                Set(form, "ReplaceSessionOverride", new Func<bool>(() => { asked++; return answer; }));
                Pump(Call(form, "Synchronize"));
                Check(asked == questions && (expected == null ? !SavedSession.Exists : SessionIs(expected)) && Field<Settings>(form, "settings").Auth == auth && (Field<string>(form, "currentTarget") == ":youtube-subscriptions") == synced, name);
            }
        };
        string session = Session("ACCOUNT_B");
        run("saved", session, "", null, false, 0, "ACCOUNT_B", true, "Synchronize uses the saved session when no browser profile is found");
        run("saved", session, "", "", false, 0, "ACCOUNT_B", true, "Synchronize uses the saved session when the profile chooser is cancelled");
        run("saved", session, signedOut, null, false, 0, "ACCOUNT_B", true, "Synchronize uses the saved session when its stored profile is signed out");
        run("saved", session, "", other, false, 1, "ACCOUNT_B", true, "Synchronize asks before a chosen profile replaces another account");
        run("saved", session, "", other, true, 1, "ACCOUNT_A", true, "Synchronize imports a chosen profile after the user confirms");
        run("saved", session, "", signedOut, false, 0, "ACCOUNT_B", false, "Synchronize reports a chosen profile that cannot be imported");
        run("saved", expired, "", null, false, 0, "ACCOUNT_B", false, "Synchronize still requires a profile when the saved session has expired");
        run("saved", null, "", null, false, 0, null, false, "Synchronize still requires a profile without a saved session");
        run("none", session, "", "", false, 0, "ACCOUNT_B", false, "Cancelling the profile chooser does not reconnect a disconnected account");
        SavedSession.Remove();
    }

    sealed class ExtractorStub<TUse> {
        public Task<RunResult> Invoke(string url, bool embedded, bool noJs, List<string> args, TUse use, CancellationToken ct) {
            return Task.FromResult(new RunResult { Code = 0, Output = "{\"id\":\"AAAAAAAAAAA\",\"formats\":[]}", Error = "ERROR: [youtube] AAAAAAAAAAA: Sign in to confirm your age" });
        }
    }
    // What the user reads when YouTube asks a guest to sign in for a video, its formats or its download.
    static string SignInMessage(string auth) {
        Backend.ClearMetadataCache();
        var backend = new Backend(new Settings { Auth = auth });
        var target = typeof(Backend).GetField("RawExtractorOverride", BindingFlags.Instance | BindingFlags.NonPublic);
        var stub = typeof(ExtractorStub<>).MakeGenericType(typeof(Backend).Assembly.GetType("LowTube.GuestExtractor").GetNestedType("Use", BindingFlags.NonPublic));
        target.SetValue(backend, Delegate.CreateDelegate(target.FieldType, Activator.CreateInstance(stub), stub.GetMethod("Invoke")));
        try { Pump(backend.Resolve("https://www.youtube.com/watch?v=AAAAAAAAAAA", false, CancellationToken.None, null, true)); }
        catch (InvalidOperationException e) { return e.Message; }
        return "";
    }
    static void SignInMessagesNameTheMissingStep() {
        // Extraction refuses to start without these files; the stub above replaces the extraction itself.
        foreach (string tool in new[] { Path.Combine(Paths.Root, "tools", "ffmpeg.exe"), JavaScriptRuntime.Executable }) {
            Directory.CreateDirectory(Path.GetDirectoryName(tool));
            File.WriteAllText(tool, "");
        }
        const string connect = "Connect a browser session in Account first.", save = "Save a YouTube session in Account first.",
            enable = "This video requires your YouTube account. In Account, open the advanced session settings, turn on “Use this session for search, playback and downloads too” and save.";
        try {
            foreach (string language in new[] { "en", "uk", "ru" }) {
                L.Set(language);
                SavedSession.Remove();
                Check(SignInMessage("none") == L.Get(connect, language), "without an account the user is asked to connect one (" + language + ")");
                Check(SignInMessage("saved") == L.Get(save, language), "without the saved session the user is asked to save one (" + language + ")");
                SavedSession.Save(Session("FAKE_A"));
                foreach (string auth in new[] { "saved", "browser", "file" })
                    Check(SignInMessage(auth) == L.Get(enable, language), "a connected account in mode " + auth + " is told to allow its use (" + language + ")");
                Check(L.Get(enable, language).Contains(L.Get("Use this session for search, playback and downloads too", language)), "the hint quotes the Account checkbox as it is shown (" + language + ")");
            }
        } finally { L.Set("en"); SavedSession.Remove(); }
    }

    // Raises the real Shown handler without showing the window. No account, so nothing else creates a lease.
    static void StartupRemovesInterruptedLeases() {
        string orphan = Orphan();
        using (var form = NewForm(new Settings())) {
            typeof(Form).GetMethod("OnShown", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(form, new object[] { EventArgs.Empty });
            var clock = Stopwatch.StartNew();
            while (Directory.Exists(orphan) && clock.Elapsed.TotalSeconds < 30) { Application.DoEvents(); Thread.Sleep(5); }
            Set(form, "closing", true);
        }
        Check(!Directory.Exists(orphan), "startup removes plaintext cookies of an interrupted run");
    }

    // Runs the real quick-setting path; the IPC command after the settings switch has no pipe and fails.
    static void QuickSetting(MainForm form, string key, string value) {
        Set(form, "latestPlayback", new Dictionary<string, object> { { "session", "fixture" }, { "speed", "1" }, { "hwdec-current", "no" } });
        Set(form, "lastPlaybackSampleUtc", DateTime.UtcNow.AddMinutes(1));
        try { Pump(Call(form, "VideoSettings", key, value)); } catch (Exception e) { if (e is TimeoutException) throw; }
    }
    static void QuickSettingsKeepAccountChanges() {
        SavedSession.Save(Session("FAKE_A"));
        // A child of this test stands in for the running player.
        using (var process = Process.Start(new ProcessStartInfo(Assembly.GetExecutingAssembly().Location, "--player") { UseShellExecute = false, CreateNoWindow = true, RedirectStandardInput = true }))
        try {
            using (var form = NewForm(new Settings())) {
                var player = Field<Player>(form, "player");
                Set(player, "process", process); Set(player, "session", "fixture"); Set(player, "playing", true);
                var original = Field<Settings>(form, "settings");
                // Connect, then close with X while the player menu changes a setting in between.
                Set(form, "AccountDialogOverride", new Action<AccountForm>(dialog => {
                    QuickSetting(form, "ontop", "true");
                    AccountForm.ApplySavedSession(original, "firefox", "fixture-profile");
                    original.AuthMedia = true;
                }));
                typeof(MainForm).GetMethod("Account", BindingFlags.Instance | BindingFlags.NonPublic).Invoke(form, null);
                Application.DoEvents();
                var live = Field<Settings>(form, "settings");
                Check(!ReferenceEquals(live, original) && live.PlayerOnTop, "player quick setting applies while the Account dialog is open");
                Check(live.Auth == "saved" && live.BrowserProfile == "fixture-profile" && live.FirefoxProfile == "fixture-profile" && live.AuthMedia, "account changes survive a player quick setting");
                Check(Field<Label>(form, "accountLabel").Text == L.T("Saved YouTube session"), "account label shows the connected session after a quick setting");

                // The account changes after the quick setting copied settings but before it replaces them.
                using (var preload = new CancellationTokenSource()) {
                    preload.Token.Register(delegate { live.Auth = "file"; live.CookiesFile = "fixture.txt"; live.KeptSession = "fixture"; });
                    Set(form, "preloadCancel", preload);
                    QuickSetting(form, "borderless", "true");
                    Set(form, "preloadCancel", null);
                }
                var replaced = Field<Settings>(form, "settings");
                Check(!ReferenceEquals(replaced, live) && replaced.PlayerBorderless && replaced.Auth == "file" && replaced.CookiesFile == "fixture.txt" && replaced.KeptSession == "fixture", "quick setting carries account changes made while it was being applied");
                Set(player, "playing", false); Set(player, "process", null);
            }
        } finally { if (!process.HasExited) process.Kill(); process.WaitForExit(); }
        SavedSession.Remove();
    }

    [STAThread]
    static int Main(string[] args) {
        if (args.Contains("--ignore-config")) return FakeExtractor(args);
        if (args.Length == 1 && args[0] == "--player") { Console.In.ReadLine(); return 0; }
        // Otherwise the first DoEvents drops the context and the form's continuations run on pool threads.
        WindowsFormsSynchronizationContext.AutoInstall = false;
        SynchronizationContext.SetSynchronizationContext(new WindowsFormsSynchronizationContext());
        string profile = Path.Combine(Path.GetTempPath(), "lowtube-account-" + Guid.NewGuid().ToString("N"));
        typeof(Paths).GetField("Data").SetValue(null, profile);
        if (Paths.Data != profile) throw new Exception("account tests require a disposable data folder");
        Directory.CreateDirectory(profile);
        // Nothing here may reach the network: the shared catalogue is paused and proxies are dead.
        System.Net.WebRequest.DefaultWebProxy = new System.Net.WebProxy("http://127.0.0.1:1");
        foreach (string name in new[] { "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY" }) Environment.SetEnvironmentVariable(name, "http://127.0.0.1:1");
        ((InnerTubeBackoff)typeof(InnerTubeClient).GetField("networkBackoff", BindingFlags.Static | BindingFlags.NonPublic).GetValue(null)).Observe(InnerTubeException.Http(429, "3600"));
        catalogue = new Catalogue();
        try {
            DeleteRemovesInterruptedLeases();
            CleanupDoesNotRaceLeases();
            ImportForgetsTheBrowserProfile();
            DeleteDisconnectsTheAccount();
            SynchronizeKeepsImportedSessions();
            SynchronizeReimportsAutomaticProfiles();
            SynchronizeNeverReportsDoneAfterAFailure();
            ListsStayWithTheirAccount();
            QuickSettingsKeepAccountChanges();
            UseFakeTools();
            SynchronizeAsksBeforeReplacingAnotherAccount();
            SignedOutProfilesNeverReplaceTheSession();
            SynchronizeKeepsUnmarkedImports();
            SynchronizeRemembersTheDecision();
            RenewedSessionsKeepTheirLists();
            StartupRemovesInterruptedLeases();
            SignInMessagesNameTheMissingStep();
        } finally { catalogue.Dispose(); try { Directory.Delete(profile, true); } catch (IOException) { } }
        Console.WriteLine("TOTAL: " + count + " account checks passed");
        return 0;
    }
}
