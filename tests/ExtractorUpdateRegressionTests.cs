using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

// Replacing yt-dlp while LowTube runs: the folders, the way back, a cut-off update and the settings panel. No network.
public static class ExtractorUpdateRegressionTests {
    const BindingFlags Any=BindingFlags.Instance|BindingFlags.Static|BindingFlags.Public|BindingFlags.NonPublic;
    static void Check(bool ok,string name){if(!ok)throw new Exception("FAIL: "+name);Console.WriteLine("PASS: "+name);}
    static string Bundle {get{return ExtractorRuntime.Bundle;}}
    static void Make(string folder,string version){
        if(Directory.Exists(folder))Directory.Delete(folder,true);
        Directory.CreateDirectory(Path.Combine(folder,"python"));Directory.CreateDirectory(Path.Combine(folder,"packages","yt_dlp"));
        File.Copy(Path.Combine(Environment.SystemDirectory,"cmd.exe"),Path.Combine(folder,"python","python.exe"));File.WriteAllText(Path.Combine(folder,"packages","yt_dlp","__main__.py"),"");
        File.WriteAllText(Path.Combine(folder,"packages","yt_dlp","version.py"),"# generated\n__version__ = '"+version+"'\n\nRELEASE_GIT_HEAD = 'x'\n");
    }
    static string At(string folder){return ExtractorUpdate.Version(folder);}
    static string State(){return At(Bundle)+"|"+At(ExtractorUpdate.Previous)+"|"+At(ExtractorUpdate.Fresh);}
    static async Task<string> Fails(Func<Task> action){try{await action();return "";}catch(Exception e){return e.GetType().Name+": "+e.Message;}}

