using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Pipes;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace LowTube {
    internal sealed class PlayerIpc : IDisposable {
        readonly NamedPipeClientStream pipe;
        readonly SemaphoreSlim writer=new SemaphoreSlim(1,1);
        readonly object gate=new object();
        readonly Dictionary<int,TaskCompletionSource<object>> requests=new Dictionary<int,TaskCompletionSource<object>>();
        int nextId;
        bool closed;

        public PlayerIpc(NamedPipeClientStream pipe){this.pipe=pipe;}

        public async Task<object> Send(object[] command){
            var reply=new TaskCompletionSource<object>(TaskCreationOptions.RunContinuationsAsynchronously);
            int id;
            lock(gate){
                if(closed)throw Disconnected();
                id=unchecked(++nextId);
                requests.Add(id,reply);
            }
            try{
                using(var timeout=new CancellationTokenSource(1500)){
                    try{
                        var bytes=Encoding.UTF8.GetBytes(Json.Serializer().Serialize(new{command=command,request_id=id})+"\n");
                        await writer.WaitAsync(timeout.Token).ConfigureAwait(false);
                        try{await pipe.WriteAsync(bytes,0,bytes.Length,timeout.Token).ConfigureAwait(false);}
                        catch(OperationCanceledException){Dispose();throw;}
                        finally{writer.Release();}
                        var expired=new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
                        using(timeout.Token.Register(()=>expired.TrySetResult(true)))
                            if(await Task.WhenAny(reply.Task,expired.Task).ConfigureAwait(false)!=reply.Task)
                                throw new TimeoutException(L.T("mpv did not respond."));
                        return await reply.Task.ConfigureAwait(false);
                    }catch(OperationCanceledException){
                        if(!timeout.IsCancellationRequested)throw Disconnected();
                        throw new TimeoutException(L.T("mpv did not respond."));
                    }
                }
            }finally{lock(gate)requests.Remove(id);}
        }

        public bool ReceiveReply(Dictionary<string,object> message){
            int id;
            if(!Int32.TryParse(Json.Str(message,"request_id"),out id))return false;
            TaskCompletionSource<object> reply;
            lock(gate){
                if(!requests.TryGetValue(id,out reply))return true;
                requests.Remove(id);
            }
            string error=Json.Str(message,"error");
            if(error=="success"){
                object data;message.TryGetValue("data",out data);
                reply.TrySetResult(data);
            }else reply.TrySetException(new InvalidOperationException("mpv: "+error));
            return true;
        }

        static IOException Disconnected(){return new IOException(L.T("mpv did not respond."));}

        public void Dispose(){
            lock(gate){
                if(closed)return;
                closed=true;
                foreach(var request in requests.Values)request.TrySetCanceled();
                requests.Clear();
            }
            pipe.Dispose();
        }
    }
}
