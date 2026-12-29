using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace LowTube {
    public sealed class UpdateResult {
        public string Text="",Page=""; // Page is set only when a newer version exists.
    }
    // Asks GitHub for the latest release when the user presses the button. Never downloads or runs anything.
    public static class UpdateCheck {
        public const string Latest="https://api.github.com/repos/CotTolstoi/LowTube/releases/latest";
        const string Releases="https://github.com/CotTolstoi/LowTube/releases/tag/";
        const int TimeoutMs=10000,MaxBytes=1024*1024;

        public static Version Parse(string tag) {
            var match=Regex.Match(tag??"",@"^v?([0-9]{1,5})\.([0-9]{1,5})\.([0-9]{1,5})(?:\.([0-9]{1,5}))?\z");
            Func<int,int> part=i=>match.Groups[i].Success?Int32.Parse(match.Groups[i].Value):0;
            return match.Success?new Version(part(1),part(2),part(3),part(4)):null;
        }
        public static UpdateResult Read(int status,string body,string current) {
            if(status==403 || status==429)return new UpdateResult{Text=L.T("GitHub is limiting requests. Try again later.")};
            string tag="";
            if(status==200)try{tag=Json.Str(Json.Object(body),"tag_name");}catch(ArgumentException){}
            var latest=Parse(tag);
            if(latest==null)return new UpdateResult{Text=L.T("GitHub gave an unexpected answer. Try again later.")};
            if(latest<=Parse(current))return new UpdateResult{Text=L.T("You have the latest version: {0}.",current)};
            return new UpdateResult{Text=L.T("Version {0} is available. You have {1}.",tag.TrimStart('v'),current),Page=Releases+tag};
        }
        // On a pool thread: HttpWebRequest looks up the proxy and the address before it becomes asynchronous.
        public static Task<UpdateResult> Run(CancellationToken ct) { return Task.Run(()=>Ask(Latest,TimeoutMs,MaxBytes,ct)); }
        public static Task<UpdateResult> Ask(string url,int timeoutMs,int maxBytes,CancellationToken ct) {
            return Ask(url,timeoutMs,maxBytes,ct,(status,body)=>Read(status,body,AppVersion.Current),L.T("Could not reach GitHub. Check the internet connection and try again."));
        }
        internal static async Task<UpdateResult> Ask(string url,int timeoutMs,int maxBytes,CancellationToken ct,Func<int,string,UpdateResult> parse,string offline) {
            InnerTubeClient.ConfigureHttpDefaults();
            var request=(HttpWebRequest)WebRequest.Create(url);
            request.UserAgent="LowTube";request.Accept="application/vnd.github+json";
            request.AllowAutoRedirect=false;request.KeepAlive=false;
            using(var timeout=CancellationTokenSource.CreateLinkedTokenSource(ct)) {
                timeout.CancelAfter(timeoutMs);
                // HttpWebRequest.Timeout does not cancel asynchronous calls. Abort waits for a running proxy or address lookup,
                // so it must not run on the thread that cancels: closing the settings would freeze the window.
                using(timeout.Token.Register(()=>ThreadPool.QueueUserWorkItem(x=>request.Abort())))try{
                    using(var response=(HttpWebResponse)await request.GetResponseAsync().ConfigureAwait(false))
                    using(var stream=response.GetResponseStream())
                    using(var body=new MemoryStream()) {
                        var chunk=new byte[8192];int read;
                        while((read=await stream.ReadAsync(chunk,0,chunk.Length,timeout.Token).ConfigureAwait(false))>0) {
                            if(body.Length+read>maxBytes)return parse(0,"");
                            body.Write(chunk,0,read);
                        }
                        return parse((int)response.StatusCode,Encoding.UTF8.GetString(body.ToArray()));
                    }
                }catch(Exception e){
                    ct.ThrowIfCancellationRequested();
                    var failure=e as WebException;
                    var answer=failure==null?null:failure.Response as HttpWebResponse;
                    if(answer!=null)using(answer)return parse((int)answer.StatusCode,"");
                    if(failure!=null || e is IOException || e is OperationCanceledException || e is ObjectDisposedException)
                        return new UpdateResult{Text=offline};
                    throw;
                }
            }
        }
    }
    public sealed class UpdatePanel : FlowLayoutPanel {
        readonly CancellationTokenSource closing=new CancellationTokenSource();
        readonly Func<CancellationToken,Task<UpdateResult>> run;
        readonly Action<string> open;
        readonly Button page;
        readonly Label result;
        string address="";
        bool busy;
        public UpdatePanel():this(null,null){}
        public UpdatePanel(Func<CancellationToken,Task<UpdateResult>> run,Action<string> open) {
            this.run=run??UpdateCheck.Run;
            this.open=open??(url=>{using(Process.Start(new ProcessStartInfo(url){UseShellExecute=true})){}});
            AutoSize=true;AutoSizeMode=AutoSizeMode.GrowAndShrink;MaximumSize=new Size(620,0);Margin=new Padding(3,0,3,0);
            Controls.Add(Ui.Button("Check for updates",Check));
            page=Ui.Button("Open release page",OpenPage);page.Visible=false;Controls.Add(page);SetFlowBreak(page,true);
            result=Ui.Label("",610);result.Visible=false;Controls.Add(result);
        }
        // The button stays enabled: disabling it would move the focus to the next button in the window.
        async void Check() {
            if(busy)return;busy=true;
            Show(new UpdateResult{Text=L.T("Checking…")});
            UpdateResult answer;
            try{answer=await run(closing.Token);}
            catch(OperationCanceledException){return;}
            catch(Exception e){answer=new UpdateResult{Text=Rules.Redact(e.Message)};}
            if(closing.IsCancellationRequested)return;
            busy=false;Show(answer);
        }
        void Show(UpdateResult value) {
            address=value.Page;page.Visible=address.Length>0;
            result.Text=value.Text;result.Visible=true;
        }
        void OpenPage() {
            try{open(address);}catch(Exception e){result.Text=e.Message;}
        }
        protected override void Dispose(bool disposing) {
            if(disposing)closing.Cancel();
            base.Dispose(disposing);
        }
    }
}
