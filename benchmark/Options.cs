using System;
using System.Collections.Generic;
using System.Linq;

namespace LowTube {
 public enum BenchPreset { Full, Quick, Legacy, Custom }
 public enum BenchFpsMode { All, Max30, HighFps }

 public sealed class BenchOptions {
  public static readonly string[] AllCodecs = new[] { "h264", "vp9", "av1", "other" };
  public static readonly int[] AllHeights = new[] { 360, 480, 720, 1080, 1440, 2160 };
  public static readonly string[] AllDecoders = new[] { "no", "dxva2", "dxva2-copy", "d3d11va", "d3d11va-copy", "nvdec", "nvdec-copy", "auto", "auto-copy" };
  public static readonly string[] AllRenderers = new[] { "d3d11", "opengl" };
  public static readonly string[] HwOnlyDecoders = new[] { "dxva2", "dxva2-copy", "d3d11va", "d3d11va-copy", "nvdec", "nvdec-copy" };

  public BenchPreset Preset = BenchPreset.Full;
  public List<string> Urls = new List<string>();
  public List<string> Codecs = new List<string>();
  public List<int> Heights = new List<int>();
  public BenchFpsMode FpsMode = BenchFpsMode.All;
  public List<string> Decoders = new List<string>();
  public List<string> Renderers = new List<string>();
  public bool IncludeBaseline = true;
  public bool AdvancedSweep = true;
  public int Seconds = 10;
  public int WarmupSeconds = 3;
  public int Repeats = 1;
  public bool Resume = true;
  public string ImportReportPath = "";
  public bool NoPause = false;

  public static BenchOptions FromPreset(BenchPreset preset) {
   var o = new BenchOptions();
   o.Preset = preset;
   if (preset == BenchPreset.Quick) {
    o.Codecs = new List<string>(new[] { "h264", "vp9", "av1" });
    o.Heights = new List<int>(new[] { 720, 1080 });
    o.FpsMode = BenchFpsMode.All;
    o.Decoders = new List<string>(new[] { "no", "d3d11va", "auto" });
    o.Renderers = new List<string>(new[] { "d3d11" });
    o.IncludeBaseline = true;
    o.AdvancedSweep = false;
   } else if (preset == BenchPreset.Legacy) {
    o.Codecs = new List<string>(new[] { "h264" });
    o.Heights = new List<int>(new[] { 360, 480, 720 });
    o.FpsMode = BenchFpsMode.Max30;
    o.Decoders = new List<string>(new[] { "no", "dxva2", "d3d11va" });
    o.Renderers = new List<string>(new[] { "d3d11" });
    o.IncludeBaseline = true;
    o.AdvancedSweep = false;
   } else {
    o.Codecs = new List<string>(AllCodecs);
    o.Heights = new List<int>(new[] { 480, 720, 1080, 1440, 2160 });
    o.FpsMode = BenchFpsMode.All;
    o.Decoders = new List<string>(AllDecoders);
    o.Renderers = new List<string>(AllRenderers);
    o.IncludeBaseline = true;
    o.AdvancedSweep = true;
   }
   o.Seconds = 10;
   o.WarmupSeconds = 3;
   o.Repeats = 1;
   o.Resume = true;
   return o;
  }

  public BenchOptions Clone() {
   return new BenchOptions {
    Preset = Preset,
    Urls = new List<string>(Urls),
    Codecs = new List<string>(Codecs),
    Heights = new List<int>(Heights),
    FpsMode = FpsMode,
    Decoders = new List<string>(Decoders),
    Renderers = new List<string>(Renderers),
    IncludeBaseline = IncludeBaseline,
    AdvancedSweep = AdvancedSweep,
    Seconds = Seconds,
    WarmupSeconds = WarmupSeconds,
    Repeats = Repeats,
    Resume = Resume,
    ImportReportPath = ImportReportPath ?? "",
    NoPause = NoPause
   };
  }

  public BenchPreset DetectPreset() {
   string fp = Fingerprint();
   foreach (BenchPreset p in new[] { BenchPreset.Full, BenchPreset.Quick, BenchPreset.Legacy }) {
    if (FromPreset(p).Fingerprint() == fp) return p;
   }
   return BenchPreset.Custom;
  }

  public int CompatiblePairCount() {
   var decs = CanonicalStrings(Decoders);
   var rens = CanonicalStrings(Renderers);
   int count = 0;
   foreach (string d in decs) {
    foreach (string r in rens) {
     if (Rules.CompatibleRenderer(d, r) == r) count++;
    }
   }
   return count;
  }

