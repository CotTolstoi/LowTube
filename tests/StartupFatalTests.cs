using System;
using System.IO;
using System.Runtime.CompilerServices;
using LowTube;

static class StartupFatalTests {
    static void Check(bool condition,string label){
        if(!condition)throw new Exception(label);
        Console.WriteLine("PASS: "+label);
    }
    [MethodImpl(MethodImplOptions.NoInlining)]
    static void Crash(){
        throw new InvalidOperationException("Synthetic early failure\nMissing 'C:\\Users\\PrivateUser\\secret folder\\file.txt'\n"+
            "Unreachable https://example.invalid/private-title?token=urlsecret\nQuery ?account=privatequery\n"+
            "Cookie: SID=privatesid\nSet-Cookie: sid=privatecookie\nAuthorization: Bearer privatebearer\n"+
            "Local file /home/private-user/secret.txt\nSession SID=privateassignment");
    }
    static void Main(){
        string dir=Path.Combine(Path.GetTempPath(),"LowTube fatal test "+Guid.NewGuid().ToString("N"));
        string path=Path.Combine(dir,"startup.txt");
        try{
            Check(!Directory.Exists(dir),"fatal fixture starts with no profile directory");
            try{Crash();}catch(InvalidOperationException ex){StartupTrace.RecordFatal(ex,dir);}
            string result=File.ReadAllText(path);
            Check(result.Contains("FATAL: System.InvalidOperationException") && result.Contains("Synthetic early failure") &&
                result.Contains("at StartupFatalTests.Crash"),"fatal type, message and frame synchronously written");
            foreach(var secret in new[]{"PrivateUser","secret folder","example.invalid","private-title","urlsecret","privatequery",
                "privatesid","privatecookie","privatebearer","private-user","privateassignment"})
                if(result.Contains(secret))throw new Exception("Fatal trace exposed fixture secret");
            Check(result.Contains("[path]") && result.Contains("[URL]") && result.Contains("[query]") &&
                result.Contains("[Private headers hidden]"),"fatal paths, URLs, queries and cookies redacted");
            StartupTrace.RecordFatal(new IOException("Unwritable test directory"),path);
            Check(File.Exists(path),"fatal write failure preserves original startup log");
        }finally{if(Directory.Exists(dir))Directory.Delete(dir,true);}
    }
}
