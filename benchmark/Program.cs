using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace LowTube {
 public static class BenchmarkProgram {
  static CancellationTokenSource cancellation = new CancellationTokenSource();

  [STAThread]
  public static void Main(string[] args) {
   InnerTubeClient.ConfigureHttpDefaults();
   if (args.Length == 2 && args[0] == "--worker") {
    try {
     var job = Json.Load<BenchWorkerInput>(args[1], null);
     if (job == null) throw new InvalidDataException("Missing worker input");
     var result = BenchRunner.RunLocal(new BenchCase(job.Test.Name, job.Test.Options), job.File, job.Seconds, job.WarmupSeconds, Console.WriteLine, CancellationToken.None).GetAwaiter().GetResult();
     Json.Save(job.Output, result);
    } catch (Exception e) {
     Console.Error.WriteLine(Rules.Redact(e.Message));
     Environment.ExitCode = 1;
    }
    return;
   }

   var cli = BenchCli.Parse(args);
   if (cli.ShowHelp) {
    Console.WriteLine(BenchCli.UsageText());
    Environment.ExitCode = 0;
    return;
   }
   if (cli.HasError) {
    Console.Error.WriteLine("ERROR: " + cli.Error);
    Environment.ExitCode = 2;
    return;
   }

   if (typeof(Player).Assembly.GetName().Version < new Version(0, 9, 1, 0)) {
    string patchError = "Install the LowTube 0.9.1 player-menu patch first.";
    if (cli.Headless) {
     Console.Error.WriteLine("ERROR: " + patchError);
     Environment.ExitCode = 2;
    } else {
     MessageBox.Show(patchError, "LowTube benchmark");
    }
    return;
   }

   BenchOptions options = cli.Options;
   if (!cli.Headless) {
    Application.EnableVisualStyles();
    Application.SetCompatibleTextRenderingDefault(false);
    using (var form = new BenchConfigForm(options)) {
     if (form.ShowDialog() != DialogResult.OK) return;
     options = form.ResultOptions;
    }
   }

   Console.CancelKeyPress += delegate(object sender, ConsoleCancelEventArgs e) {
    e.Cancel = true;
    cancellation.Cancel();
    Console.WriteLine("Stopping; saving partial results...");
   };
   try {
    if (!RunAll(options, cancellation.Token).GetAwaiter().GetResult()) Environment.ExitCode = 1;
   } catch (OperationCanceledException) {
    Console.WriteLine("Stopped. Partial reports retained.");
    Environment.ExitCode = 1;
   } catch (Exception e) {
    Console.WriteLine("ERROR: " + Rules.Redact(e.Message));
    Environment.ExitCode = 1;
   }
   Console.WriteLine("Finished. Reports: " + Path.Combine(Paths.Data, "Benchmarks"));
   if (!options.NoPause) {
    Console.WriteLine("Press Enter to close.");
    Console.ReadLine();
   }
  }

  static async Task<BenchResult> RunSaved(BenchCheckpoint state, string path, string key, BenchCase test, string clip, BenchOptions options, Action<string> log, CancellationToken ct) {
   BenchResult existing = state.Find(key);
   if (existing != null) {
    log("REUSED CASE " + existing);
    return existing;
   }
   state.Pending = key;
   Json.Save(path, state);
   BenchResult result;
   try {
    result = await BenchRunner.Run(test, clip, options.Seconds, options.WarmupSeconds, log, ct);
   } catch (OperationCanceledException) {
    state.Pending = "";
    Json.Save(path, state);
    throw;
   }
   state.Put(key, result);
   state.Pending = "";
   Json.Save(path, state);
   await Task.Delay(1000, ct);
   return result;
  }

  static async Task<BenchResult> RunCaseWithRepeats(BenchCheckpoint state, string path, string formatKey, BenchCase test, string clip, BenchOptions options, Action<string> log, CancellationToken ct) {
   if (options.Repeats <= 1) {
    string key = BenchPlan.CaseKey(formatKey, test, 1, 1);
    return await RunSaved(state, path, key, test, clip, options, log, ct);
   }
   var results = new List<BenchResult>();
   for (int r = 1; r <= options.Repeats; r++) {
    ct.ThrowIfCancellationRequested();
    string key = BenchPlan.CaseKey(formatKey, test, r, options.Repeats);
    var res = await RunSaved(state, path, key, test, clip, options, log, ct);
    results.Add(res);
    log("REPEAT " + r + "/" + options.Repeats + " " + res);
   }
   var ordered = results.OrderBy(x => x.Valid ? 0 : 1).ThenBy(x => x.Score).ToList();
   var median = ordered[ordered.Count / 2];
   log(String.Format(
    CultureInfo.InvariantCulture,
    "REPEAT SUMMARY {0}; repeats={1}; valid={2}/{1}; median_status={3}; median_cpu={4:F2}%; median_drop={5:F2}%",
    test.Name,
    options.Repeats,
    results.Count(x => x.Valid),
    median.Status,
    median.Cpu,
    median.DropPercent
   ));
   return median;
  }

  // Returns false when a video or format failed, or when nothing was measured for a video.
  static async Task<bool> RunAll(BenchOptions options, CancellationToken ct) {
   var settings = Json.Load(Path.Combine(Paths.Data, "settings.json"), new Settings());
   string directory = Path.Combine(Paths.Data, "Benchmarks");
   Directory.CreateDirectory(directory);
   string fingerprint = options.Fingerprint();
   double clipSpan = options.Seconds + options.WarmupSeconds + 9;

   bool success = true;
   foreach (string url in options.Urls) {
    bool measured = false;
    ct.ThrowIfCancellationRequested();
    string id = BenchCheckpoint.VideoId(url);
    string checkpointPath = Path.Combine(directory, BenchCheckpoint.ProgressFileName(id, options));
    string runtimeKey = BenchCheckpoint.Runtime();
    var state = options.Resume ? Json.Load<BenchCheckpoint>(checkpointPath, null) : null;
    if (state == null || !state.Matches(id, options.Seconds, runtimeKey, fingerprint)) {
     state = new BenchCheckpoint {
      Url = id,
      Seconds = options.Seconds,
      RuntimeKey = runtimeKey,
      OptionsFingerprint = fingerprint,
      Baseline = BenchCheckpoint.Clean(settings),
      Report = Path.Combine(directory, id + "_" + DateTime.Now.ToString("yyyyMMdd_HHmmss_fff") + ".txt")
     };
    }
    if (!String.IsNullOrEmpty(options.ImportReportPath)) {
     try {
      state.ImportLegacy(options.ImportReportPath);
     } catch (Exception e) {
      Console.WriteLine("Legacy import skipped: " + e.Message);
     }
    }
    string report = state.Report;
    Json.Save(checkpointPath, state);
    string work = Path.Combine(Path.GetTempPath(), "LowTube-benchmark-" + Guid.NewGuid().ToString("N"));
    Directory.CreateDirectory(work);
    using (var writer = new StreamWriter(report, true, new UTF8Encoding(true))) {
     writer.AutoFlush = true;
     Action<string> log = s => { lock (writer) writer.WriteLine(DateTime.UtcNow.ToString("O") + " | " + s); };
     try {
      Console.WriteLine("Report: " + report);
      if (state.Pending.Length > 0) {
       log("INTERRUPTED CASE SKIPPED ON RESUME: " + state.Pending);
       state.Put(state.Pending, new BenchResult { Name = state.Pending, Status = "INTERRUPTED" });
       state.Pending = "";
       Json.Save(checkpointPath, state);
      }
      log("RESUME: " + state.Results.Count + " saved cases; " + state.CompletedFormats.Count + " completed groups. Legacy groups are skipped, not re-ranked with old OK labels.");
      log(options.SummaryLine());
      log("LowTube benchmark 1.2; URL=" + url + "; LowTube assembly=" + typeof(Player).Assembly.GetName().Version);
      log("METHODOLOGY: same downloaded clip per format; stream-copy, no transcoding. 960x540 target window, 1x speed, EQ disabled. Warm-up " + options.WarmupSeconds + "s, measurement " + options.Seconds + "s, repeats " + options.Repeats + ". Each case is a fresh process. Advanced sweep changes one setting at a time on best valid base case, not an exhaustive Cartesian product. CPU%=share of all logical CPUs. Ready time is observed IPC readiness, NOT measured first screen frame. Ranking is provisional. Temperature/power=N/A. Background apps can affect results. No settings are changed.");
      log(BenchMetrics.Hardware());
      foreach (string tool in new[] { "mpv", "ffmpeg" }) {
       var version = await Runner.Run(Paths.Tool(tool), new[] { tool == "ffmpeg" ? "-version" : "--version" }, ct, 20, true, null);
       log("VERSION " + tool + ": " + version.Output.Split('\n').FirstOrDefault());
      }
      var ytdlp = BenchRunner.ResolveYtDlp();
      var ytVersion = await Runner.Run(ytdlp.Executable, ytdlp.BuildArgs(new[] { "--version" }), ct, 20, true, null);
      log("VERSION yt-dlp (" + ytdlp.Mode + "): " + ytVersion.Output.Split('\n').FirstOrDefault());
      Console.WriteLine("Reading available formats...");
      var root = await new Backend(settings).Resolve(url, false, ct, null, true);
      log("TITLE " + Json.Str(root, "title"));
      double duration = Rules.Number(root, "duration");
      string live = Json.Str(root, "live_status");
      if (live == "is_live" || live == "is_upcoming" || duration < clipSpan) {
       throw new InvalidOperationException("Use a finished video at least " + (int)Math.Ceiling(clipSpan) + " seconds long; live streams are not comparable in this test.");
      }
      var all = Json.Items(root, "formats").ToList();
      foreach (var f in all) {
       log("FORMAT " + Json.Serializer().Serialize(new {
        id = Json.Str(f, "format_id"),
        codec = Json.Str(f, "vcodec"),
        audio = Json.Str(f, "acodec"),
        width = Json.Str(f, "width"),
        height = Json.Str(f, "height"),
        fps = Json.Str(f, "fps"),
        range = Json.Str(f, "dynamic_range"),
        bitrate = Json.Str(f, "tbr"),
        protocol = Json.Str(f, "protocol"),
        drm = BenchPlan.Get(f, "has_drm")
       }));
      }
      foreach (var f in all.Where(BenchPlan.VideoFormat).Where(f => !BenchPlan.EligibleFormat(f, options))) {
       log("SKIP FORMAT " + Json.Str(f, "format_id") + ": excluded by codec/quality/FPS filter");
      }
      var formats = all.Where(f => BenchPlan.EligibleFormat(f, options))
       .GroupBy(BenchPlan.FormatKey)
       .Select(BenchPlan.SelectRepresentative)
       .OrderBy(f => Rules.Number(f, "height"))
       .ThenBy(f => Rules.Number(f, "fps"))
       .ToList();
      var audio = all.Where(f => Json.Str(f, "vcodec") == "none" && Json.Str(f, "acodec") != "none" && Json.Str(f, "url") != "" && !Object.Equals(BenchPlan.Get(f, "has_drm"), true))
       .OrderByDescending(f => Json.Str(f, "ext") == "m4a")
       .ThenByDescending(f => Rules.Number(f, "abr"))
       .FirstOrDefault();
      var basic = BenchPlan.Base(state.Baseline, options);
      log("PLAN: " + formats.Count + " distinct codec/resolution/FPS/range/audio-layout groups; " + basic.Count + " base cases each; " + (options.AdvancedSweep ? "up to 25 advanced cases per group" : "advanced sweep disabled") + "; repeats=" + options.Repeats + ".");
      if (formats.Count == 0) {
       Console.WriteLine("SKIPPED: no formats matched requested filters.");
       log("SKIPPED: no formats matched requested filters");
       continue;
      }
      int perGroupCases = basic.Count + (options.AdvancedSweep ? 25 : 0);
      Console.WriteLine("Formats: " + formats.Count + ". Estimated playback time up to " + Math.Ceiling(formats.Count * perGroupCases * options.Repeats * (options.Seconds + options.WarmupSeconds + 1) / 3600.0) + " hours, plus downloads/timeouts.");
      double start = Math.Min(60, Math.Max(0, (duration - clipSpan) / 3));
      for (int index = 0; index < formats.Count; index++) {
       ct.ThrowIfCancellationRequested();
       var f = formats[index];
       string formatKey = BenchPlan.FormatKey(f);
       if (state.CompletedFormats.Contains(formatKey)) {
        log("SKIP COMPLETED FORMAT " + formatKey);
        if (state.GroupMeasured(formatKey)) measured = true;
        else success = false;
        continue;
       }
       string fid = Json.Str(f, "format_id"), selector = fid;
       if (!Regex.IsMatch(fid, @"^[A-Za-z0-9_.-]+$")) {
        log("SKIP unsupported format identifier");
        continue;
       }
       if (Json.Str(f, "acodec") == "none") {
        if (audio == null) {
         log("SKIP " + fid + ": no audio stream for consistent A/V test");
         continue;
        }
        string aid = Json.Str(audio, "format_id");
        if (!Regex.IsMatch(aid, @"^[A-Za-z0-9_.-]+$")) continue;
        selector += "+" + aid;
       }
       string clip = Path.Combine(work, "clip.mkv");
       Console.WriteLine("FORMAT " + (index + 1) + "/" + formats.Count + ": " + fid + " " + formatKey);
       log("BEGIN FORMAT " + fid + " " + formatKey + " selected=" + selector + " requested segment=" + start + ".." + (start + clipSpan));
       try {
        var downloadClock = Stopwatch.StartNew();
        await BenchRunner.Download(settings, url, selector, clip, start, start + clipSpan, ct);
        log("CLIP DOWNLOAD seconds=" + downloadClock.Elapsed.TotalSeconds.ToString("F3", CultureInfo.InvariantCulture) + " bytes=" + new FileInfo(clip).Length + " (network preparation, not decoding performance)");
        var probe = await Runner.Run(Paths.Tool("ffprobe"), new[] { "-v", "error", "-show_entries", "stream=codec_name,profile,width,height,pix_fmt,r_frame_rate,avg_frame_rate,color_transfer:format=duration,size", "-of", "json", clip }, ct, 20, true, null);
        if (probe.Code != 0) throw new InvalidOperationException("ffprobe could not validate the downloaded clip.");
        log("LOCAL MEDIA " + probe.Output);
        BenchCase best = null;
        BenchResult bestResult = null;
        var summary = new List<BenchResult>();
        foreach (var test in basic) {
         ct.ThrowIfCancellationRequested();
         Console.WriteLine("  Base: " + test.Name);
         var r = await RunCaseWithRepeats(state, checkpointPath, formatKey, test, clip, options, log, ct);
         summary.Add(r);
         if (new[] { "OK", "FRAME_DROPS", "AV_DESYNC", "SLOW_OR_STALLED" }.Contains(r.Status) && r.Samples >= 3 && (bestResult == null || r.Score < bestResult.Score)) {
          best = test;
          bestResult = r;
         }
        }
        if (options.AdvancedSweep) {
         if (best != null) {
          log("ADVANCED BASE " + best.Name + "; status=" + bestResult.Status + " (a degraded base is not a recommendation)");
          foreach (var test in BenchPlan.Advanced(best.Options, options)) {
           ct.ThrowIfCancellationRequested();
           Console.WriteLine("  Advanced: " + test.Name);
           summary.Add(await RunCaseWithRepeats(state, checkpointPath, formatKey, test, clip, options, log, ct));
          }
         } else {
          log("ADVANCED SKIPPED: no valid base playback for this format.");
         }
        } else {
         log("ADVANCED SKIPPED: disabled by options.");
        }
        log("FORMAT SUMMARY " + fid);
        foreach (var r in summary.OrderBy(x => x.Valid ? 0 : 1).ThenBy(x => x.Score)) log(r.ToString());
        log("No automatic recommendation is applied; OK requires media speed 95–110%, A/V error <=100 ms, dropped frames <=1%. Drop counters are estimates and may overlap.");
        state.CompletedFormats.Add(formatKey);
        Json.Save(checkpointPath, state);
        if (state.GroupMeasured(formatKey)) measured = true;
        else success = false;
       } catch (OperationCanceledException) {
        throw;
       } catch (Exception e) {
        log("FORMAT FAILED " + fid + ": " + Rules.Redact(e.Message));
        Console.WriteLine("  Failed; continuing to next format.");
        success = false;
       } finally {
        foreach (string file in Directory.GetFiles(work)) try { File.Delete(file); } catch (IOException) { }
       }
      }
      log("COMPLETED: all planned format groups processed.");
     } catch (OperationCanceledException) {
      log("CANCELLED: partial results retained.");
      throw;
     } catch (Exception e) {
      log("VIDEO FAILED: " + Rules.Redact(e.Message));
      Console.WriteLine("Video failed: " + Rules.Redact(e.Message));
      success = false;
     } finally {
      if (!measured) success = false;
      try { Directory.Delete(work, true); } catch (Exception) { }
      log("REPORT CLOSED");
     }
    }
   }
   return success;
  }
 }
}