    static void Answers(){
        Func<string,string,UpdateResult> read=(v,own)=>ExtractorUpdate.Read(200,"{\"info\":{\"version\":\""+v+"\"},\"releases\":{}}",own);
        Check(read("2026.12.20","2026.12.12").Page=="2026.12.20" && read("2026.12.20","2026.12.12").Text.Contains("2026.12.12"),"a newer yt-dlp is offered");
        Check(read("2026.12.2","2026.12.02").Page=="" && read("2026.11.30","2026.12.12").Page=="" && read("2026.12.12","2026.12.12.232819").Page=="","the same or an older one is not");
        foreach(string bad in new[]{"[]","{}","{\"info\":5}","<html>","{\"info\":{\"version\":\"x\"}}"})Check(ExtractorUpdate.Read(200,bad,"2026.12.12").Page=="" && ExtractorUpdate.Read(200,bad,"2026.12.12").Text.Contains("unexpected"),"an odd answer is refused: "+bad);
        Check(ExtractorUpdate.Read(503,"{\"info\":{\"version\":\"2027.1.1\"}}","2026.12.12").Page=="","an error status is never an update");
        Check(ExtractorUpdate.Reason("Could not get release information from PyPI (pypi.org).\r\nCheck the internet connection.\r\nAt C:\\x\\Setup.ps1:27 char:9\r\n+ throw","")=="Could not get release information from PyPI (pypi.org). Check the internet connection.","only the message of the installer is shown");
    }
    static async Task Folders(){
        Make(Bundle,"2026.12.12");Make(ExtractorUpdate.Fresh,"2026.12.20");Make(ExtractorUpdate.Previous,"2026.11.01");
        await ExtractorUpdate.Install(CancellationToken.None);Check(State()=="2026.12.20|2026.12.12|","the new copy is used and exactly one previous copy stays");
        await ExtractorUpdate.GoBack(CancellationToken.None);Check(State()=="2026.12.12|2026.12.20|","the previous copy returns");
        await ExtractorUpdate.GoBack(CancellationToken.None);Check(State()=="2026.12.20|2026.12.12|","and that can be undone");
        Make(ExtractorUpdate.Fresh,"2026.12.25");
        using(File.Open(Path.Combine(Bundle,"packages","yt_dlp","version.py"),FileMode.Open,FileAccess.Read,FileShare.Read)){
            string error=await Fails(()=>ExtractorUpdate.Install(CancellationToken.None));
            Check(error.Length>0 && At(Bundle)=="2026.12.20","a locked file stops the update, and the current copy stays");
        }
        Check((await Fails(()=>ExtractorUpdate.GoBack(CancellationToken.None))).Contains("no previous") && At(Bundle)=="2026.12.20","without a previous copy there is no way back");
        Directory.Move(Bundle,ExtractorUpdate.Previous);Check(ExtractorUpdate.Restore() && At(Bundle)=="2026.12.20" && !ExtractorUpdate.Restore(),"an update cut off after the first move is repaired at the next start");
        Directory.Delete(Bundle,true);Directory.CreateDirectory(ExtractorUpdate.Previous);Check(ExtractorUpdate.Restore() && At(Bundle)=="2026.12.25","an incomplete previous copy is not restored; the prepared one is used");
        Directory.Delete(ExtractorUpdate.Previous,true);
    }
    static async Task Waiting(){
        var hold=await ExtractorRuntime.Hold(CancellationToken.None);
        Check((bool)typeof(GuestExtractor).GetField("paused",Any).GetValue(GuestExtractor.Shared),"the extractor worker stays stopped during the replacement");
        var run=ExtractorRuntime.Run(new[]{"/c"},CancellationToken.None,20,true,null);await Task.Delay(150);Check(!run.IsCompleted,"a new request waits for the replacement");
        Check((await Fails(()=>ExtractorRuntime.Hold(CancellationToken.None))).Contains("already held"),"two replacements cannot overlap");
        hold.Dispose();await run;Check(run.IsCompleted && !(bool)typeof(GuestExtractor).GetField("paused",Any).GetValue(GuestExtractor.Shared),"then it runs, and the worker may start again");
        typeof(ExtractorRuntime).GetField("running",Any).SetValue(null,1);
        string busy=await Fails(()=>ExtractorRuntime.Hold(CancellationToken.None,300));typeof(ExtractorRuntime).GetField("running",Any).SetValue(null,0);
        Check(busy.Contains("busy"),"a long request is not killed; the update gives up");
        (await ExtractorRuntime.Hold(CancellationToken.None)).Dispose();Check(true,"and leaves nothing locked");
    }
    static async Task Panel(){
        File.WriteAllText(ExtractorUpdate.Script,"");Make(Bundle,"2026.12.12");bool downloads=false;var steps=new List<string>();string stop="";
        var p=new ExtractorPanel(()=>downloads);var h=p.Handle;
        Func<string,Button> button=name=>(Button)typeof(ExtractorPanel).GetField(name,Any).GetValue(p);
        Func<string> text=()=>((Label)typeof(ExtractorPanel).GetField("result",Any).GetValue(p)).Text;
        Func<string,Task> press=name=>{typeof(Button).GetMethod("OnClick",Any).Invoke(button(name),new object[]{EventArgs.Empty});return p.Work;};
        Func<string,Func<CancellationToken,Task>> step=name=>async ct=>{steps.Add(name);await Task.Yield();if(stop==name)throw new IOException(name+" failed");};
        p.Look=ct=>Task.FromResult(ExtractorUpdate.Read(200,"{\"info\":{\"version\":\"2026.12.20\"}}","2026.12.12"));
        p.Fetch=async ct=>{await step("fetch")(ct);Make(ExtractorUpdate.Fresh,"2026.12.20");};p.Prove=step("prove");
        p.Swap=async ct=>{await step("swap")(ct);await ExtractorUpdate.Install(ct);};
        Check(text().Contains("2026.12.12") && !steps.Any(),"the settings show the version and ask nothing by themselves");
        await press("check");Check(text().Contains("2026.12.20") && !steps.Any(),"a check downloads nothing");
        downloads=true;await press("install");Check(!steps.Any() && text().Contains("downloads"),"an update waits for running downloads");downloads=false;
        foreach(string bad in new[]{"fetch","prove"}){steps.Clear();stop=bad;await press("install");Check(text()==bad+" failed" && !steps.Contains("swap") && State()=="2026.12.12||","nothing is replaced when this step fails: "+bad);}
        steps.Clear();stop="";await press("install");Check(String.Join(",",steps)=="fetch,prove,swap" && State()=="2026.12.20|2026.12.12|" && text().Contains("2026.12.20"),"the new copy is tested before it replaces the current one");
        Check(button("back").Text.Contains("2026.12.12"),"the way back names its version");
        await press("back");Check(State()=="2026.12.12|2026.12.20|" && text().Contains("2026.12.12"),"one press returns to the previous version");
        steps.Clear();var gate=new TaskCompletionSource<bool>();p.Prove=async ct=>{await Task.WhenAny(gate.Task,Task.Delay(-1,ct));ct.ThrowIfCancellationRequested();};
        var work=press("install");await Task.Delay(100);p.Dispose();await work;Check(!steps.Contains("swap") && State()=="2026.12.12|2026.12.20|","closing the settings cancels the update and removes the prepared copy");
    }
    [STAThread] public static int Main(){
        string root=Path.Combine(Path.GetTempPath(),"lowtube-extractor-"+Guid.NewGuid().ToString("N"));int result=1;Directory.CreateDirectory(Path.Combine(root,"tools"));
        typeof(Paths).GetField("Root").SetValue(null,root);typeof(Paths).GetField("Data").SetValue(null,Path.Combine(root,"data"));
        Application.SetUnhandledExceptionMode(UnhandledExceptionMode.ThrowException);SynchronizationContext.SetSynchronizationContext(new WindowsFormsSynchronizationContext());L.Set("en");
        Func<Task> all=async delegate{try{Answers();await Folders();await Waiting();await Panel();result=0;}catch(Exception e){Console.WriteLine(e);}Application.ExitThread();};
        SynchronizationContext.Current.Post(delegate{var run=all();},null);Application.Run();
        try{Directory.Delete(root,true);}catch(IOException){}catch(UnauthorizedAccessException){}
        return result;
    }
}
