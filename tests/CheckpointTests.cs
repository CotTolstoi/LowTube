using System;
using System.Collections.Generic;
using System.IO;
using LowTube;

static class CheckpointTests {
    static void Check(bool condition,string label) {
        if(!condition)throw new Exception(label);
        Console.WriteLine("PASS: "+label);
    }
    static void Drain(PlaybackWrites writer) {
        if(!writer.Flush().Wait(3000))throw new TimeoutException("Checkpoint writer did not complete");
    }
    static void Main() {
        string dir=Path.Combine(Path.GetTempPath(),"LowTube checkpoint "+Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(dir);
        try {
            string resume=Path.Combine(dir,"resume.json"),library=Path.Combine(dir,"watched.json");
            var errors=new List<Exception>();
            var writer=new PlaybackWrites(errors.Add);
            var checkpoints=new PlaybackCheckpoints(writer,resume,library);
            var watched=new Dictionary<string,WatchedVideo>();
            var points=new List<ResumePoint>();
            const string first="https://youtu.be/AbCdEfGhI01", second="https://youtu.be/AbCdEfGhI02";

            for(int pos=5;pos<=20;pos+=5) {
                if(WatchedRules.Update(watched,first,pos,100,false)!=WatchedUpdate.Unchanged)checkpoints.MarkWatchedDirty();
                ResumeRules.Record(points,first,"fixture",pos,100,false);
                checkpoints.SaveResume(points);
                Drain(writer);
                if(Json.Load(resume,new List<ResumePoint>())[0].Position!=pos)throw new Exception("Missing resume checkpoint");
            }
            Check(!File.Exists(library),"watched library skipped across four resume checkpoints");
            Check(WatchedRules.Update(watched,first,98,100,false)==WatchedUpdate.Completed,"watched completion threshold crossed");
            checkpoints.MarkWatchedDirty();
            checkpoints.FlushWatched(watched.Values);
            Drain(writer);
            Check(Json.Load(library,new List<WatchedVideo>())[0].Complete,"watched threshold persists immediately");
            Check(WatchedRules.Update(watched,first,98,100,false)==WatchedUpdate.Unchanged,"watched repeat stays clean");
            var marker=new DateTime(2001,1,1,0,0,0,DateTimeKind.Utc);
            File.SetLastWriteTimeUtc(library,marker);
            checkpoints.FlushWatched(watched.Values);
            Drain(writer);
            Check(File.GetLastWriteTimeUtc(library)==marker,"watched clean boundary avoids rewriting");

            WatchedRules.Update(watched,second,35,100,false);
            checkpoints.MarkWatchedDirty();
            checkpoints.FlushWatched(watched.Values); // Switch boundary.
            Drain(writer);
            Check(Json.Load(library,new List<WatchedVideo>()).Count==2,"watched switch flushes dirty progress");
            WatchedRules.Update(watched,second,45,100,false);
            checkpoints.MarkWatchedDirty();
            Directory.CreateDirectory(library+".tmp");
            checkpoints.FlushWatched(watched.Values);
            Drain(writer);
            Directory.Delete(library+".tmp");
            Check(errors.Count==1 && Json.Load(library,new List<WatchedVideo>()).Find(x=>!x.Complete).Position==35,
                "watched failed atomic write keeps last snapshot");
            checkpoints.FlushWatched(watched.Values); // Stop or shutdown retries the pending revision.
            Drain(writer);
            Check(Json.Load(library,new List<WatchedVideo>()).Find(x=>!x.Complete).Position==45 && !File.Exists(library+".tmp"),
                "watched stop flush retries and replaces atomically");
        }finally{Directory.Delete(dir,true);}
    }
}
