using System;
using System.Collections;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

// A failed read of a user file must never end in that file being replaced by an empty one.
public static class DataStoreRegressionTests {
    const BindingFlags Any=BindingFlags.Instance|BindingFlags.Static|BindingFlags.Public|BindingFlags.NonPublic;
    static string data;
    static void Check(bool ok,string name){
        if(!ok)throw new Exception("FAIL: "+name);
        Console.WriteLine("PASS: "+name);
    }
    static string At(string name){return Path.Combine(data,name);}
    static string[] Copies(string name){return Directory.GetFiles(data,name+".*").Where(x=>Path.GetFileName(x)!=name && !x.EndsWith(".tmp",StringComparison.Ordinal)).ToArray();}
    static bool Kept(string name,byte[] original){return Copies(name).Any(x=>File.ReadAllBytes(x).SequenceEqual(original));}
    static FileStream Hold(string path){return new FileStream(path,FileMode.Open,FileAccess.ReadWrite,FileShare.None);}
    static object Field(object o,string name){return o.GetType().GetField(name,Any).GetValue(o);}
    static object Call(object o,string name,params object[] args){
        var method=o.GetType().GetMethods(Any).First(m=>m.Name==name && m.GetParameters().Length>=args.Length);
        return method.Invoke(o,args.Concat(method.GetParameters().Skip(args.Length).Select(p=>p.DefaultValue)).ToArray());
    }
    static string Id(int i){return "UC"+i.ToString("0000000000000000000000");}
    static DownloadManager Downloads(List<Exception> errors){return new DownloadManager(At("downloads.json"),()=>new Settings(),errors.Add,(s,j,ct,p)=>Task.FromResult(0));}
    static byte[] Jobs(int count){
        Json.Save(At("downloads.json"),Enumerable.Range(0,count).Select(i=>new DownloadJob{Title="job "+i,State="Completed"}).ToList());
        return File.ReadAllBytes(At("downloads.json"));
    }
    static void Clean(){foreach(string file in Directory.GetFiles(data))File.Delete(file);}

