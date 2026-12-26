using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Threading;
using System.Windows.Forms;
using LowTube;

// Real processes: this executable starts itself as the "other copy". No window is opened.
public static class SingleInstanceRegressionTests {
    const BindingFlags Any=BindingFlags.Instance|BindingFlags.Static|BindingFlags.Public|BindingFlags.NonPublic;
    static void Check(bool ok,string name){
        if(!ok)throw new Exception("FAIL: "+name);
        Console.WriteLine("PASS: "+name);
    }
    sealed class Copy : IDisposable {
        readonly Process process;
        public Copy(string mode,string folder){
            process=Process.Start(new ProcessStartInfo(Assembly.GetExecutingAssembly().Location,Rules.Arguments(new[]{mode,folder})){UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true});
        }
        public string Line(){return process.StandardOutput.ReadLine();}
        public void Stop(){process.StandardInput.Close();process.WaitForExit();}
        public void Kill(){if(!process.HasExited){process.Kill();process.WaitForExit();}}
        public void Dispose(){Kill();process.Dispose();}
    }
    static int Child(string mode,string folder){
        new Thread(delegate(){Thread.Sleep(30000);Environment.Exit(9);}){IsBackground=true}.Start();
        if(mode=="main"){
            // What a second double-click runs. It must return before creating the data folder.
            typeof(Paths).GetField("Data").SetValue(null,folder);
            Program.Main(new string[0]);Console.WriteLine("returned");return 0;
        }
        using(var instance=new SingleInstance(folder)){
            if(mode=="serve")instance.Listen(shown=>{Console.WriteLine("asked");shown();});
            if(mode=="closing")instance.Listen(shown=>{});
            Console.WriteLine(instance.Enter(mode=="launch"?10000:0));
            Console.In.ReadToEnd();
        }
        return 0;
    }
    static InstanceEntry Enter(string folder,int timeout){using(var second=new SingleInstance(folder))return second.Enter(timeout);}
    [STAThread] public static int Main(string[] args){
        if(args.Length==2)return Child(args[0],args[1]);
        string root=Path.Combine(Path.GetTempPath(),"lowtube-instance-"+Guid.NewGuid().ToString("N")),data=Path.Combine(root,"LowTube");
        try{
            Check(SingleInstance.Name(data)==SingleInstance.Name(data.ToUpperInvariant()+"\\") && SingleInstance.Name(data)!=SingleInstance.Name(data+"2") && SingleInstance.Name(data).StartsWith("Local\\",StringComparison.Ordinal),
                "guard is scoped to the Windows session and the data folder");
            using(var first=new Copy("serve",data)){
                Check(first.Line()=="Acquired","first launch owns the data folder");
                var clock=Stopwatch.StartNew();
                Check(Enter(data,10000)==InstanceEntry.Shown && first.Line()=="asked" && clock.ElapsedMilliseconds<5000,"second launch asks the first window to show itself and stops waiting");
                using(var third=new Copy("launch",data))Check(third.Line()=="Shown","every further launch is answered too");
                Check(Enter(data+"2",0)==InstanceEntry.Acquired,"another data folder is independent");
                using(var second=new Copy("main",data))Check(second.Line()=="returned" && !Directory.Exists(data),"Program.Main of a second launch returns without touching the data folder");
                first.Stop();
                Check(Enter(data,0)==InstanceEntry.Acquired,"closing the first window releases the guard");
            }
            using(var closing=new Copy("closing",data))using(var next=Start(closing,data)){
                Thread.Sleep(1500);closing.Stop();
                Check(next.Line()=="Acquired","a launch during a slow exit waits and then starts normally");
            }
            using(var hung=new Copy("hung",data)){
                hung.Line();var clock=Stopwatch.StartNew();
                Check(Enter(data,1200)==InstanceEntry.NoAnswer && clock.ElapsedMilliseconds>=1200 && clock.ElapsedMilliseconds<6000,"a hung copy cannot hold a new launch longer than the time limit");
                hung.Kill();
                Check(Enter(data,0)==InstanceEntry.Acquired,"a crashed copy does not block the next start");
            }
            typeof(Paths).GetField("Data").SetValue(null,Path.Combine(root,"form"));
            using(var form=new MainForm()){
                var handle=form.Handle;bool shown=false;
                typeof(MainForm).GetField("closePending",Any).SetValue(form,true);
                typeof(MainForm).GetMethod("ShowForSecondLaunch",Any).Invoke(form,new object[]{(Action)(()=>shown=true)});
                Application.DoEvents();
                Check(!shown,"a closing window does not claim to be in front");
            }
            return 0;
        }catch(Exception e){Console.WriteLine(e);return 1;}
        finally{if(Directory.Exists(root))Directory.Delete(root,true);}
    }
    static Copy Start(Copy first,string data){
        if(first.Line()!="Acquired")throw new Exception("fixture did not start");
        return new Copy("launch",data);
    }
}
