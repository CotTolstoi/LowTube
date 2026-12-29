using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

// Choosing and queueing the videos of a playlist, what is put inside the files, interrupted jobs and media keys. No network.
public static class PlaylistDownloadRegressionTests {
    const BindingFlags Any=BindingFlags.Instance|BindingFlags.Static|BindingFlags.Public|BindingFlags.NonPublic;
    static void Check(bool ok,string name){if(!ok)throw new Exception("FAIL: "+name);Console.WriteLine("PASS: "+name);}
    static T Get<T>(object o,string name){return (T)o.GetType().GetField(name,Any).GetValue(o);}
    static void Set(object o,string name,object value){o.GetType().GetField(name,Any).SetValue(o,value);}
    static object Call(object o,string name,params object[] args){return o.GetType().GetMethods(Any).First(x=>x.Name==name && x.GetParameters().Length==args.Length && x.GetParameters().Zip(args,(p,a)=>a==null || p.ParameterType.IsInstanceOfType(a)).All(x2=>x2)).Invoke(o,args);}
    static string Id(int n){return "vid"+n.ToString("00000000");}
    static Video Row(int n){return new Video{Id=Id(n),Url="https://www.youtube.com/watch?v="+Id(n),Title="T"+n,Duration="1:00"};}
    static string After(List<string> args,string name){return args[args.IndexOf(name)+1];}

