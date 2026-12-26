using System;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using LowTube;

public static class TlsRegressionTests {
    static int count;
    static void Check(bool ok, string name) {
        if (!ok) throw new Exception("FAIL: " + name);
        count++;
        Console.WriteLine("PASS: " + name);
    }

    // HTTP defaults are per AppDomain, so every case starts from the untouched framework state.
    public sealed class Probe : MarshalByRefObject {
        public void Defaults() { InnerTubeClient.ConfigureHttpDefaults(); }
        public void Catalogue() { new InnerTubeClient(new Settings(), false); }
        public void Benchmark(string path) {
            Console.SetOut(TextWriter.Null);
            Assembly.LoadFrom(path).GetType("LowTube.BenchmarkProgram").GetMethod("Main").Invoke(null, new object[] { new[] { "--help" } });
        }
        public SecurityProtocolType Protocol() { return ServicePointManager.SecurityProtocol; }
        // Returns the client_version of the ClientHello sent to a loopback listener.
        public int ClientHello() {
            var listener = new TcpListener(IPAddress.Loopback, 0);
            listener.Start();
            try {
                var accepted = listener.AcceptTcpClientAsync();
                var request = (HttpWebRequest)WebRequest.Create("https://127.0.0.1:" + ((IPEndPoint)listener.LocalEndpoint).Port + "/");
                request.Proxy = null; request.Timeout = 5000;
                var response = Task.Run(delegate { try { using (request.GetResponse()) { } } catch (WebException) { } });
                if (!accepted.Wait(5000)) return 0;
                using (var client = accepted.Result) {
                    client.ReceiveTimeout = 5000;
                    var hello = new byte[11]; int read = 0;
                    while (read < hello.Length) { int n = client.GetStream().Read(hello, read, hello.Length - read); if (n == 0) return 0; read += n; }
                    listener.Stop(); client.Close(); request.Abort(); response.Wait(5000);
                    return hello[0] == 0x16 && hello[5] == 1 ? hello[9] << 8 | hello[10] : 0;
                }
            } finally { listener.Stop(); }
        }
    }

    static void Case(string name, Action<Probe> start) {
        var self = Assembly.GetExecutingAssembly();
        var domain = AppDomain.CreateDomain(name, null, new AppDomainSetup { ApplicationBase = Path.GetDirectoryName(self.Location) });
        try {
            var probe = (Probe)domain.CreateInstanceAndUnwrap(self.FullName, typeof(Probe).FullName);
            start(probe);
            var protocol = probe.Protocol();
            Check((protocol & SecurityProtocolType.Tls12) != 0 && (protocol & (SecurityProtocolType.Ssl3 | SecurityProtocolType.Tls | SecurityProtocolType.Tls11)) == 0, name + " enables TLS 1.2 without older protocols");
            int version = probe.ClientHello();
            Check(version == 0x0303, name + " offers TLS 1.2 in its ClientHello (0x" + version.ToString("x4") + ")");
        } finally { AppDomain.Unload(domain); }
    }

    static void Main() {
        Case("application startup", p => p.Defaults());
        Case("catalogue client", p => p.Catalogue());
        Case("benchmark companion", p => p.Benchmark(Path.Combine(Paths.Root, "LowTube.Benchmark.exe")));
        Console.WriteLine("TOTAL: " + count + " TLS checks passed");
    }
}
