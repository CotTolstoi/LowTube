using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.IO.Pipes;
using System.Linq;
using System.Reflection;
using System.Runtime.CompilerServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using LowTube;

public static class BenchPlanTests {
 static int checks;
 static void Check(bool value, string text) {
  if (!value) throw new Exception(text);
  checks++;
  Console.WriteLine("PASS " + text);
 }

 static void AssertNoSiblingOverlap(Control container, string context) {
  var children = new List<Control>();
  foreach (Control c in container.Controls) {
   if (c.Visible) children.Add(c);
  }
  for (int i = 0; i < children.Count; i++) {
   for (int j = i + 1; j < children.Count; j++) {
    Rectangle ra = children[i].Bounds;
    Rectangle rb = children[j].Bounds;
    if (ra.IntersectsWith(rb)) {
     throw new Exception("Control overlap at " + context + " between [" + children[i].GetType().Name + " '" + children[i].Text + "' " + ra + "] and [" + children[j].GetType().Name + " '" + children[j].Text + "' " + rb + "]");
    }
   }
  }
  foreach (Control c in children) {
   if (c is Panel || c is GroupBox) {
    AssertNoSiblingOverlap(c, context);
   }
  }
 }

 // Feeds one sample per second taken from sender time 1000, read at the given times. The clip plays at the given speed.
 static BenchResult Sampled(int warmup, double speed, bool sendTime, double[] readTimes, List<double> measuredReads) {
  var result = new BenchResult { Name = "sampled" };
  var sampler = new BenchSampler(result, warmup, 5);
  double lastCpuRead = 5;
  for (int i = 0; i < readTimes.Length; i++) {
   double now = readTimes[i];
   var data = new Dictionary<string, object> { { "ready", true }, { "time-pos", (i + 1) * speed }, { "container-fps", 30 }, { "hwdec-current", "no" }, { "avsync", 0 }, { "frame-drop-count", i < 5 ? 40 : 41 }, { "decoder-frame-drop-count", 0 } };
   if (sendTime) data["sample-time"] = 1000.0 + i;
   Dictionary<string, object> resources;
   bool measured = sampler.Add(data, now, delegate {
    // A read over a few milliseconds reports a meaningless spike, as the real counters do.
    double cpu = now - lastCpuRead < 0.5 ? 100 : 4;
    lastCpuRead = now;
    return new Dictionary<string, object> { { "mpv_cpu_percent_machine", cpu }, { "mpv_working_set_MiB", 50 } };
   }, out resources);
   if (measured) measuredReads.Add(now);
   if (measured && result.Elapsed >= 10) { result.Classify(); break; }
  }
  return result;
 }

 [MethodImpl(MethodImplOptions.NoInlining)]
 static bool PathsUnder(string folder) {
  return Paths.Root.StartsWith(folder, StringComparison.OrdinalIgnoreCase) && Paths.Data.StartsWith(folder, StringComparison.OrdinalIgnoreCase);
 }

 // Runs the real entry point; the output goes to a string because it contains ERROR lines by design.
 static int ExitCodeOf(string[] args, out string output) {
  TextWriter console = Console.Out, errors = Console.Error;
  var text = new StringWriter();
  Environment.ExitCode = 0;
  try {
   Console.SetOut(text);
   Console.SetError(text);
   BenchmarkProgram.Main(args);
   output = text.ToString();
   return Environment.ExitCode;
  } finally {
   Console.SetOut(console);
   Console.SetError(errors);
   Environment.ExitCode = 0;
  }
 }