    static void Damaged(){
        foreach(string kind in new[]{"zero-filled","truncated","misshapen","oversized"}){
            Clean();byte[] original=Jobs(30);
            if(kind=="zero-filled")original=new byte[original.Length];
            else if(kind=="truncated")original=original.Take(original.Length-20).ToArray();
            else if(kind=="misshapen")original=Encoding.UTF8.GetBytes("[{\"Title\":{}}]");
            else original=Encoding.UTF8.GetBytes("[]"+new string(' ',32*1024*1024));
            File.WriteAllBytes(At("downloads.json"),original);
            var errors=new List<Exception>();var manager=Downloads(errors);
            manager.Save();manager.Shutdown().Wait();
            Check(Kept("downloads.json",original),kind+" downloads file is kept after two saves of the empty list");
            Check(errors.Count==0 && Json.Load(At("downloads.json"),new List<DownloadJob>{null}).Count==0,kind+" downloads file does not block new saves");
        }
        Clean();var seen=new List<byte[]>();
        for(int i=0;i<6;i++){
            var bytes=Encoding.UTF8.GetBytes("damage "+i);seen.Add(bytes);File.WriteAllBytes(At("downloads.json"),bytes);
            Downloads(new List<Exception>()).Save();Thread.Sleep(5);
        }
        Check(Copies("downloads.json").Length==3 && Kept("downloads.json",seen[5]) && Kept("downloads.json",seen[4]),"copies of damaged files are limited to the newest three");
    }
    static void Locked(){
        Clean();byte[] original=Jobs(30);var errors=new List<Exception>();DownloadManager manager;
        using(Hold(At("downloads.json")))manager=Downloads(errors);
        manager.Save();manager.Shutdown().Wait();
        Check(File.ReadAllBytes(At("downloads.json")).SequenceEqual(original),"a file locked during startup is not overwritten after the lock is gone");
        Check(errors.Count>0 && errors.All(e=>e.Message.Contains("downloads.json")),"refused saves are reported with the file name");
        Check(Downloads(errors).Jobs.Count==30,"the list is back after the next start");

        byte[] brief=Jobs(12);var hold=Hold(At("downloads.json"));
        var release=Task.Run(()=>{Thread.Sleep(120);hold.Dispose();});
        Check(Downloads(errors).Jobs.Count==12,"a lock that lasts a moment is waited out");release.Wait();
        Check(File.ReadAllBytes(At("downloads.json")).SequenceEqual(brief),"waiting for a lock does not modify the file");
    }
    static void Subscriptions(){
        Clean();LocalFeeds.Save(Enumerable.Range(0,40).Select(i=>new LocalChannel{Id=Id(i),Title="c"+i}).ToList());
        byte[] original=File.ReadAllBytes(LocalFeeds.StorePath);bool refused=false;
        var edited=LocalFeeds.LoadForEdit();
        using(var form=new MainForm()){
            var handle=form.Handle;form.GetType().GetField("initializing",Any).SetValue(form,false);
            Action subscribe=delegate{
                var work=(Task)Call(form,"Subscribe",new Video{ChannelId=Id(99),Channel="new"});
                while(!work.IsCompleted){Application.DoEvents();Thread.Sleep(5);}
            };
            using(Hold(LocalFeeds.StorePath)){
                Check(LocalFeeds.Load().Count==0,"display code tolerates a locked subscriptions file");
                Check(((Label)Field(form,"status")).Text==L.T("{0} is in use by another program or cannot be read. Try again.","subscriptions.json"),"the notice about a locked subscriptions file does not ask for a restart");
                subscribe();
            }
            Check(File.ReadAllBytes(LocalFeeds.StorePath).SequenceEqual(original),"subscribing while the file is locked keeps the other subscriptions");
            LocalFeeds.Save(edited);
            Check(LocalFeeds.Load().Count==40,"a list opened for editing can still be saved after a view met a locked file");
            subscribe();
            Check(LocalFeeds.Load().Count==41,"subscribing works again once the file can be read");
        }
        using(Hold(LocalFeeds.StorePath))using(var dialog=new ChannelsForm(new Settings())){
            var buttons=All(dialog).OfType<Button>().ToList();
            refused=!buttons.First(b=>b.Text==L.T("Add channel")).Enabled && !buttons.First(b=>b.Text==L.T("Remove channel")).Enabled && buttons.First(b=>b.Text==L.T("Close")).Enabled;
        }
        Check(refused,"the channel editor cannot save over a list it could not read");
    }
    static IEnumerable<Control> All(Control root){foreach(Control child in root.Controls){yield return child;foreach(var nested in All(child))yield return nested;}}
    static void Workspace(){
        Clean();
        var files=new Dictionary<string,byte[]>();
        Json.Save(At("settings.json"),new Settings{Language="uk",Theme="dark"});
        Json.Save(At("watch-queue.json"),new List<WatchEntry>{new WatchEntry{Video=new Video{Url="https://youtu.be/abcdefghijk"}}});
        Json.Save(At("resume.json"),new List<ResumePoint>{new ResumePoint{Key="abcdefghijk",Position=60,Duration=600}});
        Json.Save(At("watched.json"),new List<WatchedVideo>{new WatchedVideo{Key="abcdefghijk",Position=60,Duration=600}});
        Json.Save(At("local-playlists.json"),new List<LocalPlaylist>{new LocalPlaylist{Name="Old"}});
        foreach(string file in Directory.GetFiles(data))files[file]=File.ReadAllBytes(file);
        UserData.TakeIssues();
        var held=files.Keys.Select(Hold).ToList();MainForm form;
        try{form=new MainForm();}finally{foreach(var stream in held)stream.Dispose();}
        using(form){
            Check(UserData.TakeIssues().Count==5,"every unreadable file is reported once");
            // The writes made by the form when it closes.
            Call(form,"SaveSettings");Call(form,"SaveResume");Call(form,"SaveResume");Call(form,"FlushWatched");Call(form,"SaveQueue");Call(form,"SaveLocalPlaylists");
            var writes=Field(form,"playbackWrites");((Task)Call(writes,"Flush")).Wait();
            foreach(var file in files)Check(File.ReadAllBytes(file.Key).SequenceEqual(file.Value),Path.GetFileName(file.Key)+" is unchanged when it could not be read at startup");
            var handle=form.Handle;var log=(TextBoxBase)Field(form,"log");Application.DoEvents(); // Messages are posted to the window.
            foreach(string edit in new[]{"first","second"}){
                int before=log.TextLength;Call(form,"SaveLocalPlaylists");((Task)Call(writes,"Flush")).Wait();Application.DoEvents();
                Check(log.Text.Substring(before).Contains("local-playlists.json"),"the "+edit+" playlist edit that cannot be saved is reported");
            }
            UserData.Forget(At("resume.json"));Call(form,"SaveResume");((Task)Call(writes,"Flush")).Wait();
            Check(Json.Load<List<ResumePoint>>(At("resume.json"),null).Count==0,"clearing history still erases a file that could not be read");
        }
        L.Set("en");
        foreach(string file in files.Keys)File.WriteAllBytes(file,new byte[40]);
        using(form=new MainForm()){
            Call(form,"SaveSettings");Call(form,"SaveResume");Call(form,"FlushWatched");Call(form,"SaveQueue");Call(form,"SaveLocalPlaylists");
            ((Task)Call(Field(form,"playbackWrites"),"Flush")).Wait();
            foreach(var file in files)Check(Kept(Path.GetFileName(file.Key),new byte[40]),"damaged "+Path.GetFileName(file.Key)+" is kept beside the new file");
        }
        var notes=UserData.TakeIssues();
        Check(notes.Count==5 && notes.All(x=>x.Contains(".damaged-")),"the notice names the preserved copy");
        UserData.Forget(At("resume.json"));
        Check(Copies("resume.json").Length==0 && Copies("watched.json").Length==1,"clearing history removes only its own damaged copies");
        File.WriteAllText(At("cache.json"),"broken");Json.Load(At("cache.json"),new List<Video>());
        Check(Copies("cache.json").Length==0 && UserData.TakeIssues().Count==0,"disposable caches are still dropped silently");
        Json.SaveDurable(At("durable.json"),new Settings{Height=480});Json.SaveDurable(At("durable.json"),new Settings{Height=360});
        Check(Json.Load(At("durable.json"),new Settings()).Height==360 && !File.Exists(At("durable.json.tmp")),"durable save replaces the file atomically");
    }
    static void PlaylistsDoNotWaitForTheDisk(){
        Clean();string path=At("local-playlists.json");
        using(var form=new MainForm())using(var disk=new ManualResetEvent(false)){
            var handle=form.Handle;var writes=Field(form,"playbackWrites");
            var lists=(List<LocalPlaylist>)Field(form,"localPlaylists");
            try{
                Call(writes,"Queue",At("slow-disk"),new Action(()=>disk.WaitOne(10000)));
                lists.Add(new LocalPlaylist{Name="First"});Call(form,"SaveLocalPlaylists");
                lists.Add(new LocalPlaylist{Name="Second"});Call(form,"SaveLocalPlaylists");
                Check(!File.Exists(path),"editing a local playlist does not write to the disk on the UI thread");
                lists[1].Name="Not saved yet";
            }finally{disk.Set();}
            ((Task)Call(writes,"Flush")).Wait();
            Check(String.Join(",",Json.Load(path,new List<LocalPlaylist>()).Select(p=>p.Name))=="First,Second","the last saved state of the local playlists is written, unchanged by later edits");
        }
    }
    [STAThread] public static int Main(){
        data=Path.Combine(Path.GetTempPath(),"lowtube-store-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(data);
        typeof(Paths).GetField("Data").SetValue(null,data);
        try{
            if(Paths.Data!=data)throw new Exception("profile is not isolated");
            // Otherwise the first DoEvents drops the context and the form's continuations run on pool threads.
            WindowsFormsSynchronizationContext.AutoInstall = false;
            SynchronizationContext.SetSynchronizationContext(new WindowsFormsSynchronizationContext());
            L.Set("en");Damaged();Locked();Subscriptions();Workspace();PlaylistsDoNotWaitForTheDisk();return 0;
        }catch(Exception e){Console.WriteLine(e);return 1;}
        finally{Directory.Delete(data,true);}
    }
}
