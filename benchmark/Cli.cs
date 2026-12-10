using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;

namespace LowTube {
 public sealed class BenchCliResult {
  public bool ShowHelp;
  public bool HasError;
  public string Error = "";
  public BenchOptions Options = BenchOptions.FromPreset(BenchPreset.Full);
  public bool Headless;
 }

 public static class BenchCli {
  public static BenchCliResult Parse(string[] args) {
   var result = new BenchCliResult();
   var list = args ?? new string[0];
   var options = BenchOptions.FromPreset(BenchPreset.Full);
   bool headless = false;

   for (int i = 0; i < list.Length; i++) {
    string raw = list[i] ?? "";
    string flag = raw.Trim().ToLowerInvariant();
    if (flag == "--help" || flag == "-h") {
     result.ShowHelp = true;
     return result;
    }
    try {
     if (flag == "--url") {
      string val = NextValue(list, ref i, raw);
      foreach (string part in SplitTokens(val)) {
       string clean = Rules.YouTubeUrl(part);
       if (ContentFeeds.IsPlaylist(clean)) throw new ArgumentException("Use individual video URLs, not playlists.");
       if (!options.Urls.Contains(clean)) options.Urls.Add(clean);
      }
      headless = true;
      options.NoPause = true;
     } else if (flag == "--preset") {
      string val = NextValue(list, ref i, raw).ToLowerInvariant();
      BenchPreset preset;
      if (val == "full") preset = BenchPreset.Full;
      else if (val == "quick") preset = BenchPreset.Quick;
      else if (val == "legacy") preset = BenchPreset.Legacy;
      else throw new ArgumentException("Invalid --preset value '" + val + "'. Use full, quick, or legacy.");

      var urls = new List<string>(options.Urls);
      bool resume = options.Resume;
      string importPath = options.ImportReportPath;
      bool noPause = options.NoPause;
      options = BenchOptions.FromPreset(preset);
      options.Urls = urls;
      options.Resume = resume;
      options.ImportReportPath = importPath;
      options.NoPause = noPause;
     } else if (flag == "--codecs") {
      string val = NextValue(list, ref i, raw).ToLowerInvariant();
      if (val == "all") {
       options.Codecs = new List<string>(BenchOptions.AllCodecs);
      } else {
       var parsed = SplitTokens(val);
       if (parsed.Count == 0 || parsed.Any(c => !BenchOptions.AllCodecs.Contains(c)))
        throw new ArgumentException("Invalid --codecs value. Use all or subset of: " + String.Join(",", BenchOptions.AllCodecs));
       options.Codecs = parsed.Distinct(StringComparer.Ordinal).ToList();
      }
     } else if (flag == "--heights") {
      string val = NextValue(list, ref i, raw).ToLowerInvariant();
      if (val == "all") {
       options.Heights = new List<int>(BenchOptions.AllHeights);
      } else {
       var parsed = new List<int>();
       foreach (string token in SplitTokens(val)) {
        int h;
        if (!Int32.TryParse(token, NumberStyles.Integer, CultureInfo.InvariantCulture, out h) || !BenchOptions.AllHeights.Contains(h))
         throw new ArgumentException("Invalid --heights value '" + token + "'. Use all or subset of: 360,480,720,1080,1440,2160.");
        if (!parsed.Contains(h)) parsed.Add(h);
       }
       if (parsed.Count == 0) throw new ArgumentException("Select at least one height.");
       options.Heights = parsed;
      }
     } else if (flag == "--fps") {
      string val = NextValue(list, ref i, raw).ToLowerInvariant();
      if (val == "all") options.FpsMode = BenchFpsMode.All;
      else if (val == "30") options.FpsMode = BenchFpsMode.Max30;
      else if (val == "60") options.FpsMode = BenchFpsMode.HighFps;
      else throw new ArgumentException("Invalid --fps value '" + val + "'. Use all, 30, or 60.");
     } else if (flag == "--decoders") {
      string val = NextValue(list, ref i, raw).ToLowerInvariant();
      if (val == "all") {
       options.Decoders = new List<string>(BenchOptions.AllDecoders);
      } else {
       var parsed = SplitTokens(val);
       if (parsed.Count == 0 || parsed.Any(d => !BenchOptions.AllDecoders.Contains(d)))
        throw new ArgumentException("Invalid --decoders value. Use all or subset of: " + String.Join(",", BenchOptions.AllDecoders));
       options.Decoders = parsed.Distinct(StringComparer.Ordinal).ToList();
      }
     } else if (flag == "--renderers") {
      string val = NextValue(list, ref i, raw).ToLowerInvariant();
      if (val == "all") {
       options.Renderers = new List<string>(BenchOptions.AllRenderers);
      } else {
       var parsed = SplitTokens(val);
       if (parsed.Count == 0 || parsed.Any(r => !BenchOptions.AllRenderers.Contains(r)))
        throw new ArgumentException("Invalid --renderers value. Use all or subset of: " + String.Join(",", BenchOptions.AllRenderers));
       options.Renderers = parsed.Distinct(StringComparer.Ordinal).ToList();
      }
     } else if (flag == "--seconds") {
      options.Seconds = ParseRange(NextValue(list, ref i, raw), 10, 120, "--seconds");
     } else if (flag == "--warmup") {
      options.WarmupSeconds = ParseRange(NextValue(list, ref i, raw), 0, 10, "--warmup");
     } else if (flag == "--repeats") {
      options.Repeats = ParseRange(NextValue(list, ref i, raw), 1, 3, "--repeats");
     } else if (flag == "--no-advanced") {
      options.AdvancedSweep = false;
     } else if (flag == "--no-baseline") {
      options.IncludeBaseline = false;
     } else if (flag == "--no-resume") {
      options.Resume = false;
     } else if (flag == "--import") {
      options.ImportReportPath = NextValue(list, ref i, raw);
     } else if (flag == "--no-pause") {
      options.NoPause = true;
     } else {
      throw new ArgumentException("Unknown or unexpected argument: " + raw);
     }
    } catch (Exception ex) {
     result.HasError = true;
     result.Error = ex.Message;
     return result;
    }
   }

   try {
    options.Preset = options.DetectPreset();
    options.Validate(headless);
   } catch (Exception ex) {
    result.HasError = true;
    result.Error = ex.Message;
    return result;
   }

   result.Options = options;
   result.Headless = headless;
   return result;
  }

