using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using LowTube;

// The answers of GitHub come from a local server. No network.
public static class UpdateCheckRegressionTests {
    static int count;
    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }

    static string Limited, Odd, Offline;
    static string Tag(string value) { return "{\"tag_name\":" + Json.Serializer().Serialize(value) + ",\"html_url\":\"https://evil.invalid/x.exe\",\"assets\":[{\"browser_download_url\":\"https://evil.invalid/x.exe\"}]}"; }

    static void Answers() {
        var newer = UpdateCheck.Read(200, Tag("v1.10.0"), "1.9.3");
        Check(newer.Text == L.T("Version {0} is available. You have {1}.", "1.10.0", "1.9.3"), "1.10.0 is newer than 1.9.3");
        Check(newer.Page == "https://github.com/CotTolstoi/LowTube/releases/tag/v1.10.0", "the page address is built from the tag, not taken from the answer");
        foreach (string same in new[] { "v1.9.3", "1.9.3.0", "v1.9.2", "v1.8.99", "0.99.99" }) {
            var result = UpdateCheck.Read(200, Tag(same), "1.9.3");
            Check(result.Page == "" && result.Text == L.T("You have the latest version: {0}.", "1.9.3"), "no update is offered for " + same);
        }
        foreach (string bad in new[] { "", "v2", "v2.0", "v2.0.0-beta", "v2.0.0/../../x", "v2.0.0\n", " v2.0.0", "vv2.0.0", "v2.0.0?x=1", "v٢.0.0", "v999999.0.0", "v99999999999999.0.0" })
            Check(UpdateCheck.Read(200, Tag(bad), "1.9.3").Text == Odd && UpdateCheck.Read(200, Tag(bad), "1.9.3").Page == "", "an odd tag is refused: " + bad.Trim());
        foreach (string body in new[] { "", "<html>", "[]", "null", "\"v2.0.0\"", "{}", "{\"tag_name\":{\"a\":1}}", "{\"tag_name\":\"v2.0.0\"" })
            Check(UpdateCheck.Read(200, body, "1.9.3").Text == Odd, "an odd answer is refused: " + body);
        Check(UpdateCheck.Read(403, "", "1.9.3").Text == Limited && UpdateCheck.Read(429, "", "1.9.3").Text == Limited, "a rate limit is explained");
        Check(UpdateCheck.Read(404, Tag("v2.0.0"), "1.9.3").Text == Odd && UpdateCheck.Read(500, "", "1.9.3").Text == Odd, "an error status is never an update");
        Check(UpdateCheck.Parse(AppVersion.Current) != null, "the current version can be compared");
    }

    // Serves one answer; null keeps the connection open without an answer.
    static UpdateResult Serve(string answer, CancellationToken ct, int timeoutMs, Action<string> seen) {
        var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var done = new ManualResetEventSlim();
        var server = Task.Run(delegate {
            using (var client = listener.AcceptTcpClient()) {
                var stream = client.GetStream();
                var text = new StringBuilder();
                var one = new byte[1];
                while (!text.ToString().EndsWith("\r\n\r\n") && stream.Read(one, 0, 1) == 1) text.Append((char)one[0]);
                seen(text.ToString());
                try {
                    if (answer != null) { var bytes = Encoding.UTF8.GetBytes(answer); stream.Write(bytes, 0, bytes.Length); }
                    else done.Wait(20000);
                } catch (IOException) { }
            }
        });
        try {
            var asked = UpdateCheck.Ask("http://127.0.0.1:" + ((IPEndPoint)listener.LocalEndpoint).Port + "/", timeoutMs, 4096, ct);
            if (Task.WaitAny(new Task[] { asked }, 15000) < 0) throw new Exception("FAIL: the request did not end");
            return asked.GetAwaiter().GetResult();
        }
        finally { done.Set(); listener.Stop(); server.Wait(5000); }
    }

    sealed class SlowProxy : IWebProxy {
        public readonly ManualResetEventSlim Asked = new ManualResetEventSlim(), Answer = new ManualResetEventSlim();
        public ICredentials Credentials { get; set; }
        public bool IsBypassed(Uri host) { return false; }
        public Uri GetProxy(Uri destination) { Asked.Set(); Answer.Wait(5000); return new Uri("http://127.0.0.1:1/"); }
    }

    // Windows can look for a proxy or an address for many seconds. Closing the settings cancels on the UI thread.
    static void SlowLookup() {
        var before = WebRequest.DefaultWebProxy;
        var proxy = new SlowProxy();
        WebRequest.DefaultWebProxy = proxy;
        try {
            using (var cancel = new CancellationTokenSource()) {
                var asked = Task.Run(() => UpdateCheck.Ask("http://lowtube.invalid/", 15000, 4096, cancel.Token));
                if (!proxy.Asked.Wait(10000)) throw new Exception("FAIL: the proxy was not asked");
                var clock = Stopwatch.StartNew();
                cancel.Cancel();
                long took = clock.ElapsedMilliseconds;
                proxy.Answer.Set();
                bool cancelled = false;
                try { asked.GetAwaiter().GetResult(); } catch (OperationCanceledException) { cancelled = true; }
                Check(cancelled && took < 2000, "closing the window does not wait for a slow proxy lookup: " + took + " ms");
            }
        } finally { WebRequest.DefaultWebProxy = before; }
    }

    static void Requests() {
        string request = "";
        Action<string> seen = text => request = text;
        Func<string, string, string> http = (status, body) => "HTTP/1.1 " + status + "\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n" + body;
        var found = Serve(http("200 OK", Tag("v99.0.0")), CancellationToken.None, 5000, seen);
        Check(found.Page.EndsWith("/tag/v99.0.0"), "a newer release is found over HTTP");
        Check(request.StartsWith("GET / HTTP/1.1\r\n") && request.Contains("User-Agent: LowTube\r\n") && !request.Contains(Environment.UserName) && !request.Contains(Environment.MachineName) && !request.Contains("Cookie") && !request.Contains(AppVersion.Current),
            "the request names only the client");
        Check((ServicePointManager.SecurityProtocol & SecurityProtocolType.Tls12) != 0, "the check enables TLS 1.2");
        Check(UpdateCheck.Latest.StartsWith("https://api.github.com/repos/CotTolstoi/LowTube/"), "the check uses HTTPS");
        Check(Serve(http("403 Forbidden", "{}"), CancellationToken.None, 5000, seen).Text == Limited, "HTTP 403 is explained as a limit");
        Check(Serve(http("302 Found\r\nLocation: http://127.0.0.1:1/", ""), CancellationToken.None, 5000, seen).Text == Odd, "a redirect is not followed");
        Check(Serve(http("200 OK", Tag("v99.0.0") + new string(' ', 5000)), CancellationToken.None, 5000, seen).Text == Odd, "an answer above the size limit is refused");
        var clock = Stopwatch.StartNew();
        Check(Serve(null, CancellationToken.None, 300, seen).Text == Offline && clock.ElapsedMilliseconds < 5000, "a silent server ends with a clear message");
        clock.Restart();
        using (var cancel = new CancellationTokenSource(200)) {
            bool cancelled = false;
            try { Serve(null, cancel.Token, 15000, seen); } catch (OperationCanceledException) { cancelled = true; }
            Check(cancelled && clock.ElapsedMilliseconds < 5000, "closing the window cancels the request");
        }
        var unused = new TcpListener(IPAddress.Loopback, 0);
        unused.Start();
        int port = ((IPEndPoint)unused.LocalEndpoint).Port;
        unused.Stop();
        Check(UpdateCheck.Ask("http://127.0.0.1:" + port + "/", 5000, 4096, CancellationToken.None).GetAwaiter().GetResult().Text == Offline, "no connection is explained");
    }

    public static int Main() {
        try {
            L.Set("en");
            Limited = L.T("GitHub is limiting requests. Try again later.");
            Odd = L.T("GitHub gave an unexpected answer. Try again later.");
            Offline = L.T("Could not reach GitHub. Check the internet connection and try again.");
            Answers();
            Requests();
            SlowLookup();
            Console.WriteLine("TOTAL: " + count + " update check checks passed");
            return 0;
        } catch (Exception e) {
            Console.Error.WriteLine(e);
            return 1;
        }
    }
}
