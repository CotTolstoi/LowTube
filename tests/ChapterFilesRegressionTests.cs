using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Reflection;
using LowTube;

// Uses real processes with TEMP redirected; mpv is not started.
public static class ChapterFilesRegressionTests {
    static void Check(bool ok,string name){
        if(!ok)throw new Exception("FAIL: "+name);
        Console.WriteLine("PASS: "+name);
    }
    static string Stage(string session){
        return Chapters.WriteTempFile(Chapters.TempDirectory(),session,new List<ChapterEntry>{new ChapterEntry{Title="A",Start=0},new ChapterEntry{Title="B",Start=60}},120);
    }
    // The cleanup Player.PrepareCore runs before it starts mpv.
    static void PlayerStart(){Chapters.CleanupDirectory(Chapters.TempDirectory());}
    static Process Start(string temp){
        var info=new ProcessStartInfo(Assembly.GetExecutingAssembly().Location,"copy"){UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true};
        info.EnvironmentVariables["TEMP"]=info.EnvironmentVariables["TMP"]=temp;return Process.Start(info);
    }
    public static int Main(string[] args){
        if(args.Length==1){PlayerStart();Console.WriteLine(Stage("abc123"));Console.In.ReadToEnd();return 0;}
        string temp=Path.Combine(Path.GetTempPath(),"lowtube-chapters-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(temp);
        Process first=null,second=null,third=null;
        try{
            Environment.SetEnvironmentVariable("TEMP",temp);Environment.SetEnvironmentVariable("TMP",temp);
            Check(Path.GetTempPath().StartsWith(temp,StringComparison.OrdinalIgnoreCase),"temporary folder is isolated");
            string root=Path.Combine(temp,"LowTube");Directory.CreateDirectory(root);
            string legacy=Path.Combine(root,"chapters-old.ffmeta"),recent=Path.Combine(root,"chapters-new.ffmeta");
            File.WriteAllText(legacy,"x");File.SetLastWriteTimeUtc(legacy,DateTime.UtcNow.AddDays(-2));File.WriteAllText(recent,"x");

            first=Start(temp);string staged=first.StandardOutput.ReadLine();
            Check(File.Exists(staged),"first player stages a chapter file");
            second=Start(temp);string other=second.StandardOutput.ReadLine();
            Check(File.Exists(staged) && File.Exists(other) && staged!=other,"starting a second player keeps the chapters staged by the first");
            Check(!File.Exists(legacy) && File.Exists(recent),"only old files of the previous shared layout are removed");
            string own=Stage("leftover");PlayerStart();
            Check(!File.Exists(own) && File.Exists(staged),"a restarted player removes its own leftovers only");

            first.Kill();first.WaitForExit();
            third=Start(temp);third.StandardOutput.ReadLine();
            Check(!Directory.Exists(Path.GetDirectoryName(staged)) && File.Exists(other),"the folder of a crashed player is removed at the next start");
            return 0;
        }catch(Exception e){Console.WriteLine(e);return 1;}
        finally{
            foreach(var p in new[]{first,second,third})if(p!=null){if(!p.HasExited){p.Kill();p.WaitForExit();}p.Dispose();}
            var marker=typeof(Chapters).GetField("ownMarker",BindingFlags.Static|BindingFlags.NonPublic);
            if(marker!=null && marker.GetValue(null)!=null)((FileStream)marker.GetValue(null)).Dispose();
            Directory.Delete(temp,true);
        }
    }
}
