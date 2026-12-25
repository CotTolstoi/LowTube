using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using System.Threading;

namespace LowTube {
    public enum InstanceEntry { Acquired, Shown, NoAnswer }
    // User lists are loaded once and saved whole, so two windows on one data folder
    // overwrite each other. The names are local to the Windows session and keyed by that folder.
    public sealed class SingleInstance : IDisposable {
        readonly Mutex owner;
        readonly EventWaitHandle request,answer;
        RegisteredWaitHandle listening;
        bool owned;
        public SingleInstance(string folder){
            string name=Name(folder);bool created;
            // An elevated copy must stay reachable for a normal launch by the same user.
            var user=WindowsIdentity.GetCurrent().User;
            var mutexRights=new MutexSecurity();mutexRights.AddAccessRule(new MutexAccessRule(user,MutexRights.FullControl,AccessControlType.Allow));
            var eventRights=new EventWaitHandleSecurity();eventRights.AddAccessRule(new EventWaitHandleAccessRule(user,EventWaitHandleRights.FullControl,AccessControlType.Allow));
            owner=new Mutex(false,name,out created,mutexRights);
            request=new EventWaitHandle(false,EventResetMode.AutoReset,name+".request",out created,eventRights);
            answer=new EventWaitHandle(false,EventResetMode.ManualReset,name+".answer",out created,eventRights);
        }
        // The guard is a safety net: if Windows refuses the names, LowTube still starts.
        public static SingleInstance Open(string folder){
            try{return new SingleInstance(folder);}
            catch(UnauthorizedAccessException){}catch(IOException){}catch(WaitHandleCannotBeOpenedException){}
            return null;
        }
        public static string Name(string folder){
            string full=Path.GetFullPath(folder).TrimEnd('\\','/').ToUpperInvariant();
            using(var sha=SHA256.Create())return @"Local\LowTube-"+BitConverter.ToString(sha.ComputeHash(Encoding.UTF8.GetBytes(full)),0,16).Replace("-","");
        }
        // Call from the thread that later disposes this object: Windows ties a mutex to its thread.
        // Waits for whichever comes first: the other copy shows its window, or it exits.
        public InstanceEntry Enter(int timeoutMs){
            if(owned)return InstanceEntry.Acquired;
            var clock=System.Diagnostics.Stopwatch.StartNew();bool asked=false;
            while(true){
                int left=(int)Math.Max(0,timeoutMs-clock.ElapsedMilliseconds),index;
                try{index=WaitHandle.WaitAny(asked?new WaitHandle[]{owner,answer}:new WaitHandle[]{owner},asked?Math.Min(1000,left):0);}
                catch(AbandonedMutexException){index=0;} // The other copy crashed or was closed by force.
                if(index==0){owned=true;return InstanceEntry.Acquired;}
                if(index==1)return InstanceEntry.Shown;
                if(asked && clock.ElapsedMilliseconds>=timeoutMs)return InstanceEntry.NoAnswer;
                if(!asked){AllowSetForegroundWindow(-1);answer.Reset();asked=true;}
                request.Set();
            }
        }
        // show receives a callback to confirm that the window is really in front. No
        // confirmation (hung or closing window) keeps the second launch waiting.
        public void Listen(Action<Action> show){
            if(listening!=null)return;
            listening=ThreadPool.RegisterWaitForSingleObject(request,delegate{
                show(delegate{try{answer.Set();}catch(ObjectDisposedException){}});
            },null,Timeout.Infinite,false);
        }
        public void Dispose(){
            if(listening!=null){listening.Unregister(null);listening=null;}
            if(owned){owned=false;owner.ReleaseMutex();}
            owner.Dispose();request.Dispose();answer.Dispose();
        }
        [DllImport("user32.dll")] static extern bool AllowSetForegroundWindow(int processId);
        [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr window);
        [DllImport("user32.dll")] static extern bool IsIconic(IntPtr window);
        [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr window,int command);
        [DllImport("user32.dll")] static extern IntPtr GetLastActivePopup(IntPtr window);
        internal static void BringToFront(IntPtr window){
            if(IsIconic(window))ShowWindow(window,9);
            // An open dialog is the window that accepts input.
            SetForegroundWindow(GetLastActivePopup(window));
        }
    }
}
