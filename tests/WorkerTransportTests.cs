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
        }finally{Directory.Delete(dir,true);}
    }
}
