using System;
using System.Collections;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;


namespace LowTube {
    public static class JavaScriptRuntime {
        public const string Profile="node22";
        public static string Executable { get { return Path.Combine(Paths.Root,"tools","js","node22","node.exe"); } }
        public static string Argument {
            get {
                if(!File.Exists(Executable))throw new FileNotFoundException(L.T("Not found: ")+"node"+L.T(".exe. Run SETUP.cmd in the LowTube folder."));
                return "node:"+Executable;
            }
        }
    }

    public class Settings {
        public string Language = "en";
        public string Theme = "light";
        public string ResourceProfile = ResourceProfiles.Balanced; // derived on load via ResourceProfiles.Normalize for backward compatibility
        public int FeedPreset = 1;
        public int PageSize = 25;
        public EqualizerSettings Equalizer=new EqualizerSettings();
        public string DiscoveryLanguage = "any";
        public string DiscoveryTopic = "science and technology";
        public int Height = 720;
        public bool H264 = true;
        public bool Fps30 = true;
        public string SubtitleLanguage = TrackSelection.Off;
        public string AudioLanguage = TrackSelection.Auto;
        public bool SponsorBlock = false;
        public string SponsorBlockCategories = "sponsor";
        public bool DownloadFps30 = false;
        public int DownloadLimitKiB = 0;
        public bool AutoRecover = true, PreloadNext = true;
        public double PlayerVolume = 100;
        public bool PlayerMuted;
        public int PlayerWindowWidth, PlayerWindowHeight;
        public int BufferSeconds = 60;
        public int BufferMiB = 0; // 0 migrates the old preset memory limit
        public int BackBufferMiB = 4;
        public int BufferStartSeconds = 3;
        public bool SafeSeeking = true;
        public bool PlayerOnTop = false;
        public bool AboveFullscreen = false, ResumePlayback = true, AutoNext = true;
        public string QueueRepeat = LowTube.QueueRepeat.Off;
        public bool PlayerBorderless = false;
        public bool CardView = true;
        public string Decoder = "auto";
        public string Renderer = "d3d11";
        public bool D3D11Flip=false,D3D11ZeroCopy=false,VideoDeband=false,VideoInterpolation=false,VideoDeinterlace=false,AudioPitchCorrection=true;
        public int DecodeThreads=2;
        public string VideoScale="bilinear",VideoSync="audio",FrameDrop="vo";

