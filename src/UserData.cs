using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading;

namespace LowTube {
    // Files the user would miss (settings, queue, playlists, subscriptions, history...).
    // A failed read must not look like an empty list that the next save writes back.
    // Disposable caches keep the silent fallback of Json.Load.
    public static class UserData {
        const int DamagedCopies=3;
        sealed class Issue {public string File,Copy,Text;}
        static readonly object gate=new object();
        static readonly HashSet<string> unread=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        static readonly List<Issue> issues=new List<Issue>();
        public static event Action IssueAdded;

        // strict: throw while the file is held by another program. For callers that
        // write the loaded value straight back and can show the error.
        public static T Load<T>(string path,T fallback,bool strict=false){
            for(int attempt=1;;attempt++)try{
                if(!File.Exists(path)){Loaded(path);return fallback;}
                string text=Read(path);
                try{
                    if(text==null)throw new ArgumentException("User data exceeds limit.");
                    T value=Json.Serializer().Deserialize<T>(text);Loaded(path);return value;
                }
                catch(ArgumentException){}
                catch(InvalidOperationException){}
                string copy=SetAside(path);Loaded(path);Report(path,copy);return fallback;
            }catch(Exception e){
                if(!(e is IOException) && !(e is UnauthorizedAccessException))throw;
                if(attempt<5){Thread.Sleep(50*attempt);continue;}
                if(strict)throw new IOException(L.T("{0} is in use by another program or cannot be read. Try again.",Path.GetFileName(path)),e);
                bool added;lock(gate)added=unread.Add(path);
                if(added)Report(path,null);
                return fallback;
            }
        }
        internal static string Read(string path){
            using(var stream=new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.ReadWrite|FileShare.Delete)){
                if(stream.Length>32*1024*1024)return null;
                using(var reader=new StreamReader(stream,Encoding.UTF8,true))return reader.ReadToEnd();
            }
        }
        static void Loaded(string path){lock(gate)unread.Remove(path);}
        // Moved once, under a name no save ever uses, so later saves cannot rotate it away.
        static string SetAside(string path){
            string name=path+".damaged-"+DateTime.UtcNow.ToString("yyyyMMdd-HHmmss-fff",System.Globalization.CultureInfo.InvariantCulture);
            File.Move(path,name);
            foreach(string old in Damaged(path).OrderByDescending(x=>x,StringComparer.Ordinal).Skip(DamagedCopies))Delete(old);
            return Path.GetFileName(name);
        }
        static string[] Damaged(string path){
            string folder=Path.GetDirectoryName(path);
            return Directory.Exists(folder)?Directory.GetFiles(folder,Path.GetFileName(path)+".damaged-*"):new string[0];
        }
        static void Delete(string path){try{File.Delete(path);}catch(IOException){}catch(UnauthorizedAccessException){}}
        internal static void Notice(string text){Report(new Issue{Text=text});}
        static void Report(string path,string copy){Report(new Issue{File=Path.GetFileName(path),Copy=copy});}
        static void Report(Issue issue){
            lock(gate)issues.Add(issue);
            var added=IssueAdded;if(added!=null)added();
        }
        // Translated when shown: settings.json is read before the language is known.
        public static List<string> TakeIssues(){
            lock(gate){
                var result=issues.Select(x=>x.Text!=null?x.Text:x.Copy==null?Unread(x.File):L.T("{0} was damaged and could not be loaded. The original was kept as {1} in the LowTube data folder.",x.File,x.Copy)).ToList();
                issues.Clear();return result;
            }
        }
        static string Unread(string file){return L.T("{0} could not be read. It is left unchanged, and changes to it are not saved until LowTube is restarted.",file);}
        internal static void RequireLoaded(string path){
            lock(gate)if(!unread.Contains(path))return;
            throw new UnreadDataException(Unread(Path.GetFileName(path)));
        }
        // The user asked to erase this list: drop every copy that would still hold it.
        public static void Forget(string path){
            bool skipped;lock(gate)skipped=unread.Remove(path);
            if(skipped)Delete(path);
            try{foreach(string copy in Damaged(path))Delete(copy);}catch(IOException){}catch(UnauthorizedAccessException){}
        }
    }
    public sealed class UnreadDataException : IOException {
        public UnreadDataException(string message):base(message){}
    }
}
