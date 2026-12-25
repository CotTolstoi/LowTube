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

    static void Main() {
        ExpiryUnits();
        Console.WriteLine("TOTAL: " + count + " session cookie checks passed");
    }
}