        public string Auth = "none";
        public string FirefoxProfile = "";
        public string BrowserName = "firefox";
        public string BrowserProfile = "";
        public string CookiesFile = "";
        public string KeptSession = ""; // see MainForm.SessionChoice
        public bool AuthMedia = false;
        public string GuestPlaybackClients = "visionos,tv_samsung";
        public string DownloadFolder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "LowTube");
        public string DownloadFormat = "MP4 (H.264 + AAC)";
        public int DownloadHeight = 720;
        public bool DownloadH264 = true;
        public string AudioDownloadFormat = "M4A";
        public int AudioBitrate = 192;
        public bool DownloadEmbed = true, ResumeDownloads = false;
        public bool MediaKeys = false;
    }
    public class DownloadSelection {
        public string Kind, FormatId;
        public bool Combined;
        public int Height, Bitrate=192;
        public string Subtitle=""; // yt-dlp's key of the human subtitles to save beside the video
        public bool Best, Fps30, H264; // the best stream up to Height; the exact one is not known, as for a playlist
        public bool Embed; // title, chapters and cover inside the file
        public bool AudioOnly { get { return Kind=="M4A" || Kind=="MP3" || Kind=="Opus"; } }
        internal DownloadSelection Copy() { return (DownloadSelection)MemberwiseClone(); }
        public string Selector() {
            if(!Regex.IsMatch(FormatId??"",@"^[A-Za-z0-9_.-]+$")) throw new ArgumentException(L.T("Invalid format ID."));
            if(AudioOnly || Combined) return FormatId;
            if(Kind=="MP4") return FormatId+"+ba[ext=m4a]";
            if(Kind=="WebM") return FormatId+"+ba[ext=webm]";
            if(Kind=="MKV") return FormatId+"+ba[ext=m4a]/"+FormatId+"+ba";
            throw new ArgumentException(L.T("Unknown download format."));
        }
    }
    public class Video {
        public string Id = "";
        public string Title = "";
        public string Channel = "";
        public string ChannelId = "";
        public string ChannelUrl = "";
        public string ChannelAvatarUrl = "";
        public string Published = "";
        public string SortTime = ""; // estimated from a relative or missing date
        public string Kind = "video";
        public string LiveStatus = "";
        public string Url = "";
        public string Duration = "";
        public string Date = "";
        internal bool IsKnownLive { get { return LiveStatus=="is_live" || LiveStatus=="is_upcoming" || (Kind=="live" && LiveStatus!="was_live"); } }
        internal Video Copy(){return (Video)MemberwiseClone();}
        public static Video From(Dictionary<string, object> d) {
            string id = Json.Str(d, "id");
            string kind=ContentFeeds.Kind(d);
            string url = Json.Str(d, "webpage_url");
            if (String.IsNullOrEmpty(url)) url = Json.Str(d, "url");
            if (kind!="playlist" && Regex.IsMatch(id, @"^[A-Za-z0-9_-]{11}$")) url = "https://www.youtube.com/watch?v=" + id;
            double seconds;
            string duration = Double.TryParse(Json.Str(d, "duration"), System.Globalization.NumberStyles.Any,
                System.Globalization.CultureInfo.InvariantCulture, out seconds) && seconds > 0
                ? Ui.Time(seconds) : "—";
            var video=new Video { Kind=kind,LiveStatus=Json.Str(d,"live_status"), Id=id, Title=Json.Str(d,"title"), Channel=Json.Str(d,"channel",Json.Str(d,"uploader")), ChannelId=Json.Str(d,"channel_id"), ChannelUrl=Json.Str(d,"channel_url",Json.Str(d,"uploader_url")), Url=url, Duration=duration };
            FeedCache.SetDate(video,d);return video;
        }
    }
    public static class Json {
        public static JsonCodec Serializer() { return new JsonCodec(); }
        public static Dictionary<string, object> Object(string text) { return Serializer().Deserialize<Dictionary<string, object>>(text); }
        public static Dictionary<string, object> Object(string text, HashSet<string> skipKeys) { return skipKeys==null || skipKeys.Count==0 ? Object(text) : Serializer().DeserializeSkipping<Dictionary<string, object>>(text,skipKeys); }
        public static string Str(Dictionary<string, object> d, string key, string fallback="") {
            object value; return d != null && d.TryGetValue(key, out value) && value != null ? Convert.ToString(value, System.Globalization.CultureInfo.InvariantCulture) : fallback;
        }
        public static IEnumerable<Dictionary<string, object>> Items(Dictionary<string, object> d, string key) {
            object value;
            if (d == null || !d.TryGetValue(key, out value) || !(value is IEnumerable)) yield break;
            foreach(object o in (IEnumerable)value) { var item=o as Dictionary<string, object>; if(item!=null) yield return item; }
        }
        public static void Save(string path, object value) {
            SaveSerialized(path,Serializer().Serialize(value));
        }
        // Survives a power cut right after the save. Waits for the disk, so not for frequent writes.
        public static void SaveDurable(string path, object value) {
            SaveSerialized(path,Serializer().Serialize(value),true);
        }
        internal static void SaveSerialized(string path,string value,bool durable=false){
            UserData.RequireLoaded(path);
            Directory.CreateDirectory(Path.GetDirectoryName(path));
            string temp=path+".tmp";
            if(durable)using(var stream=new FileStream(temp,FileMode.Create,FileAccess.Write,FileShare.None))using(var writer=new StreamWriter(stream,new UTF8Encoding(false))){writer.Write(value);writer.Flush();stream.Flush(true);}
            else File.WriteAllText(temp,value,new UTF8Encoding(false));
            if(File.Exists(path)) File.Replace(temp,path,null); else File.Move(temp,path);
        }
        public static T Load<T>(string path, T fallback) {
            try { return File.Exists(path) && new FileInfo(path).Length<=32*1024*1024 ? Serializer().Deserialize<T>(File.ReadAllText(path,Encoding.UTF8)) : fallback; }
            catch(IOException) { return fallback; }
            catch(ArgumentException) { return fallback; }
            catch(InvalidOperationException) { return fallback; }
        }
    }
    public static class Paths {
        public static readonly string Root=AppDomain.CurrentDomain.BaseDirectory;
        public static readonly string Data=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"LowTube");
        public static string Tool(string name) {
            string path=FindTool(name);
            if(path!=null)return path;
            throw new FileNotFoundException(L.T("Not found: ")+name+L.T(".exe. Run SETUP.cmd in the LowTube folder."));
        }
        public static string FindTool(string name) {
            string direct=Path.Combine(Root,"tools",name+".exe");
            string nested=Path.Combine(Root,"tools",name=="ffprobe"?"ffmpeg":name,name+".exe");
            if(name=="yt-dlp" && File.Exists(nested))return nested;
            if(File.Exists(direct)) return direct;
            if(File.Exists(nested)) return nested;
            return null;
        }
    }
    public static class Rules {
        public static string ThumbnailUrl(string id) { return Regex.IsMatch(id??"",@"^[A-Za-z0-9_-]{11}$")?"https://i.ytimg.com/vi/"+id+"/hqdefault.jpg":""; }
        public static string KindCode(string value) { return new[]{"MP4","MKV","WebM","M4A","MP3","Opus"}.FirstOrDefault(x=>(value??"").StartsWith(x,StringComparison.Ordinal))??"MP4"; }
        public static double Number(Dictionary<string,object> d,string key) { double n;return Double.TryParse(Json.Str(d,key),System.Globalization.NumberStyles.Any,System.Globalization.CultureInfo.InvariantCulture,out n)?n:0; }
        public static bool Downloadable(Dictionary<string,object> f,string kind,bool fps30,bool h264) {
            if(Json.Str(f,"has_drm").Equals("true",StringComparison.OrdinalIgnoreCase) || String.IsNullOrEmpty(Json.Str(f,"url")))return false;
            if(!Regex.IsMatch(Json.Str(f,"format_id"),@"^[A-Za-z0-9_.-]+$"))return false;
            string vc=Json.Str(f,"vcodec"),ac=Json.Str(f,"acodec"),ext=Json.Str(f,"ext");
            if(kind=="M4A" || kind=="MP3" || kind=="Opus") return vc=="none" && ac.Length>0 && ac!="none" &&
                (kind=="MP3" || (kind=="M4A" && ext=="m4a") || (kind=="Opus" && ac.StartsWith("opus",StringComparison.Ordinal)));
            if(vc.Length==0 || vc=="none" || vc=="images" || ac.Length==0 || Number(f,"height")<=0 || (fps30 && Number(f,"fps")>30))return false;
            if(kind=="MP4")return ext=="mp4" && (!h264 || vc.StartsWith("avc1",StringComparison.Ordinal)) && (ac=="none" || ac.StartsWith("mp4a",StringComparison.Ordinal));
            if(kind=="WebM")return ext=="webm";
            return kind=="MKV" && (!h264 || vc.StartsWith("avc1",StringComparison.Ordinal));
        }
        public static bool HasDownloadAudio(IEnumerable<Dictionary<string,object>> formats,string kind) {
            return formats.Any(f=>Json.Str(f,"vcodec")=="none" && Json.Str(f,"acodec").Length>0 && Json.Str(f,"acodec")!="none" &&
                Json.Str(f,"url").Length>0 && !Json.Str(f,"has_drm").Equals("true",StringComparison.OrdinalIgnoreCase) &&
                (kind=="MKV" || (kind=="MP4" && Json.Str(f,"ext")=="m4a") || (kind=="WebM" && Json.Str(f,"ext")=="webm")));
        }
        public static readonly string[] Decoders={"auto","auto-copy","d3d11va","d3d11va-copy","dxva2","dxva2-copy","nvdec","nvdec-copy","no"};
        public static string CompatibleRenderer(string decoder,string renderer) {
            if(decoder=="dxva2" || decoder=="d3d11va")return "d3d11";
            if(decoder=="nvdec")return "opengl";
            return renderer;
        }
        // YouTube's "stable volume" copy of an audio track, marked the way yt-dlp does.
        public static bool IsDrc(Dictionary<string,object> f) { return Regex.IsMatch(Json.Str(f,"format_note"),@"\bDRC\b"); }
        public static int DownloadTier(Dictionary<string,object> f) {
            var note=Regex.Match(Json.Str(f,"format_note"),@"(?:^|\s)(144|240|360|480|720|1080|1440|2160|4320)p");
            int value;if(note.Success && Int32.TryParse(note.Groups[1].Value,out value))return value;
            // Preserve native aspect ratios, including ultrawide streams.
            double size=Math.Max(Number(f,"height"),Number(f,"width")*9.0/16.0);
            foreach(int tier in new[]{4320,2160,1440,1080,720,480,360,240,144})if(size>=tier-2)return tier;
            return (int)Number(f,"height");
        }
        public static readonly string[] Renderers={"d3d11","opengl"};
        public static string YouTubeUrl(string input) {
            string value=(input??"").Trim();
            if(Regex.IsMatch(value,@"^[A-Za-z0-9_-]{11}$")) return "https://www.youtube.com/watch?v="+value;
            Uri uri;
            if(!Uri.TryCreate(value,UriKind.Absolute,out uri) || (uri.Scheme!="https" && uri.Scheme!="http") || !String.IsNullOrEmpty(uri.UserInfo))
                throw new ArgumentException(L.T("Paste a YouTube URL or an 11-character video ID."));
            string host=uri.DnsSafeHost.ToLowerInvariant();
            if(host!="youtu.be" && host!="youtube.com" && !host.EndsWith(".youtube.com",StringComparison.Ordinal))
                throw new ArgumentException(L.T("Only youtube.com and youtu.be links are supported."));
            if(!uri.IsDefaultPort) throw new ArgumentException(L.T("Non-standard ports are not supported."));
            var safe=new UriBuilder(uri) { Scheme="https",Port=-1,Fragment="" };
            return safe.Uri.AbsoluteUri;
        }
        public static string Search(string input, int count) {
            string q=(input??"").Trim();
            if(q.Length==0) throw new ArgumentException(L.T("Enter a video title or URL."));
            if(q.StartsWith("http:",StringComparison.OrdinalIgnoreCase) || q.StartsWith("https:",StringComparison.OrdinalIgnoreCase)) return YouTubeUrl(q);
            return "ytsearch"+count+":"+q;
        }
        public static string Filter(int height, bool fps30) {
            if(!new[]{144,240,360,480,720,1080,1440,2160}.Contains(height)) throw new ArgumentException(L.T("Unsupported quality."));
            return "[height<="+height+"]"+(fps30 ? "[fps<=?30]" : "");
        }
        public static string VideoFormat(int height, bool fps30, bool h264) {
            string f=Filter(height,fps30)+(h264?"[vcodec^=avc1]":"");
            return "bv"+f+"+ba[ext=m4a]/bv"+f+"+ba/b"+f;
        }
        public static string PlaybackFormat(Settings s,bool audio) { return audio?"ba[ext=m4a]/ba":VideoFormat(s.Height,s.Fps30,s.H264); }
        public static int CacheSeconds(Settings s) { return s.BufferSeconds>=5 && s.BufferSeconds<=3600?s.BufferSeconds:60; }
        public static int CacheMiB(Settings s) { if(s.BufferMiB>=16 && s.BufferMiB<=1024)return s.BufferMiB;int seconds=CacheSeconds(s); return seconds==12?32:seconds==120?128:64; }
        public static int BackCacheMiB(Settings s){return s.BackBufferMiB>=0 && s.BackBufferMiB<=512?s.BackBufferMiB:4;}
        public static int StartCacheSeconds(Settings s){return Math.Min(CacheSeconds(s),s.BufferStartSeconds>=1 && s.BufferStartSeconds<=30?s.BufferStartSeconds:3);}
        public static string Dimensions(Dictionary<string,object> f) {
            string w=Json.Str(f,"width"),h=Json.Str(f,"height");
            return w.Length>0 && h.Length>0?w+"×"+h:Json.Str(f,"resolution",L.T("unknown"));
        }
        public static string SelectedFormat(Dictionary<string,object> root) {
            var streams=Json.Items(root,"requested_formats").ToList();
            if(streams.Count==0) streams.Add(root);
            return String.Join(" + ",streams.Select(f=>"ID "+Json.Str(f,"format_id","?")+": "+
                (Json.Str(f,"vcodec")=="none"?L.T(" audio ")+Json.Str(f,"acodec"):Dimensions(f)+" / "+Json.Str(f,"fps","?")+" FPS / "+Json.Str(f,"vcodec"))+
                " ["+Json.Str(f,"format_note",Json.Str(f,"ext"))+"]"));
        }
        // Windows CommandLineToArgvW / CRT quoting. Never invoke a shell for user input.
        public static string Quote(string value) {
            if(value==null) value="";
            var b=new StringBuilder("\""); int slashes=0;
            foreach(char c in value) {
                if(c=='\\') { slashes++; continue; }
                if(c=='\"') { b.Append('\\',slashes*2+1); b.Append(c); slashes=0; continue; }
                b.Append('\\',slashes); slashes=0; b.Append(c);
            }
            b.Append('\\',slashes*2); b.Append('"'); return b.ToString();
        }
        public static string Arguments(IEnumerable<string> values) { return String.Join(" ",values.Select(Quote)); }
        public static string Redact(string value) {
            if(Regex.IsMatch(value??"",@"(?i)(authorization\s*:|cookie\s*:)")) return L.T("[Private headers hidden]");
            return Regex.Replace(value??"",@"https?://[^\s\""<>]+",delegate(Match m) { Uri u; return Uri.TryCreate(m.Value,UriKind.Absolute,out u) ? u.GetLeftPart(UriPartial.Path)+" [URL]" : "[URL]"; });
        }
        public static List<string> DownloadArgs(Settings s,string kind,DownloadSelection selection=null) {
            var a=new List<string>{"--no-playlist","--newline","--progress","--no-overwrites","--windows-filenames","--trim-filenames","160","--concurrent-fragments","1",
                "--paths",s.DownloadFolder,"--output","%(title).96B [%(id)s] [%(format_id)s].%(ext)s",
                "--no-simulate","--print","before_dl:"+L.T("Selected: ")+"%(format_id)s | %(resolution)s | %(fps)s FPS | %(format_note)s"};
            a.AddRange(DownloadFiles.ReportArgs);
            if(s.DownloadLimitKiB>0)a.AddRange(new[]{"--limit-rate",Math.Min(1048576,s.DownloadLimitKiB).ToString(System.Globalization.CultureInfo.InvariantCulture)+"K"});
            bool best=selection!=null && selection.Best;
            int height=best?selection.Height:s.Height;bool fps30=best?selection.Fps30:s.DownloadFps30;
            string f=Filter(height,fps30);
            if(kind.StartsWith("MP4")) a.AddRange(new[]{"-f","bv[ext=mp4][vcodec^=avc1]"+f+"+ba[ext=m4a]/b[ext=mp4][vcodec^=avc1]"+f,"--merge-output-format","mp4","--remux-video","mp4"});
            else if(kind.StartsWith("MKV")) a.AddRange(new[]{"-f",VideoFormat(height,fps30,best?selection.H264:s.H264),"--merge-output-format","mkv","--remux-video","mkv"});
            else if(kind.StartsWith("WebM")) a.AddRange(new[]{"-f","bv[ext=webm]"+f+"+ba[ext=webm]/b[ext=webm]"+f,"--merge-output-format","webm","--remux-video","webm"});
            else if(kind.StartsWith("M4A")) a.AddRange(new[]{"-f","ba[ext=m4a]","-x","--audio-format","m4a"});
            else if(kind.StartsWith("MP3")) a.AddRange(new[]{"-f","ba","-x","--audio-format","mp3","--audio-quality","5"});
            else if(kind.StartsWith("Opus")) a.AddRange(new[]{"-f","ba[acodec=opus]","-x","--audio-format","opus"});
            else throw new ArgumentException(L.T("Unknown download format."));
            if(selection!=null) {
                if(selection.Kind!=kind)throw new ArgumentException(L.T("Download format mismatch."));
                if(!best)a[a.IndexOf("-f")+1]=selection.Selector();
                if(kind=="MP3") {
                    if(!new[]{96,128,192,256,320}.Contains(selection.Bitrate))throw new ArgumentException(L.T("Invalid audio bitrate."));
                    a[a.IndexOf("--audio-quality")+1]=selection.Bitrate+"K";
                    a[a.IndexOf("--output")+1]="%(title).96B [%(id)s] [%(format_id)s-"+selection.Bitrate+"k].%(ext)s";
                }
                // With a shared name yt-dlp remuxes, then deletes, the MP4 already saved from the same stream.
                if(kind=="MKV" && (selection.Combined || best))a[a.IndexOf("--output")+1]="%(title).96B [%(id)s] [%(format_id)s-mkv].%(ext)s";
                if(selection.Embed)a.AddRange(DownloadFiles.EmbedArgs(kind));
            }
            return a;
        }
    }
    public class RunResult { public int Code; public string Output; public string Error; }
    public static class Runner {
        public static async Task<RunResult> Run(string exe,IEnumerable<string> args,CancellationToken cancel,int timeoutSeconds,bool capture,Action<string> progress,StartupTrace.Attempt trace=null) {
            cancel.ThrowIfCancellationRequested();
            var runClock=Stopwatch.StartNew();if(trace!=null)trace.Event("yt-dlp process launch requested");
            var psi=new ProcessStartInfo(exe,Rules.Arguments(args)) { UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,RedirectStandardError=true,
                StandardOutputEncoding=Encoding.UTF8,StandardErrorEncoding=Encoding.UTF8,WorkingDirectory=Paths.Root };
            using(var p=new Process { StartInfo=psi }) using(var job=new ProcessJob()) {
                await Task.Run(delegate{cancel.ThrowIfCancellationRequested();p.Start();job.Attach(p);});
                if(trace!=null)trace.Event("yt-dlp process created; launch="+runClock.Elapsed.TotalSeconds.ToString("0.000",System.Globalization.CultureInfo.InvariantCulture)+" s");
                using(var monitor=new StartupTrace.ProcessMonitor(job,p.Id,trace))
                using(var timeout=new CancellationTokenSource(TimeSpan.FromSeconds(timeoutSeconds)))
                using(var linked=CancellationTokenSource.CreateLinkedTokenSource(cancel,timeout.Token))
                    using(linked.Token.Register(delegate { job.Kill(); try { if(!p.HasExited) p.Kill(); } catch(InvalidOperationException) {} catch(System.ComponentModel.Win32Exception) {} })) {
                    Task<string> stdout=Read(p.StandardOutput,capture?32*1024*1024:16000,capture?null:progress,capture,trace,false);
                    Task<string> stderr=Read(p.StandardError,16000,progress,false,trace,true);
                    await Task.Run(delegate { p.WaitForExit(); });
                    string output=await stdout; string error=await stderr;
                    if(trace!=null)trace.Event("yt-dlp process exited; code="+p.ExitCode+"; elapsed="+runClock.Elapsed.TotalSeconds.ToString("0.000",System.Globalization.CultureInfo.InvariantCulture)+" s");
                    cancel.ThrowIfCancellationRequested();
                    if(timeout.IsCancellationRequested) throw new TimeoutException(L.T("The server did not respond in time. Retry or update components."));
                    return new RunResult { Code=p.ExitCode,Output=output,Error=Rules.Redact(error) };
                }
            }
        }
        static async Task<string> Read(StreamReader reader,int max,Action<string> progress,bool strict,StartupTrace.Attempt trace=null,bool stderr=false) {
            var b=new StringBuilder(); char[] buffer=new char[4096]; int count; bool overflow=false;bool first=true;string remainder="";int diagnosticLines=0;
            while((count=await reader.ReadAsync(buffer,0,buffer.Length))>0) {
                string text=new string(buffer,0,count);
                if(trace!=null){
                    if(first){first=false;trace.Event(stderr?"yt-dlp first stderr output":"yt-dlp first metadata output");}
                    if(stderr && diagnosticLines<100){
                        string[] rows=(remainder+text).Split('\n');remainder=rows[rows.Length-1];if(remainder.Length>8192)remainder="";
                        for(int i=0;i<rows.Length-1 && diagnosticLines<100;i++){string row=rows[i].Trim();if(progress!=null && (row.StartsWith("ERROR:") || row.StartsWith("WARNING:")))progress(Rules.Redact(row));string stage=StartupTrace.Stage(row);if(stage!=null){trace.Event(stage);diagnosticLines++;}}
                    }
                }
                if(progress!=null && !(stderr && trace!=null)) progress(Rules.Redact(text));
                if(strict) { if(b.Length+count>max) overflow=true; else if(!overflow) b.Append(text); }
                else { b.Append(text); if(b.Length>max) b.Remove(0,b.Length-max); }
            }
            if(trace!=null && stderr && remainder.Length>0){string stage=StartupTrace.Stage(remainder.Trim());if(stage!=null && diagnosticLines<100)trace.Event(stage);if(progress!=null && (remainder.StartsWith("ERROR:") || remainder.StartsWith("WARNING:")))progress(Rules.Redact(remainder));}
            if(overflow) throw new InvalidDataException(L.T("Response exceeds 32 MB. Request fewer results."));
            return b.ToString();
        }
    }
    public class Backend {
        readonly Settings settings;
        readonly StartupTrace.Attempt trace;
        readonly InnerTubeClient catalogue;
        static readonly FormatCache metadata=new FormatCache();
        static int guestFastOpenFailures;
        const int GuestFastBackoffThreshold=2;
        static readonly object stage0Gate=new object();
        static int stage0Failures;
        static int stage0Trips;
        static DateTime stage0CooldownUntil=DateTime.MinValue;
        static bool stage0ProbeInFlight;
        static DateTime stage0ProbeUntil=DateTime.MinValue;
        const int Stage0FailureThreshold=2;
        const int Stage0ProbeLeaseSeconds=30;
        static readonly TimeSpan Stage0BaseCooldown=TimeSpan.FromMinutes(2);
        static readonly TimeSpan Stage0MaxCooldown=TimeSpan.FromMinutes(10);
        internal static Func<DateTime> Stage0Clock=delegate{return DateTime.UtcNow;};
        Dictionary<string,object> embeddedRoot,embeddedSelection;
        bool usedGuestNodeFallback,escalatedToSaved,stage0Retried;
        const string GuestFastSuffix="\nguest-nojs";
        const string GuestFastMarker="_lowtube_guest_nojs";
        const string Stage0Suffix="\nstage0-nojs";
        const string Stage0Marker="_lowtube_stage0_nojs";
        internal const string SavedFallbackMarker="_lowtube_saved_fallback";
        internal Func<bool> HasSavedSessionOverride;
        internal Func<string> SavedSessionStampOverride;
        internal Func<string,bool,bool,List<string>,GuestExtractor.Use,CancellationToken,Task<RunResult>> RawExtractorOverride;
        internal Func<string,CancellationToken,Task<Stage0Result>> Stage0Override;
        internal bool CanRefreshPlayback {get{return !usedGuestNodeFallback && !escalatedToSaved;}}
        public static void ClearMetadataCache(){
            metadata.Clear();
            InnerTubeClient.ClearCache();
            Interlocked.Exchange(ref guestFastOpenFailures,0);
            ResetStage0Breaker();
            Stage0Extractor.ClearVisitorData();
        }
        internal static bool IsGuestFast(Dictionary<string,object> info){return info!=null && info.ContainsKey(GuestFastMarker);}
        internal static bool IsStage0(Dictionary<string,object> info){return info!=null && info.ContainsKey(Stage0Marker);}
        internal static void ResetStage0Breaker(){
            lock(stage0Gate){
                stage0Failures=0;
                stage0Trips=0;
                stage0CooldownUntil=DateTime.MinValue;
                stage0ProbeInFlight=false;
                stage0ProbeUntil=DateTime.MinValue;
            }
        }
        static bool TryAcquireStage0Slot(out bool isProbe){
            lock(stage0Gate){
                DateTime now=Stage0Clock();
                if(stage0Failures<Stage0FailureThreshold){
                    isProbe=false;
                    return true;
                }
                if(now<stage0CooldownUntil){
                    isProbe=false;
                    return false;
                }
                if(stage0ProbeInFlight){
                    if(now<stage0ProbeUntil){
                        isProbe=false;
                        return false;
                    }
                    stage0ProbeInFlight=false;
                    stage0ProbeUntil=DateTime.MinValue;
                }
                stage0ProbeInFlight=true;
                stage0ProbeUntil=now.AddSeconds(Stage0ProbeLeaseSeconds);
                isProbe=true;
                return true;
            }
        }
        static void ReleaseStage0Probe(){
            lock(stage0Gate){
                stage0ProbeInFlight=false;
                stage0ProbeUntil=DateTime.MinValue;
            }
        }
        static void RecordStage0Failure(){
            lock(stage0Gate){
                DateTime now=Stage0Clock();
                stage0ProbeInFlight=false;
                stage0ProbeUntil=DateTime.MinValue;
                stage0Failures++;
                if(stage0Failures>=Stage0FailureThreshold){
                    int shift=Math.Min(stage0Trips,4);
                    double minutes=Stage0BaseCooldown.TotalMinutes*(1<<shift);
                    if(minutes>Stage0MaxCooldown.TotalMinutes)minutes=Stage0MaxCooldown.TotalMinutes;
                    stage0CooldownUntil=now.AddMinutes(minutes);
                    if(stage0Trips<10)stage0Trips++;
                }
            }
        }
        internal static bool IsStage0BreakerOpen(){
            lock(stage0Gate){
                return stage0Failures>=Stage0FailureThreshold && Stage0Clock()<stage0CooldownUntil;
            }
        }
        // YouTube puts some anonymous visitors into a group whose links are refused (HTTP 403) for every video.
        // The next request has to come from a new visitor, and links given to the refused one are of no use.
        static void ForgetVisitor(Dictionary<string,object> info){
            if(info==null || info.ContainsKey(SavedFallbackMarker))return;
            if(IsStage0(info)){Stage0Extractor.ClearVisitorData();metadata.RemoveWhere(key=>key.EndsWith(Stage0Suffix,StringComparison.Ordinal));return;}
            bool noJs=IsGuestFast(info);
            GuestExtractor.Shared.NewVisitor(noJs);
            metadata.RemoveWhere(key=>noJs?key.EndsWith(GuestFastSuffix,StringComparison.Ordinal):key.Contains(ClientSuffix));
        }
        internal static void RecordStreamOpenResult(Dictionary<string,object> info,bool succeeded){
            if(!succeeded)ForgetVisitor(info);
            if(IsStage0(info)){
                if(succeeded)ResetStage0Breaker();
                else RecordStage0Failure();
                return;
            }
            if(!IsGuestFast(info))return;
            if(succeeded)Interlocked.Exchange(ref guestFastOpenFailures,0);
            else Interlocked.Increment(ref guestFastOpenFailures);
        }
        bool HasSavedSession {get{return HasSavedSessionOverride!=null?HasSavedSessionOverride():SavedSession.Exists;}}
        string CurrentSavedStamp {get{return SavedSessionStampOverride!=null?SavedSessionStampOverride():SavedSession.Stamp;}}
        bool CanFallbackToSaved {get{return GuestMedia && settings.Auth=="saved" && HasSavedSession;}}
        string CacheKey(string url){return MediaCacheKey(url,false);}
        string MediaCacheKey(string url,bool forceSavedAuth){
            string id=ResumeRules.Key(url);
            string mediaKey=(id.Length==0?url:id)+"\n"+JavaScriptRuntime.Profile;
            if(forceSavedAuth)return mediaKey+"\nsaved\n"+CurrentSavedStamp;
            if(!settings.AuthMedia || settings.Auth=="none")return mediaKey;
            if(settings.Auth=="saved")return mediaKey+"\nsaved\n"+CurrentSavedStamp;
            if(settings.Auth=="file"){
                string stamp=File.Exists(settings.CookiesFile)?File.GetLastWriteTimeUtc(settings.CookiesFile).Ticks.ToString():"";
                return mediaKey+"\nfile\n"+settings.CookiesFile+"\n"+stamp;
            }
            return mediaKey+"\n"+settings.Auth+"\n"+BrowserSessions.Browser(settings)+"\n"+BrowserSessions.Profile(settings);
        }
        bool GuestMedia {get{return !settings.AuthMedia || settings.Auth=="none";}}
        sealed class AuthGateException : InvalidOperationException {
            public readonly bool AccountOnly;
            public AuthGateException(string message,bool accountOnly):base(message){AccountOnly=accountOnly;}
        }
        static string NormalizeGateText(string message){
            return (message??"").Replace('\u2019','\'').Replace('\u2018','\'').ToLowerInvariant();
        }
        public static bool IsAccountOnlyGate(string message){
            string text=NormalizeGateText(message);
            if(text.Length==0)return false;
            return text.Contains("sign in to confirm your age")
                || text.Contains("age-restricted")
                || text.Contains("inappropriate for some users")
                || text.Contains("members-only")
                || text.Contains("members only")
                || text.Contains("join this channel to get access")
                || text.Contains("available to this channel's members")
                || text.Contains("private video")
                || text.Contains("sign in if you've been granted access");
        }
        public static bool IsAuthGateError(string message){
            if(IsAccountOnlyGate(message))return true;
            string text=NormalizeGateText(message);
            if(text.Length==0)return false;
            return text.Contains("sign in to confirm you're not a bot")
                || text.Contains("login required")
                || text.Contains("please sign in");
        }
        internal static bool IsAuthGateAvailability(string availability){
            string a=(availability??"").Trim().ToLowerInvariant();
            return a=="needs_auth" || a=="subscriber_only" || a=="premium_only" || a=="private";
        }
        internal static string ExtractAuthReason(string error){
            if(String.IsNullOrWhiteSpace(error))return "";
            string[] lines=error.Split(new[]{'\r','\n'},StringSplitOptions.RemoveEmptyEntries);
            string authError="",authAny="",firstError="";
            foreach(string raw in lines){
                string line=raw.Trim();
                if(line.Length==0 || line.StartsWith("[debug]",StringComparison.OrdinalIgnoreCase))continue;
                bool isErr=line.StartsWith("ERROR:",StringComparison.OrdinalIgnoreCase);
                bool isAuth=IsAuthGateError(line);
                if(isErr && isAuth && authError.Length==0){authError=line;break;}
                if(isAuth && authAny.Length==0)authAny=line;
                if(isErr && firstError.Length==0)firstError=line;
            }
            string chosen=authError.Length>0?authError:(authAny.Length>0?authAny:firstError);
            return CleanReason(chosen);
        }
        static string CleanReason(string reason){
            if(reason.Length==0)return "";
            string clean=Rules.Redact(reason);
            clean=Regex.Replace(clean,@"[A-Za-z]:\\[^\s\""'<>]+","[path]").Trim();
            if(clean.Length>300)clean=clean.Substring(0,300).TrimEnd()+"...";
            return clean;
        }
        // --ignore-no-formats-error turns YouTube's reason into a "[youtube] ..." warning followed by "No video formats found!".
        // The worker reports warnings without the "WARNING:" prefix. Notes about the extraction itself are not a reason.
        static readonly Regex ExtractionNote=new Regex(@"^Extracting URL:|^Unable to |^HTTP Error|\bclients?\b|player responses|initial data|JavaScript|\bJS\b|PO Token|po_token|Retrying|Giving up",RegexOptions.IgnoreCase);
        internal static string ExtractUnavailableReason(string error,string videoId){
            const string drm="This video is DRM protected";
            string reason="";
            foreach(string raw in (error??"").Split(new[]{'\r','\n'},StringSplitOptions.RemoveEmptyEntries)){
                string line=raw.Trim();
                if(line.StartsWith("WARNING:",StringComparison.Ordinal))line=line.Substring(8).TrimStart();
                if(line=="No video formats found!")break;
                if(line==drm || (line.StartsWith("[youtube] ",StringComparison.Ordinal) && line.EndsWith(": "+drm,StringComparison.Ordinal)))return drm+".";
                if(!line.StartsWith("[youtube] ",StringComparison.Ordinal))continue;
                line=line.Substring(10).Trim();
                if(!line.StartsWith(videoId+": ",StringComparison.Ordinal) && !ExtractionNote.IsMatch(line))reason=line;
            }
            return CleanReason(reason);
        }
        static string AuthenticatedAuthGateMessage(string reason,string availability){
            if(!String.IsNullOrWhiteSpace(reason))return reason;
            string avail=(availability??"").Trim();
            if(avail.Length>0)return "YouTube denied access to this video ("+avail+").";
            return "YouTube denied access to this video.";
        }
        string GuestNodeClients {
            get {
                string configured=(settings.GuestPlaybackClients??"").Trim();
                return Regex.IsMatch(configured,@"^[a-z0-9_]+(?:,[a-z0-9_]+)*$")?configured:"";
            }
        }
        const string ClientSuffix="\nplayer_client=";
        static string ClientCacheSuffix(string clients){return clients.Length==0?"":ClientSuffix+clients;}
        internal static object GuestWorkerOptions(Settings settings){
            var backend=new Backend(settings);
            return new{fast=backend.MetadataArguments(false,true,""),node=backend.MetadataArguments(false,false,backend.GuestNodeClients)};
        }
        public void InvalidateStreamCache(string url){
            string clean=Rules.YouTubeUrl(url);
            string key=CacheKey(clean);
            metadata.Remove(key);
            metadata.Remove(key+ClientCacheSuffix(GuestNodeClients));
            metadata.Remove(key+"\nembedded");
            metadata.Remove(key+GuestFastSuffix);
            metadata.Remove(key+Stage0Suffix);
            if(settings.Auth=="saved")metadata.Remove(MediaCacheKey(clean,true));
        }
        public Backend(Settings s,StartupTrace.Attempt attempt=null):this(s,attempt,null){}
        public Backend(Settings s,StartupTrace.Attempt attempt,InnerTubeClient catalogue) { settings=s;trace=attempt;this.catalogue=catalogue; }
        InnerTubeClient Catalogue(bool authenticated,bool discovery=false){return catalogue??InnerTubeClient.For(settings,authenticated,discovery);}
        List<string> Common(bool auth,bool noJs=false) {
            return ExtractorArguments(settings,auth,Path.GetDirectoryName(Paths.Tool("ffmpeg")),noJs?null:JavaScriptRuntime.Argument);
        }
        static List<string> ExtractorArguments(Settings settings,bool auth,string ffmpegDirectory,string javascript) {
            string retries=javascript==null?"0":"2";
            var a=new List<string>{"--ignore-config","--no-plugin-dirs","--encoding","utf-8","--no-colors","--socket-timeout",javascript==null?"8":"25","--retries",retries,"--extractor-retries",retries,"--no-js-runtimes","--ffmpeg-location",ffmpegDirectory};
            if(javascript!=null)a.AddRange(new[]{"--js-runtimes",javascript});
            if(auth && (settings.Auth=="firefox" || settings.Auth=="browser")) {
                a.AddRange(new[]{"--cookies-from-browser",BrowserSessions.Argument(BrowserSessions.Browser(settings),BrowserSessions.Profile(settings))});
            } else if(auth && settings.Auth=="file") {
                if(!File.Exists(settings.CookiesFile)) throw new FileNotFoundException(L.T("Choose an existing cookies.txt in account settings."));
                a.AddRange(new[]{"--cookies",settings.CookiesFile});
            }
            if(auth && settings.Auth=="saved")a.AddRange(new[]{"--cookies","LOWTUBE_SAVED_SESSION"});
            return a;
        }
        // With --verbose the reason sits between debug output and a Python traceback.
        static string FailureMessage(RunResult result){
            var lines=(result.Error??"").Split(new[]{'\r','\n'},StringSplitOptions.RemoveEmptyEntries);
            var errors=lines.Where(line=>line.StartsWith("ERROR:",StringComparison.Ordinal)).Distinct().ToList();
            if(errors.Count>0)return String.Join(Environment.NewLine,errors);
            string last=lines.LastOrDefault(line=>!Char.IsWhiteSpace(line[0]) && !line.StartsWith("[debug]",StringComparison.Ordinal) && !line.StartsWith("Traceback ",StringComparison.Ordinal));
            return last??L.T("yt-dlp exited with code ")+result.Code;
        }
        async Task<RunResult> Execute(List<string> a,CancellationToken ct,int timeout,bool capture,Action<string> progress,bool partial=false) {
            var clock=Stopwatch.StartNew();
            RunResult r;
            int cookieIndex=a.IndexOf("LOWTUBE_SAVED_SESSION");
            if(cookieIndex>=0){if(trace!=null)trace.Event("saved session preparation started");using(var lease=new SavedSession.Lease(true)){if(trace!=null)trace.Event("saved session ready");a[cookieIndex]=lease.FilePath;r=await ExtractorRuntime.Run(a,ct,timeout,capture,progress,trace);}}
            else r=await ExtractorRuntime.Run(a,ct,timeout,capture,progress,trace);
            StartupTrace.Mark("yt-dlp operation: "+clock.Elapsed.TotalSeconds.ToString("0.0",System.Globalization.CultureInfo.InvariantCulture)+" s");
            if(progress!=null)progress(L.T("yt-dlp operation: {0:0.0} s",clock.Elapsed.TotalSeconds));
            if(r.Code!=0 && (!partial || String.IsNullOrWhiteSpace(r.Output))) throw new InvalidOperationException(FailureMessage(r));
            return r;
        }
        internal static bool ShouldWarmAuthenticated(Settings s){return s!=null && s.Auth!="none";}
        internal Task WarmCatalogue(CancellationToken ct){return Catalogue(ShouldWarmAuthenticated(settings)).Warm(ct);}
        public async Task<List<Video>> Browse(string target,int page,bool account,CancellationToken ct,Action<string> progress,bool guestOnly=false,int pageSize=0) {
            if(account && settings.Auth=="none") throw new InvalidOperationException(L.T("Connect a browser session in Account first."));
            int size=Paging.Size(pageSize==0?settings.PageSize:pageSize);
            return await Catalogue(!guestOnly && settings.Auth!="none" && (account || settings.AuthMedia),guestOnly).Browse(target,page,size,account,ct,progress,page==0);
        }
        public async Task<PlaylistBatch> BrowsePage(string target,int page,bool account,CancellationToken ct,Action<string> progress,bool guestOnly=false,int pageSize=0) {
            return await BrowsePage(target,page,account,ct,progress,guestOnly,pageSize,null);
        }
        public async Task<PlaylistBatch> BrowsePage(string target,int page,bool account,CancellationToken ct,Action<string> progress,bool guestOnly,int pageSize,Action<PlaylistBatch> onPartial) {
            return await BrowsePage(target,page,account,ct,progress,guestOnly,pageSize,onPartial,false);
        }
        internal async Task<PlaylistBatch> BrowsePage(string target,int page,bool account,CancellationToken ct,Action<string> progress,bool guestOnly,int pageSize,Action<PlaylistBatch> onPartial,bool reload) {
            if(account && settings.Auth=="none")throw new InvalidOperationException(L.T("Connect a browser session in Account first."));
            int size=Paging.Size(pageSize==0?settings.PageSize:pageSize);
            return await Catalogue(!guestOnly && settings.Auth!="none" && (account || settings.AuthMedia),guestOnly).BrowsePage(target,page,size,account,ct,progress,page==0 && !reload,onPartial,false,reload);
        }
        public async Task<PlaylistBatch> BrowseVisiblePage(string target,int page,bool account,string kind,CancellationToken ct,Action<string> progress,bool guestOnly=false,int pageSize=0) {
            return await BrowseVisiblePage(target,page,account,kind,ct,progress,guestOnly,pageSize,null);
        }
        public async Task<PlaylistBatch> BrowseVisiblePage(string target,int page,bool account,string kind,CancellationToken ct,Action<string> progress,bool guestOnly,int pageSize,Action<PlaylistBatch> onPartial) {
            return await BrowseVisiblePage(target,page,account,kind,ct,progress,guestOnly,pageSize,onPartial,false);
        }
        internal async Task<PlaylistBatch> BrowseVisiblePage(string target,int page,bool account,string kind,CancellationToken ct,Action<string> progress,bool guestOnly,int pageSize,Action<PlaylistBatch> onPartial,bool reload) {
            if(account && settings.Auth=="none")throw new InvalidOperationException(L.T("Connect a browser session in Account first."));
            int size=Paging.Size(pageSize==0?settings.PageSize:pageSize);
            return await Catalogue(!guestOnly && settings.Auth!="none" && (account || settings.AuthMedia),guestOnly).BrowseVisiblePage(target,page,size,account,kind,ct,progress,page==0 && !reload,onPartial,reload);
        }
        public async Task<PlaylistBatch> PlaylistPage(string target,int page,int size,bool account,CancellationToken ct,Action<string> progress){
            return await Catalogue(settings.Auth!="none" && (account || settings.AuthMedia)).Playlist(Rules.YouTubeUrl(target),page,size,account,ct,progress);
        }
        public async Task<List<LocalChannel>> SessionChannels(CancellationToken ct,Action<string> progress){
            return await Catalogue(true).SessionChannels(ct,progress);
        }
        async Task<List<Video>> ChannelRows(LocalChannel channel,string kind,int page,int size,bool account,CancellationToken ct,Action<string> progress){
            if(account && settings.Auth=="none")throw new InvalidOperationException(L.T("Connect a browser session in Account first."));
            return (await Catalogue(settings.Auth!="none" && account,!account).BrowsePage(ContentFeeds.ChannelTarget(channel.Id,kind),page,size,account,ct,progress,page==0,null,true)).Items;
        }
        static void StampChannel(List<Video> rows,LocalChannel channel,string kind){
            rows.RemoveAll(x=>ContentFeeds.IsPlaylist(x.Url)!=(kind=="playlist"));
            foreach(var item in rows){item.ChannelId=channel.Id;item.Channel=channel.Title;item.Kind=kind;}
        }
        internal string BatchFailure=""; // Why the last channel of ChannelBatch could not be read.
        public async Task<Dictionary<string,List<Video>>> ChannelBatch(List<LocalChannel> channels,string kind,int page,bool account,CancellationToken ct,Action<string> progress,int count=25){
            count=Paging.BatchCount(count);var result=new Dictionary<string,List<Video>>();
            foreach(var channel in channels){
                ct.ThrowIfCancellationRequested();
                try{
                    // Channel cache pages are fixed at 25, independently of UI size.
                    var rows=new List<Video>();int remaining=count,offset=Math.Max(0,page);
                    while(remaining>0){int take=Math.Min(25,remaining);var part=await ChannelRows(channel,kind,offset,25,account,ct,progress);rows.AddRange(part);if(part.Count<25)break;remaining-=take;offset++;}
                    StampChannel(rows,channel,kind);result[channel.Id]=rows;
                }catch(OperationCanceledException){throw;}catch(InnerTubeException e){BatchFailure=e.Message;if(progress!=null)progress(L.T("Channel content unavailable: {0}",channel.Title)+" "+e.Message);if(e.StopsBatch)break;}catch(TimeoutException e){BatchFailure=e.Message;if(progress!=null)progress(e.Message);break;}catch(Exception e){BatchFailure=Rules.Redact(e.Message);if(progress!=null)progress(L.T("Channel content unavailable: {0}",channel.Title)+" "+Rules.Redact(e.Message));}
            }
            return result;
        }
        public static Dictionary<string,List<Video>> ParseChannelBatch(string output,List<LocalChannel> channels,string kind){
            var result=new Dictionary<string,List<Video>>();
            foreach(string line in output.Split(new[]{'\r','\n'},StringSplitOptions.RemoveEmptyEntries)){
                Dictionary<string,object> root;try{root=Json.Object(line);}catch(ArgumentException){continue;}
                if(root==null)continue;string id=Json.Str(root,"channel_id",Json.Str(root,"id"));
                var channel=channels.FirstOrDefault(c=>c.Id==id);
                if(channel==null){string url=Json.Str(root,"webpage_url");channel=channels.FirstOrDefault(c=>url==ContentFeeds.ChannelTarget(c.Id,kind));}
                if(channel==null || !root.ContainsKey("entries"))continue;
                var rows=new List<Video>();foreach(var d in Json.Items(root,"entries")){var v=Video.From(d);try{v.Url=Rules.YouTubeUrl(v.Url);}catch(ArgumentException){continue;}v.ChannelId=channel.Id;v.Channel=channel.Title;v.Kind=kind;rows.Add(v);}result[channel.Id]=rows;
            }
            return result;
        }
        public async Task<List<Video>> ChannelContent(List<LocalChannel> channels,string kind,int page,bool account,CancellationToken ct,Action<string> progress){
            using(var gate=new SemaphoreSlim(2)){
                var tasks=channels.Select(async channel=>{await gate.WaitAsync(ct);try{
                    if(kind!="all"){var tab=await ChannelRows(channel,kind,page,Paging.Size(settings.PageSize),account,ct,progress);StampChannel(tab,channel,kind);return tab;}
                    var rows=await Browse(ContentFeeds.ChannelTarget(channel.Id,kind),page,account,ct,progress,!account);
                    foreach(var item in rows){item.ChannelId=channel.Id;item.Channel=channel.Title;}
                    return rows;
                }catch(OperationCanceledException){throw;}catch(Exception){if(progress!=null)progress(L.T("Channel content unavailable: {0}",channel.Title));return new List<Video>();}finally{gate.Release();}}).ToArray();
                var result=await Task.WhenAll(tasks);ct.ThrowIfCancellationRequested();return result.SelectMany(x=>x).GroupBy(x=>x.Url).Select(x=>x.First()).ToList();
            }
        }
        // Keep the five-argument method for benchmark builds compiled against 0.10.
        // An optional parameter on the six-argument method changes its CLR signature.
        public Task<Dictionary<string,object>> Resolve(string url,bool audio,CancellationToken ct,Action<string> progress,bool formatsOnly=false) {
            return Resolve(url,audio,ct,progress,formatsOnly,false);
        }
        public Task<Dictionary<string,object>> Resolve(string url,bool audio,CancellationToken ct,Action<string> progress,bool formatsOnly,bool fresh) {
            return Resolve(url,audio,ct,progress,formatsOnly,fresh,false,false);
        }
        string PlaybackSelection(bool audio){return audio+"|"+settings.Height+"|"+settings.H264+"|"+settings.Fps30+"|"+TrackSelection.NormalizeAudioLanguage(settings.AudioLanguage);}
        internal bool GetCachedMediaTracks(string url,out List<SubtitleTrack> subtitles,out List<AudioTrackOption> audioTracks){
            subtitles=new List<SubtitleTrack>();
            audioTracks=new List<AudioTrackOption>();
            if(String.IsNullOrWhiteSpace(url))return false;
            string clean;
            try{clean=Rules.YouTubeUrl(url);}catch(ArgumentException){return false;}
            string baseKey=CacheKey(clean);
            string clients=ClientCacheSuffix(GuestNodeClients);
            var keys=new List<string>{
                baseKey+Stage0Suffix,
                baseKey+GuestFastSuffix,
                baseKey+clients,
                baseKey,
                baseKey+"\nembedded"
            };
            if(settings.Auth=="saved")keys.Add(MediaCacheKey(clean,true));
            foreach(string key in keys){
                var root=metadata.Get(key);
                if(root==null)continue;
                TrackSelection.FromRoot(root,out subtitles,out audioTracks);
                return true;
            }
            return false;
        }
        Dictionary<string,object> VerifiedEmbedded(string url,bool audio){
            return metadata.GetVerifiedPlayback(CacheKey(url)+"\nembedded",PlaybackSelection(audio));
        }
        internal const int MaxGuestFastHeight=1080;
        bool CanTryGuestFast(string url,bool audio){
            return Interlocked.CompareExchange(ref guestFastOpenFailures,0,0)<GuestFastBackoffThreshold &&
                !Program.NodeFirst && !audio && settings.AutoRecover && GuestMedia && settings.Height<=MaxGuestFastHeight &&
                ResumeRules.Key(url).Length>0 && !new Uri(url).AbsolutePath.StartsWith("/live/",StringComparison.OrdinalIgnoreCase) &&
                metadata.Get(CacheKey(url)+ClientCacheSuffix(GuestNodeClients))==null;
        }
        async Task<Dictionary<string,object>> TryResolveStage0(string url,bool audio,bool canFallbackSaved,CancellationToken ct){
            string baseKey=CacheKey(url);
            if(metadata.Get(baseKey+GuestFastSuffix)!=null)return null;
            string stage0Key=baseKey+Stage0Suffix;
            var cached=metadata.Get(stage0Key);
            if(cached!=null){
                try{
                    if(!FormatPicker.IsLive(cached)){
                        var cachedSelected=FormatPicker.Select(cached,settings,audio,false,false);
                        if(FormatPicker.GuestFastSatisfiesTarget(cached,Json.Items(cachedSelected,"requested_formats").FirstOrDefault(),settings)){
                            cachedSelected[GuestFastMarker]=true;
                            cachedSelected[Stage0Marker]=true;
                            if(trace!=null)trace.Event("stage0: cache hit; elapsed=0 ms");
                            return ReportSelected(cachedSelected);
                        }
                    }
                }catch(FormatSelectionException){}
                return null;
            }
            bool isProbe;
            if(!TryAcquireStage0Slot(out isProbe)){
                if(trace!=null)trace.Event("stage0: skipped (reason="+(IsStage0BreakerOpen()?"circuit_open":"probe_in_flight")+")");
                return null;
            }
            var clock=Stopwatch.StartNew();
            bool returnedStage0=false;
            bool breakerFailureRecorded=false;
            try{
                if(trace!=null)trace.Event("stage0: started (client="+Stage0Extractor.ClientName+", timeout="+Stage0Extractor.TimeoutMs+"ms)");
                var result=Stage0Override!=null
                    ?await Stage0Override(url,ct)
                    :await Stage0Extractor.ExtractAsync(url,ct);
                ct.ThrowIfCancellationRequested();
                if(result==null)result=Stage0Result.Skip();
                if(!result.Ok){
                    if(result.Failure==Stage0Failure.AccountOnly && canFallbackSaved){
                        if(trace!=null)trace.Event("stage0: fallback reason="+Stage0Result.TraceLabel(result.Failure)+"; elapsed="+clock.ElapsedMilliseconds+" ms");
                        string reason=String.IsNullOrWhiteSpace(result.AuthReason)?"YouTube requires account authentication for this video.":result.AuthReason;
                        throw new AuthGateException(reason,true);
                    }
                    if(Stage0Result.TripsCircuitBreaker(result.Failure)){
                        RecordStage0Failure();
                        breakerFailureRecorded=true;
                    }
                    if(trace!=null)trace.Event("stage0: fallback reason="+Stage0Result.TraceLabel(result.Failure)+"; elapsed="+clock.ElapsedMilliseconds+" ms");
                    return null;
                }
                if(FormatPicker.IsLive(result.Root)){
                    if(trace!=null)trace.Event("stage0: fallback reason="+Stage0Result.TraceLabel(Stage0Failure.Live)+"; elapsed="+clock.ElapsedMilliseconds+" ms");
                    return null;
                }
                Dictionary<string,object> selected;
                try{
                    selected=FormatPicker.Select(result.Root,settings,audio,false,false);
                }catch(FormatSelectionException){
                    if(trace!=null)trace.Event("stage0: fallback reason="+Stage0Result.TraceLabel(Stage0Failure.FormatMismatch)+"; elapsed="+clock.ElapsedMilliseconds+" ms");
                    return null;
                }
                if(!FormatPicker.GuestFastSatisfiesTarget(result.Root,Json.Items(selected,"requested_formats").FirstOrDefault(),settings)){
                    if(trace!=null)trace.Event("stage0: fallback reason="+Stage0Result.TraceLabel(Stage0Failure.TargetNotMet)+"; elapsed="+clock.ElapsedMilliseconds+" ms");
                    return null;
                }
                metadata.Put(stage0Key,result.Root,result.Bytes);
                selected[GuestFastMarker]=true;
                selected[Stage0Marker]=true;
                returnedStage0=true;
                if(trace!=null)trace.Event("stage0: hit; elapsed="+clock.ElapsedMilliseconds+" ms");
                return ReportSelected(selected);
            }finally{
                if(isProbe && !returnedStage0 && !breakerFailureRecorded)ReleaseStage0Probe();
            }
        }
        internal async Task<Dictionary<string,object>> ResolvePlayback(string url,bool audio,CancellationToken ct,Action<string> progress,bool fresh=false,bool allowGuestFast=true,bool knownLive=false) {
            ct.ThrowIfCancellationRequested();
            url=Rules.YouTubeUrl(url);
            var verified=fresh?null:VerifiedEmbedded(url,audio);
            if(verified!=null){
                if(trace!=null)trace.Event("using verified embedded playback from memory");
                return ReportSelected(FormatPicker.Select(verified,settings,audio,true,null));
            }
            bool canFallbackSaved=CanFallbackToSaved;
            if(!fresh && canFallbackSaved && metadata.Get(MediaCacheKey(url,true))!=null){
                if(trace!=null)trace.Event("reusing cached saved-session metadata for auth-gated video");
                var cachedSaved=await Resolve(url,audio,ct,progress,false,false,true,false,true);
                cachedSaved[SavedFallbackMarker]=true;
                return cachedSaved;
            }
            bool escalateSaved=false;
            try{
                if(knownLive && trace!=null)trace.Event("known live stream; skipping no-JS fast path");
                if(!fresh && allowGuestFast && !knownLive && CanTryGuestFast(url,audio)){
                    var stage0Selected=await TryResolveStage0(url,audio,canFallbackSaved,ct);
                    if(stage0Selected!=null)return stage0Selected;
                    ct.ThrowIfCancellationRequested();
                    return await ResolveGuestStages(async delegate{
                        ExtractedFormats fast;
                        try{
                            fast=await GetFormats(url,false,false,ct,progress,true,"",trace!=null?GuestExtractor.Use.Foreground:GuestExtractor.Use.Cli,false);
                        }catch(InvalidOperationException ex){
                            if(canFallbackSaved && IsAccountOnlyGate(ex.Message))throw new AuthGateException(ex.Message,true);
                            throw;
                        }
                        if(!FormatPicker.HasMedia(fast.Root,audio) && (fast.AccountOnlyGate || IsAuthGateAvailability(Json.Str(fast.Root,"availability")))){
                            if(canFallbackSaved)throw new AuthGateException("YouTube requires account authentication for this video.",true);
                        }
                        if(!FormatPicker.IsLive(fast.Root) && !fast.ChallengeFailed){
                            var selected=FormatPicker.Select(fast.Root,settings,audio,false,false);
                            if(FormatPicker.GuestFastSatisfiesTarget(fast.Root,Json.Items(selected,"requested_formats").FirstOrDefault(),settings)){
                                selected[GuestFastMarker]=true;
                                return ReportSelected(selected);
                            }
                        }
                        return null;
                    },delegate{
                        usedGuestNodeFallback=true;
                        if(trace!=null)trace.Event("guest fast path did not provide requested playback; enabling Node.js");
                        return Resolve(url,audio,ct,progress,false,true,true,false,false);
                    },ct);
                }
                return await Resolve(url,audio,ct,progress,false,fresh,true,false,false);
            }catch(InvalidOperationException ex){
                if(!canFallbackSaved || escalatedToSaved || ex is FormatSelectionException || (!(ex is AuthGateException) && !IsAuthGateError(ex.Message)))throw;
                escalateSaved=true;
            }
            if(!escalateSaved)throw new InvalidOperationException();
            escalatedToSaved=true;
            if(trace!=null)trace.Event("guest extraction hit auth gate; retrying once with saved session");
            var saved=await Resolve(url,audio,ct,progress,false,fresh,true,false,true);
            saved[SavedFallbackMarker]=true;
            return saved;
        }
        internal static async Task<Dictionary<string,object>> ResolveGuestStages(Func<Task<Dictionary<string,object>>> fast,Func<Task<Dictionary<string,object>>> node,CancellationToken ct){
            try{
                var selected=await fast();
                if(selected!=null)return selected;
            }catch(AuthGateException ex){if(ex.AccountOnly)throw;}catch(InvalidOperationException){}catch(TimeoutException){}
            ct.ThrowIfCancellationRequested();
            return await node();
        }
        internal static bool ShouldRetryFullExtraction(FormatSelectionException error,bool fresh){return !fresh && error.CanRefresh;}
        internal void RememberOpenedPlayback(string url,bool audio,Dictionary<string,object> selection){
            if(embeddedRoot==null || !Object.ReferenceEquals(selection,embeddedSelection))return;
            metadata.VerifyPlayback(CacheKey(Rules.YouTubeUrl(url))+"\nembedded",embeddedRoot,PlaybackSelection(audio));
        }
        internal Dictionary<string,object> AlternatePlayback(Dictionary<string,object> current,bool audio) {
            if(current==null || FormatPicker.IsLive(current))return null;
            bool hls=!FormatPicker.UsesHls(current);
            try{return ReportAlternate(FormatPicker.Select(current,settings,audio,false,hls));}
            catch(FormatSelectionException){return null;}
        }
        Dictionary<string,object> ReportAlternate(Dictionary<string,object> alternate){
            if(trace!=null)trace.Event("retry using alternate stream from existing metadata");
            return ReportSelected(alternate);
        }
        internal async Task<Dictionary<string,object>> RefreshPlayback(string url,bool audio,Dictionary<string,object> current,CancellationToken ct,Action<string> progress) {
            if(current!=null && current.ContainsKey(SavedFallbackMarker)){
                var refreshedSaved=await Resolve(url,audio,ct,progress,false,true,true,false,true);
                refreshedSaved[SavedFallbackMarker]=true;
                return refreshedSaved;
            }
            // Another visitor is usually served, and asking for one takes a fraction of a second.
            if(IsStage0(current) && !stage0Retried){
                stage0Retried=true;
                if(trace!=null)trace.Event("stage0: stream refused; asking as a new visitor");
                var again=await TryResolveStage0(Rules.YouTubeUrl(url),audio,false,ct);
                if(again!=null)return again;
            }
            // The same client may return the same rejected CDN route. The embedded
            // client can offer HLS for public VOD, but has more limited availability.
            bool embedded=current!=null && !IsGuestFast(current) && !FormatPicker.UsesHls(current) && !FormatPicker.IsLive(current) && Json.Str(current,"availability")=="public";
            return await Resolve(url,audio,ct,progress,false,true,true,embedded,false);
        }
        internal Task PrimePlayback(string url,CancellationToken ct,bool knownLive=false){
            ct.ThrowIfCancellationRequested();
            url=Rules.YouTubeUrl(url);
            if(VerifiedEmbedded(url,false)!=null)return Task.FromResult(false);
            bool noJs=!knownLive && CanTryGuestFast(url,false);
            return GetFormats(url,false,false,ct,null,noJs,!noJs && GuestMedia?GuestNodeClients:"",
                GuestMedia?GuestExtractor.Use.Prefetch:GuestExtractor.Use.Cli,false);
        }
        Task<ExtractedFormats> GetFormats(string url,bool embedded,bool fresh,CancellationToken ct,Action<string> progress,bool noJs=false,string clients="",GuestExtractor.Use use=GuestExtractor.Use.Cli,bool forceSavedAuth=false){
            string key=MediaCacheKey(url,forceSavedAuth)+(noJs?GuestFastSuffix:embedded?"\nembedded":ClientCacheSuffix(clients));
            return metadata.GetOrExtract(key,fresh,ct,token=>Extract(url,embedded,token,progress,noJs,clients,use,forceSavedAuth),source=>{
                bool cached=source=="cache";
                if(trace!=null)trace.Event(cached?"format cache HIT (no yt-dlp process)":source=="pending"?"joined active yt-dlp extraction":"format cache MISS (absent, expired or evicted)");
                if(source=="pending" && use==GuestExtractor.Use.Foreground)GuestExtractor.Shared.PromoteJoined();
                if(cached && progress!=null)progress(L.T("Using recent stream metadata (memory cache)."));
            });
        }
        async Task<Dictionary<string,object>> Resolve(string url,bool audio,CancellationToken ct,Action<string> progress,bool formatsOnly,bool fresh,bool playback,bool embedded,bool forceSavedAuth=false) {
            ct.ThrowIfCancellationRequested();
            url=Rules.YouTubeUrl(url);
            bool effectiveGuest=GuestMedia && !forceSavedAuth;
            string clients=playback && !audio && !embedded && effectiveGuest?GuestNodeClients:"";
            var use=playback && !audio && effectiveGuest && trace!=null?GuestExtractor.Use.Foreground:GuestExtractor.Use.Cli;
            var extraction=await GetFormats(url,embedded,fresh,ct,progress,false,clients,use,forceSavedAuth);
            ct.ThrowIfCancellationRequested();
            var root=extraction.Root;
            string availability=Json.Str(root,"availability");
            bool authenticatedMedia=forceSavedAuth || (settings.AuthMedia && settings.Auth!="none");
            if(!FormatPicker.HasMedia(root,!formatsOnly && audio) && (extraction.AuthRequired || IsAuthGateAvailability(availability))){
                string message=authenticatedMedia
                    ?AuthenticatedAuthGateMessage(extraction.AuthReason,availability)
                    :L.T(settings.Auth=="none"?"Connect a browser session in Account first."
                        :settings.Auth=="saved" && !HasSavedSession?"Save a YouTube session in Account first."
                        :"This video requires your YouTube account. In Account, open the advanced session settings, turn on “Use this session for search, playback and downloads too” and save.");
                throw new AuthGateException(message,extraction.AccountOnlyGate || IsAuthGateAvailability(availability));
            }
            if(extraction.ChallengeFailed && !FormatPicker.HasMedia(root,!formatsOnly && audio))
                throw new InvalidOperationException(L.T("yt-dlp could not solve YouTube's JavaScript challenge or retrieve a stream. Close LowTube, run SETUP.cmd, then try again."));
            // The embedded client gives its own reasons, such as disabled playback on other websites. They do not explain a failed stream.
            if(!embedded && extraction.UnavailableReason.Length>0 && FormatPicker.StreamFormats(root).Count==0)
                throw new InvalidOperationException(extraction.UnavailableReason);
            bool preferHls=playback && !FormatPicker.IsLive(root) && (embedded || authenticatedMedia);
            try{
                var selected=formatsOnly?root:FormatPicker.Select(root,settings,audio,preferHls,null,preferHls && (forceSavedAuth || (settings.Auth=="saved" && settings.AuthMedia)));
                if(embedded && playback){embeddedRoot=root;embeddedSelection=selected;}
                return ReportSelected(selected);
            }catch(FormatSelectionException error){
                if(trace!=null)trace.Event("format selection rejected; refresh="+error.CanRefresh);
                if(!ShouldRetryFullExtraction(error,fresh))throw;
            }
            if(trace!=null)trace.Event("no playable media returned; refreshing once");
            if(progress!=null)progress(L.T("No suitable formats returned. Checking once more…"));
            return await Resolve(url,audio,ct,progress,formatsOnly,true,playback,embedded,forceSavedAuth);
        }
        Dictionary<string,object> ReportSelected(Dictionary<string,object> selected){
            if(trace!=null){
                trace.Event("format selection complete; height="+Rules.Number(selected,"height")+"; fps="+Rules.Number(selected,"fps"));
                foreach(var stream in Json.Items(selected,"requested_formats"))trace.Event("selected stream: "+StreamOpenRecovery.FormatLabel(stream));
            }
            return selected;
        }
        List<string> MetadataArguments(bool embedded,bool noJs,string clients,bool forceSavedAuth=false){
            return BuildMetadataArguments(settings,embedded,noJs,clients,Path.GetDirectoryName(Paths.Tool("ffmpeg")),noJs?null:JavaScriptRuntime.Argument,trace,forceSavedAuth);
        }
        public static List<string> BuildMetadataArguments(Settings settings,bool embedded,bool noJs,string clients,string ffmpegDirectory,string javascript,StartupTrace.Attempt trace=null){
            return BuildMetadataArguments(settings,embedded,noJs,clients,ffmpegDirectory,javascript,trace,false);
        }
        internal static List<string> BuildMetadataArguments(Settings settings,bool embedded,bool noJs,string clients,string ffmpegDirectory,string javascript,StartupTrace.Attempt trace,bool forceSavedAuth){
            var args=ExtractorArguments(settings,!noJs && !embedded && (settings.AuthMedia || forceSavedAuth),ffmpegDirectory,noJs?null:javascript);
            if(noJs && trace!=null)trace.Event("guest extraction without JavaScript");
            if(trace!=null)args.Add("--verbose");
            if(embedded){
                if(trace!=null)trace.Event("retrying with YouTube embedded player client");
                args.AddRange(new[]{"--extractor-args","youtube:player_client=web_embedded"});
            }else if(noJs){
                args.AddRange(new[]{"--extractor-args","youtube:skip=hls"});
            }else if(clients.Length>0){
                if(trace!=null)trace.Event("guest Node.js playback client order: "+clients);
                args.AddRange(new[]{"--extractor-args","youtube:player_client="+clients});
            }
            args.AddRange(new[]{"--no-playlist","--dump-single-json","--skip-download","--ignore-no-formats-error"});
            return args;
        }
        async Task<ExtractedFormats> Extract(string url,bool embedded,CancellationToken ct,Action<string> progress,bool noJs,string clients,GuestExtractor.Use use,bool forceSavedAuth=false){
            var args=MetadataArguments(embedded,noJs,clients,forceSavedAuth);
            args.AddRange(new[]{"--",url});
            var clock=Stopwatch.StartNew();
            RunResult result;
            if(RawExtractorOverride!=null){
                result=await RawExtractorOverride(url,embedded,noJs,args,use,ct);
                if(result.Code!=0)throw new InvalidOperationException(FailureMessage(result));
            }else{
                result=await GuestExtractor.Shared.TryExtract(args,use,ct,noJs?12:240,trace);
                if(result==null)result=await Execute(args,ct,noJs?12:240,true,progress);
                else{
                    if(trace!=null)trace.Event("extractor worker returned; code="+result.Code+"; elapsed="+clock.Elapsed.TotalSeconds.ToString("0.000",System.Globalization.CultureInfo.InvariantCulture)+" s");
                    if(result.Code!=0)throw new InvalidOperationException(FailureMessage(result));
                }
            }
            if(trace!=null)trace.Event("metadata parsing started");
            var root=Json.Object(result.Output);
            ct.ThrowIfCancellationRequested();
            if(Json.Str(root,"live_status")=="is_upcoming")throw new InvalidOperationException(L.T("This live stream has not started yet."));
            if(trace!=null)trace.Event("metadata parsing complete");
            string err=result.Error??"";
            bool challengeFailed=err.IndexOf("challenge solving failed",StringComparison.OrdinalIgnoreCase)>=0
                || err.IndexOf("Signature solving failed",StringComparison.OrdinalIgnoreCase)>=0
                || err.IndexOf("[jsc] Error solving",StringComparison.OrdinalIgnoreCase)>=0;
            bool accountOnly=IsAccountOnlyGate(err);
            bool authRequired=accountOnly || IsAuthGateError(err);
            string authReason=ExtractAuthReason(err);
            return new ExtractedFormats(root,Encoding.UTF8.GetByteCount(result.Output),challengeFailed,authRequired,accountOnly,authReason){UnavailableReason=ExtractUnavailableReason(err,Json.Str(root,"id"))};
        }

        // Returns the final path reported by yt-dlp, or "" if it reported none.
        public async Task<string> Download(string url,string kind,CancellationToken ct,Action<string> progress,DownloadSelection selection=null) {
            Directory.CreateDirectory(settings.DownloadFolder);
            var a=Common(settings.AuthMedia); a.AddRange(Rules.DownloadArgs(settings,kind,selection)); a.Add("--"); a.Add(Rules.YouTubeUrl(url));
            var result=await Execute(a,ct,86400,false,progress==null?null:new Action<string>(raw=>progress(DownloadFiles.WithoutReport(raw))));
            return DownloadFiles.Reported(result.Output);
        }
        // A separate run after the video: yt-dlp drops the whole download when a subtitle in it fails.
        public async Task DownloadSubtitles(string url,string key,string video,CancellationToken ct,Action<string> progress) {
            if(video.Length==0)throw new FileNotFoundException(L.T("The name of the video file is not known."));
            string target=DownloadFiles.SubtitlePath(video,key);
            if(File.Exists(target))return;
            string temp=Path.Combine(Path.GetTempPath(),"LowTube-subtitles-"+Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(temp);
            try{
                var a=Common(settings.AuthMedia);a.AddRange(DownloadFiles.SubtitleArgs(key,temp));a.Add("--");a.Add(Rules.YouTubeUrl(url));
                await Execute(a,ct,240,false,progress);
                string file=Directory.GetFiles(temp,"*.srt").FirstOrDefault(x=>new FileInfo(x).Length>0);
                if(file==null)throw new InvalidOperationException(L.T("YouTube did not provide them."));
                File.Move(file,target);
            }finally{try{Directory.Delete(temp,true);}catch(IOException){}catch(UnauthorizedAccessException){}}
        }
        public async Task<LocalChannel> ResolveChannel(string input,CancellationToken ct,Action<string> progress) {
            return await Catalogue(false).ResolveChannel(input,ct,progress);
        }
        internal Task<VideoDetails> VideoDetails(string url,CancellationToken ct){return Catalogue(settings.Auth!="none" && settings.AuthMedia).Details(url,L.Language,ct);}
        internal Task<CommentPage> VideoComments(string id,string continuation,CancellationToken ct){return Catalogue(settings.Auth!="none" && settings.AuthMedia).Comments(id,continuation,L.Language,ct);}
        public Task<Dictionary<string,object>> VideoMetadata(string url,CancellationToken ct,Action<string> progress){return Catalogue(settings.Auth!="none" && settings.AuthMedia).Metadata(url,ct,progress);}
    }
}
