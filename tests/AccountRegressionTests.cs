using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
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
        var clock = System.Diagnostics.Stopwatch.StartNew();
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
            Check(detected == 1 && asked == 1 && SessionIs("ACCOUNT_B") && Field<string>(form, "currentTarget") != ":youtube-subscriptions", "Synchronize asks before a detected profile replaces a saved session, and cancelling changes nothing");
        }
        SavedSession.Remove();
    }

    [STAThread]
    static void Main() {
        string profile = Path.Combine(Path.GetTempPath(), "lowtube-account-" + Guid.NewGuid().ToString("N"));
        typeof(Paths).GetField("Data").SetValue(null, profile);
        if (Paths.Data != profile) throw new Exception("account tests require a disposable data folder");
        Directory.CreateDirectory(profile);
        // Nothing here may reach the network: the shared catalogue is paused and proxies are dead.
        System.Net.WebRequest.DefaultWebProxy = new System.Net.WebProxy("http://127.0.0.1:1");
        foreach (string name in new[] { "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY" }) Environment.SetEnvironmentVariable(name, "http://127.0.0.1:1");
        ((InnerTubeBackoff)typeof(InnerTubeClient).GetField("networkBackoff", BindingFlags.Static | BindingFlags.NonPublic).GetValue(null)).Observe(InnerTubeException.Http(429, "3600"));
        try {
            DeleteRemovesInterruptedLeases();
            CleanupDoesNotRaceLeases();
            ImportForgetsTheBrowserProfile();
            DeleteDisconnectsTheAccount();
            SynchronizeKeepsImportedSessions();
        } finally { try { Directory.Delete(profile, true); } catch (IOException) { } }
        Console.WriteLine("TOTAL: " + count + " account checks passed");
    }
}
