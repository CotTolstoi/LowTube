using System;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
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

    [STAThread]
    static void Main() {
        string profile = Path.Combine(Path.GetTempPath(), "lowtube-account-" + Guid.NewGuid().ToString("N"));
        typeof(Paths).GetField("Data").SetValue(null, profile);
        if (Paths.Data != profile) throw new Exception("account tests require a disposable data folder");
        Directory.CreateDirectory(profile);
        try {
            DeleteRemovesInterruptedLeases();
            CleanupDoesNotRaceLeases();
        } finally { try { Directory.Delete(profile, true); } catch (IOException) { } }
        Console.WriteLine("TOTAL: " + count + " account checks passed");
    }
}
