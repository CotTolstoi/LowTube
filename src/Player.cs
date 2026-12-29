using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Pipes;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading.Tasks;
using System.Threading;
using System.Collections;
using System.Globalization;

namespace LowTube {
    // Windows job object owns child processes, including ffmpeg and the JS runtime.
    public sealed class ProcessJob : IDisposable {
        IntPtr handle;
        [StructLayout(LayoutKind.Sequential)] struct Basic {
            public long PerProcessUserTimeLimit,PerJobUserTimeLimit;
            public uint LimitFlags;
            public UIntPtr MinimumWorkingSetSize,MaximumWorkingSetSize;
            public uint ActiveProcessLimit;
            public UIntPtr Affinity;
            public uint PriorityClass,SchedulingClass;
        }
        [StructLayout(LayoutKind.Sequential)] struct Io {
            public ulong ReadOperationCount,WriteOperationCount,OtherOperationCount,ReadTransferCount,WriteTransferCount,OtherTransferCount;
        }
        [StructLayout(LayoutKind.Sequential)] struct Extended {
            public Basic BasicLimitInformation; public Io IoInfo;
            public UIntPtr ProcessMemoryLimit,JobMemoryLimit,PeakProcessMemoryUsed,PeakJobMemoryUsed;
        }
        [DllImport("kernel32.dll",CharSet=CharSet.Unicode)] static extern IntPtr CreateJobObject(IntPtr attributes,string name);
        [DllImport("kernel32.dll")] static extern bool SetInformationJobObject(IntPtr job,int info,IntPtr data,uint length);
        [DllImport("kernel32.dll")] static extern bool AssignProcessToJobObject(IntPtr job,IntPtr process);
        [DllImport("kernel32.dll")] static extern bool TerminateJobObject(IntPtr job,uint code);
        [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr handle);
        public ProcessJob() {
            if(Environment.OSVersion.Platform!=PlatformID.Win32NT) return;
            handle=CreateJobObject(IntPtr.Zero,null);
            if(handle==IntPtr.Zero) throw new InvalidOperationException(L.T("Windows could not create a process group."));
            var info=new Extended(); info.BasicLimitInformation.LimitFlags=0x2000;
            int size=Marshal.SizeOf(typeof(Extended)); IntPtr ptr=Marshal.AllocHGlobal(size);
            try { Marshal.StructureToPtr(info,ptr,false); if(!SetInformationJobObject(handle,9,ptr,(uint)size)) { Dispose(); throw new InvalidOperationException(L.T("Could not configure the Windows process group.")); } }
            finally { Marshal.FreeHGlobal(ptr); }
        }
        public void Attach(Process p) {
            if(p.HasExited) return;
            if(handle!=IntPtr.Zero && !AssignProcessToJobObject(handle,p.Handle)) {
                if(p.HasExited) return;
                try { p.Kill(); } catch(InvalidOperationException) {}
                throw new InvalidOperationException(L.T("Could not attach to the Windows process group. Run LowTube outside a sandbox or another launcher."));
            }
        }
        [DllImport("kernel32.dll",SetLastError=true)] static extern bool QueryInformationJobObject(IntPtr job,int info,IntPtr data,uint length,out uint returned);
        public int[] MemberProcessIds(){
            if(handle==IntPtr.Zero)return null;
            for(int capacity=32;capacity<=4096;capacity*=2){
                int size=8+capacity*IntPtr.Size;IntPtr data=Marshal.AllocHGlobal(size);
                try{
                    uint returned;bool ok=QueryInformationJobObject(handle,3,data,(uint)size,out returned);
                    if(!ok){if(Marshal.GetLastWin32Error()==234)continue;return null;}
                    int assigned=Marshal.ReadInt32(data,0),count=Marshal.ReadInt32(data,4);
                    if(assigned>count)continue;
                    if(count<0 || count>capacity)return null;
                    var ids=new int[count];for(int i=0;i<count;i++)ids[i]=checked((int)Marshal.ReadIntPtr(data,8+i*IntPtr.Size).ToInt64());return ids;
                }finally{Marshal.FreeHGlobal(data);}
            }
            return null;
        }
        public void Kill() { if(handle!=IntPtr.Zero) TerminateJobObject(handle,1); }
        public void Dispose() { if(handle!=IntPtr.Zero) { CloseHandle(handle); handle=IntPtr.Zero; } }
    }
    public class Media {
        public string VideoUrl="", AudioUrl="", Title="", TlsCaFile="";
        public string SubtitleUrl="", SubtitleLanguage="", SubtitleLabel="";
        public bool IsLive, MissingCdnCa;
        public Dictionary<string,object> Headers=new Dictionary<string,object>();
        public List<ChapterEntry> Chapters=new List<ChapterEntry>();
        public List<SubtitleTrack> SubtitleTracks=new List<SubtitleTrack>();
        public List<AudioTrackOption> AudioTracks=new List<AudioTrackOption>();
        static string StreamUrl(string url) {
            Uri u;
            if(!Uri.TryCreate(url,UriKind.Absolute,out u) || (u.Scheme!="https" && u.Scheme!="http") || !String.IsNullOrEmpty(u.UserInfo))
                throw new InvalidDataException(L.T("YouTube did not return a usable HTTP stream. Update yt-dlp."));
            return url;
        }
        public static string PlayerUrl(string url,string protocol,bool live,bool certAvailable) {
            url=StreamUrl(url);var uri=new Uri(url);
            // Use FFmpeg's bounded HTTP requests only for direct YouTube CDN files.
            // Manifests and live streams retain their normal protocol handling.
            if(certAvailable && !live && (protocol=="http" || protocol=="https") && uri.Host.EndsWith(".googlevideo.com",StringComparison.OrdinalIgnoreCase) && uri.AbsolutePath.Equals("/videoplayback",StringComparison.Ordinal))return "lavf://"+url;
            return url;
        }
        public static Media From(Dictionary<string,object> root,bool audio) {
            return From(root,audio,null);
        }
        public static Media From(Dictionary<string,object> root,bool audio,Settings settings) {
            var m=new Media { Title=Json.Str(root,"title","LowTube"),IsLive=Json.Str(root,"live_status")=="is_live" || Json.Str(root,"is_live").Equals("True",StringComparison.OrdinalIgnoreCase) };
            string ca=ExtractorRuntime.CaFile();bool certAvailable=ca.Length!=0;
            var headers=new Dictionary<string,object>(StringComparer.OrdinalIgnoreCase);
            foreach(var header in InnerTubeJson.Map(InnerTubeJson.At(root,"http_headers")))headers[header.Key]=header.Value;
            m.Headers=headers;
            var streams=Json.Items(root,"requested_formats").ToList();
            if(streams.Count==0) streams.Add(root);
            foreach(var stream in streams) {
                string url=Json.Str(stream,"url"); if(url.Length==0) continue;
                bool hasVideo=FormatPicker.Video(stream),hasAudio=FormatPicker.Audio(stream);
                string protocol=Json.Str(stream,"protocol");
                if(audio?hasAudio:hasVideo){
                    m.VideoUrl=PlayerUrl(url,protocol,m.IsLive,certAvailable);
                    m.MissingCdnCa|=!certAvailable && PlayerUrl(url,protocol,m.IsLive,true).StartsWith("lavf://",StringComparison.Ordinal);
                    foreach(var header in InnerTubeJson.Map(InnerTubeJson.At(stream,"http_headers")))headers[header.Key]=header.Value;
                    if(audio)break;
                }else if(!audio && hasAudio){
                    m.AudioUrl=PlayerUrl(url,protocol,m.IsLive,certAvailable);
                    m.MissingCdnCa|=!certAvailable && PlayerUrl(url,protocol,m.IsLive,true).StartsWith("lavf://",StringComparison.Ordinal);
                }
            }
            if(m.VideoUrl.Length==0) throw new InvalidDataException(audio?L.T("A separate audio stream is unavailable."):L.T("No video stream matches these settings. Check available formats or disable H.264 only. "));
            List<SubtitleTrack> subTracks;
            List<AudioTrackOption> audioTracks;
            TrackSelection.FromRoot(root,out subTracks,out audioTracks);
            m.SubtitleTracks=subTracks;
            m.AudioTracks=audioTracks;
            if(!audio && settings!=null){
                var pickedSub=TrackSelection.SelectSubtitle(subTracks,settings.SubtitleLanguage);
                if(pickedSub!=null){
                    m.SubtitleUrl=pickedSub.Url;
                    m.SubtitleLanguage=pickedSub.Language;
                    m.SubtitleLabel=pickedSub.Label;
                }
            }
            if(m.VideoUrl.StartsWith("lavf://",StringComparison.Ordinal) || m.AudioUrl.StartsWith("lavf://",StringComparison.Ordinal) || m.SubtitleUrl.Length>0)m.TlsCaFile=ca;
            object rawChapters;
            if(!audio && root.TryGetValue("chapters",out rawChapters))
                m.Chapters=LowTube.Chapters.FromYtDlp(rawChapters,LowTube.Chapters.ReadDuration(root));
            return m;
        }
    }
    // mpv centres a window of another shape on the previous one and keeps it on the screen, so a portrait
    // video would move the window for good. This remembers one place for each shape until the user moves or
    // resizes the window. Rectangles are client areas; an empty one means full screen, maximized or minimized.
    // Tells a size that the user gave to the player window from one that mpv chose for a video.
    // The next video is fitted into the saved size, so it has to be the size the window really has.
    public sealed class WindowSizeWatch {
        System.Drawing.Size seen;
        public void Forget(){seen=System.Drawing.Size.Empty;}
        public void Fitted(System.Drawing.Size size){seen=Player.HasUsableWindowSize(size.Width,size.Height)?size:System.Drawing.Size.Empty;}
        public bool Resized(System.Drawing.Size size,Settings settings){
            if(!Player.HasUsableWindowSize(size.Width,size.Height))return false;
            if(seen.IsEmpty){seen=size;return false;}
            if(Math.Abs(size.Width-seen.Width)<=2 && Math.Abs(size.Height-seen.Height)<=2)return false; // rounding by mpv
            seen=size;
            if(size.Width==settings.PlayerWindowWidth && size.Height==settings.PlayerWindowHeight)return false;
            settings.PlayerWindowWidth=size.Width;settings.PlayerWindowHeight=size.Height;return true;
        }
    }
    public sealed class WindowPlace {
        readonly List<System.Drawing.Rectangle> places=new List<System.Drawing.Rectangle>();
        System.Drawing.Rectangle last,seen;bool pending;
        public bool Pending {get{lock(places)return pending;}}
        void Chosen(System.Drawing.Rectangle now){places.Clear();places.Add(now);last=now;pending=false;}
        // A file opens. Another size may already belong to the next video: the event can arrive late.
        public void Opening(System.Drawing.Rectangle now){lock(places)if(!now.IsEmpty && now!=last && now.Size==last.Size)Chosen(now);}
        // Called every second while a video plays. A new size counts only when it is seen twice: until its
        // event arrives, it can belong to the next video.
        public void Idle(System.Drawing.Rectangle now){lock(places){if(!now.IsEmpty && now!=last && (now.Size==last.Size || now==seen))Chosen(now);seen=now;}}
        // The window has the shape of its video. Returns where to move it, or an empty rectangle.
        public System.Drawing.Rectangle Shown(System.Drawing.Rectangle now){lock(places){
            if(now.IsEmpty){pending=true;return now;}
            if(!pending && now.Size==last.Size){if(now!=last)Chosen(now);return System.Drawing.Rectangle.Empty;}
            pending=false;var known=places.FirstOrDefault(x=>Math.Abs(x.Width-now.Width)<=2 && Math.Abs(x.Height-now.Height)<=2);
            if(known.IsEmpty){places.Add(now);last=now;return System.Drawing.Rectangle.Empty;}
            // mpv keeps the horizontal centre. Another centre is a move by the user that nobody saw, for example
            // right before full screen.
            Func<System.Drawing.Rectangle,int> centre=x=>x.X*2+x.Width;
            if(Math.Abs(centre(now)-centre(last))>8 && Math.Abs(centre(now)-centre(known))>8){Chosen(now);return System.Drawing.Rectangle.Empty;}
            last=new System.Drawing.Rectangle(known.Location,now.Size);return last==now?System.Drawing.Rectangle.Empty:last;
        }}
    }
    public sealed class Player : IDisposable {
        readonly object lifecycle=new object();
        readonly PlaybackTrace playbackLog=new PlaybackTrace();
        Process process;
        ProcessJob job;
        string pipe;
        NamedPipeClientStream events;
        volatile PlayerIpc ipc;
        public event Action SettingsRequested;
        public event Action<string,string> QuickSettingRequested;
        public event Action<string,bool> PlaybackEnded;
        public event Action<Dictionary<string,object>> Progress;
        public event Action<string,string> PlaybackFailed;
        public event Action<string> PreparedStarted;
        public event Action<string> PreparedDropped;
        public event Action NextRequested;
        public event Action Stopped;
        string nextOwner,nextTicket;
        string activeChaptersFile,nextChaptersFile;
        TaskCompletionSource<bool> staged,cancelledNext;
        string cancellingTicket,manualNextTicket;
        TaskCompletionSource<bool> manualNext;
        public bool HasPrepared(string owner){return nextOwner==owner && nextTicket!=null;}
        readonly SemaphoreSlim gate=new SemaphoreSlim(1,1);
        const int PrewarmRestartLimit=3;
        static readonly TimeSpan PrewarmFailureWindow=TimeSpan.FromMinutes(5);
        readonly Queue<DateTime> prewarmFailures=new Queue<DateTime>();
        DateTime prewarmRetryAt;
        Task warmTask;
        string warmKey;
        CancellationTokenSource warmCancel;
        internal Func<Settings,Action<string>,CancellationToken,Task> prewarmPrepare;
        internal Func<bool> prewarmCanPrepare;
        internal Func<bool> prewarmIsAlive;
        internal Func<DateTime> prewarmClock;
        string session,activeRenderer,replacingSession,activeEntry;
        bool playing;
        volatile bool disposed;
        int stopGeneration;
        StartupTrace.Attempt activeTrace;
        Stopwatch mediaClock;
        bool loadObserved,playbackObserved,awaitingEntry,loadPaused;
        bool nextNeedsAudio, preparedOpening, preparedNeedsAudio, preparedAudioVerified, fullscreen;
        readonly WindowSizeWatch sizeWatch=new WindowSizeWatch();
        string appliedAutofit;
        bool windowSizeReady,applyingAutofit;
        WindowPlace place=new WindowPlace();IntPtr placeWindow;
        bool seekReloading;
        int diagnosticLines;
        TaskCompletionSource<bool> ready,loaded;
        public string Session { get { return session; } }
        public bool Running {get{return playing && Alive;}}
        // mpv keeps the video window after a stream has ended or failed, until the host opens another one or closes it.
        volatile bool windowHeld;
        public bool WindowHeld {get{return windowHeld && !playing && Alive;}}

