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
        internal static string WorkerScript { get { return Path.Combine(Bundle,"worker.py"); } }
        internal static bool Embedded {
            get { return File.Exists(Python) && File.Exists(Path.Combine(Bundle,"packages","yt_dlp","__main__.py")); }
        }
        internal static string CaFile() {
            foreach(string path in new[]{
                Path.Combine(Bundle,"packages","certifi","cacert.pem"),
                Path.Combine(Bundle,"_internal","certifi","cacert.pem")})
                if(File.Exists(path))return path;
            return "";
        }
        internal static Task<RunResult> Run(IEnumerable<string> args,CancellationToken ct,int timeout,bool capture,Action<string> progress,StartupTrace.Attempt trace=null) {
            bool embedded=Embedded;
            if(trace!=null)trace.Event("yt-dlp transport: "+(embedded?"module CLI":"legacy CLI"));
            return Runner.Run(embedded?Python:Paths.Tool("yt-dlp"),
                embedded?new[]{"-I","-B","-m","yt_dlp"}.Concat(args):args,ct,timeout,capture,progress,trace);
        }
    }

    internal sealed class GuestExtractor {
        internal static readonly GuestExtractor Shared=new GuestExtractor();
        internal enum Use { Cli, Foreground, Prefetch }
        const int StartupMs=4000, PrefetchGraceMs=1750, RestartLimit=3;
        const long PrivateLimit=225L*1024*1024;
        readonly object gate=new object();
        readonly Queue<DateTime> failures=new Queue<DateTime>();
        DateTime retryAt, nextRamCheck;
        Session current;
        Active active;
        long nextId;
        bool closed;

        sealed class Active {
            internal Session Session;
            internal bool FastPrefetch;
            internal Task<RunResult> Result;
        }

        sealed class Session {
            readonly object gate=new object();
            readonly ProcessJob job=new ProcessJob();
            readonly Process process;
            readonly Action<Session> onExit;
            readonly Settings settings;
            readonly Stopwatch age=Stopwatch.StartNew();
            bool stopped,started,foregroundRequested;
            internal Task<bool> Ready;

            internal Session(Action<Session> onExit,Settings settings) {
                this.onExit=onExit;
                this.settings=settings;
                var arguments=Rules.Arguments(new[]{"-I","-B",ExtractorRuntime.WorkerScript});
                process=new Process{StartInfo=new ProcessStartInfo(ExtractorRuntime.Python,arguments){
                    UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,
                    RedirectStandardOutput=true,RedirectStandardError=true,WorkingDirectory=Paths.Root,
                    StandardOutputEncoding=Encoding.UTF8,StandardErrorEncoding=Encoding.UTF8}};
            }
            internal int StartupRemaining { get { return Math.Max(0,StartupMs-(int)age.ElapsedMilliseconds); } }
            internal async Task<bool> Start() {
                Task<string> handshake;
                lock(gate) {
                    if(stopped)return false;
                    process.Start();started=true;
                    job.Attach(process);
                    SetPriority(foregroundRequested?ProcessPriorityClass.Normal:ProcessPriorityClass.BelowNormal);
                    process.Exited+=(sender,args)=>Task.Run(()=>onExit(this));
                    process.EnableRaisingEvents=true;
                    process.BeginErrorReadLine();
                    Write(Backend.GuestWorkerOptions(settings));
                    handshake=process.StandardOutput.ReadLineAsync();
                }
                if(await Task.WhenAny(handshake,Task.Delay(StartupRemaining)).ConfigureAwait(false)!=handshake)return false;
                return await handshake.ConfigureAwait(false)=="ready 1";
            }
            void SetPriority(ProcessPriorityClass priority) {
                try{if(started && !process.HasExited)process.PriorityClass=priority;}
                catch(InvalidOperationException){}catch(System.ComponentModel.Win32Exception){}
            }
            internal void Foreground() {
                lock(gate){
                    if(stopped || foregroundRequested)return;
                    foregroundRequested=true;SetPriority(ProcessPriorityClass.Normal);
                }
            }
            internal bool OverMemory() {
                lock(gate){
                    if(stopped || !started || process.HasExited)return false;
                    try{process.Refresh();return process.PrivateMemorySize64>PrivateLimit;}
                    catch(InvalidOperationException){return false;}catch(System.ComponentModel.Win32Exception){return false;}
                }
            }
            void Write(object value){
                string json=Json.Serializer().Serialize(value)+"\n";
                var bytes=Encoding.UTF8.GetBytes(json);
                var input=process.StandardInput.BaseStream;
                input.Write(bytes,0,bytes.Length);
                input.Flush();
            }
            internal async Task<RunResult> Exchange(long id,IEnumerable<string> args,int timeoutMs) {
                Task<string> response;
                lock(gate){
                    if(stopped)throw new IOException("Extractor worker stopped.");
                    Write(new{id=id,args=args.ToArray()});
                    response=process.StandardOutput.ReadLineAsync();
                }
                if(await Task.WhenAny(response,Task.Delay(timeoutMs)).ConfigureAwait(false)!=response)
                    throw new TimeoutException("Extractor worker response timed out.");
                string line=await response.ConfigureAwait(false);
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
                        if(started && graceful && !process.HasExited){
                            try{process.StandardInput.BaseStream.Close();}catch(IOException){}
                            process.WaitForExit(250);
                        }
                    } finally {
                        job.Dispose();
                        if(started)try{process.WaitForExit(500);}catch(InvalidOperationException){}
                        process.Dispose();
                    }
                }
            }
        }

        internal void Maintain(Settings settings) {
            if(!ExtractorRuntime.Embedded || !File.Exists(ExtractorRuntime.WorkerScript) || !File.Exists(JavaScriptRuntime.Executable))return;
            Session recycle=null;
            lock(gate){
                if(closed || DateTime.UtcNow<retryAt)return;
                if(current!=null){
                    if(active==null && current.Ready.Status==TaskStatus.RanToCompletion && current.Ready.Result && DateTime.UtcNow>=nextRamCheck){
                        nextRamCheck=DateTime.UtcNow.AddSeconds(5);
                        if(current.OverMemory()){recycle=current;current=null;}
                    }
                }else{
                    Session value;
                    try{value=new Session(UnexpectedExit,settings);}
                    catch(InvalidOperationException){retryAt=DateTime.UtcNow.AddSeconds(30);return;}
                    current=value;
                    StartupTrace.Mark("extractor worker warm-up started");
                    value.Ready=Task.Run(()=>Warm(value));
                }
            }
            if(recycle!=null){
                StartupTrace.Mark("extractor worker idle recycle: private bytes over 225 MiB");
                Task.Run(()=>recycle.Stop(true));
            }
        }
        internal void PromoteWarmup(StartupTrace.Attempt trace) {
            Session worker;
            lock(gate)worker=current;
            if(worker!=null && !worker.Ready.IsCompleted){
                worker.Foreground();
                trace.Event("extractor worker boosted for Play");
            }
        }
        async Task<bool> Warm(Session worker) {
            try{
                if(await worker.Start().ConfigureAwait(false)){
                    StartupTrace.Mark("extractor worker ready");
                    return true;
                }
            }catch(Exception){}
            Retire(worker,"initialization failed or timed out");
            return false;
        }
        void UnexpectedExit(Session worker){Retire(worker,"unexpected exit");}
        void Retire(Session worker,string reason) {
            lock(gate){
                if(current!=worker)return;
                current=null;
                active=null;
                var now=DateTime.UtcNow;
                while(failures.Count>0 && (now-failures.Peek()).TotalMinutes>=5)failures.Dequeue();
                failures.Enqueue(now);
                retryAt=failures.Count>=RestartLimit?failures.Peek().AddMinutes(5):now.AddSeconds(1<<failures.Count);
                // Remove the old process before exposing a cold CLI fallback.
                worker.Stop(false);
                StartupTrace.Mark("extractor worker "+reason+(failures.Count>=RestartLimit?"; restart cap reached, using module CLI":"; restart backoff"));
            }
        }
        internal async Task<RunResult> TryExtract(IEnumerable<string> args,Use use,CancellationToken ct,int timeoutSeconds,StartupTrace.Attempt trace) {
            if(use==Use.Cli || !ExtractorRuntime.Embedded || !File.Exists(ExtractorRuntime.WorkerScript))return null;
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
            if(!await Wait(worker.Ready,worker.StartupRemaining,ct).ConfigureAwait(false)){
                Retire(worker,"readiness deadline");
                if(!foreground)throw new OperationCanceledException();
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
                    Retire(worker,previous.FastPrefetch?"prefetch wait deadline":"superseded active request");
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
                request=new Active{Session=worker,FastPrefetch=!foreground && fast};
                long id=++nextId;
                if(foreground && trace!=null)trace.Event("yt-dlp transport: worker; "+(fast?"no-js":"node"));
                active=request;
                request.Result=Task.Run(()=>Run(request,id,args,timeoutSeconds));
            }
            try{
                await Wait(request.Result,Timeout.Infinite,ct).ConfigureAwait(false);
                return await request.Result.ConfigureAwait(false);
            }catch(OperationCanceledException){
                if(!request.FastPrefetch && !request.Result.IsCompleted)Retire(worker,"active request cancelled");
                throw;
            }
        }
        async Task<RunResult> Run(Active request,long id,IEnumerable<string> args,int timeoutSeconds) {
            try{return await request.Session.Exchange(id,args,timeoutSeconds*1000).ConfigureAwait(false);}
            catch(Exception){
                Retire(request.Session,"request failed");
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
        internal void Shutdown() {
            Session worker;
            bool idle;
            lock(gate){closed=true;worker=current;current=null;idle=active==null;active=null;}
            if(worker!=null)worker.Stop(idle);
        }
    }
}
