using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace LowTube {
    // Replaces the portable yt-dlp while LowTube runs. Setup.ps1 downloads and verifies the new copy beside the current one;
    // the copy has to read a real video before the folders are swapped, and the previous copy stays for a way back.
    internal static class ExtractorUpdate {
        internal const string Latest="https://pypi.org/pypi/yt-dlp/json",TestVideo="https://www.youtube.com/watch?v=jNQXAC9IVRw";
        internal static string Fresh {get{return ExtractorRuntime.Bundle+".new";}}
        internal static string Previous {get{return ExtractorRuntime.Bundle+".previous";}}
        internal static string Script {get{return Path.Combine(Paths.Root,"Setup.ps1");}}

        // yt-dlp's versions are dates, sometimes with a fourth part. "" when the folder holds no complete copy.
        internal static string Version(string bundle){
            try{
                if(!File.Exists(Path.Combine(bundle,"python","python.exe")))return "";
                var m=Regex.Match(File.ReadAllText(Path.Combine(bundle,"packages","yt_dlp","version.py")),@"(?m)^__version__ = '([0-9]{4}(?:\.[0-9]{1,6}){2,3})'");
                return m.Success?m.Groups[1].Value:"";
            }catch(IOException){return "";}catch(UnauthorizedAccessException){return "";}
        }
        // PyPI writes 2026.12.2 where yt-dlp writes 2026.12.02.
        internal static Version Number(string text){Version v;return System.Version.TryParse(text??"",out v)?v:null;}
        internal static UpdateResult Read(int status,string body,string current){
            string found="";
            if(status==200)try{found=Json.Str(InnerTubeJson.Map(InnerTubeJson.Map(Json.Object(body))["info"]),"version");}catch(ArgumentException){}catch(KeyNotFoundException){}
            var latest=Number(found);var own=Number(current);
            if(latest==null)return new UpdateResult{Text=L.T("PyPI gave an unexpected answer. Try again later.")};
            if(own!=null && latest<=own)return new UpdateResult{Text=L.T("You have the latest yt-dlp: {0}.",current)};
            return new UpdateResult{Text=L.T("yt-dlp {0} is available. You have {1}. About 20 MB will be downloaded from pypi.org and python.org and checked before it is used.",found,current),Page=found};
        }
        internal static Task<UpdateResult> Check(CancellationToken ct){
            return Task.Run(()=>UpdateCheck.Ask(Latest,20000,32*1024*1024,ct,(status,body)=>Read(status,body,Version(ExtractorRuntime.Bundle)),L.T("Could not reach PyPI. Check the internet connection and try again.")));
        }

        // An update was cut off between the two moves of a swap: one of the other folders holds the only copy.
        internal static bool Restore(){
            if(Directory.Exists(ExtractorRuntime.Bundle))return false;
            foreach(string copy in new[]{Previous,Fresh})
                if(Version(copy).Length>0)try{Directory.Move(copy,ExtractorRuntime.Bundle);return true;}catch(IOException){}catch(UnauthorizedAccessException){}
            return false;
        }
        internal static async Task Download(CancellationToken ct){
            string shell=Path.Combine(Environment.SystemDirectory,"WindowsPowerShell","v1.0","powershell.exe");
            var result=await Runner.Run(shell,new[]{"-NoLogo","-NoProfile","-NonInteractive","-ExecutionPolicy","Bypass","-File",Script,"-StageYtDlp"},ct,900,false,null).ConfigureAwait(false);
            if(result.Code!=0 || Version(Fresh).Length==0)throw new IOException(Reason(result.Error,result.Output));
        }
        // PowerShell prints the message first and then where it was thrown.
        internal static string Reason(string error,string output){
            string text=(String.IsNullOrWhiteSpace(error)?output:error)??"";
            var lines=text.Split('\n').Select(x=>x.Trim()).TakeWhile(x=>!Regex.IsMatch(x,@"^(?:At |\+ |CategoryInfo)")).Where(x=>x.Length>0).Take(4).ToArray();
            return lines.Length==0?L.T("Setup did not finish."):Rules.Redact(String.Join(" ",lines));
        }
        internal static async Task Test(string bundle,CancellationToken ct){
            var args=new List<string>{"-I","-B","-m","yt_dlp","--ignore-config","--no-plugin-dirs","--no-cache-dir","--socket-timeout","20","--js-runtimes",JavaScriptRuntime.Argument,"--simulate","--no-playlist","--print","%(id)s|%(format_id)s",TestVideo};
            var result=await Runner.Run(Path.Combine(bundle,"python","python.exe"),args,ct,120,true,null).ConfigureAwait(false);
            if(result.Code!=0 || !Regex.IsMatch(result.Output,@"(?m)^jNQXAC9IVRw\|[0-9]"))
                throw new IOException(L.T("The new yt-dlp could not read a test video, so the current one stays.")+" "+Reason(result.Error,""));
        }
        // The current copy becomes the previous one. Nothing may run from it meanwhile.
        internal static async Task Install(CancellationToken ct){
            using(await ExtractorRuntime.Hold(ct).ConfigureAwait(false)){
                if(Directory.Exists(Previous))await Patiently(()=>Directory.Delete(Previous,true)).ConfigureAwait(false);
                await Patiently(()=>Directory.Move(ExtractorRuntime.Bundle,Previous)).ConfigureAwait(false);
                await Second(()=>Directory.Move(Fresh,ExtractorRuntime.Bundle),()=>Directory.Move(Previous,ExtractorRuntime.Bundle)).ConfigureAwait(false);
            }
        }
        // Exchanges the two copies, so that this can be undone in the same way.
        internal static async Task GoBack(CancellationToken ct){
            using(await ExtractorRuntime.Hold(ct).ConfigureAwait(false)){
                if(Version(Previous).Length==0)throw new IOException(L.T("There is no previous yt-dlp."));
                if(Directory.Exists(Fresh))await Patiently(()=>Directory.Delete(Fresh,true)).ConfigureAwait(false);
                await Patiently(()=>Directory.Move(ExtractorRuntime.Bundle,Fresh)).ConfigureAwait(false);
                await Second(()=>Directory.Move(Previous,ExtractorRuntime.Bundle),()=>Directory.Move(Fresh,ExtractorRuntime.Bundle)).ConfigureAwait(false);
                await Patiently(()=>Directory.Move(Fresh,Previous)).ConfigureAwait(false);
            }
        }
        static async Task Second(Action move,Action undo){
            Exception failure=null;
            try{await Patiently(move).ConfigureAwait(false);}catch(IOException e){failure=e;}catch(UnauthorizedAccessException e){failure=e;}
            if(failure==null)return;
            await Patiently(undo).ConfigureAwait(false);throw new IOException(failure.Message,failure);
        }
        // Antivirus programs and a process that has just ended keep files for a moment.
        static async Task Patiently(Action action){
            for(int i=0;;i++){
                try{action();return;}
                catch(IOException){if(i==20)throw;}
                catch(UnauthorizedAccessException){if(i==20)throw;}
                await Task.Delay(250).ConfigureAwait(false);
            }
        }
        internal static void Discard(){try{if(Directory.Exists(Fresh) && Directory.Exists(ExtractorRuntime.Bundle))Directory.Delete(Fresh,true);}catch(IOException){}catch(UnauthorizedAccessException){}}
    }

    // Settings: the version, a check, the update after a second press, and the way back.
    internal sealed class ExtractorPanel : FlowLayoutPanel {
        internal Func<CancellationToken,Task<UpdateResult>> Look=ExtractorUpdate.Check;
        internal Func<CancellationToken,Task> Fetch=ExtractorUpdate.Download,Prove=ct=>ExtractorUpdate.Test(ExtractorUpdate.Fresh,ct),Swap=ExtractorUpdate.Install,Back=ExtractorUpdate.GoBack;
        readonly CancellationTokenSource closing=new CancellationTokenSource();
        readonly Func<bool> downloading;
        readonly Button check,install,back;
        readonly Label result;
        bool busy;
        internal Task Work=Task.FromResult(0);
        internal ExtractorPanel(Func<bool> downloading){
            this.downloading=downloading;
            AutoSize=true;AutoSizeMode=AutoSizeMode.GrowAndShrink;MaximumSize=new Size(620,0);Margin=new Padding(3,0,3,0);
            check=Ui.Button("Check yt-dlp",delegate{Begin(Checking);});Controls.Add(check);
            install=Ui.Button("Update yt-dlp",delegate{Begin(Installing);});install.Visible=false;Controls.Add(install);
            back=Ui.Button("",delegate{Begin(Returning);});Controls.Add(back);SetFlowBreak(back,true);
            result=Ui.Label("",610);result.Tag="data";Controls.Add(result);Describe();
        }
        void Describe(){
            string current=ExtractorUpdate.Version(ExtractorRuntime.Bundle),previous=ExtractorUpdate.Version(ExtractorUpdate.Previous);
            result.Text=current.Length>0?L.T("yt-dlp {0}. It reads YouTube pages; an update often helps when videos stop opening.",current):L.T("This copy has no portable yt-dlp. Close LowTube and run SETUP.cmd.");
            check.Visible=current.Length>0 && File.Exists(ExtractorUpdate.Script);
            back.Visible=current.Length>0 && previous.Length>0;back.Text=L.T("Return to yt-dlp {0}",previous);
        }
        void Begin(Func<CancellationToken,Task> action){if(!busy){busy=true;Work=Run(action);}}
        async Task Run(Func<CancellationToken,Task> action){
            try{await action(closing.Token);}
            catch(OperationCanceledException){if(!closing.IsCancellationRequested)Say(L.T("Cancelled"));}
            catch(Exception e){Say(Rules.Redact(e.Message));}
            busy=false;
        }
        void Say(string text){if(!closing.IsCancellationRequested && !IsDisposed)result.Text=text;}
        async Task Checking(CancellationToken ct){
            install.Visible=false;Say(L.T("Checking…"));var answer=await Look(ct);ct.ThrowIfCancellationRequested();
            install.Visible=answer.Page.Length>0;Say(answer.Text);
        }
        bool Occupied(){if(!downloading())return false;Say(L.T("Finish or cancel the downloads first."));return true;}
        async Task Installing(CancellationToken ct){
            if(Occupied())return;
            Exception failure=null;
            try{
                Say(L.T("Downloading yt-dlp… Keep this window open; closing it cancels the update."));await Fetch(ct);
                Say(L.T("Reading a test video with the new yt-dlp…"));await Prove(ct);
                if(downloading())throw new InvalidOperationException(L.T("Finish or cancel the downloads first."));
                await Swap(ct);
            }catch(Exception e){failure=e;}
            await Task.Run(new Action(ExtractorUpdate.Discard)); // the prepared copy, unless it is in use now
            if(failure!=null)System.Runtime.ExceptionServices.ExceptionDispatchInfo.Capture(failure).Throw();
            if(ct.IsCancellationRequested)return;
            install.Visible=false;Describe();Say(L.T("yt-dlp is updated: {0}. The previous version is kept.",ExtractorUpdate.Version(ExtractorRuntime.Bundle)));
        }
        async Task Returning(CancellationToken ct){
            if(Occupied())return;
            await Back(ct);if(ct.IsCancellationRequested)return;
            install.Visible=false;Describe();
        }
        protected override void Dispose(bool disposing){if(disposing)closing.Cancel();base.Dispose(disposing);}
    }
}