        public bool Alive { get { try { var p=process; return p!=null && !p.HasExited; } catch(InvalidOperationException) { return false; } } }
        public static List<string> BuildArgs(Settings s,Media m,bool audio,string pipe,double position=0,bool paused=false,double volume=100,double speed=1) {
            if(!Rules.Decoders.Contains(s.Decoder) || !Rules.Renderers.Contains(s.Renderer)) throw new ArgumentException(L.T("Unsupported decoder or renderer."));
            string effectiveRenderer=Rules.CompatibleRenderer(s.Decoder,s.Renderer);
            // mpv expands ${...} and $$ in --title, but not in the media title: untrusted text goes only there.
            var a=new List<string>{"--no-config","--load-scripts=no","--ytdl=no","--force-window="+(audio?"no":"yes"),"--keep-open=no","--input-ipc-server="+pipe,
                "--title=LowTube — ${media-title}","--force-media-title="+m.Title,"--cache=yes","--cache-secs="+Rules.CacheSeconds(s),"--demuxer-max-bytes="+Rules.CacheMiB(s)+"MiB","--demuxer-max-back-bytes="+Rules.BackCacheMiB(s)+"MiB","--demuxer-donate-buffer=no","--cache-on-disk=no",
                "--cache-pause=yes","--cache-pause-initial=yes","--cache-pause-wait="+Rules.StartCacheSeconds(s),"--initial-audio-sync=yes","--stream-lavf-o=request_size=8388608,short_seek_size=8388608",
                "--hwdec="+(audio?"no":s.Decoder),"--msg-level=all=warn"};
            a.AddRange(PlayerTuning.Arguments(s));
            a.Add("--af="+AudioEqualizer.Filter(s.Equalizer));
            if(audio) a.AddRange(new[]{"--vid=no","--audio-display=no","--vo=null"});
            else {
                a.Add("--ontop="+(s.PlayerOnTop?"yes":"no"));
                a.Add("--border="+(s.PlayerBorderless?"no":"yes"));
                a.Add("--osc=no");
                a.Add("--sub-auto=no");
                a.Add("--script="+Path.Combine(Paths.Root,"player","lowtube_osc.lua"));
                a.Add("--script="+Path.Combine(Paths.Root,"player","lowtube.lua"));
                a.Add("--script-opts=lowtube-safe_seek="+(s.SafeSeeking?"yes":"no")+",lowtube-language="+L.Language+",osc-idlescreen=no");
                a.Add("--hr-seek="+(s.SafeSeeking?"yes":"default"));
                a.AddRange(new[]{"--vo=gpu","--gpu-context="+(effectiveRenderer=="opengl"?"win":"d3d11"),"--autofit="+SavedAutofit(s),"--autofit-smaller="+SmallestFit(SavedAutofit(s)),"--autofit-larger=95%x95%","--auto-window-resize=yes","--keepaspect-window=yes"});
                if(effectiveRenderer=="d3d11") a.Add("--d3d11-flip="+(s.D3D11Flip?"yes":"no"));
            }
            if(!audio && m.AudioUrl.Length>0) a.Add("--audio-file="+m.AudioUrl);
            if(m.TlsCaFile.Length>0){a.Add("--tls-verify=yes");a.Add("--tls-ca-file="+m.TlsCaFile);}
            // YouTube CDN generally needs UA and Referer; never forward account cookies to mpv.
            string ua=Json.Str(m.Headers,"User-Agent"),referer=Json.Str(m.Headers,"Referer");
            if(ua.Length>0 && !ua.Contains("\r") && !ua.Contains("\n")) a.Add("--user-agent="+ua);
            if(referer.Length>0 && !referer.Contains("\r") && !referer.Contains("\n")) a.Add("--referrer="+referer);
            if(Double.IsNaN(position) || Double.IsInfinity(position) || position<0)position=0;
            if(Double.IsNaN(volume) || Double.IsInfinity(volume))volume=100;
            if(Double.IsNaN(speed) || Double.IsInfinity(speed))speed=1;
            if(position>0)a.Add("--start="+position.ToString("0.###",CultureInfo.InvariantCulture));
            a.Add("--pause="+(paused?"yes":"no"));a.Add("--volume="+Math.Max(0,Math.Min(130,volume)).ToString("0.###",CultureInfo.InvariantCulture));
            a.Add("--speed="+Math.Max(0.25,Math.Min(2,speed)).ToString("0.###",CultureInfo.InvariantCulture));
            a.Add("--"); a.Add(m.VideoUrl); return a;
        }
        bool IsPrewarmAlive(){
            var check=prewarmIsAlive;
            return check!=null?check():Alive;
        }
        DateTime PrewarmNow(){
            var clock=prewarmClock;
            return clock!=null?clock():DateTime.UtcNow;
        }
        static bool DefaultCanPrepare(){
            return Paths.FindTool("mpv")!=null &&
                File.Exists(Path.Combine(Paths.Root,"player","lowtube.lua")) &&
                File.Exists(Path.Combine(Paths.Root,"player","lowtube_osc.lua"));
        }
        bool CanPrewarm(){
            var check=prewarmCanPrepare;
            return check!=null?check():DefaultCanPrepare();
        }
        void RecordPrewarmFailure(string reason){
            int count;
            lock(lifecycle){
                if(disposed)return;
                DateTime now=PrewarmNow();
                while(prewarmFailures.Count>0 && now-prewarmFailures.Peek()>=PrewarmFailureWindow)
                    prewarmFailures.Dequeue();
                prewarmFailures.Enqueue(now);
                count=prewarmFailures.Count;
                prewarmRetryAt=count>=PrewarmRestartLimit
                    ?prewarmFailures.Peek().Add(PrewarmFailureWindow)
                    :now.AddSeconds(1<<count);
            }
            StartupTrace.Mark("mpv pre-warm "+reason+(count>=PrewarmRestartLimit?"; restart cap reached":"; restart backoff"));
        }
        void CancelWarmup(){
            CancellationTokenSource cts;
            lock(lifecycle)cts=warmCancel;
            if(cts!=null){try{cts.Cancel();}catch(ObjectDisposedException){}}
        }
        void CancelMismatchedWarmup(string requestedKey){
            CancellationTokenSource cts=null;
            lock(lifecycle){
                if(warmTask!=null && !warmTask.IsCompleted && warmKey!=requestedKey)
                    cts=warmCancel;
            }
            if(cts!=null){try{cts.Cancel();}catch(ObjectDisposedException){}}
        }
        Task RunPrepare(Settings s,Action<string> progress,CancellationToken ct){
            var custom=prewarmPrepare;
            return custom!=null?custom(s,progress,ct):PrepareCore(s,progress,ct);
        }
        internal bool Maintain(Settings s,Action<string> progress){
            if(s==null || disposed || !CanPrewarm())return false;
            string requestedKey=PlayerTuning.ProcessKey(s);
            CancellationTokenSource stale=null;
            bool busy=false;
            lock(lifecycle){
                if(disposed || playing || session!=null || replacingSession!=null || nextTicket!=null)return false;
                if(warmTask!=null && !warmTask.IsCompleted){
                    busy=true;
                    if(warmKey!=requestedKey)stale=warmCancel;
                }
            }
            if(stale!=null){try{stale.Cancel();}catch(ObjectDisposedException){}}
            if(busy)return false;
            if(!gate.Wait(0))return false;
            bool started=false;
            bool recycle=false;
            CancellationTokenSource cts=null;
            try{
                DateTime now=PrewarmNow();
                lock(lifecycle){
                    if(disposed || playing || session!=null || replacingSession!=null || nextTicket!=null)return false;
                    if(warmTask!=null && !warmTask.IsCompleted)return false;
                    if(IsPrewarmAlive()){
                        if(activeRenderer==requestedKey)return false;
                        if(now<prewarmRetryAt)return false;
                        recycle=true;
                    }else{
                        if(now<prewarmRetryAt)return false;
                    }
                }
                if(recycle){
                    StartupTrace.Mark("mpv idle recycle: renderer key changed");
                    Shutdown();
                }
                lock(lifecycle){
                    if(disposed || playing || session!=null || replacingSession!=null || nextTicket!=null)return false;
                    cts=new CancellationTokenSource();
                    warmKey=requestedKey;
                    warmCancel=cts;
                    Action<string> safeProgress=progress??delegate{};
                    var ownCts=cts;
                    warmTask=Task.Run(()=>RunPrewarm(s,requestedKey,safeProgress,ownCts));
                    started=true;
                }
                return true;
            }finally{
                if(!started){
                    if(cts!=null)cts.Dispose();
                    gate.Release();
                }
            }
        }
        async Task RunPrewarm(Settings s,string requestedKey,Action<string> progress,CancellationTokenSource cts){
            try{
                if(disposed || cts.IsCancellationRequested)return;
                StartupTrace.Mark("mpv pre-warm started");
                await RunPrepare(s,progress,cts.Token).ConfigureAwait(false);
                if(!disposed && !cts.IsCancellationRequested)
                    StartupTrace.Mark("mpv pre-warm ready");
            }catch(OperationCanceledException){
                // Intentional cancellation (dispose or ProcessKey change) does not consume restart budget.
            }catch(Exception){
                if(!disposed && !cts.IsCancellationRequested)
                    RecordPrewarmFailure("initialization failed or timed out");
            }finally{
                lock(lifecycle){
                    if(warmCancel==cts){
                        warmTask=null;
                        warmKey=null;
                        warmCancel=null;
                    }
                }
                cts.Dispose();
                gate.Release();
            }
        }
        public async Task Prepare(Settings s,Action<string> progress){
            Action<string> safeProgress=progress??delegate{};
            await gate.WaitAsync();
            try{
                try{await RunPrepare(s,safeProgress,CancellationToken.None);}
                catch(OperationCanceledException){throw;}
                catch(Exception){
                    if(!disposed)RecordPrewarmFailure("initialization failed or timed out");
                    throw;
                }
            }finally{gate.Release();}
        }
        async Task PrepareCore(Settings s,Action<string> progress,CancellationToken ct=default(CancellationToken)){
            if(disposed)throw new ObjectDisposedException("Player");
            ct.ThrowIfCancellationRequested();
            if(Alive && activeRenderer==PlayerTuning.ProcessKey(s)){if(ready!=null)await ready.Task;return;}
            Shutdown();
            Chapters.CleanupDirectory(Chapters.TempDirectory());
            if(!File.Exists(Path.Combine(Paths.Root,"player","lowtube.lua")) || !File.Exists(Path.Combine(Paths.Root,"player","lowtube_osc.lua")))throw new FileNotFoundException(L.T("Missing player script. Extract the complete LowTube archive."));
            pipe="lowtube-"+Guid.NewGuid().ToString("N");string own=pipe;
            var args=BuildArgs(s,new Media{Title="LowTube",VideoUrl="unused"},false,@"\\.\pipe\"+pipe,volume:s.PlayerVolume);
            args.RemoveRange(args.Count-2,2);
            args.RemoveAll(x=>x.StartsWith("--autofit=",StringComparison.Ordinal) || x.StartsWith("--autofit-smaller=",StringComparison.Ordinal));
            NormalizeSavedWindowSize(s);
            appliedAutofit=WindowAutofit(s,IntPtr.Zero);
            args.Add("--autofit="+appliedAutofit);args.Add("--autofit-smaller="+SmallestFit(appliedAutofit));
            args.Add("--mute="+(s.PlayerMuted?"yes":"no"));
            args.RemoveAll(x=>x.StartsWith("--force-window=") || x.StartsWith("--pause="));
            args.AddRange(new[]{"--idle=yes","--force-window=no","--terminal=no","--audio-display=no","--gapless-audio=weak"});
            ready=new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
            var info=new ProcessStartInfo(Paths.Tool("mpv"),Rules.Arguments(args)){UseShellExecute=false,CreateNoWindow=true,RedirectStandardError=true,RedirectStandardOutput=true,StandardErrorEncoding=Encoding.UTF8,StandardOutputEncoding=Encoding.UTF8,WorkingDirectory=Paths.Root};
            var p=new Process{StartInfo=info};var group=new ProcessJob();var clock=Stopwatch.StartNew();
            bool attached=false;
            try{
                ct.ThrowIfCancellationRequested();
                await Task.Run(delegate{
                    ct.ThrowIfCancellationRequested();
                    p.Start();
                    group.Attach(p);
                    lock(lifecycle){
                        if(disposed || pipe!=own || ct.IsCancellationRequested){
                            group.Dispose();
                            try{if(!p.HasExited)p.Kill();}catch(InvalidOperationException){}
                            p.Dispose();
                            throw new OperationCanceledException();
                        }
                        process=p;job=group;attached=true;
                    }
                });
                activeRenderer=PlayerTuning.ProcessKey(s);
                Drain(p.StandardOutput,progress);Drain(p.StandardError,progress);Listen(own,p,clock,progress);
                if(await Task.WhenAny(ready.Task,Task.Delay(90000,ct))!=ready.Task){
                    ct.ThrowIfCancellationRequested();
                    throw new TimeoutException(L.T("mpv did not respond."));
                }
                ct.ThrowIfCancellationRequested();
                await ready.Task;
                ct.ThrowIfCancellationRequested();
                await Task.WhenAll(Command("observe_property",1,"volume"),Command("observe_property",2,"mute"),Command("observe_property",3,"fullscreen"),Command("observe_property",4,"pause"));
            }catch{
                if(!attached){group.Dispose();p.Dispose();}
                else{group.Dispose();Shutdown();}
                throw;
            }
        }
        static Dictionary<string,object> LoadOptions(Settings s,Media media,bool audio,double position,bool paused,double speed){
            var opts=new Dictionary<string,object>();
            foreach(string arg in BuildArgs(s,media,audio,"unused",position,paused,speed:speed)){
                if(!arg.StartsWith("--") || arg.IndexOf('=')<0)continue;
                int eq=arg.IndexOf('=');string key=arg.Substring(2,eq-2);
                if(new[]{"title","force-media-title","cache-secs","demuxer-max-bytes","demuxer-max-back-bytes","cache-pause-wait","hwdec","hr-seek","user-agent","referrer","tls-ca-file","tls-verify","start","pause","speed","af","vd-lavc-threads","scale","cscale","dscale","video-sync","framedrop","deband","interpolation","deinterlace","audio-pitch-correction","d3d11va-zero-copy"}.Contains(key))opts[key]=arg.Substring(eq+1);
            }
            opts["vid"]=audio?"no":"auto";if(!media.IsLive || position>0)opts["start"]=Math.Max(0,position).ToString("0.###",CultureInfo.InvariantCulture);
            return opts;
        }
        public async Task StageNext(Settings s,Media media,bool audio,double position,string owner,string ticket){
            await gate.WaitAsync();try{
                if(!Running || session!=owner)throw new OperationCanceledException();
                if(activeRenderer!=PlayerTuning.ProcessKey(s))throw new InvalidOperationException("Prefetch requires the current rendering context.");
                var options=LoadOptions(s,media,audio,position,false,1);
                // Preserve current user controls at transition; cap the prefetched demuxer.
                options.Remove("pause");options.Remove("speed");
                options["demuxer-max-bytes"]=Math.Min(16,Rules.CacheMiB(s))+"MiB";
                options["demuxer-max-back-bytes"]="0";
                nextNeedsAudio=!audio && media.AudioUrl.Length>0;
                string prevNextChapters=nextChaptersFile;nextChaptersFile=null;Chapters.CleanupFile(prevNextChapters);
                string stagedChapters=audio?"":Chapters.WriteTempFile(Chapters.TempDirectory(),ticket,media.Chapters);
                string stagedSubtitle=audio?"":TrackSelection.ResolveSubtitleUrl(media,s);
                var stagedSubTrack=audio?null:TrackSelection.SelectSubtitle(media.SubtitleTracks,s.SubtitleLanguage);
                string stagedSubLabel=stagedSubTrack!=null?stagedSubTrack.Label:"";
                string stagedSubLang=stagedSubTrack!=null?stagedSubTrack.Language:"";
                nextOwner=owner;nextTicket=ticket;nextChaptersFile=stagedChapters;staged=new TaskCompletionSource<bool>();
                try{
                    await Command("script-message","lowtube-stage",Json.Serializer().Serialize(new{session=ticket,owner=owner,url=media.VideoUrl,audio=media.AudioUrl,subtitle=stagedSubtitle,subtitle_label=stagedSubLabel,subtitle_lang=stagedSubLang,chapters_file=stagedChapters,options=options,cache_mib=Rules.CacheMiB(s),back_mib=Rules.BackCacheMiB(s)}));
                    if(await Task.WhenAny(staged.Task,Task.Delay(5000))!=staged.Task)throw new TimeoutException("Prefetch acknowledgement timed out.");
                    await staged.Task;
                }catch{
                    if(nextChaptersFile==stagedChapters)nextChaptersFile=null;
                    Chapters.CleanupFile(stagedChapters);
                    throw;
                }
            }finally{gate.Release();}
        }
        internal async Task<bool> PlayPreparedNext(string owner,string ticket){
            await gate.WaitAsync();
            try{
                if(Running && session==ticket)return preparedAudioVerified;
                if(!Running || session!=owner || !HasPrepared(owner) || nextTicket!=ticket ||
                    staged==null || staged.Task.Status!=TaskStatus.RanToCompletion)return false;
                manualNextTicket=ticket;
                var completion=new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
                manualNext=completion;
                await Command("script-message","lowtube-play-next",owner,ticket);
                using(var timer=new CancellationTokenSource()){
                    if(await Task.WhenAny(completion.Task,Task.Delay(8000,timer.Token))!=completion.Task)return false;
                    timer.Cancel();
                    return await completion.Task;
                }
            }finally{manualNextTicket=null;manualNext=null;gate.Release();}
        }
        void FinishManualNext(bool opened){
            var completion=manualNext;
            if(completion!=null)completion.TrySetResult(opened);
        }
        // An in-place reload removes the appended entry inside mpv; nothing is prepared any more.
        void DropPrepared(){
            string ticket=nextTicket;if(ticket==null)return;
            nextOwner=null;nextTicket=null;string staleChapters=nextChaptersFile;nextChaptersFile=null;Chapters.CleanupFile(staleChapters);
            if(staged!=null)staged.TrySetException(new IOException("Prefetch unavailable."));
            FinishManualNext(false);
            if(PreparedDropped!=null)PreparedDropped(ticket);
        }
        public async Task CancelNext(){
            FinishManualNext(false);
            if(nextTicket==null)return;
            await gate.WaitAsync();try{
                string ticket=nextTicket;if(ticket==null)return;
                if(Alive){
                    cancellingTicket=ticket;cancelledNext=new TaskCompletionSource<bool>();
                    await Command("script-message","lowtube-cancel-next",ticket);
                    if(await Task.WhenAny(cancelledNext.Task,Task.Delay(5000))!=cancelledNext.Task)throw new TimeoutException("Prefetch cancellation timed out.");
                    await cancelledNext.Task;
                }
                if(nextTicket==ticket){nextOwner=null;nextTicket=null;string staleChapters=nextChaptersFile;nextChaptersFile=null;Chapters.CleanupFile(staleChapters);}
            }finally{cancellingTicket=null;gate.Release();}
        }
        public async Task Start(Settings s,Media media,bool audio,Action<string> onError,double position=0,bool paused=false,double speed=1,StartupTrace.Attempt trace=null,CancellationToken ct=default(CancellationToken)){
            int generation=stopGeneration;bool opening=false;
            string requestedKey=PlayerTuning.ProcessKey(s);
            bool reusingInflight=false;
            lock(lifecycle){reusingInflight=warmTask!=null && !warmTask.IsCompleted && warmKey==requestedKey;}
            CancelMismatchedWarmup(requestedKey);
            await gate.WaitAsync(ct);try{Exception failure=null;try{
                if(generation!=stopGeneration)throw new OperationCanceledException();
                if(trace!=null)trace.Event(reusingInflight?"mpv reuse requested (in-flight pre-warm)":(Alive && activeRenderer==requestedKey?"mpv reuse requested":"mpv process preparation required"));
                CaptureWindowSize(s);
                NormalizeSavedWindowSize(s);if(!audio)windowSettings=s;
                await RunPrepare(s,onError??delegate{},ct);
                if(!audio){
                    await ApplyAutofit(s);
                    // Not options of the file: mpv resets those between files, and a window that is on top
                    // for a moment then stays above the other windows.
                    await Command("set_property","border",!s.PlayerBorderless);
                    await Command("set_property","ontop",s.PlayerOnTop);
                }
                if(trace!=null){trace.Event("mpv IPC ready for this attempt; PID="+process.Id);trace.Event("buffer configuration: target="+Rules.CacheSeconds(s)+" s; initial="+Rules.StartCacheSeconds(s)+" s; cap="+Rules.CacheMiB(s)+" MiB per demuxer");}
                ct.ThrowIfCancellationRequested();
                if(generation!=stopGeneration)throw new OperationCanceledException();
                nextOwner=null;nextTicket=null;if(staged!=null)staged.TrySetCanceled();
                string staleNextChapters=nextChaptersFile;nextChaptersFile=null;Chapters.CleanupFile(staleNextChapters);
                var opts=LoadOptions(s,media,audio,position,paused,speed);
                playbackLog.Begin(s,audio);
                playbackLog.Event("performance: "+PlayerTuning.Signature(s));
                activeTrace=trace;diagnosticLines=0;mediaClock=Stopwatch.StartNew();loadObserved=false;playbackObserved=false;
                string newSubtitle=audio?"":TrackSelection.ResolveSubtitleUrl(media,s);
                var activeSubTrack=audio?null:TrackSelection.SelectSubtitle(media.SubtitleTracks,s.SubtitleLanguage);
                string activeSubLabel=activeSubTrack!=null?activeSubTrack.Label:"";
                string activeSubLang=activeSubTrack!=null?activeSubTrack.Language:"";
                if(trace!=null){
                    if(media.MissingCdnCa)trace.Event("mpv CDN transport=https; reason=ca_missing");
                    else if(media.TlsCaFile.Length!=0)trace.Event("mpv CDN transport=lavf; CA verified path");
                    trace.Event("mpv subtitle="+(newSubtitle.Length>0?"attached (lang="+TrackSelection.SafeLangTag(activeSubLang)+")":"off"));
                    trace.Event("mpv stream load requested; position="+position.ToString("0.###",CultureInfo.InvariantCulture)+"; paused="+paused);
                }
                string nextSession=Guid.NewGuid().ToString("N");
                string oldChapters=activeChaptersFile;
                string newChapters=audio?"":Chapters.WriteTempFile(Chapters.TempDirectory(),nextSession,media.Chapters);
                activeChaptersFile=newChapters;windowHeld=!audio;
                windowSizeReady=false;seekReloading=false;preparedOpening=false;replacingSession=session;loadPaused=paused;loaded=new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);playing=true;session=nextSession;activeEntry=null;awaitingEntry=true;opening=true;
                string payload=Json.Serializer().Serialize(new{session=session,url=media.VideoUrl,audio=media.AudioUrl,subtitle=newSubtitle,subtitle_label=activeSubLabel,subtitle_lang=activeSubLang,chapters_file=newChapters,options=opts,language=s.Language,safe_seek=s.SafeSeeking,debug=PlaybackTrace.Enabled});
                await Command("script-message","lowtube-load",payload);
                using(var waiting=CancellationTokenSource.CreateLinkedTokenSource(ct)){
                    if(await Task.WhenAny(loaded.Task,Task.Delay(60000,waiting.Token))!=loaded.Task){
                        ct.ThrowIfCancellationRequested();
                        throw new TimeoutException(L.T("mpv did not respond."));
                    }
                    waiting.Cancel();
                    await loaded.Task;
                }
                Chapters.CleanupFile(oldChapters);
                ct.ThrowIfCancellationRequested();
                if(!audio && media.AudioUrl.Length>0)await VerifyAudioTrack(trace,ct);
                if(!audio){await FitVideoRounding(session);await SyncMenu(s,false,media.SubtitleTracks,media.AudioTracks,activeSubLang.Length>0?activeSubLang:TrackSelection.Off);await FocusWhenReady(generation);}
                if(generation!=stopGeneration)throw new OperationCanceledException();
            }catch(Exception e){failure=e;}
            if(failure!=null){
                // Finish cleanup under this gate; a delayed async Stop must not stop a later Start.
                // Without a Stop from the user the window stays for the next attempt; the host closes it when there is none.
                if(opening){bool keepWindow=generation==stopGeneration;if(keepWindow)CancelPlayback();await StopCore(keepWindow);}
                System.Runtime.ExceptionServices.ExceptionDispatchInfo.Capture(failure).Throw();
            }}finally{replacingSession=null;gate.Release();}
        }
        async void Listen(string own,Process p,Stopwatch clock,Action<string> progress){
            bool connected=false;
            try{
                // Cold HDD startup can be slow; connect off the UI thread, without a fixed delay.
                while(pipe==own && Alive && clock.Elapsed.TotalSeconds<90){
                    var client=new NamedPipeClientStream(".",own,PipeDirection.InOut,PipeOptions.Asynchronous);events=client;
                    try{await Task.Run(delegate{client.Connect(1200);});}
                    catch(TimeoutException){}
                    if(!client.IsConnected){client.Dispose();await Task.Delay(250);continue;}
                    using(var connection=new PlayerIpc(client))
                    using(var reader=new StreamReader(client,Encoding.UTF8,false,4096,true)){
                        lock(lifecycle){
                            if(pipe!=own)return;
                            ipc=connection;connected=true;
                            if(ready!=null)ready.TrySetResult(true);
                        }
                        StartupTrace.Mark("mpv IPC ready: "+clock.Elapsed.TotalSeconds.ToString("0.0",CultureInfo.InvariantCulture)+" s");
                        string line;
                        while(pipe==own && (line=await reader.ReadLineAsync())!=null){
                            if(pipe!=own)break;
                            if(line.Length>1024*1024)continue;
                            var message=Json.Object(line);
                            if(connection.ReceiveReply(message))continue;
                            string kind=Json.Str(message,"event");
                            if(kind=="property-change"){UpdateProperty(message);continue;}
                            // A quit ends the entire process, including any pending replacement load.
                            // Handle it before entry filtering so it cannot become an IPC recovery failure.
                            if(kind=="end-file" && Json.Str(message,"reason")=="quit"){
                                if(activeTrace!=null)activeTrace.Event("mpv orderly exit; playback cancelled");
                                NativeStopped();continue;
                            }
                            if(kind=="start-file" && session!=null){windowSizeReady=false;place.Opening(WindowBounds());activeEntry=Json.Str(message,"playlist_entry_id");awaitingEntry=false;}
                            // Replacement/Stop events from the previous playlist entry cannot finish a new load.
                            if((kind=="file-loaded" || kind=="playback-restart" || kind=="end-file") && (session==null || awaitingEntry))continue;
                            if(kind=="end-file" && !String.IsNullOrEmpty(activeEntry) && Json.Str(message,"playlist_entry_id").Length>0 && Json.Str(message,"playlist_entry_id")!=activeEntry)continue;
                            if(new[]{"file-loaded","seek","playback-restart","end-file","video-reconfig","audio-reconfig"}.Contains(kind))playbackLog.Event(kind);
                            if(kind=="file-loaded"){
                                loadObserved=true;place.Opening(WindowBounds());if(activeTrace!=null)activeTrace.Event("mpv file-loaded (streams opened)");
                                if(loadPaused && !preparedOpening && loaded!=null)RememberClientSize();
                                if(loadPaused && loaded!=null)loaded.TrySetResult(true);
                                if(preparedOpening){preparedOpening=false;CompletePreparedOpen(session,preparedNeedsAudio);}
                            }
                            if(kind=="playback-restart" && seekReloading){seekReloading=false;FitPreparedWindow(session);}
                            if(kind=="playback-restart" && loadObserved && !playbackObserved){
                                playbackObserved=true;
                                if(loaded==null)FitPreparedWindow(session);
                                if(activeTrace!=null)activeTrace.Event("mpv playback-restart; load-to-ready="+mediaClock.Elapsed.TotalSeconds.ToString("0.000",CultureInfo.InvariantCulture)+" s (mpv readiness, not measured screen frame)");
                                if(loaded!=null)loaded.TrySetResult(true);
                            }
                            if(kind=="end-file"){
                                string reason=Json.Str(message,"reason");
                                if(activeTrace!=null && new[]{"eof","stop","quit","error","redirect"}.Contains(reason))activeTrace.Event("mpv end-file: "+reason+(reason=="stop" && !loadObserved?" (may be previous stream during replacement)":""));
                                if((reason=="error" || reason=="eof" || reason=="stop") && session==manualNextTicket)FinishManualNext(false);
                                if(reason=="error"){playing=false;var failure=StreamOpenException.FromEvent(message);if(activeTrace!=null)activeTrace.Event("mpv stream error: "+failure.Reason);if(loaded!=null)loaded.TrySetException(failure);progress(failure.Message);if(PlaybackFailed!=null)PlaybackFailed(session,failure.Message);}
                                else if(reason=="eof"){
                                    playing=false;
                                    if(loaded!=null && loaded.TrySetException(new StreamOpenException("no audio or video data played")))continue;
                                    if(PlaybackEnded!=null)PlaybackEnded(session,HasPrepared(session));
                                }else if(reason=="stop"){
                                    playing=false;
                                    if(loaded!=null)loaded.TrySetCanceled();
                                }
                            }
                            if(kind=="client-message"){
                                object raw;var args=message.TryGetValue("args",out raw)?raw as object[]:null;
                                if(args!=null && args.Length==2 && Object.Equals(args[0],"lowtube-next-cancelled") && Convert.ToString(args[1])==cancellingTicket && cancelledNext!=null)cancelledNext.TrySetResult(true);
                                if(args!=null && args.Length==2 && Object.Equals(args[0],"lowtube-stage-ready") && Convert.ToString(args[1])==nextTicket && staged!=null)staged.TrySetResult(true);
                                if(args!=null && args.Length==2 && Object.Equals(args[0],"lowtube-stage-error") && Convert.ToString(args[1])==nextTicket && staged!=null)staged.TrySetException(new IOException("Prefetch unavailable."));
                                if(args!=null && args.Length==2 && Object.Equals(args[0],"lowtube-play-next-declined") &&
                                    Object.Equals(args[1],manualNextTicket) && session!=manualNextTicket)FinishManualNext(false);
                                if(args!=null && args.Length==2 && Object.Equals(args[0],"lowtube-next-start") && Convert.ToString(args[1])==nextTicket){
                                    string oldActiveChapters=activeChaptersFile;activeChaptersFile=nextChaptersFile;nextChaptersFile=null;Chapters.CleanupFile(oldActiveChapters);
                                    session=nextTicket;nextOwner=null;nextTicket=null;playing=true;loaded=null;activeTrace=null;loadObserved=false;playbackObserved=false;
                                    preparedNeedsAudio=nextNeedsAudio;preparedAudioVerified=false;preparedOpening=true;
                                }
                                if(args!=null && args.Length==2 && Object.Equals(args[0],"lowtube-progress") && Progress!=null)Progress(Json.Object(Convert.ToString(args[1])));
                                if(args!=null && args.Length==1 && Object.Equals(args[0],"lowtube-debug-mark"))playbackLog.Event("USER MARK F8");
                                if(args!=null && args.Length==2 && Object.Equals(args[0],"lowtube-debug"))playbackLog.Sample(Convert.ToString(args[1],CultureInfo.InvariantCulture),p);
                                if(args!=null && args.Length==2 && Object.Equals(args[0],"lowtube-stopped")){
                                    string stoppedSession=Convert.ToString(args[1]);
                                    if(stoppedSession.Length>0 && (stoppedSession==session || stoppedSession==replacingSession)){
                                        NativeStopped();
                                    }
                                }
                                if(args!=null && args.Length==3 && Object.Equals(args[0],"lowtube-window-size")){
                                    int width,height;if(Int32.TryParse(args[1] as string,out width) && Int32.TryParse(args[2] as string,out height))ResizedWhileOpening(width,height);
                                    continue;
                                }
                                if(args!=null && args.Length==1 && Object.Equals(args[0],"lowtube-closed")){
                                    // The window was closed between two streams, or while the next one was being sent: no session reports the stop.
                                    bool opened=session!=null && (loaded==null || loaded.Task.IsCompleted);
                                    bool between=windowHeld && !opened;windowHeld=false;
                                    if(between){CancelPlayback();if(Stopped!=null)Stopped();}
                                }
                                if(args!=null && args.Length==2 && Object.Equals(args[0],"lowtube-seek-reload") && Object.Equals(args[1],session)){awaitingEntry=true;seekReloading=true;DropPrepared();}
                                if(args!=null && args.Length==2 && Object.Equals(args[0],"lowtube-load-error") && Object.Equals(args[1],session) && loaded!=null)loaded.TrySetException(new StreamOpenException("unknown"));
                                if(args!=null && args.Length==3 && Object.Equals(args[0],"lowtube-quick") && QuickSettingRequested!=null)QuickSettingRequested(Convert.ToString(args[1]),Convert.ToString(args[2]));
                                if(args!=null && args.Length==1 && Object.Equals(args[0],"lowtube-settings") && SettingsRequested!=null)SettingsRequested();
                                if(args!=null && args.Length==1 && Object.Equals(args[0],"lowtube-next-request") && NextRequested!=null)NextRequested();
                            }
                        }
                    }
                    break;
                }
                if(pipe==own && !connected){progress(L.T("mpv controls did not become ready. Check Player diagnostics and the startup report."));await StartupTrace.Save();}
            }catch(IOException){}catch(ObjectDisposedException){}catch(Exception e){if(pipe==own)progress(Rules.Redact(e.Message));}
            if(pipe==own){
                // Windows JSON IPC closes on shutdown without forwarding that event.
                // A normal idle quit has no end-file either. Read its exit status before cleanup.
                bool normalExit=false;
                try{normalExit=await Task.Run(()=>p.WaitForExit(500) && p.ExitCode==0);}catch(InvalidOperationException){}
                if(pipe!=own)return;
                if(normalExit)NativeStopped();
                var failure=new IOException(L.T("mpv did not respond."));bool failed=playing;string failedSession=session;
                if(ready!=null)ready.TrySetException(failure);if(loaded!=null)loaded.TrySetException(failure);
                Shutdown();
                if(!disposed)RecordPrewarmFailure("unexpected exit");
                if(failed && PlaybackFailed!=null)PlaybackFailed(failedSession,failure.Message);
            }
        }
        async void Drain(StreamReader reader,Action<string> onError) {
            try { string line; while((line=await reader.ReadLineAsync())!=null) if(!String.IsNullOrWhiteSpace(line)){string diagnostic=StreamOpenRecovery.Diagnostic(line);var trace=activeTrace;if(diagnostic!=null && trace!=null && Interlocked.Increment(ref diagnosticLines)<=20)trace.Event("mpv diagnostic: "+diagnostic);onError(StreamOpenRecovery.SafeLog(line));} }
            catch(IOException) {} catch(ObjectDisposedException) {}
        }
        public async Task ApplyEqualizer(EqualizerSettings settings){
            await gate.WaitAsync();try{
                if(!Alive)return;
                object old=await Command("get_property","af");
                Exception failure=null;try{await Command("set_property","af",AudioEqualizer.MergeFilters(old,settings));}catch(Exception e){failure=e;}
                if(failure!=null){try{await Command("set_property","af",old);}catch(Exception){}throw failure;}
            }finally{gate.Release();}
        }
        public async Task<object> Command(params object[] command) {
            var connection=ipc;
            if(connection==null || !Alive)throw new InvalidOperationException(L.T("Player is not running."));
            return await connection.Send(command).ConfigureAwait(false);
        }
        // Safe seeking pauses mpv until the frame is ready; only a pause the user asked for counts here.
        public async Task<bool> PausedByUser(){
            var held=Command("get_property","user-data/lowtube-seek-hold");
            var paused=Command("get_property","pause");
            try{if(Object.Equals(await held,true))return false;}
            catch(InvalidOperationException){/* Not set until the first guarded seek. */}
            return Object.Equals(await paused,true);
        }
        public Task SetSubtitle(string ownerSession,SubtitleTrack track){
            string safeUrl=track!=null?TrackSelection.ValidateSubtitleUrl(track.Url,false,false):"";
            string safeLabel=track!=null && safeUrl.Length>0?TrackSelection.SanitizeLabel(track.Label,track.Language):"";
            string safeLang=track!=null && safeUrl.Length>0?TrackSelection.NormalizeLanguageTag(track.Language):"";
            string payload=Json.Serializer().Serialize(new{
                session=ownerSession??"",
                subtitle=safeUrl,
                label=safeLabel,
                lang=safeLang
            });
            return Command("script-message","lowtube-subtitle",payload);
        }
        public Task ApplySponsorSegments(string ownerSession,IEnumerable<SponsorSegment> segments){
            if(String.IsNullOrEmpty(ownerSession) || session!=ownerSession || !Running)
                return Task.FromResult<object>(null);
            return Command("script-message","lowtube-sponsorblock",SponsorBlock.SerializeForPlayer(segments));
        }
        public Task SyncMenu(Settings s,bool busy){
            return SyncMenu(s,busy,null,null,TrackSelection.Off);
        }
        public Task SyncMenu(Settings s,bool busy,IEnumerable<SubtitleTrack> subtitleTracks,IEnumerable<AudioTrackOption> audioTracks,string activeSubtitleLang=TrackSelection.Off){
            string subSetting=TrackSelection.NormalizeSubtitleLanguage(s.SubtitleLanguage);
            string subActive=TrackSelection.NormalizeSubtitleLanguage(activeSubtitleLang);
            string audioLang=TrackSelection.NormalizeAudioLanguage(s.AudioLanguage);
            object[] menuSubs=TrackSelection.ToMenuSubtitleList(subtitleTracks,subActive,s.Language);
            object[] menuAudio=TrackSelection.ToMenuAudioList(audioTracks);
            return Command("script-message","lowtube-menu-state",Json.Serializer().Serialize(new{
                height=s.Height,
                h264=s.H264,
                fps=s.Fps30,
                language=s.Language,
                busy=busy,
                sub=subSetting,
                sub_active=subActive,
                sub_tracks=menuSubs,
                audio_lang=audioLang,
                audio_tracks=menuAudio
            }));
        }
        Task VerifyAudioTrack(StartupTrace.Attempt trace,CancellationToken ct){
            return VerifyAudioTrackWithRetry(()=>Command("get_property","track-list"),trace,ct);
        }
        public static async Task VerifyAudioTrackWithRetry(Func<Task<object>> getTrackList,StartupTrace.Attempt trace,CancellationToken ct,int maxAttempts=4,int delayMs=100){
            int lastAudioCount=0;bool lastAudioSelected=false;
            for(int attempt=1;attempt<=maxAttempts;attempt++){
                ct.ThrowIfCancellationRequested();
                var tracks=await getTrackList() as System.Collections.IEnumerable;
                int audioCount=0;bool audioSelected=false;
                if(tracks!=null){
                    foreach(var entry in tracks.Cast<object>().OfType<Dictionary<string,object>>()){
                        if(Json.Str(entry,"type")!="audio")continue;
                        audioCount++;
                        if(Object.Equals(entry.ContainsKey("selected")?entry["selected"]:null,true))audioSelected=true;
                    }
                }
                lastAudioCount=audioCount;lastAudioSelected=audioSelected;
                if(audioSelected){
                    if(trace!=null)trace.Event("mpv external audio track selected"+(attempt>1?" (attempt "+attempt+")":""));
                    return;
                }
                if(attempt<maxAttempts)await Task.Delay(delayMs,ct).ConfigureAwait(false);
            }
            if(trace!=null){
                trace.Event("mpv track-list summary: audio_tracks="+lastAudioCount+"; audio_selected="+(lastAudioSelected?"true":"false")+"; attempts="+maxAttempts);
                trace.Event("mpv stream error: missing external audio");
            }
            throw new StreamOpenException("missing external audio");
        }
        async void CompletePreparedOpen(string ticket,bool needsAudio){
            bool opened=true;
            try{if(needsAudio)await VerifyAudioTrack(null,CancellationToken.None);}
            catch(Exception){opened=false;}
            if(session!=ticket)return;
            preparedAudioVerified=opened;
            if(ticket==manualNextTicket){FinishManualNext(opened);return;}
            if(PreparedStarted!=null)PreparedStarted(ticket);
            if(!opened && PlaybackFailed!=null)PlaybackFailed(ticket,"missing external audio");
        }
        public event Action<double?,bool?> AudioControlsChanged;
        public event Action<bool> PauseChanged;
        void UpdateProperty(Dictionary<string,object> message){
            object value;message.TryGetValue("data",out value);
            switch(Json.Str(message,"name")){
                case "fullscreen":fullscreen=Object.Equals(value,true);sizeWatch.Forget();if(!fullscreen)LeaveFullscreen();break;
                case "pause":
                    if(value is bool){
                        Action<bool> handler=PauseChanged;
                        if(handler!=null)handler((bool)value);
                    }
                    break;
                case "mute":if(value is bool && AudioControlsChanged!=null)AudioControlsChanged(null,(bool)value);break;
                case "volume":
                    double volume;
                    if(Double.TryParse(Json.Str(message,"data"),NumberStyles.Float,CultureInfo.InvariantCulture,out volume) &&
                        !Double.IsNaN(volume) && !Double.IsInfinity(volume) && AudioControlsChanged!=null)
                        AudioControlsChanged(Math.Max(0,Math.Min(130,volume)),null);
                    break;
            }
        }
        [StructLayout(LayoutKind.Sequential)] struct WindowRect { public int Left,Top,Right,Bottom; }
        [DllImport("user32.dll")]static extern bool GetWindowRect(IntPtr window,out WindowRect rect);
        [DllImport("user32.dll")]static extern bool IsZoomed(IntPtr window);
        [DllImport("user32.dll")]static extern bool IsWindowVisible(IntPtr window);
        IntPtr NormalWindow(){
            var p=process;
            if(p==null || fullscreen)return IntPtr.Zero;
            p.Refresh();var window=p.MainWindowHandle;
            return window!=IntPtr.Zero && IsWindowVisible(window) && !IsIconic(window) && !IsZoomed(window)?window:IntPtr.Zero;
        }
        [DllImport("user32.dll")]static extern bool GetClientRect(IntPtr window,out WindowRect rect);
        static System.Drawing.Size ClientSize(IntPtr window){
            WindowRect rect;
            return window!=IntPtr.Zero && GetClientRect(window,out rect)?new System.Drawing.Size(rect.Right,rect.Bottom):System.Drawing.Size.Empty;
        }
        [DllImport("user32.dll")]static extern bool ClientToScreen(IntPtr window,ref System.Drawing.Point point);
        System.Drawing.Rectangle WindowBounds(){
            var window=NormalWindow();var size=ClientSize(window);var at=System.Drawing.Point.Empty;
            if(size.Width<=0 || size.Height<=0 || !ClientToScreen(window,ref at))return System.Drawing.Rectangle.Empty;
            if(window!=placeWindow){placeWindow=window;place=new WindowPlace();}
            // Leaving full screen is reported before the window becomes smaller.
            var now=new System.Drawing.Rectangle(at,size);return System.Windows.Forms.Screen.FromRectangle(now).Bounds==now?System.Drawing.Rectangle.Empty:now;
        }
        async void LeaveFullscreen(){
            for(int i=0;i<10 && place.Pending && windowSizeReady && !fullscreen;i++){await Task.Delay(50);if(!WindowBounds().IsEmpty){RestorePlace();return;}}
        }
        void RestorePlace(){
            var now=WindowBounds();var to=place.Shown(now);WindowRect outer;var window=NormalWindow();
            if(!to.IsEmpty && System.Windows.Forms.Screen.AllScreens.Any(x=>x.WorkingArea.IntersectsWith(to)) && GetWindowRect(window,out outer))
                SetWindowPos(window,IntPtr.Zero,outer.Left+to.X-now.X,outer.Top+to.Y-now.Y,0,0,0x15);
        }
        void RememberClientSize(){
            sizeWatch.Fitted(ClientSize(NormalWindow()));
            windowSizeReady=true;
        }
        // Win32 mpv rounds the display size of anamorphic sources to integer pixels.
        // Correct small rounding differences around the common display ratios only.
        async Task FitVideoRounding(string owner){
            windowSizeReady=false;
            try{
                if(NormalWindow()==IntPtr.Zero)return;
                object raw=await Command("get_property","video-params/aspect");
                double aspect;
                if(!Double.TryParse(Convert.ToString(raw,CultureInfo.InvariantCulture),NumberStyles.Float,CultureInfo.InvariantCulture,out aspect))return;
                double target=new[]{16.0/9,9.0/16,21.0/9}.FirstOrDefault(r=>Math.Abs(r/aspect-1)<0.002);
                if(target==0 || session!=owner)return;
                var window=NormalWindow();
                var size=ClientSize(window);
                int w=size.Width,h=size.Height;
                // Match the saved bounds as mpv would, using the display ratio before rounding.
                var bound=appliedAutofit==null?new string[0]:appliedAutofit.Split('x');
                int bw,bh;
                if(bound.Length==2 && Int32.TryParse(bound[0],out bw) && Int32.TryParse(bound[1],out bh)){
                    w=Math.Min(bw,(int)Math.Round(bh*target));
                    h=Math.Min(bh,(int)Math.Round(bw/target));
                }
                WindowRect outer;
                if(w>0 && h>0 && Math.Abs(w-size.Width)<=2 && Math.Abs(h-size.Height)<=2 &&
                    (w!=size.Width || h!=size.Height) && GetWindowRect(window,out outer))
                    SetWindowPos(window,IntPtr.Zero,0,0,outer.Right-outer.Left+w-size.Width,outer.Bottom-outer.Top+h-size.Height,0x16);
            }catch(InvalidOperationException){}catch(IOException){}catch(TimeoutException){}catch(OperationCanceledException){}
            finally{if(session==owner){RestorePlace();RememberClientSize();}}
        }
        async void FitPreparedWindow(string owner){await FitVideoRounding(owner);}
        public const int MinWindowWidth=480,MinWindowHeight=270;
        // Percent of both sides: a single number limits only the width, and a 4:3 video then became higher than a 16:9 one.
        const string DefaultAutofit="85%x85%";
        // A small wide window is a choice of the user. A narrow upright one comes from a portrait video and is of no use for others.
        public static bool HasUsableWindowSize(int width,int height){return width>=MinWindowWidth && height>=MinWindowHeight || width>=height && width>=240 && height>=100;}
        // mpv enlarges both sides below this size. The usual shapes, from 1:1 to 21:9, have to stay above it inside the size of the user.
        public static string SmallestFit(string autofit){
            var bound=(autofit??"").Split('x');int w,h;
            if(bound.Length!=2 || !Int32.TryParse(bound[0],out w) || !Int32.TryParse(bound[1],out h))return MinWindowWidth+"x"+MinWindowHeight;
            return Math.Min(MinWindowWidth,Math.Min(w,h)-2)+"x"+Math.Min(MinWindowHeight,Math.Min(h,w*3/7)-2)/2*2; // an even height: lowtube.lua changes it by one
        }
        public static bool NormalizeSavedWindowSize(Settings settings){
            if(settings==null)return false;
            if((settings.PlayerWindowWidth>0 || settings.PlayerWindowHeight>0) && !HasUsableWindowSize(settings.PlayerWindowWidth,settings.PlayerWindowHeight)){
                settings.PlayerWindowWidth=0;settings.PlayerWindowHeight=0;return true;
            }
            return false;
        }
        public static string ResolveAutofit(int savedWidth,int savedHeight,System.Drawing.Size workingArea,int frameWidth,int frameHeight){
            if(!HasUsableWindowSize(savedWidth,savedHeight))return DefaultAutofit;
            int safeFrameW=frameWidth>0 && frameWidth<workingArea.Width/2?frameWidth:0;
            int safeFrameH=frameHeight>0 && frameHeight<workingArea.Height/2?frameHeight:0;
            int maxW=Math.Max(1,workingArea.Width-safeFrameW);
            int maxH=Math.Max(1,workingArea.Height-safeFrameH);
            return Math.Min(savedWidth,maxW)+"x"+Math.Min(savedHeight,maxH);
        }
        static string SavedAutofit(Settings settings){
            return HasUsableWindowSize(settings.PlayerWindowWidth,settings.PlayerWindowHeight)?settings.PlayerWindowWidth+"x"+settings.PlayerWindowHeight:DefaultAutofit;
        }
        public bool CaptureWindowSize(Settings settings){
            try{
                if(!Running || !windowSizeReady || applyingAutofit)return false;
                if(place.Pending)RestorePlace();else place.Idle(WindowBounds());
                return sizeWatch.Resized(ClientSize(NormalWindow()),settings);
            }catch(InvalidOperationException){return false;}
        }
        [StructLayout(LayoutKind.Sequential)] struct GuiThreadInfo { public int Size,Flags; public IntPtr Active,Focus,Capture,MenuOwner,MoveSize,Caret; public WindowRect CaretRect; }
        [DllImport("user32.dll")]static extern uint GetWindowThreadProcessId(IntPtr window,IntPtr process);
        [DllImport("user32.dll")]static extern bool GetGUIThreadInfo(uint thread,ref GuiThreadInfo info);
        // The user still holds an edge or the title bar: the size is not final, and fitting the window now would pull it back.
        public bool WindowBeingDragged(){
            try{
                var window=NormalWindow();var info=new GuiThreadInfo{Size=Marshal.SizeOf(typeof(GuiThreadInfo))};
                return window!=IntPtr.Zero && GetGUIThreadInfo(GetWindowThreadProcessId(window,IntPtr.Zero),ref info) && (info.Flags&2)!=0;
            }catch(InvalidOperationException){return false;}
        }
        static string WindowAutofit(Settings settings,IntPtr window){
            if(!HasUsableWindowSize(settings.PlayerWindowWidth,settings.PlayerWindowHeight))return DefaultAutofit;
            var area=(window==IntPtr.Zero?System.Windows.Forms.Screen.FromPoint(System.Windows.Forms.Cursor.Position):System.Windows.Forms.Screen.FromHandle(window)).WorkingArea;
            var client=ClientSize(window);WindowRect outer;
            int frameWidth=0,frameHeight=0;
            if(!client.IsEmpty && GetWindowRect(window,out outer)){
                frameWidth=Math.Max(0,outer.Right-outer.Left-client.Width);
                frameHeight=Math.Max(0,outer.Bottom-outer.Top-client.Height);
            }
            return ResolveAutofit(settings.PlayerWindowWidth,settings.PlayerWindowHeight,area.Size,frameWidth,frameHeight);
        }
        async Task ApplyAutofit(Settings settings){
            string value=WindowAutofit(settings,NormalWindow());
            if(value==appliedAutofit)return;
            applyingAutofit=true;
            try{
                await Command("set_property","options/autofit-smaller",SmallestFit(value));
                await Command("set_property","options/autofit",value);
                // sizeWatch keeps the size of the user: a resize that goes on after this one has to be noticed.
                appliedAutofit=value;
            }finally{applyingAutofit=false;}
        }
        Settings windowSettings;
        public event Action WindowResized;
        // lowtube.lua reports the size right before mpv sizes the window for the next video. While that video
        // was opening, the window still had the size of the previous one or a new size from the user.
        async void ResizedWhileOpening(int width,int height){
            var settings=windowSettings;
            if(settings==null || !sizeWatch.Resized(new System.Drawing.Size(width,height),settings))return;
            try{await ApplyAutofit(settings);}catch(IOException){}catch(InvalidOperationException){}catch(TimeoutException){}catch(OperationCanceledException){}
            var handler=WindowResized;if(handler!=null)handler();
        }
        public async Task UpdateWindowAutofit(Settings settings){
            await gate.WaitAsync();
            try{if(Running)await ApplyAutofit(settings);}
            finally{gate.Release();}
        }
        [DllImport("user32.dll")]static extern bool ShowWindowAsync(IntPtr window,int command);
        [DllImport("user32.dll")]static extern bool SetWindowPos(IntPtr window,IntPtr after,int x,int y,int width,int height,uint flags);
        [DllImport("user32.dll")]static extern bool IsIconic(IntPtr window);
        [DllImport("user32.dll")]static extern bool AllowSetForegroundWindow(int processId);
        async Task FocusWhenReady(int generation){
            for(int i=0;i<15 && generation==stopGeneration && Running;i++){
                process.Refresh();if(process.MainWindowHandle!=IntPtr.Zero){FocusWindow();return;}await Task.Delay(100);
            }
        }
        [DllImport("user32.dll")]static extern bool SetForegroundWindow(IntPtr window);
        public void FocusWindow(){try{if(Running){process.Refresh();var window=process.MainWindowHandle;if(window!=IntPtr.Zero){AllowSetForegroundWindow(process.Id);if(IsIconic(window))ShowWindowAsync(window,9);else ShowWindowAsync(window,5);SetWindowPos(window,IntPtr.Zero,0,0,0,0,0x43);SetForegroundWindow(window);}}}catch(InvalidOperationException){}catch(DllNotFoundException){}}
        public void RaiseTopmost(){try{if(Running){process.Refresh();var w=process.MainWindowHandle;if(w!=IntPtr.Zero && !IsIconic(w))SetWindowPos(w,new IntPtr(-1),0,0,0,0,0x13);}}catch(InvalidOperationException){}catch(DllNotFoundException){}}
        void CancelPlayback(){
            if(playing && activeTrace!=null)activeTrace.Event("stop requested");
            Interlocked.Increment(ref stopGeneration);playing=false;session=null;replacingSession=null;nextOwner=null;nextTicket=null;if(staged!=null)staged.TrySetCanceled();
            if(loaded!=null)loaded.TrySetCanceled();
            FinishManualNext(false);
        }
        void NativeStopped(){
            if(session==null && replacingSession==null)return;
            CancelPlayback();if(Stopped!=null)Stopped();
        }
        void ClearChaptersFiles(){
            string active,next;
            lock(lifecycle){active=activeChaptersFile;next=nextChaptersFile;activeChaptersFile=null;nextChaptersFile=null;}
            Chapters.CleanupFile(active);
            Chapters.CleanupFile(next);
        }
        async Task StopCore(bool keepWindow=false){
            if(!keepWindow)windowHeld=false;
            try{if(Alive){if(keepWindow)await Command("script-message","lowtube-stop","keep-window");else await Command("script-message","lowtube-stop");}}catch(Exception){}finally{ClearChaptersFiles();}
        }
        // The script ignores this when a load has already been sent.
        public async void CloseIdleWindow(){
            if(!WindowHeld || !gate.Wait(0))return;
            try{if(WindowHeld){windowHeld=false;await Command("script-message","lowtube-close-window");}}catch(Exception){}finally{gate.Release();}
        }
        public async void Stop(){
            CancelPlayback();int generation=stopGeneration;
            await gate.WaitAsync();try{if(generation==stopGeneration && session==null)await StopCore();}finally{gate.Release();}
        }
        void Shutdown() {
            lock(lifecycle){
            playing=false;pipe=null;windowHeld=false;windowSizeReady=false;sizeWatch.Forget();appliedAutofit=null;fullscreen=false;FinishManualNext(false);var connection=ipc;ipc=null;if(connection!=null)connection.Dispose();if(ready!=null)ready.TrySetCanceled();if(loaded!=null)loaded.TrySetCanceled();if(events!=null){events.Dispose();events=null;}
            if(job!=null) { job.Dispose(); job=null; }
            if(process!=null) { try { if(!process.HasExited) process.Kill(); } catch(InvalidOperationException){} process.Dispose(); process=null; }
        }
            ClearChaptersFiles();
        }
        public void Dispose() { disposed=true;CancelWarmup();Shutdown(); }
    }
}
