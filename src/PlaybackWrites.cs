using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;

namespace LowTube {
    // Resume checkpoints are frequent. Watched snapshots are queued by the UI
    // at completion or a playback boundary, and confirmed by the writer thread.
    internal sealed class PlaybackCheckpoints {
        readonly PlaybackWrites writes;
        readonly string resumePath, watchedPath;
        long revision, queued, persisted;

        internal PlaybackCheckpoints(PlaybackWrites writes, string resumePath, string watchedPath) {
            this.writes=writes;
            this.resumePath=resumePath;
            this.watchedPath=watchedPath;
        }
        internal void MarkWatchedDirty(){revision++;}
        internal void SaveResume(IEnumerable<ResumePoint> points,bool durable=false){
            var snapshot=points.ToArray();
            writes.Queue(resumePath,()=>{if(durable)Json.SaveDurable(resumePath,snapshot);else Json.Save(resumePath,snapshot);});
        }
        internal void FlushWatched(IEnumerable<WatchedVideo> videos){
            long current=revision;
            if(current==Interlocked.Read(ref queued) || current==Interlocked.Read(ref persisted))return;
            var snapshot=videos.ToArray();
            Interlocked.Exchange(ref queued,current);
            writes.Queue(watchedPath,()=>{
                try{
                    Json.SaveDurable(watchedPath,snapshot.OrderByDescending(x=>x.Updated).Take(5000).ToList());
                    Interlocked.Exchange(ref persisted,current);
                }finally{Interlocked.CompareExchange(ref queued,0,current);}
            });
        }
    }

    // MainForm hands off snapshots. Only one worker writes these files at a time.
    internal sealed class PlaybackWrites {
        readonly object gate=new object();
        readonly Dictionary<string,Action> pending=new Dictionary<string,Action>();
        readonly HashSet<string> refused=new HashSet<string>();
        Task worker=Task.FromResult(false);
        readonly Action<Exception> failed;

        public PlaybackWrites(Action<Exception> failed){this.failed=failed;}

        public void Queue(string path,Action write){
            lock(gate){
                pending[path]=write;
                if(worker.IsCompleted)worker=Task.Run((Action)Drain);
            }
        }

        public Task Flush(){lock(gate)return worker;}

        void Drain(){
            while(true){
                KeyValuePair<string,Action> next=default(KeyValuePair<string,Action>);
                lock(gate){
                    if(pending.Count==0){worker=Task.FromResult(false);return;}
                    foreach(var item in pending){next=item;break;}
                    pending.Remove(next.Key);
                }
                try{next.Value();}
                catch(UnreadDataException error){if(refused.Add(next.Key))failed(error);}
                catch(Exception error){failed(error);}
            }
        }
    }
}