 // Stands in for mpv when this test is copied to tools\mpv.exe. Every sample is one second of player time.
 // The first ones are sent at once, like those queued while the runner looks for counters for that long.
 static void FakePlayer(string[] args, int queued, int clip) {
  string pipe = args.First(x => x.StartsWith("--input-ipc-server=")).Substring(@"--input-ipc-server=\\.\pipe\".Length);
  bool paused = args.Contains("--pause=yes");
  using (var server = new NamedPipeServerStream(pipe, PipeDirection.InOut, 1, PipeTransmissionMode.Byte, PipeOptions.Asynchronous)) {
   server.WaitForConnection();
   var command = new StreamReader(server).ReadLineAsync();
   var writer = new StreamWriter(server, new UTF8Encoding(false)) { AutoFlush = true };
   int position = 0;
   for (int i = 0; i < 60; i++) {
    if (i >= queued) {
     Thread.Sleep(600);
     if (command.IsCompleted && command.Result == "{\"command\":[\"set_property\",\"pause\",false]}") paused = false;
    }
    if (!paused) position = Math.Min(clip, position + 1);
    var data = new Dictionary<string, object> { { "ready", true }, { "pause", paused }, { "sample-time", 1000 + i }, { "time-pos", position }, { "container-fps", 30 }, { "hwdec-current", "no" }, { "avsync", 0 } };
    writer.WriteLine(Json.Serializer().Serialize(new { @event = "client-message", args = new[] { "lowtube-benchmark-sample", Json.Serializer().Serialize(data) } }));
   }
  }
 }

 [STAThread]
 public static void Main(string[] args) {
  if (args.Any(x => x.StartsWith("--input-ipc-server="))) { FakePlayer(args, 14, 12); return; }
  RunTests();
 }

 [MethodImpl(MethodImplOptions.NoInlining)]
 static void RunTests() {
  var original = new Settings { D3D11Flip = true, Equalizer = new EqualizerSettings { Enabled = true } };
  string before = Json.Serializer().Serialize(original);
  var cases = BenchPlan.Base(original);
  Check(cases.Count >= 12, "base includes direct/copy/software/automatic modes");
  Check(Json.Serializer().Serialize(original) == before, "planning never changes user settings");
  Check(cases.All(c => !c.Options.Equalizer.Enabled && !c.Options.PlayerOnTop), "consistent EQ and stacking");
  Check(cases.All(c => Rules.CompatibleRenderer(c.Options.Decoder, c.Options.Renderer) == c.Options.Renderer), "only compatible direct rendering pairs");
  foreach (var c in cases) Check(Player.BuildArgs(c.Options, new Media { VideoUrl = "clip.mkv" }, false, "test").Count > 0, "valid arguments: " + c.Name);

  var advanced = BenchPlan.Advanced(new Settings { Decoder = "no", Renderer = "opengl" });
  Check(!advanced.Any(c => c.Name.Contains("D3D11")), "OpenGL excludes D3D11 tuning");
  Check(advanced.Select(c => PlayerTuning.Signature(c.Options)).Distinct().Count() == advanced.Count, "no duplicate advanced profiles");
  Check(advanced.Any(c => c.Options.DecodeThreads == 0) && advanced.Any(c => c.Options.DecodeThreads == 16), "CPU thread sweep");
  Check(advanced.Any(c => c.Options.VideoInterpolation && c.Options.VideoSync == "display-resample"), "interpolation has display synchronization");
  Check(BenchPlan.Advanced(new Settings { Decoder = "d3d11va" }).Any(c => c.Options.D3D11ZeroCopy), "hardware D3D11 zero copy tested");

  Check(BenchPlan.Status("dxva2", "no").StartsWith("FALLBACK"), "CPU fallback never misreported as hardware");
  Check(BenchPlan.Status("auto", "no") == "AUTO_SOFTWARE", "auto reports actual software choice");
  Check(BenchPlan.Status("no", "unknown") == "UNKNOWN", "missing property is not fabricated software result");

  var f = Json.Object("{\"vcodec\":\"avc1\",\"height\":720,\"width\":1280,\"fps\":30,\"acodec\":\"none\",\"url\":\"https://example.com/x\"}");
  Check(BenchPlan.VideoFormat(f), "valid video format admitted");
  f["has_drm"] = true;
  Check(!BenchPlan.VideoFormat(f), "DRM excluded");
  f["has_drm"] = false;
  string key = BenchPlan.FormatKey(f);
  f["fps"] = 60;
  Check(key != BenchPlan.FormatKey(f), "30 and 60fps not collapsed");
  f["fps"] = 30;
  f["protocol"] = "other";
  Check(key == BenchPlan.FormatKey(f), "transport variants grouped");

  var low = Json.Object("{\"vcodec\":\"avc1\",\"width\":640,\"height\":360,\"url\":\"https://example.com/x\",\"format_note\":\"360p\"}");
  Check(!BenchPlan.EligibleFormat(low), "360p excluded before download");
  low["width"] = 854; low["height"] = 480; low["format_note"] = "480p";
  Check(BenchPlan.EligibleFormat(low), "480p included");
  low["width"] = 3840; low["height"] = 2160; low["format_note"] = "2160p60";
  Check(BenchPlan.EligibleFormat(low), "4K retained");
  low["width"] = 1120; low["height"] = 480; low["format_note"] = "360p";
  Check(!BenchPlan.EligibleFormat(low), "explicit YouTube tier takes precedence");
  low["width"] = 1120; low["height"] = 468; low["format_note"] = "720p";
  Check(BenchPlan.EligibleFormat(low), "ultrawide 720p retained below 480 physical pixels");

  Check(BenchPlan.NormalizeCodec("vp9") == BenchPlan.NormalizeCodec("vp09.00.41.08"), "equivalent 8-bit profile 0 VP9 spelling deduplicates");
  Check(BenchPlan.NormalizeCodec("vp09.02.41.10") != BenchPlan.NormalizeCodec("vp9"), "10-bit VP9 stays distinct");

  var rating = new BenchResult { Samples = 11, Fps = 60, Elapsed = 10, Advance = 10, AvSync = 0.01, Drops = 2 };
  rating.Classify();
  Check(rating.Valid, "smooth playback is valid");
  rating.AvSync = 1.69; rating.Classify();
  Check(rating.Status == "AV_DESYNC" && !rating.Valid, "large desync cannot be OK");
  rating.AvSync = 0.01; rating.Drops = 127; rating.Classify();
  Check(rating.Status == "FRAME_DROPS" && rating.DropPercent > 20, "many dropped frames cannot be OK");
  rating.Drops = 0; rating.Advance = 8.3; rating.Classify();
  Check(rating.Status == "SLOW_OR_STALLED", "83 percent playback speed is not smooth");
  rating.Advance = 10; rating.Fps = 0; rating.Classify();
  Check(!rating.Valid, "missing FPS cannot be verified smooth");

  // Counter enumeration blocked the reader for five seconds: samples 1-5 are waiting and are read in one burst.
  var burst = new[] { 5.01, 5.02, 5.03, 5.04, 5.05 }.Concat(Enumerable.Range(6, 20).Select(x => x + 0.0)).ToArray();
  foreach (int warmup in new[] { 0, 3 }) {
   var reads = new List<double>();
   var late = Sampled(warmup, 1, true, burst, reads);
   Check(late.Status == "OK" && late.Elapsed == 10 && late.Advance == late.Elapsed, "queued samples do not shrink measured time, warm-up " + warmup + ": " + late);
   Check(reads[0] == 6 && late.Cpu == 4 && late.PeakCpu == 4, "measurement and CPU load start after the queue is drained, warm-up " + warmup);
   Check(Math.Abs(late.ReadySeconds - 1) < 0.001, "ready time is when the player was ready, not when its message was read, warm-up " + warmup);
  }
  var slow = Sampled(0, 0.8, true, burst, new List<double>());
  Check(slow.Status == "SLOW_OR_STALLED", "really slow playback is still reported after a queued start");
  var stall = Enumerable.Range(6, 4).Select(x => x + 0.0).Concat(new[] { 13.0, 13.01, 13.02, 13.03 }).Concat(Enumerable.Range(14, 12).Select(x => x + 0.0)).ToArray();
  var stalled = Sampled(0, 1, true, stall, new List<double>());
  Check(stalled.Status == "OK" && stalled.Elapsed == 10 && stalled.PeakCpu == 4, "a reader pause during measurement changes neither speed nor CPU load");
  var warm = Sampled(3, 1, true, Enumerable.Range(6, 20).Select(x => x + 0.0).ToArray(), new List<double>());
  Check(warm.Status == "OK" && warm.Samples == 11 && warm.ReadySeconds == 6, "samples read on time are measured after the warm-up");
  foreach (int warmup in new[] { 0, 3 }) {
   // Paused samples are queued for 20 s, then playback starts; the clip ends 9 s after the measurement.
   var held = new BenchResult { Name = "held" };
   var holder = new BenchSampler(held, warmup, 25);
   int first = -1;
   for (int i = 0; i < 60 && held.Elapsed < 10; i++) {
    var data = new Dictionary<string, object> { { "ready", true }, { "pause", i < 20 }, { "sample-time", 1000.0 + i }, { "time-pos", Math.Min(10 + warmup + 9, Math.Max(0, i - 20)) }, { "container-fps", 30 } };
    Dictionary<string, object> unused;
    if (holder.Add(data, i < 20 ? 25.01 : 6 + i, delegate { return new Dictionary<string, object>(); }, out unused) && first < 0) first = i;
   }
   held.Classify();
   Check(first == 20 + warmup && held.Status == "OK" && held.Advance == 10 && Math.Abs(held.ReadySeconds - 6) < 1.01, "paused samples are neither measured nor counted as warm-up " + warmup);
  }
  var untimed = Sampled(0, 1, false, burst, new List<double>());
  Check(untimed.Status == "OK" && untimed.Elapsed == 10, "an older sample.lua without sender time falls back to read time");

  var saved = new BenchCheckpoint { Url = "8AApd803TUE", Seconds = 10, Baseline = BenchCheckpoint.Clean(new Settings { CookiesFile = "PRIVATE", KeptSession = "PRIVATE", Auth = "saved", AuthMedia = true }) };
  saved.Pending = "case";
  saved.Put("done", rating);
  var restored = Json.Serializer().Deserialize<BenchCheckpoint>(Json.Serializer().Serialize(saved));
  Check(restored.Pending == "case" && restored.Find("done") != null && restored.Baseline.CookiesFile == "" && restored.Baseline.KeptSession == "" && !restored.Baseline.AuthMedia, "checkpoint restores results and pending case without credentials");

  Check(new BenchCheckpoint { Url = "id", Seconds = 10, RuntimeKey = "r", OptionsFingerprint = "f" }.Matches("id", 10, "r", "f"), "matching checkpoint is resumed");
  Check(!new BenchCheckpoint { Version = 12, Url = "id", Seconds = 10, RuntimeKey = "r", OptionsFingerprint = "f" }.Matches("id", 10, "r", "f"), "results measured by the old read-time method are not reused");

  Check(new[] { "OK", "FRAME_DROPS", "AV_DESYNC", "SLOW_OR_STALLED", "FALLBACK", "UNVERIFIED_DECODER", "UNVERIFIED_FPS" }.All(x => new BenchResult { Status = x }.Measured), "ordinary verdicts count as measured");
  Check(!new[] { "FAILED", "FAILED: IOException", "WORKER_FAILED", "WORKER_RESULT_MISSING", "WATCHDOG_TIMEOUT", "TIMEOUT", "PROCESS_EXIT", "IPC_CLOSED", "EARLY_END", "INTERRUPTED", "INSUFFICIENT_DATA" }.Any(x => new BenchResult { Status = x }.Measured), "failed cases do not count as measured");
  var group = new BenchCheckpoint();
  Check(group.GroupMeasured("a"), "group imported without saved cases is not a failure");
  group.Put("a::1", new BenchResult { Status = "WORKER_FAILED" });
  group.Put("ab::1", new BenchResult { Status = "OK" });
  Check(!group.GroupMeasured("a"), "group where every case failed measured nothing");
  group.Put("a::2", new BenchResult { Status = "FRAME_DROPS" });
  Check(group.GroupMeasured("a"), "one measured case is enough for a group");

  string legacy = Environment.GetEnvironmentVariable("LOWTUBE_TEST_REPORT");
  if (!String.IsNullOrEmpty(legacy)) {
   saved.ImportLegacy(legacy);
   Check(saved.CompletedFormats.Count == 7, "supplied legacy report imports seven distinct completed groups");
   saved.ImportLegacy(legacy);
   Check(saved.CompletedFormats.Count == 7, "legacy import is idempotent");
  }

  // 1. CLI parser tests
  var helpRes = BenchCli.Parse(new[] { "--help" });
  Check(helpRes.ShowHelp && !helpRes.HasError, "CLI --help sets ShowHelp");
  var shortHelp = BenchCli.Parse(new[] { "-h" });
  Check(shortHelp.ShowHelp && !shortHelp.HasError, "CLI -h sets ShowHelp");

  var quickCli = BenchCli.Parse(new[] { "--preset", "quick" });
  Check(!quickCli.HasError && !quickCli.Headless && quickCli.Options.Preset == BenchPreset.Quick && !quickCli.Options.AdvancedSweep && quickCli.Options.Heights.SequenceEqual(new[] { 720, 1080 }), "CLI --preset quick applies Quick preset without headless");

  var explicitCli = BenchCli.Parse(new[] {
   "--url", "https://www.youtube.com/watch?v=8AApd803TUE",
   "--url", "https://youtu.be/dQw4w9WgXcQ,https://www.youtube.com/watch?v=8AApd803TUE",
   "--codecs", "h264,vp9",
   "--heights", "360,720",
   "--fps", "30",
   "--decoders", "no,d3d11va",
   "--renderers", "d3d11",
   "--seconds", "25",
   "--warmup", "5",
   "--repeats", "2",
   "--no-advanced",
   "--no-baseline",
   "--no-resume"
  });
  Check(!explicitCli.HasError && explicitCli.Headless && explicitCli.Options.NoPause, "CLI --url enables Headless and NoPause");
  Check(explicitCli.Options.Urls.Count == 2, "CLI deduplicates repeated URLs across repeatable/comma flags");
  Check(explicitCli.Options.Preset == BenchPreset.Custom, "CLI customized flags detect Custom preset");
  Check(explicitCli.Options.FpsMode == BenchFpsMode.Max30 && explicitCli.Options.Seconds == 25 && explicitCli.Options.WarmupSeconds == 5 && explicitCli.Options.Repeats == 2, "CLI timing and fps flags parsed");
  Check(!explicitCli.Options.AdvancedSweep && !explicitCli.Options.IncludeBaseline && !explicitCli.Options.Resume, "CLI boolean disable flags parsed");

  Check(BenchCli.Parse(new[] { "--invalid-flag" }).HasError, "CLI rejects unknown flag");
  Check(BenchCli.Parse(new[] { "--seconds", "9" }).HasError, "CLI rejects out-of-range --seconds < 10");
  Check(BenchCli.Parse(new[] { "--seconds", "121" }).HasError, "CLI rejects out-of-range --seconds > 120");
  Check(BenchCli.Parse(new[] { "--warmup", "11" }).HasError, "CLI rejects out-of-range --warmup > 10");
  Check(BenchCli.Parse(new[] { "--repeats", "4" }).HasError, "CLI rejects out-of-range --repeats > 3");
  Check(BenchCli.Parse(new[] { "--url", "https://www.youtube.com/playlist?list=PL123" }).HasError, "CLI rejects playlist URL");
  Check(BenchCli.Parse(new[] { "--decoders", "nvdec", "--renderers", "d3d11", "--no-baseline" }).HasError, "CLI rejects zero compatible decoder/renderer pairs when baseline disabled");

  string[] presetOverrides = new[] { "--url", "https://youtu.be/dQw4w9WgXcQ", "--codecs", "av1", "--heights", "480", "--fps", "60", "--decoders", "no", "--renderers", "opengl", "--seconds", "60", "--warmup", "0", "--repeats", "3", "--no-baseline", "--no-resume", "--import", "--preset" };
  foreach (string name in new[] { "full", "quick", "legacy" }) {
   var presetFirst = BenchCli.Parse(new[] { "--preset", name }.Concat(presetOverrides).ToArray());
   var presetLast = BenchCli.Parse(presetOverrides.Concat(new[] { "--preset", name }).ToArray());
   Check(!presetFirst.HasError && !presetLast.HasError && presetLast.Headless && presetLast.Options.Seconds == 60 && presetLast.Options.Repeats == 3 && presetLast.Options.Codecs.SequenceEqual(new[] { "av1" }), "CLI keeps explicit flags given before --preset " + name);
   Check(Json.Serializer().Serialize(presetFirst.Options) == Json.Serializer().Serialize(presetLast.Options) && presetLast.Options.ImportReportPath == "--preset", "CLI result does not depend on where --preset " + name + " stands");
  }
  var twoPresets = BenchCli.Parse(new[] { "--preset", "legacy", "--seconds", "30", "--preset", "quick" });
  Check(!twoPresets.HasError && twoPresets.Options.Seconds == 30 && twoPresets.Options.Heights.SequenceEqual(new[] { 720, 1080 }), "CLI last --preset wins under explicit flags");
  Check(BenchCli.Parse(new[] { "--preset", "wrong" }).HasError && BenchCli.Parse(new[] { "--preset" }).HasError && BenchCli.Parse(new[] { "--preset", "quick", "--help" }).ShowHelp, "CLI still reports bad --preset values and --help");

  // 2. Codec & format filtering tests
  Check(BenchPlan.CodecFamily("avc1.640028") == "h264", "avc1 maps to h264 family");
  Check(BenchPlan.CodecFamily("vp09.00.41.08") == "vp9", "8-bit vp09 maps to vp9 family");
  Check(BenchPlan.CodecFamily("vp09.02.41.10") == "vp9", "10-bit vp09 maps to vp9 family");
  Check(BenchPlan.CodecFamily("av01.0.08M.08") == "av1", "av01 maps to av1 family");
  Check(BenchPlan.CodecFamily("mp4v.20.9") == "other", "unknown codec maps to other family");

  var opt360 = BenchOptions.FromPreset(BenchPreset.Legacy);
  var f360 = Json.Object("{\"vcodec\":\"avc1.42001E\",\"width\":640,\"height\":360,\"fps\":30,\"url\":\"https://example.com/x\",\"format_note\":\"360p\"}");
  Check(BenchPlan.EligibleFormat(f360, opt360), "360p opt-in admitted by Legacy options");
  var f60fps = Json.Object("{\"vcodec\":\"avc1.640020\",\"width\":1280,\"height\":720,\"fps\":60,\"url\":\"https://example.com/x\",\"format_note\":\"720p60\"}");
  Check(!BenchPlan.EligibleFormat(f60fps, opt360), "Max30 excludes 60fps");
  var opt60 = BenchOptions.FromPreset(BenchPreset.Quick);
  opt60.FpsMode = BenchFpsMode.HighFps;
  Check(BenchPlan.EligibleFormat(f60fps, opt60) && !BenchPlan.EligibleFormat(f360, opt60), "HighFps keeps >30fps and excludes 30fps");
  var onlyAv1 = BenchOptions.FromPreset(BenchPreset.Quick);
  onlyAv1.Codecs = new List<string>(new[] { "av1" });
  var emptyMatched = new[] { f360, f60fps }.Where(x => BenchPlan.EligibleFormat(x, onlyAv1)).ToList();
  Check(emptyMatched.Count == 0, "empty format filter match returns 0 formats without throwing");

  // 3. Plan generation tests
  var subsetOpt = BenchOptions.FromPreset(BenchPreset.Full);
  subsetOpt.Decoders = new List<string>(new[] { "nvdec", "d3d11va", "no" });
  subsetOpt.Renderers = new List<string>(new[] { "d3d11" });
  subsetOpt.IncludeBaseline = false;
  subsetOpt.AdvancedSweep = false;
  var subsetBase = BenchPlan.Base(original, subsetOpt);
  Check(subsetBase.Count == 2 && subsetBase.All(c => c.Options.Renderer == "d3d11" && c.Options.Decoder != "nvdec"), "Base enforces decoder/renderer subset and Rules.CompatibleRenderer (nvdec excluded on d3d11)");
  Check(!subsetBase.Any(c => c.Name.Contains("Current LowTube settings")), "IncludeBaseline=false omits baseline case");
  Check(BenchPlan.Advanced(original, subsetOpt).Count == 0, "AdvancedSweep=false yields 0 advanced variants");

  string r1 = BenchPlan.CaseKey("k", subsetBase[0], 1, 2);
  string r2 = BenchPlan.CaseKey("k", subsetBase[0], 2, 2);
  Check(r1 != r2 && r1.EndsWith("#r1") && r2.EndsWith("#r2"), "Repeats=2 produces distinct deterministic run keys");

  // 4. Checkpoint fingerprint isolation tests
  var fpA = BenchOptions.FromPreset(BenchPreset.Quick);
  var fpB = BenchOptions.FromPreset(BenchPreset.Quick);
  fpB.Codecs = new List<string>(new[] { "av1", "vp9", "h264" });
  fpB.Heights = new List<int>(new[] { 1080, 720 });
  Check(BenchCheckpoint.CheckpointHash("8AApd803TUE", fpA) == BenchCheckpoint.CheckpointHash("8AApd803TUE", fpB), "re-ordered same codecs/heights produce identical checkpoint hash");
  fpB.WarmupSeconds = 5;
  Check(BenchCheckpoint.CheckpointHash("8AApd803TUE", fpA) != BenchCheckpoint.CheckpointHash("8AApd803TUE", fpB), "changing WarmupSeconds changes checkpoint hash");
  fpB = BenchOptions.FromPreset(BenchPreset.Quick); fpB.Repeats = 2;
  Check(BenchCheckpoint.CheckpointHash("8AApd803TUE", fpA) != BenchCheckpoint.CheckpointHash("8AApd803TUE", fpB), "changing Repeats changes checkpoint hash");
  fpB = BenchOptions.FromPreset(BenchPreset.Quick); fpB.FpsMode = BenchFpsMode.Max30;
  Check(BenchCheckpoint.CheckpointHash("8AApd803TUE", fpA) != BenchCheckpoint.CheckpointHash("8AApd803TUE", fpB), "changing FpsMode changes checkpoint hash");

  // 5. WinForms High-DPI dialog contract tests
  using (var form = new BenchConfigForm(BenchOptions.FromPreset(BenchPreset.Full))) {
   form.CreateControl();
   form.PerformLayout();
   Check(form.AutoScaleMode == AutoScaleMode.Dpi, "BenchConfigForm uses AutoScaleMode.Dpi");
   Check(form.AutoScaleDimensions == new SizeF(96F, 96F), "BenchConfigForm uses 96 DPI AutoScaleDimensions");
   AssertNoSiblingOverlap(form, "100%");

   Check(form.SelectedPreset == BenchPreset.Full, "dialog opens with Full preset");
   var urlBoxes = new List<TextBox>();
   var queue = new Queue<Control>(new Control[] { form });
   while (queue.Count > 0) {
    foreach (Control child in queue.Dequeue().Controls) {
     queue.Enqueue(child);
     var box = child as TextBox;
     if (box != null && box.Multiline) urlBoxes.Add(box);
    }
   }
   Check(urlBoxes.Count == 1 && urlBoxes[0].AcceptsReturn, "Enter in the one-per-line URL box adds a line instead of pressing Start");
   form.SelectedPreset = BenchPreset.Legacy;
   var legacyBuilt = form.BuildOptions();
   Check(form.SelectedPreset == BenchPreset.Legacy && legacyBuilt.FpsMode == BenchFpsMode.Max30 && !legacyBuilt.AdvancedSweep, "switching dialog preset to Legacy updates controls");

   form.SetCodecChecked("vp9", true);
   Check(form.SelectedPreset == BenchPreset.Custom, "manual control toggle switches dialog preset to Custom");

   form.Scale(new SizeF(1.25F, 1.25F));
   form.PerformLayout();
   AssertNoSiblingOverlap(form, "125%");
   Check(true, "BenchConfigForm has zero sibling control overlap at 100% and 125% scale");
  }

  // 6. yt-dlp runtime resolution tests
  string tmpRoot = Path.Combine(Path.GetTempPath(), "LowTube-ytdlp-resolve-" + Guid.NewGuid().ToString("N"));
  try {
   Directory.CreateDirectory(tmpRoot);
   bool threwMissing = false;
   try {
    BenchRunner.ResolveYtDlp(tmpRoot);
   } catch (FileNotFoundException ex) {
    threwMissing = ex.Message.Contains("Run SETUP.cmd in the LowTube folder");
   }
   Check(threwMissing, "ResolveYtDlp throws clear missing-tool error when neither runtime exists");

   string standaloneDir = Path.Combine(tmpRoot, "tools", "yt-dlp");
   Directory.CreateDirectory(standaloneDir);
   string standaloneExe = Path.Combine(standaloneDir, "yt-dlp.exe");
   File.WriteAllText(standaloneExe, "");
   var legacyCmd = BenchRunner.ResolveYtDlp(tmpRoot);
   Check(legacyCmd.Mode == "standalone-exe" && String.Equals(legacyCmd.Executable, standaloneExe, StringComparison.OrdinalIgnoreCase), "ResolveYtDlp falls back to standalone yt-dlp.exe");
   Check(legacyCmd.PrefixArgs.Length == 0 && legacyCmd.BuildArgs(new[] { "--version" }).SequenceEqual(new[] { "--version" }), "standalone yt-dlp.exe uses empty prefix args");

   string pyDir = Path.Combine(standaloneDir, "python");
   string pkgDir = Path.Combine(standaloneDir, "packages", "yt_dlp");
   Directory.CreateDirectory(pyDir);
   Directory.CreateDirectory(pkgDir);
   string pyExe = Path.Combine(pyDir, "python.exe");
   string mainPy = Path.Combine(pkgDir, "__main__.py");
   File.WriteAllText(pyExe, "");
   File.WriteAllText(mainPy, "");
   var bundledCmd = BenchRunner.ResolveYtDlp(tmpRoot);
   Check(bundledCmd.Mode == "bundled-python" && String.Equals(bundledCmd.Executable, pyExe, StringComparison.OrdinalIgnoreCase), "ResolveYtDlp prefers bundled Python when present");
   Check(bundledCmd.PrefixArgs.SequenceEqual(new[] { "-I", "-B", "-m", "yt_dlp" }) && bundledCmd.BuildArgs(new[] { "--version" }).SequenceEqual(new[] { "-I", "-B", "-m", "yt_dlp", "--version" }), "bundled Python prepends -I -B -m yt_dlp before caller args");
  } finally {
   try { Directory.Delete(tmpRoot, true); } catch { }
  }

  // 7. Protocol preference tests
  var hls720 = Json.Object("{\"format_id\":\"232\",\"vcodec\":\"avc1.64001F\",\"width\":1280,\"height\":720,\"fps\":30,\"tbr\":1923.4,\"protocol\":\"m3u8_native\",\"url\":\"https://example.com/232\"}");
  var https720 = Json.Object("{\"format_id\":\"136\",\"vcodec\":\"avc1.64001F\",\"width\":1280,\"height\":720,\"fps\":30,\"tbr\":1207.0,\"protocol\":\"https\",\"url\":\"https://example.com/136\"}");
  var selected = BenchPlan.SelectRepresentative(new[] { hls720, https720 });
  Check(Json.Str(selected, "format_id") == "136", "SelectRepresentative prefers direct https over higher-tbr m3u8_native");
  var onlyHls = BenchPlan.SelectRepresentative(new[] { hls720 });
  Check(Json.Str(onlyHls, "format_id") == "232", "SelectRepresentative keeps m3u8_native when no direct https candidate exists");

  // 8. Launcher tests
  foreach (string folder in new[] { "benchmark", "hybrid" }) {
   foreach (string launcher in Directory.GetFiles(Path.Combine(Paths.Root, folder), "*.cmd")) {
    foreach (string line in File.ReadAllLines(launcher).Where(x => x.TrimStart().StartsWith("\".\\LowTube.", StringComparison.OrdinalIgnoreCase))) {
     Check(line.TrimEnd().EndsWith("%*"), Path.GetFileName(launcher) + " forwards its command line arguments");
    }
   }
  }

  // 9. Exit code tests. Every run fails before it can use the network, because its tools are missing or empty files.
  string exitRoot = Path.Combine(Path.GetTempPath(), "LowTube-bench-exit-" + Guid.NewGuid().ToString("N"));
  string realRoot = Paths.Root, realData = Paths.Data;
  FieldInfo rootField = typeof(Paths).GetField("Root"), dataField = typeof(Paths).GetField("Data");
  var cancelField = typeof(BenchmarkProgram).GetField("cancellation", BindingFlags.NonPublic | BindingFlags.Static);
  // The dialog test above leaves its message-loop context on this thread; Main starts without one.
  SynchronizationContext.SetSynchronizationContext(null);
  try {
   Directory.CreateDirectory(exitRoot);
   rootField.SetValue(null, exitRoot);
   dataField.SetValue(null, Path.Combine(exitRoot, "data"));
   if (!PathsUnder(exitRoot)) throw new Exception("Test sandbox was not applied; refusing to run the benchmark.");
   var runArgs = new[] { "--url", "https://youtu.be/dQw4w9WgXcQ", "--preset", "quick" };
   string output;
   int code = ExitCodeOf(runArgs, out output);
   Check(code == 1 && output.Contains("mpv.exe"), "headless run without tools exits with 1");

   foreach (string tool in new[] { "mpv", "ffmpeg", "ffprobe", "yt-dlp" }) {
    Directory.CreateDirectory(Path.Combine(exitRoot, "tools"));
    File.WriteAllText(Path.Combine(exitRoot, "tools", tool + ".exe"), "");
   }
   code = ExitCodeOf(runArgs, out output);
   Check(code == 1 && output.Contains("Video failed:"), "headless run whose video fails exits with 1");

   Check(ExitCodeOf(new[] { "--seconds", "5" }, out output) == 2, "argument errors still exit with 2");
   Check(ExitCodeOf(new[] { "--help" }, out output) == 0, "--help still exits with 0");

   var stopped = new CancellationTokenSource();
   stopped.Cancel();
   object running = cancelField.GetValue(null);
   try {
    cancelField.SetValue(null, stopped);
    code = ExitCodeOf(runArgs, out output);
   } finally { cancelField.SetValue(null, running); }
   Check(code == 1 && output.Contains("Stopped."), "cancelled run exits with 1");

   // 10. A 3-second run gets a 12-second clip; the counters take 14 seconds to find.
   string player = Path.Combine(exitRoot, "tools", "mpv.exe");
   File.Copy(Assembly.GetExecutingAssembly().Location, player, true);
   File.Copy(typeof(Paths).Assembly.Location, Path.Combine(exitRoot, "tools", "LowTube.exe"));
   var played = BenchRunner.RunLocal(new BenchCase("slow counters", new Settings { Decoder = "no", Renderer = "opengl" }), "clip.mkv", 3, 0, delegate { }, CancellationToken.None).GetAwaiter().GetResult();
   Check(played.Status == "OK" && played.Elapsed == 3 && played.Advance == 3, "smooth playback stays OK when finding counters takes longer than the clip: " + played);
  } finally {
   rootField.SetValue(null, realRoot);
   dataField.SetValue(null, realData);
   try { Directory.Delete(exitRoot, true); } catch { }
  }

  Console.WriteLine("TOTAL " + checks + " benchmark planning checks passed");
 }
}
