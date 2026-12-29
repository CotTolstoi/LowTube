using System;
using System.Diagnostics;
using System.IO;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

static class WorkerTransportTests {
    static void Check(bool condition,string label){
        if(!condition)throw new Exception(label);
        Console.WriteLine("PASS: "+label);
    }
    static void VerifyReap(bool cancel,string directory){
        string pidFile=Path.Combine(directory,cancel?"cancel.pid":"timeout.pid");
        var info=new ProcessStartInfo(typeof(WorkerTransportTests).Assembly.Location,Rules.Arguments(new[]{"--stall",pidFile}));
        var worker=new GuestExtractor.Session(delegate{},info);
        try {
            // Below normal priority, a busy 2-core machine starves the fixture past the startup limit.
            worker.Foreground();
            var ready=worker.Start(new {mode="fixture"});
            if(!ready.Wait(5000) || !ready.Result)throw new Exception("Mock worker never became ready");
            using(var child=Process.GetProcessById(Int32.Parse(File.ReadAllText(pidFile))))
            using(var ct=new CancellationTokenSource()){
                var clock=Stopwatch.StartNew();
                // A request larger than the redirected pipe buffer cannot finish writing.
                var pending=worker.Exchange(1,new[]{new string('a',1024*1024)},cancel?5000:250,ct.Token);
                if(cancel)ct.CancelAfter(250);
                var settled=Task.WhenAny(pending,Task.Delay(3000)).GetAwaiter().GetResult();
                if(settled!=pending)throw new TimeoutException("Stalled stdin did not settle");
                Exception error=null;
                try{pending.GetAwaiter().GetResult();}catch(Exception e){error=e;}
                Check((cancel?error is OperationCanceledException:error is TimeoutException) && child.WaitForExit(800),
                    "worker stalled stdin "+(cancel?"cancelled":"timed out")+" and child reaped in "+clock.ElapsedMilliseconds+" ms");
            }
        }finally{worker.Stop(false);}
    }
    static void VerifyUi(){
        int seen=0,thread=Thread.CurrentThread.ManagedThreadId;
        using(var form=new Form())
        using(var log=new TextBox()){
            form.Controls.Add(log);
            if(form.Handle==IntPtr.Zero)throw new Exception("Hidden fixture failed to create handle");
            var ui=new UiPoster(form);
            Action append=delegate{
                if(Thread.CurrentThread.ManagedThreadId!=thread)throw new Exception("Wrong UI thread");
                log.AppendText("entry");
                seen++;
            };
            var before=Task.Run(()=>{for(int i=0;i<40;i++)ui.Post(append);});
            if(!before.Wait(1000))throw new TimeoutException("Posting live diagnostics timed out");
            var timer=Stopwatch.StartNew();
            while(seen<40 && timer.ElapsedMilliseconds<1500)Application.DoEvents();
            Check(seen==40 && !form.Visible,"concurrent live diagnostics delivered on hidden UI thread");
            using(var posted=new ManualResetEventSlim()){
                var during=Task.Run(()=>{
                    ui.Post(append);
                    posted.Set();
                    for(int i=0;i<200;i++)ui.Post(append);
                });
                if(!posted.Wait(1000))throw new TimeoutException("Disposal race not started");
                form.Dispose();
                if(!during.Wait(1000))throw new TimeoutException("Posting during disposal timed out");
                Application.DoEvents();
                Check(seen==40,"concurrent diagnostics suppressed safely after disposal");
            }
        }
    }
    [STAThread]
    static void Main(string[] args){
        if(args.Length==2 && args[0]=="--stall"){
            Console.ReadLine();
            using(var p=Process.GetCurrentProcess())File.WriteAllText(args[1],p.Id.ToString());
            Console.WriteLine("ready 1");
            Thread.Sleep(9000);
            return;
        }
        string dir=Path.Combine(Path.GetTempPath(),"LowTube worker test "+Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        try{
            VerifyReap(false,dir);
            VerifyReap(true,dir);
            VerifyUi();
            VerifyRealWorkerScript();
        }finally{Directory.Delete(dir,true);}
    }
    static void VerifyRealWorkerScript(){
        var runtimeType=typeof(Backend).Assembly.GetType("LowTube.ExtractorRuntime");
        bool embedded=(bool)runtimeType.GetProperty("Embedded",System.Reflection.BindingFlags.NonPublic|System.Reflection.BindingFlags.Static).GetValue(null,null);
        string script=(string)runtimeType.GetProperty("WorkerScript",System.Reflection.BindingFlags.NonPublic|System.Reflection.BindingFlags.Static).GetValue(null,null);
        Check(script.EndsWith("yt-dlp-worker.py",StringComparison.OrdinalIgnoreCase) && File.Exists(script),"WorkerScript prefers shipped root yt-dlp-worker.py");
        if(!embedded)return;
        string py=(string)runtimeType.GetProperty("Python",System.Reflection.BindingFlags.NonPublic|System.Reflection.BindingFlags.Static).GetValue(null,null);
        // Reject cookies in node options during lazy-node validation at startup
        var rejectStart=new ProcessStartInfo(py,Rules.Arguments(new[]{"-I","-B",script})){WorkingDirectory=Paths.Root};
        rejectStart.UseShellExecute=false;rejectStart.CreateNoWindow=true;
        rejectStart.RedirectStandardInput=true;rejectStart.RedirectStandardOutput=true;rejectStart.RedirectStandardError=true;
        using(var reject=Process.Start(rejectStart)){
            try{
                var stdout=reject.StandardOutput.ReadToEndAsync();
                var stderr=reject.StandardError.ReadToEndAsync();
                reject.StandardInput.WriteLine("{\"fast\":[\"--no-playlist\"],\"node\":[\"--cookies\",\"secret.txt\"]}");
                reject.StandardInput.Close();
                if(!reject.WaitForExit(15000))throw new TimeoutException("Cookie rejection did not settle");
                // A worker that dies for any other reason must not pass as a cookie refusal.
                Check(reject.ExitCode!=0 && stdout.Result.Length==0 && stderr.Result.Contains("Cookies are unavailable in the guest worker."),
                    "lazy-node worker startup still rejects --cookies in node options");
            }finally{if(!reject.HasExited)reject.Kill();}
        }

        // Start real worker with lazy node init, verify fast readiness and offline request validation
        var guestOpts=typeof(Backend).GetMethod("GuestWorkerOptions",System.Reflection.BindingFlags.NonPublic|System.Reflection.BindingFlags.Static).Invoke(null,new object[]{new Settings()});
        var liveSession=new GuestExtractor.Session(delegate{},new ProcessStartInfo(py,Rules.Arguments(new[]{"-I","-B",script})){WorkingDirectory=Paths.Root});
        try{
            liveSession.Foreground();
            var sw=Stopwatch.StartNew();
            bool ok=liveSession.Start(guestOpts).GetAwaiter().GetResult();
            Check(ok,"real yt-dlp-worker.py reaches ready 1 with lazy node session ("+sw.ElapsedMilliseconds+" ms)");
            var badHost=liveSession.Exchange(1,new[]{"--no-playlist","--","https://example.invalid/x"},3000,CancellationToken.None).GetAwaiter().GetResult();
            Check(badHost.Code==1 && badHost.Error.Contains("Expected a YouTube video URL"),"real yt-dlp-worker.py rejects non-YouTube URLs offline");
            var cookieReq=liveSession.Exchange(2,new[]{"--cookies","secret.txt","--","https://www.youtube.com/watch?v=rMW2sfAWIJU"},3000,CancellationToken.None).GetAwaiter().GetResult();
            Check(cookieReq.Code==1 && cookieReq.Error.Contains("Cookies are unavailable"),"real yt-dlp-worker.py rejects --cookies requests offline");
            var renewed=liveSession.Exchange(3,new[]{"--no-playlist","--","https://example.invalid/x"},8000,CancellationToken.None,true).GetAwaiter().GetResult();
            Check(renewed.Code==1 && renewed.Error.Contains("Expected a YouTube video URL"),"real yt-dlp-worker.py goes on after a request for a new visitor");
        }finally{liveSession.Stop(true);}
    }
}
