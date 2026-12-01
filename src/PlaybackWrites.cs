using System;
using System.Collections.Generic;
using System.Threading.Tasks;

namespace LowTube {
    // MainForm hands off snapshots. Only one worker writes these files at a time.
    internal sealed class PlaybackWrites {
        readonly object gate=new object();
        readonly Dictionary<string,Action> pending=new Dictionary<string,Action>();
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
                try{next.Value();}catch(Exception error){failed(error);}
            }
        }
    }
}
