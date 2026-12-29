using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace LowTube {
    internal static class ExtractorRuntime {
        internal static string Bundle { get { return Path.Combine(Paths.Root,"tools","yt-dlp"); } }
        internal static string Python { get { return Path.Combine(Bundle,"python","python.exe"); } }
        internal static string WorkerScript {
            get {
                string rootScript=Path.Combine(Paths.Root,"yt-dlp-worker.py");
                return File.Exists(rootScript)?rootScript:Path.Combine(Bundle,"worker.py");
            }
        }
        internal static bool Embedded {
            get { return File.Exists(Python) && File.Exists(Path.Combine(Bundle,"packages","yt_dlp","__main__.py")); }
        }
        // The worker keeps YouTube's player code here in the form its solver needs, at most three versions.
        internal static string PlayerCache { get { return Path.Combine(Paths.Data,"player-cache"); } }
        internal static void ClearPlayerCache() {
            try{if(Directory.Exists(PlayerCache))foreach(string file in Directory.GetFiles(PlayerCache,"*.player"))File.Delete(file);}
            catch(IOException){}catch(UnauthorizedAccessException){}
        }
        internal static string CaFile() {
            foreach(string path in new[]{
                Path.Combine(Bundle,"packages","certifi","cacert.pem"),
                Path.Combine(Bundle,"_internal","certifi","cacert.pem")})
                if(File.Exists(path))return path;
            return "";
        }
        static readonly object gate=new object();
        static int running;
        static TaskCompletionSource<bool> held;
        internal static async Task<RunResult> Run(IEnumerable<string> args,CancellationToken ct,int timeout,bool capture,Action<string> progress,StartupTrace.Attempt trace=null) {
            while(true){
                Task wait;lock(gate){if(held==null){running++;break;}wait=held.Task;}
                await wait; // The folder is being replaced: a matter of a second.
            }
            try{
                bool embedded=Embedded;
                if(trace!=null)trace.Event("yt-dlp transport: "+(embedded?"module CLI":"legacy CLI"));
                return await Runner.Run(embedded?Python:Paths.Tool("yt-dlp"),
                    embedded?new[]{"-I","-B","-m","yt_dlp"}.Concat(args):args,ct,timeout,capture,progress,trace);
            }finally{lock(gate)running--;}
        }
        sealed class Release : IDisposable { public void Dispose(){TaskCompletionSource<bool> done;lock(gate){done=held;held=null;}GuestExtractor.Shared.Resume();if(done!=null)done.TrySetResult(true);} }
        // Nothing runs from the bundle until the result is disposed, so that its folder can be replaced.
        internal static async Task<IDisposable> Hold(CancellationToken ct,int waitMs=20000){
            lock(gate){if(held!=null)throw new InvalidOperationException("The extractor is already held.");held=new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);}
            var release=new Release();
            try{
                await Task.Run(new Action(GuestExtractor.Shared.Pause)).ConfigureAwait(false);
                for(var clock=Stopwatch.StartNew();;){
                    lock(gate)if(running==0)return release;
                    if(clock.ElapsedMilliseconds>waitMs)throw new IOException(L.T("yt-dlp is busy. Wait until the current request ends and try again."));
                    await Task.Delay(100,ct).ConfigureAwait(false);
                }
            }catch{release.Dispose();throw;}
        }
    }

    internal sealed class GuestExtractor {
        internal static readonly GuestExtractor Shared=new GuestExtractor();
        internal enum Use { Cli, Foreground, Prefetch }
        // A slow or busy PC needs far more than Play is willing to wait. The worker goes on warming up for the next video.
        const int StartupMs=45000, PlayWaitMs=4000, PrefetchGraceMs=1750, CancelledRestartMs=2000, RestartLimit=3;
        internal const int PrefetchDeadlineMs=12000;
        const long PrivateLimit=225L*1024*1024;
        readonly object gate=new object();
        readonly Queue<DateTime> failures=new Queue<DateTime>();
        DateTime retryAt, nextRamCheck;
        Session current;
        Active active;
        long nextId;
        bool closed,paused,newFastVisitor,newNodeVisitor;

        sealed class Active {
            internal Session Session;
            internal bool FastPrefetch,Prefetch;
            internal readonly Stopwatch Age=Stopwatch.StartNew();
            internal Task<RunResult> Result;
        }

        internal sealed class Session {
            readonly object gate=new object();
            readonly ProcessJob job=new ProcessJob();
            readonly Process process;
            readonly Action<Session> onExit;
            Stream input;
            StreamReader output;
            readonly Stopwatch age=Stopwatch.StartNew();
            volatile bool stopped;
            bool started,foregroundRequested;
            internal Task<bool> Ready;
            internal bool Stopped { get { return stopped; } }

            internal Session(Action<Session> onExit) : this(onExit,new ProcessStartInfo(ExtractorRuntime.Python,
                Rules.Arguments(new[]{"-I","-B",ExtractorRuntime.WorkerScript})){WorkingDirectory=Paths.Root}){}
            internal Session(Action<Session> onExit,ProcessStartInfo start){
                this.onExit=onExit;
                start.UseShellExecute=false;start.CreateNoWindow=true;
                start.RedirectStandardInput=true;start.RedirectStandardOutput=true;start.RedirectStandardError=true;
                start.StandardOutputEncoding=Encoding.UTF8;start.StandardErrorEncoding=Encoding.UTF8;
                start.EnvironmentVariables["LOWTUBE_PLAYER_CACHE"]=ExtractorRuntime.PlayerCache;
                process=new Process{StartInfo=start};
            }
            internal int StartupRemaining { get { return Math.Max(0,StartupMs-(int)age.ElapsedMilliseconds); } }
            internal async Task<bool> Start(object options) {
                lock(gate) {
                    if(stopped)return false;
                    process.Start();started=true;
                    job.Attach(process);
                    SetPriority(foregroundRequested?ProcessPriorityClass.Normal:ProcessPriorityClass.BelowNormal);
                    process.Exited+=(sender,args)=>Task.Run(()=>onExit(this));
                    process.EnableRaisingEvents=true;
                    input=process.StandardInput.BaseStream;output=process.StandardOutput;
                    process.BeginErrorReadLine();
                }
                return await Transact(options,StartupRemaining,CancellationToken.None).ConfigureAwait(false)=="ready 1";
            }
            // Play no longer waits for this worker: it must not compete with the extraction that replaced it.
            internal void Background() {
                lock(gate){
                    if(stopped || !foregroundRequested)return;
                    foregroundRequested=false;SetPriority(ProcessPriorityClass.BelowNormal);
                }
            }
            void SetPriority(ProcessPriorityClass priority) {
                try{if(started && !process.HasExited)process.PriorityClass=priority;}
                catch(InvalidOperationException){}catch(System.ComponentModel.Win32Exception){}
            }
            internal void Foreground() {
                lock(gate){
                    if(stopped || foregroundRequested)return;
                    foregroundRequested=true;SetPriority(ProcessPriorityClass.Normal);
                    RaiseChildren();
                }
            }
            // Node.js inherited the priority the worker had when it started it, and keeps it for its lifetime.
            void RaiseChildren() {
                foreach(int id in job.MemberProcessIds()??new int[0]){
                    try{
                        using(var child=Process.GetProcessById(id))
                            if(child.PriorityClass==ProcessPriorityClass.BelowNormal)child.PriorityClass=ProcessPriorityClass.Normal;
                    }catch(ArgumentException){}catch(InvalidOperationException){}catch(System.ComponentModel.Win32Exception){}
                }
            }
            internal bool OverMemory() {
                lock(gate){
                    if(stopped || !started || process.HasExited)return false;
                    try{process.Refresh();return process.PrivateMemorySize64>PrivateLimit;}
                    catch(InvalidOperationException){return false;}catch(System.ComponentModel.Win32Exception){return false;}
                }
            }
            static void ObserveFailure(Task task){
                task.ContinueWith(failed=>GC.KeepAlive(failed.Exception),CancellationToken.None,
                    TaskContinuationOptions.OnlyOnFaulted|TaskContinuationOptions.ExecuteSynchronously,TaskScheduler.Default);
            }
            async Task<string> Transact(object value,int timeoutMs,CancellationToken ct){
                Stream stdin;StreamReader stdout;
                lock(gate){
                    if(stopped)throw new IOException("Extractor worker stopped.");
                    stdin=input;stdout=output;
                }
                Task<string> io=Task.Run(async delegate{
                    ct.ThrowIfCancellationRequested();
                    var bytes=Encoding.UTF8.GetBytes(Json.Serializer().Serialize(value)+"\n");
                    await stdin.WriteAsync(bytes,0,bytes.Length,ct).ConfigureAwait(false);
                    await stdin.FlushAsync(ct).ConfigureAwait(false);
                    return await stdout.ReadLineAsync().ConfigureAwait(false);
                });
                try{
                    if(!await Wait(io,timeoutMs,ct).ConfigureAwait(false))
                        throw new TimeoutException("Extractor worker transaction timed out.");
                    return await io.ConfigureAwait(false);
                }catch{
                    ObserveFailure(io);
                    // Windows anonymous-pipe I/O can ignore in-flight cancellation.
                    // Kill the job without holding an I/O lock so its pipe ends close.
                    Stop(false);
                    throw;
                }
            }
            internal async Task<RunResult> Exchange(long id,IEnumerable<string> args,int timeoutMs,CancellationToken ct,bool newVisitor=false) {
                string line=await Transact(new{id=id,args=args.ToArray(),new_visitor=newVisitor},timeoutMs,ct).ConfigureAwait(false);
                if(line==null || line.Length>40*1024*1024)throw new IOException("Invalid extractor response.");
                var data=Json.Object(line);
                if(Rules.Number(data,"id")!=id)throw new IOException("Unexpected extractor response ID.");
                return new RunResult{Code=(int)Rules.Number(data,"code"),Output=Json.Str(data,"output"),Error=Rules.Redact(Json.Str(data,"error"))};
            }
            internal void Stop(bool graceful) {
                lock(gate){
                    if(stopped)return;
                    stopped=true;
                    try{
                        if(started && graceful && Ready!=null && Ready.Status==TaskStatus.RanToCompletion &&
                            Ready.Result && !process.HasExited){
                            try{input.Dispose();}catch(IOException){}
                            process.WaitForExit(250);
                        }
                    } finally {
                        job.Dispose();
                        try{
                            if(started && !process.WaitForExit(500)){
                                // Access is denied while a terminated worker is still exiting on a busy PC.
                                try{process.Kill();}catch(InvalidOperationException){}catch(System.ComponentModel.Win32Exception){}
                                process.WaitForExit(500);
                            }
                        }finally{
                            try{if(input!=null)input.Dispose();}catch(IOException){}
                            finally{
                                try{if(output!=null)output.Dispose();}catch(IOException){}
                                finally{process.Dispose();}
                            }
                        }
                    }
                }
            }
        }

        internal void Maintain(Settings settings) {
            if(!ExtractorRuntime.Embedded || !File.Exists(ExtractorRuntime.WorkerScript) || !File.Exists(JavaScriptRuntime.Executable))return;
            Session recycle=null;
            lock(gate){
                if(closed || paused || DateTime.UtcNow<retryAt)return;
                if(current!=null){
                    if(active==null && current.Ready.Status==TaskStatus.RanToCompletion && current.Ready.Result && DateTime.UtcNow>=nextRamCheck){
                        nextRamCheck=DateTime.UtcNow.AddSeconds(5);
                        if(current.OverMemory()){recycle=current;current=null;}
                    }
                }else{
                    Session value;
                    try{value=new Session(UnexpectedExit);}
                    catch(InvalidOperationException){retryAt=DateTime.UtcNow.AddSeconds(30);return;}
                    current=value;
                    StartupTrace.Mark("extractor worker warm-up started");
                    value.Ready=Task.Run(()=>Warm(value,settings));
                }
            }
            if(recycle!=null){
                StartupTrace.Mark("extractor worker idle recycle: private bytes over 225 MiB");
                Task.Run(()=>recycle.Stop(true));
            }
        }
        // The worker keeps one yt-dlp session, and so one anonymous visitor, for each mode. YouTube refused the links of this one.
        internal void NewVisitor(bool noJs) {
            lock(gate){if(noJs)newFastVisitor=true;else newNodeVisitor=true;}
        }
        internal void PromoteWarmup(StartupTrace.Attempt trace) {
            Session worker;
            lock(gate)worker=current;
            if(worker!=null && !worker.Ready.IsCompleted){
                worker.Foreground();
                trace.Event("extractor worker boosted for Play");
            }
        }
        // Play now waits for a request that began as a prefetch, usually on an already warm worker.
        internal void PromoteJoined() {
            Session worker;
            lock(gate){worker=current;if(active!=null)active.Prefetch=false;}
            if(worker!=null)worker.Foreground();
        }
        async Task<bool> Warm(Session worker,Settings settings) {
            try{
                if(await worker.Start(Backend.GuestWorkerOptions(settings)).ConfigureAwait(false)){
                    StartupTrace.Mark("extractor worker ready");
                    return true;
                }
            }catch(Exception){}
            Retire(worker,"initialization failed or timed out");
            return false;
        }
        void UnexpectedExit(Session worker){
            // Whoever stopped a session retires it with the real reason; its Exited event must not count as a crash.
            if(!worker.Stopped)Retire(worker,"unexpected exit");
        }
        void Retire(Session worker,string reason,bool failed=true) {
            lock(gate){
                if(current!=worker)return;
                current=null;
                active=null;
                var now=DateTime.UtcNow;
                while(failures.Count>0 && (now-failures.Peek()).TotalMinutes>=5)failures.Dequeue();
                if(failed){
                    failures.Enqueue(now);
                    retryAt=failures.Count>=RestartLimit?failures.Peek().AddMinutes(5):now.AddSeconds(1<<failures.Count);
                }else{
                    // Intentional: spare the crash budget, but do not start Python for every card browsed.
                    var pause=now.AddMilliseconds(CancelledRestartMs);
                    if(retryAt<pause)retryAt=pause;
                }
                // Remove the old process before exposing a cold CLI fallback.
                worker.Stop(false);
                StartupTrace.Mark("extractor worker "+reason+(!failed?"; restart after a short pause":failures.Count>=RestartLimit?"; restart cap reached, using module CLI":"; restart backoff"));
            }
        }
        internal async Task<RunResult> TryExtract(IEnumerable<string> args,Use use,CancellationToken ct,int timeoutSeconds,StartupTrace.Attempt trace) {
            if(use==Use.Cli || args.Any(a=>a!=null && a.StartsWith("--cookies",StringComparison.Ordinal)) || !ExtractorRuntime.Embedded || !File.Exists(ExtractorRuntime.WorkerScript))return null;
            bool foreground=use==Use.Foreground;
            bool fast=!args.Contains("--js-runtimes");
            Session worker;
            lock(gate)worker=current;
            if(worker==null){
                if(!foreground)throw new OperationCanceledException();
                return null;
            }
            if(!worker.Ready.IsCompleted && foreground){
                worker.Foreground();
                if(trace!=null)trace.Event("waiting for extractor worker readiness at normal priority");
            }
            if(!foreground && !worker.Ready.IsCompleted)throw new OperationCanceledException();
            if(!await Wait(worker.Ready,Math.Min(PlayWaitMs,worker.StartupRemaining),ct).ConfigureAwait(false)){
                if(!foreground)throw new OperationCanceledException();
                worker.Background();
                if(trace!=null)trace.Event("extractor worker is still starting; using module CLI for this video");
                return null;
            }
            if(!await worker.Ready.ConfigureAwait(false)){
                if(!foreground)throw new OperationCanceledException();
                return null;
            }
            Active previous;
            lock(gate)previous=active;
            if(previous!=null){
                if(!foreground)throw new OperationCanceledException();
                if(previous.FastPrefetch && trace!=null)trace.Event("waiting for active no-JS prefetch; cap=1750 ms");
                if(!previous.FastPrefetch || !await Wait(previous.Result,PrefetchGraceMs,ct).ConfigureAwait(false)){
                    Retire(worker,previous.FastPrefetch?"prefetch wait deadline":"superseded active request",false);
                    if(trace!=null)trace.Event("extractor worker preempted; using module CLI");
                    return null;
                }
            }
            Active request;
            lock(gate){
                ct.ThrowIfCancellationRequested();
                if(worker!=current || (active!=null && !active.Result.IsCompleted)){
                    if(!foreground)throw new OperationCanceledException();
                    return null;
                }
                if(foreground)worker.Foreground();
                request=new Active{Session=worker,FastPrefetch=!foreground && fast,Prefetch=!foreground};
                long id=++nextId;
                if(foreground && trace!=null)trace.Event("yt-dlp transport: worker; "+(fast?"no-js":"node"));
                active=request;
                bool newVisitor=fast?newFastVisitor:newNodeVisitor;
                if(fast)newFastVisitor=false;else newNodeVisitor=false;
                if(newVisitor && trace!=null)trace.Event("extractor worker asks as a new visitor");
                request.Result=Task.Run(()=>Run(request,id,args,newVisitor,timeoutSeconds,ct));
            }
            return await request.Result.ConfigureAwait(false);
        }
        async Task<RunResult> Run(Active request,long id,IEnumerable<string> args,bool newVisitor,int timeoutSeconds,CancellationToken ct) {
            try{return await request.Session.Exchange(id,args,timeoutSeconds*1000,ct,newVisitor).ConfigureAwait(false);}
            catch(OperationCanceledException){
                // The caller's deadline arrives as a plain cancellation, just ahead of our own timeout.
                // A worker silent for nearly that long is stuck, not merely browsed past.
                bool hung=request.Prefetch && request.Age.ElapsedMilliseconds>=PrefetchDeadlineMs-2000;
                Retire(request.Session,hung?"prefetch deadline":"active request cancelled",hung);
                throw;
            }
            catch(Exception){
                Retire(request.Session,"request failed");
                ct.ThrowIfCancellationRequested();
                return null;
            }finally{
                lock(gate){if(active==request)active=null;}
            }
        }
        static async Task<bool> Wait(Task task,int timeout,CancellationToken ct){
            ct.ThrowIfCancellationRequested();
            using(var timer=CancellationTokenSource.CreateLinkedTokenSource(ct)){
                var delay=Task.Delay(timeout,timer.Token);
                bool done=await Task.WhenAny(task,delay).ConfigureAwait(false)==task;
                timer.Cancel();
                ct.ThrowIfCancellationRequested();
                return done;
            }
        }
        internal void Pause() {
            Session worker;
            lock(gate){paused=true;worker=current;current=null;active=null;}
            if(worker!=null)worker.Stop(false);
        }
        internal void Resume() { lock(gate){paused=false;retryAt=DateTime.MinValue;} }
        internal void Shutdown() {
            Session worker;
            bool idle;
            lock(gate){closed=true;worker=current;current=null;idle=active==null;active=null;}
            if(worker!=null)worker.Stop(idle);
        }
    }
}