  public static string UsageText() {
   return String.Join(Environment.NewLine, new[] {
    "LowTube.Benchmark.exe [options]",
    "",
    "  --help, -h               Show this help and exit",
    "  --url <url>              YouTube video URL (repeatable or comma-separated; runs headless)",
    "  --preset <name>          full | quick | legacy",
    "  --codecs <list>          all | h264,vp9,av1,other",
    "  --heights <list>         all | 360,480,720,1080,1440,2160",
    "  --fps <mode>             all | 30 | 60",
    "  --decoders <list>        all | no,dxva2,dxva2-copy,d3d11va,d3d11va-copy,nvdec,nvdec-copy,auto,auto-copy",
    "  --renderers <list>       all | d3d11,opengl",
    "  --seconds <10-120>       Measured seconds per case (default 10)",
    "  --warmup <0-10>          Warm-up seconds per case (default 3)",
    "  --repeats <1-3>          Repetitions per case (default 1)",
    "  --no-advanced            Skip the 25 advanced tuning cases",
    "  --no-baseline            Skip the current LowTube settings baseline case",
    "  --no-resume              Ignore saved checkpoint progress",
    "  --import <path>          Import completed groups from a legacy .txt report",
    "  --no-pause               Exit without waiting for Enter"
   });
  }

  static string NextValue(string[] args, ref int index, string flag) {
   if (index + 1 >= args.Length) throw new ArgumentException("Missing value for " + flag + ".");
   index++;
   return args[index] ?? "";
  }

  static List<string> SplitTokens(string value) {
   return (value ?? "")
    .Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries)
    .Select(x => x.Trim())
    .Where(x => x.Length > 0)
    .ToList();
  }

  static int ParseRange(string raw, int min, int max, string flag) {
   int v;
   if (!Int32.TryParse((raw ?? "").Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out v) || v < min || v > max)
    throw new ArgumentException("Invalid " + flag + " value '" + raw + "'. Expected integer in " + min + ".." + max + ".");
   return v;
  }
 }
}