    static void Arguments(){
        var s=new Settings{Height=360,H264=true,Fps30=true,DownloadFps30=true};
        Func<string,DownloadSelection> best=kind=>new DownloadSelection{Kind=kind,Best=true,Height=1080,Embed=true,Bitrate=256};
        var mp4=Rules.DownloadArgs(s,"MP4",best("MP4"));
        Check(After(mp4,"-f").Contains("[height<=1080]") && !After(mp4,"-f").Contains("360") && !After(mp4,"-f").Contains("fps<="),"a playlist uses its own height and frame rate, not the ones of playback");
        var mkv=Rules.DownloadArgs(s,"MKV",best("MKV"));
        Check(!After(mkv,"-f").Contains("avc1") && After(mkv,"--output").Contains("-mkv]"),"MKV takes any codec unless H.264 is chosen, and never replaces an MP4 of the same stream");
        var chosen=best("MKV");chosen.H264=true;chosen.Fps30=true;Check(After(Rules.DownloadArgs(s,"MKV",chosen),"-f").Contains("[fps<=?30][vcodec^=avc1]"),"both limits are applied when chosen");
        Check(After(Rules.DownloadArgs(s,"MP3",best("MP3")),"--audio-quality")=="256K","MP3 uses the chosen bitrate");
        foreach(string kind in new[]{"MP4","MKV","WebM","M4A","MP3","Opus"}){
            var a=Rules.DownloadArgs(s,kind,best(kind));bool cover=kind!="WebM" && kind!="Opus";
            Check(a.Contains("--embed-metadata") && a.Contains("--embed-chapters") && a.Contains("--embed-thumbnail")==cover,kind+(cover?" gets a title, chapters and a cover":" gets a title and chapters; it cannot hold a cover"));
            var plain=best(kind);plain.Embed=false;Check(!Rules.DownloadArgs(s,kind,plain).Any(x=>x.StartsWith("--embed",StringComparison.Ordinal)),kind+" stays as it is when this is switched off");
        }
        Check(After(mp4,"--ppa").EndsWith("-disposition:v:1 attached_pic",StringComparison.Ordinal) && After(Rules.DownloadArgs(s,"M4A",best("M4A")),"--ppa").EndsWith("-disposition:v:0 attached_pic",StringComparison.Ordinal),"the cover is marked as a picture, not as a second video");
        Check(mp4.Contains("Metadata+ffmpeg_o:-map -0:v:1?") && !Rules.DownloadArgs(s,"MKV",best("MKV")).Contains("--ppa"),"a repeated MP4 download replaces the old cover first, so its chapters keep their times");
        var old=Json.Serializer().Deserialize<DownloadSelection>("{\"Kind\":\"MP4\",\"FormatId\":\"137\",\"Height\":1080}");
        Check(!old.Best && !old.Embed && After(Rules.DownloadArgs(s,"MP4",old),"-f")=="137+ba[ext=m4a]","a job saved by an older version is downloaded as before");
    }
    static void Folders(){
        Func<string,string> name=PlaylistDownloadForm.FolderName;
        Check(name("A: B/C\\D? \"x\"")=="A B C D x" && name("Музика 🎵")=="Музика 🎵","characters that Windows refuses are replaced");
        Check(name("..\\..\\x")=="x" || !name("..\\..\\x").Contains("\\"),"a title cannot lead out of the download folder");
        Check(name(" . . ")=="Playlist" && name(null)=="Playlist" && name("con")=="_con" && name("LPT1.x")=="_LPT1.x" && name("Console")=="Console","empty and reserved names");
        string emoji=new String('a',79)+"🎵";Check(name(emoji)==new String('a',79) && name(new String('b',300)).Length==80,"a long title is cut without breaking a character");
    }
    static async Task Dialog(){
        var pages=new List<TaskCompletionSource<PlaylistBatch>>();CancellationToken token=CancellationToken.None;var asked=new List<int>();
        var present=new Dictionary<string,HashSet<string>>{{"MP4",new HashSet<string>{Id(2)}},{"MP3",new HashSet<string>{Id(1)}}};
        var f=new PlaylistDownloadForm(new Settings{DownloadHeight=720},"List",SystemFonts.MessageBoxFont,(page,ct)=>{asked.Add(page);token=ct;pages.Add(new TaskCompletionSource<PlaylistBatch>());return pages[pages.Count-1].Task;},kind=>present.ContainsKey(kind)?present[kind]:new HashSet<string>());
        var handle=f.Handle;var list=Get<CheckedListBox>(f,"list");var h=list.Handle;var download=Get<Button>(f,"download");var status=Get<Label>(f,"status");
        Func<string> marks=()=>String.Concat(Enumerable.Range(0,list.Items.Count).Select(i=>list.GetItemChecked(i)?"1":"0"));
        Check(!download.Enabled,"nothing can be downloaded before videos are loaded");
        Call(f,"BeginLoad");var live=Row(4);live.LiveStatus="is_live";
        pages[0].SetResult(new PlaylistBatch{Items=new List<Video>{Row(1),Row(2),Row(1),new Video{Url="https://www.youtube.com/playlist?list=PLx"},Row(3),live},HasMore=true});await Task.Delay(20);
        Check(list.Items.Count==4 && marks()=="1010" && asked.SequenceEqual(new[]{0,1}),"the first page is shown while the next one loads; repeats, finished files and broadcasts are not chosen");
        pages[1].SetException(new InvalidOperationException("offline"));await Get<Task>(f,"Loading");
        Check(status.Text=="offline" && Get<Button>(f,"retry").Enabled && list.Items.Count==4,"a failed page keeps the ones before it");
        list.SetItemChecked(2,false);var kind_=Get<ComboBox>(f,"kind");kind_.SelectedItem="MP3";
        Check(marks()=="0100","another format has other finished files; the user's own choice stays");
        Check(!Get<ComboBox>(f,"height").Enabled,"sound has no resolution");kind_.SelectedItem="MP4";
        Call(f,"BeginLoad");Check(asked.Last()==1,"trying again asks for the page that failed");
        pages[2].SetResult(new PlaylistBatch{Items=new List<Video>{Row(5)}});await Get<Task>(f,"Loading");
        Check(list.Items.Count==5 && marks()=="10001","the rest of the playlist follows");
        Call(f,"CheckAll",true);Check(marks()=="11101" && download.Text.Contains("(4)"),"Select all takes finished videos too, but no broadcast");
        Call(f,"Confirm");
        Check(f.DialogResult==DialogResult.OK && String.Join(",",f.Chosen.Select(x=>x.Title))=="T1,T2,T3,T5" && f.Selection.Best && f.Selection.Height==720 && f.Selection.Embed,"the chosen videos and the format are returned in order");
        f.Dispose();
        var big=new PlaylistDownloadForm(new Settings(),"Big",SystemFonts.MessageBoxFont,(page,ct)=>Task.FromResult(new PlaylistBatch{Items=Enumerable.Range(page*400,400).Select(Row).ToList(),HasMore=true}),x=>new HashSet<string>());
        handle=big.Handle;Call(big,"BeginLoad");await Get<Task>(big,"Loading");
        Check(Get<CheckedListBox>(big,"list").Items.Count==1000 && Get<Label>(big,"status").Text.Contains("1000"),"an endless list stops at the size of the downloads list and says so");
        big.Dispose();
        Check(Get<CancellationTokenSource>(big,"closing").IsCancellationRequested,"closing the window stops the loading");
    }
    static async Task Jobs(string folder){
        string path=Path.Combine(folder,"jobs.json"),done=Path.Combine(folder,"done.mp4");File.WriteAllText(done,"x");
        var started=new List<string>();var gate=new TaskCompletionSource<bool>();
        Json.Save(path,Enumerable.Range(0,998).Select(n=>new DownloadJob{Url=Row(n).Url,Title="T"+n,State=n==0?"Completed":n==1?"Completed":n==2?"Downloading":n==3?"Failed":"Cancelled",FilePath=n==0?done:n==1?done+".gone":"",Selection=new DownloadSelection{Kind="MP4"}}).ToList());
        var m=new DownloadManager(path,()=>new Settings(),e=>{throw e;},async (s,j,ct,p)=>{started.Add(j.Title+"|"+s.DownloadFolder);await gate.Task;});
        Check(m.Present("MP4").SetEquals(new[]{Id(0),Id(2)}) && m.Present("MP3").Count==0,"a file that was deleted, or failed, may be chosen again");
        var selection=new DownloadSelection{Kind="MP3",Best=true};
        Check(m.AddAll(new[]{Row(2001),Row(2002),Row(2003)},"D:\\X",selection)==2 && m.Jobs.Count==1000,"only as many as fit are added, and the number is known");
        Check(m.Jobs[998].Selection!=m.Jobs[999].Selection && m.Jobs[999].Selection.Best,"every job has its own copy of the format");
        await Task.Delay(30);Check(started.Count==1 && started[0]=="T2001|D:\\X","one at a time, in order, into the chosen folder");
        m.RetryAll("Interrupted");Check(m.Jobs[2].State=="Queued" && m.Jobs[3].State=="Failed","continuing takes only the interrupted jobs");
        m.RetryAll("Failed");Check(m.Jobs[3].State=="Queued" && m.Jobs[4].State=="Cancelled","retrying takes only the failed ones; cancelled jobs stay cancelled");
        gate.SetResult(true);await m.Shutdown();
        Check(new DownloadManager(path,()=>new Settings(),e=>{throw e;}).Jobs.Last().Selection.Best,"the format of a playlist survives a restart");
    }
    static async Task Window(string folder){
        typeof(Paths).GetField("Data").SetValue(null,folder);
        foreach(bool resume in new[]{false,true}){
            Json.Save(Path.Combine(folder,"settings.json"),new Settings{ResumeDownloads=resume,DownloadFolder=folder});L.Set("en");
            using(var form=new MainForm()){
                var handle=form.Handle;Set(form,"initializing",false);var started=new List<DownloadJob>();
                string jobs=Path.Combine(folder,"window-"+resume+".json");Json.Save(jobs,new List<DownloadJob>{new DownloadJob{Url=Row(1).Url,Title="old",Folder=folder,State="Downloading",Selection=new DownloadSelection{Kind="MP4"}}});
                Set(form,"downloads",new DownloadManager(jobs,()=>new Settings(),e=>{throw e;},(s,j,c,p)=>{started.Add(j);return Task.FromResult(0);}));
                Call(form,"OfferInterruptedDownloads");await Task.Delay(30);
                Check(started.Count==(resume?1:0) && Get<TextBox>(form,"log").Text.Contains("Interrupted downloads"),resume?"interrupted downloads continue at the start when this is chosen":"otherwise the user is only told about them");
                if(resume)continue;
                form.PlaylistDialogOverride=d=>{var h=d.Handle;Call(d,"BeginLoad");Call(d,"Confirm");return d.DialogResult==DialogResult.OK;};
                var local=new LocalPlaylist{Name="My: list"};local.Items.AddRange(new[]{Row(7),Row(8)});Call(form,"DownloadPlaylist",local);await Task.Delay(30);
                Check(started.Count==2 && started.All(x=>x.Folder==Path.Combine(folder,"My list")) && Get<Form>(form,"downloadsWindow")!=null,"a local playlist goes to its own folder and the downloads window opens");
                using(var menu=form.BuildVideoContextMenu(new Video{Kind="playlist",Url="https://www.youtube.com/playlist?list=PLx"}))Check(menu.Items.Cast<ToolStripItem>().Any(x=>x.Text=="Download playlist"),"the menu of a playlist offers the download");
                Keys(form);Get<Form>(form,"downloadsWindow").Close();
            }
        }
    }
    static void Keys(MainForm form){
        var calls=new List<string>();form.mediaKeys.Register=(w,id,key)=>{calls.Add("+"+key.ToString("X"));return true;};form.mediaKeys.Unregister=(w,id)=>{calls.Add("-");return true;};
        Set(form,"mediaAudio",true);Set(form,"miniPlayerVisible",true);Set(form,"mediaUrl",Row(1).Url);Set(form,"resumeSession","x"); // interrupted sound: nothing runs, but Play can continue it
        Call(form,"UpdateMediaKeys");Check(calls.Count==0,"media keys are left to other programs by default");
        Get<Settings>(form,"settings").MediaKeys=true;Call(form,"UpdateMediaKeys");Call(form,"UpdateMediaKeys");
        Check(String.Join("",calls)=="+B0+B1+B2+B3","they are taken once, only next, previous, stop and pause");
        Set(form,"mediaAudio",false);Call(form,"UpdateMediaKeys");Check(calls.Count==8 && !form.mediaKeys.Held,"video gives them back");
        calls.Clear();form.mediaKeys.Register=(w,id,key)=>false;Set(form,"mediaAudio",true);var log=Get<TextBox>(form,"log");int before=log.TextLength;
        Call(form,"UpdateMediaKeys");int after=log.TextLength;Check(after>before && log.Text.Contains("Another program uses the media keys."),"taken keys are reported");
        form.mediaKeys.Release();Check(calls.Count==0,"keys that were not received are not given back");
        Check(MediaKeyHolder.For(0x312,(IntPtr)(MediaKeyHolder.FirstId+3))==MediaKey.PlayPause && MediaKeyHolder.For(0x312,(IntPtr)1)==MediaKey.None && MediaKeyHolder.For(0x100,(IntPtr)MediaKeyHolder.FirstId)==MediaKey.None,"only LowTube's own key messages are read");
        Set(form,"resumeSession","");Set(form,"miniPlayerVisible",false);Call(form,"UpdateMediaKeys");
    }
    [STAThread] public static int Main(){
        string folder=Path.Combine(Path.GetTempPath(),"lowtube-playlist-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(folder);int result=1;
        Application.SetUnhandledExceptionMode(UnhandledExceptionMode.ThrowException);SynchronizationContext.SetSynchronizationContext(new WindowsFormsSynchronizationContext());L.Set("en");
        Func<Task> all=async delegate{try{Arguments();Folders();await Dialog();await Jobs(folder);await Window(folder);result=0;}catch(Exception e){Console.WriteLine(e);}Application.ExitThread();};
        SynchronizationContext.Current.Post(delegate{var run=all();},null);Application.Run();
        try{Directory.Delete(folder,true);}catch(IOException){}catch(UnauthorizedAccessException){}
        return result;
    }
}
