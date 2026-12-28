using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
namespace LowTube {
    public sealed class DownloadJob {
        public string Id=Guid.NewGuid().ToString("N"),Url="",Title="",Folder="",State="Queued",Detail="",LastOutput="";
        public string FilePath=""; // the finished media file; empty in entries made before 1.4.0
        internal string Warning="";
        public DownloadSelection Selection=new DownloadSelection();
    }
    // All job state changes are on the UI context. Reader threads only update a bounded progress string.
    public sealed class DownloadManager {
        readonly string path;readonly Func<Settings> settings;readonly Action<Exception> report;
        readonly Func<Settings,DownloadJob,CancellationToken,Action<string>,Task> transfer;
        public readonly List<DownloadJob> Jobs;CancellationTokenSource active;DownloadJob current;Task pump=Task.FromResult(0);bool stopping;
        public DownloadManager(string path,Func<Settings> settings,Action<Exception> report,Func<Settings,DownloadJob,CancellationToken,Action<string>,Task> transfer=null){
            this.path=path;this.settings=settings;this.report=report;this.transfer=transfer??Transfer;
            Jobs=(UserData.Load(path,new List<DownloadJob>())??new List<DownloadJob>()).Where(x=>x!=null && x.Selection!=null).Take(1000).ToList();
            foreach(var j in Jobs)if(j.State=="Downloading" || j.State=="Queued"){j.State="Interrupted";j.Detail="";}
        }
        async Task Transfer(Settings s,DownloadJob j,CancellationToken ct,Action<string> progress){
            var backend=new Backend(s);
            j.FilePath=await backend.Download(j.Url,j.Selection.Kind,ct,progress,j.Selection);
            if(String.IsNullOrEmpty(j.Selection.Subtitle) || j.Selection.AudioOnly)return;
            // The video is already saved, so nothing that happens to its subtitles may fail the job.
            string problem;
            try{progress(L.T("Saving subtitles…"));await backend.DownloadSubtitles(j.Url,j.Selection.Subtitle,j.FilePath,ct,progress);return;}
            catch(OperationCanceledException){if(stopping)throw;problem=L.T("Cancelled");}
            catch(Exception e){problem=Rules.Redact(e.Message);}
            j.Warning=L.T("Subtitles were not saved: {0}",problem);
        }
        public bool Busy {get{return current!=null;}}
        public void Save(){Save(false);}
        void Save(bool durable){try{if(durable)Json.SaveDurable(path,Jobs);else Json.Save(path,Jobs);}catch(Exception e){report(e);}}
        public void Add(string url,string title,string folder,DownloadSelection selection){
            if(Jobs.Count>=1000)throw new InvalidOperationException(L.T("Remove old downloads before adding more."));
            Jobs.Add(new DownloadJob{Url=url,Title=title,Folder=folder,Selection=selection});Save();Start();
        }
        void Start(){if(!stopping && pump.IsCompleted)pump=Run();}
        async Task Run(){
            // Yield before taking a job so Start always retains the actual running task.
            await Task.Yield();
            while(!stopping){
                var j=Jobs.FirstOrDefault(x=>x.State=="Queued");if(j==null)break;
                current=j;active=new CancellationTokenSource();j.State="Downloading";j.Detail=j.LastOutput=j.FilePath=j.Warning="";Save();
                try{
                    var s=Json.Serializer().Deserialize<Settings>(Json.Serializer().Serialize(settings()));s.DownloadFolder=j.Folder;
                    await transfer(s,j,active.Token,delegate(string raw){
                        var lines=Rules.Redact(raw).Split(new[]{'\r','\n'},StringSplitOptions.RemoveEmptyEntries);
                        if(lines.Length>0){string text=lines[lines.Length-1];j.LastOutput=text.Length>700?text.Substring(text.Length-700):text;}
                    });
                    j.State="Completed";j.Detail=L.T("Saved to: {0}",j.FilePath.Length>0?j.FilePath:j.Folder);
                    if(j.Warning.Length>0){j.Detail=j.Warning+Environment.NewLine+j.Detail;report(new InvalidOperationException(j.Title+": "+j.Warning));}
                }catch(OperationCanceledException){if(j.State=="Downloading")j.State=stopping?"Interrupted":"Cancelled";j.Detail="";}
                catch(Exception e){j.State="Failed";j.Detail=Rules.Redact(e.Message);}
                finally{active.Dispose();active=null;current=null;Save();}
            }
        }
        public void Cancel(DownloadJob j){if(j==null)return;if(j==current){j.State="Cancelled";active.Cancel();}else if(j.State=="Queued")j.State="Cancelled";Save();}
        public void Retry(DownloadJob j){if(j==null || j==current || j.State=="Downloading" || j.State=="Queued")return;j.State="Queued";j.Detail="";Save();Start();}
        public void Remove(DownloadJob j){if(j!=null && j!=current && j.State!="Queued"){Jobs.Remove(j);Save();}}
        // Only the list: the files stay where they are.
        public void ClearCompleted(){if(Jobs.RemoveAll(j=>j.State=="Completed")>0)Save();}
        public async Task Shutdown(){stopping=true;if(current!=null){current.State="Interrupted";active.Cancel();}foreach(var j in Jobs)if(j.State=="Queued")j.State="Interrupted";Save(true);await pump;}
    }
}
