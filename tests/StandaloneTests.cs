using System;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using LowTube;

static class StandaloneTests {
    static void Check(bool condition, string label) {
        if (!condition) throw new Exception(label);
        Console.WriteLine("PASS: " + label);
    }

    static void Main() {
        string root = AppDomain.CurrentDomain.BaseDirectory;
        string[] whitelist = File.ReadAllLines(Path.Combine(root, "scripts", "Standalone-Files.txt"));
        Check(whitelist.Distinct(StringComparer.OrdinalIgnoreCase).Count() == whitelist.Length &&
              whitelist.All(path => File.Exists(Path.Combine(root, path))), "standalone whitelist files exist");
        Check(whitelist.Contains("LowTube.exe.config"), "standalone whitelist includes LowTube.exe.config");
        string standalone = Path.Combine(Path.GetTempPath(), "LowTube standalone test " + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(standalone);
        try {
            foreach (string path in whitelist) {
                string target = Path.Combine(standalone, path);
                Directory.CreateDirectory(Path.GetDirectoryName(target));
                File.Copy(Path.Combine(root, path), target);
            }
            foreach (string language in new[] { "en", "uk", "ru" }) {
                string file = "README_" + language.ToUpperInvariant() + ".txt";
                Check(Instructions.Resolve(root, language) == Path.Combine(root, "docs", file), "source guide " + language);
                Check(Instructions.Resolve(standalone, language) == Path.Combine(standalone, "README.md"), "standalone guide " + language);
            }

            string legacy = Path.Combine(standalone, "README_UK.txt");
            File.WriteAllText(legacy, "");
            Check(Instructions.Resolve(standalone, "uk") == legacy, "legacy guide precedes README.md");
            string docs = Directory.CreateDirectory(Path.Combine(standalone, "docs")).FullName;
            string localized = Path.Combine(docs, "README_UK.txt");
            File.WriteAllText(localized, "");
            Check(Instructions.Resolve(standalone, "uk") == localized, "docs guide precedes legacy guide");
            File.Delete(Path.Combine(standalone, "README.md"));
            Check(Instructions.Resolve(standalone, "en") == null, "missing guide uses built-in help");
        } finally { Directory.Delete(standalone, true); }

        foreach (string path in new[] { "Setup.ps1", "src/I18n.cs", "src/Core.cs", "src/MainForm.cs" }) {
            string text = File.ReadAllText(Path.Combine(root, path));
            Check(!Regex.IsMatch(text, @"(?i)(?:docs|scripts)[/\\][^\s""']+\.(?:cmd|ps1|txt|md)"),
                  "standalone path hints in " + path);
        }
    }
}