  public void Validate(bool requireUrls) {
   var normalizedUrls = new List<string>();
   foreach (string raw in Urls) {
    string trimmed = (raw ?? "").Trim();
    if (trimmed.Length == 0) continue;
    string clean = Rules.YouTubeUrl(trimmed);
    if (ContentFeeds.IsPlaylist(clean)) throw new ArgumentException("Use individual video URLs, not playlists.");
    if (!normalizedUrls.Contains(clean)) normalizedUrls.Add(clean);
   }
   if (requireUrls && normalizedUrls.Count == 0) throw new ArgumentException("Enter a YouTube video URL.");
   Urls = normalizedUrls;

   var cleanCodecs = CanonicalStrings(Codecs);
   if (cleanCodecs.Count == 0 || cleanCodecs.Any(c => !AllCodecs.Contains(c))) throw new ArgumentException("Select at least one valid codec.");
   Codecs = cleanCodecs;

   var cleanHeights = CanonicalHeights(Heights);
   if (cleanHeights.Count == 0 || cleanHeights.Any(h => !AllHeights.Contains(h))) throw new ArgumentException("Select at least one valid quality tier.");
   Heights = cleanHeights;

   var cleanDecoders = CanonicalStrings(Decoders);
   if (cleanDecoders.Any(d => !AllDecoders.Contains(d))) throw new ArgumentException("Invalid decoder selected.");
   Decoders = cleanDecoders;

   var cleanRenderers = CanonicalStrings(Renderers);
   if (cleanRenderers.Any(r => !AllRenderers.Contains(r))) throw new ArgumentException("Invalid renderer selected.");
   Renderers = cleanRenderers;

   if (Seconds < 10 || Seconds > 120) throw new ArgumentException("Seconds must be between 10 and 120.");
   if (WarmupSeconds < 0 || WarmupSeconds > 10) throw new ArgumentException("Warm-up seconds must be between 0 and 10.");
   if (Repeats < 1 || Repeats > 3) throw new ArgumentException("Repeats must be between 1 and 3.");
   if (CompatiblePairCount() == 0 && !IncludeBaseline) throw new ArgumentException("Select at least one compatible decoder/renderer pair or enable baseline.");
  }

  public string Fingerprint() {
   var codecs = CanonicalStrings(Codecs);
   var heights = CanonicalHeights(Heights);
   var decoders = CanonicalStrings(Decoders);
   var renderers = CanonicalStrings(Renderers);
   return String.Join("|", new[] {
    "codecs=" + String.Join(",", codecs),
    "heights=" + String.Join(",", heights.Select(h => h.ToString()).ToArray()),
    "fps=" + FpsMode,
    "decoders=" + String.Join(",", decoders),
    "renderers=" + String.Join(",", renderers),
    "baseline=" + (IncludeBaseline ? "1" : "0"),
    "advanced=" + (AdvancedSweep ? "1" : "0"),
    "seconds=" + Seconds,
    "warmup=" + WarmupSeconds,
    "repeats=" + Repeats
   });
  }

  public string SummaryLine() {
   string fpsLabel = FpsMode == BenchFpsMode.Max30 ? "<=30" : (FpsMode == BenchFpsMode.HighFps ? ">30" : "all");
   return "OPTIONS: preset=" + Preset +
    "; codecs=" + String.Join(",", CanonicalStrings(Codecs)) +
    "; heights=" + String.Join(",", CanonicalHeights(Heights).Select(h => h + "p").ToArray()) +
    "; fps=" + fpsLabel +
    "; decoders=" + String.Join(",", CanonicalStrings(Decoders)) +
    "; renderers=" + String.Join(",", CanonicalStrings(Renderers)) +
    "; baseline=" + IncludeBaseline +
    "; advanced=" + AdvancedSweep +
    "; seconds=" + Seconds +
    "; warmup=" + WarmupSeconds +
    "; repeats=" + Repeats +
    "; resume=" + Resume;
  }

  static List<string> CanonicalStrings(IEnumerable<string> items) {
   return (items ?? Enumerable.Empty<string>())
    .Select(x => (x ?? "").Trim().ToLowerInvariant())
    .Where(x => x.Length > 0)
    .Distinct(StringComparer.Ordinal)
    .OrderBy(x => x, StringComparer.Ordinal)
    .ToList();
  }

  static List<int> CanonicalHeights(IEnumerable<int> items) {
   return (items ?? Enumerable.Empty<int>())
    .Distinct()
    .OrderBy(x => x)
    .ToList();
  }
 }
}
