using System;
using System.IO;
using System.Linq;
using System.Net;
using LowTube;

public static class SessionCookieRegressionTests {
    static int count;
    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }
    static string Row(string expiry, string name = "SAPISID", string host = ".youtube.com") {
        return host + "\tTRUE\t/\tTRUE\t" + expiry + "\t" + name + "\tFAKE_VALUE";
    }
    static Cookie Loaded(string expiry) {
        var now = new DateTime(2026, 1, 1, 0, 0, 0, DateTimeKind.Utc);
        return InnerTubeClient.CookieJar(Row(expiry), now).GetCookies(new Uri("https://www.youtube.com/"))["SAPISID"];
    }
    static string Expiry(string expiry) {
        return SavedSession.Filter(Row(expiry)).Split('\n')[1].Split('\t')[4];
    }

    static void ExpiryUnits() {
        var chromium = Loaded("13644473600000000");
        Check(chromium != null && chromium.Expires.ToUniversalTime() == new DateTime(2033, 5, 18, 3, 33, 20, DateTimeKind.Utc), "catalogue keeps a Chromium cookie with a 1601-epoch microsecond expiry");
        Check(InnerTubeClient.Authorization(InnerTubeClient.CookieJar(Row("13644473600000000"), DateTime.UtcNow), 1).StartsWith("SAPISIDHASH "), "imported Chromium session authorizes catalogue requests");
        var milliseconds = Loaded("2000000000000");
        Check(milliseconds != null && milliseconds.Expires == chromium.Expires, "catalogue keeps a cookie with a Unix millisecond expiry");
        Check(!SavedSession.HasSignInCookies(Row("13244473600000000")), "expired Chromium sign-in cookie is rejected");
        Check(SavedSession.HasSignInCookies(Row("13644473600000000")), "valid Chromium sign-in cookie is recognized");
        Check(Expiry("13644473600000000") == "2000000000", "yt-dlp lease receives Unix seconds");
        Check(Expiry("0") == "0" && Expiry("2000000000") == "2000000000" && Expiry("1") == "1", "session and Unix second expiries stay unchanged");
        Check(Expiry("11644473600000000") == "1", "converted expiry never becomes a session cookie");
        Check(Expiry(Int64.MaxValue.ToString()) == "253402300799" && Loaded(Int64.MaxValue.ToString()) != null, "very distant expiry is clamped to the DateTime range");
        string row = SavedSession.Filter(Row("13644473600000000", "SID", "#HttpOnly_.youtube.com")).Split('\n')[1].TrimEnd('\r');
        Check(row == Row("2000000000", "SID", "#HttpOnly_.youtube.com"), "expiry conversion keeps the HttpOnly prefix and other fields");
        Check(SavedSession.SameCookies(Row("13644473600000000"), Row("2000000000")), "sessions saved with raw Chromium expiries match after refresh");
    }

    static void Touch(params string[] parts) {
        string path = Path.Combine(parts);
        Directory.CreateDirectory(Path.GetDirectoryName(path));
        File.WriteAllText(path, "{}");
    }
    static void OperaLayouts(string root) {
        string local = Path.Combine(root, "local"), roaming = Path.Combine(root, "roaming");
        string stable = Path.Combine(roaming, "Opera Software", "Opera Stable"), child = Path.Combine(stable, "Default");
        string gx = Path.Combine(roaming, "Opera Software", "Opera GX Stable");
        Directory.CreateDirectory(local);
        Touch(stable, "Local State"); Touch(child, "Network", "Cookies");
        Touch(gx, "Local State"); Touch(gx, "Network", "Cookies");
        var found = BrowserDiscovery.Scan(local, roaming, new string[0], System.Threading.CancellationToken.None).Profiles;
        var choice = found.Single(x => x.Profile == child);
        Check(BrowserSessions.Argument(choice.Browser, choice.Profile) == "chromium:" + child, "discovered Opera child profile is exported with the chromium engine");
        Check(BrowserSessions.Argument("opera", child + "\\") == "chromium:" + child, "trailing separator does not hide the Opera Local State folder");
        choice = found.Single(x => x.Profile == gx);
        Check(BrowserSessions.Argument(choice.Browser, choice.Profile) == "opera:" + gx, "root Opera GX profile keeps the opera engine");
        Check(BrowserSessions.Argument("opera", "") == "opera" && BrowserSessions.Argument("opera", "Default") == "opera:Default" && BrowserSessions.Argument("chrome", child) == "chrome:" + child, "automatic, named and non-Opera profiles stay unchanged");
    }

    static void Main() {
        ExpiryUnits();
        string root = Path.Combine(Path.GetTempPath(), "lowtube-session-" + Guid.NewGuid().ToString("N"));
        try { OperaLayouts(root); } finally { if (Directory.Exists(root)) Directory.Delete(root, true); }
        Console.WriteLine("TOTAL: " + count + " session cookie checks passed");
    }
}
