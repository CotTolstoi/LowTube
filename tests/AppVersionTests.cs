using System;
using System.Diagnostics;
using LowTube;

static class AppVersionTests {
    static void Check(bool condition, string label) {
        if (!condition) throw new Exception(label);
        Console.WriteLine("PASS: " + label);
    }

    static void Main() {
        var assembly = typeof(AppVersion).Assembly;
        Check(assembly.GetName().Version == new Version("0.11.0.0"), "binary compatibility version");
        Check(FileVersionInfo.GetVersionInfo(assembly.Location).FileVersion == AppVersion.Current + ".0",
              "Windows file version follows app version");
        foreach (var language in new[] { "en", "uk", "ru" }) {
            L.Set(language);
            var title = L.WindowTitle;
            Check(title.StartsWith("LowTube " + AppVersion.Current + " —") &&
                  (language == "en" || !title.EndsWith("lightweight YouTube client")), "versioned title " + language);
        }
        Check(StartupTrace.Report().StartsWith("LowTube " + AppVersion.Current + " —"), "startup report version");
    }
}
