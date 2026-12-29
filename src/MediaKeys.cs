using System;
using System.Linq;
using System.Runtime.InteropServices;
using System.Windows.Forms;

namespace LowTube {
    internal enum MediaKey { None,Next,Previous,Stop,PlayPause }
    // The keys belong to the whole system, so they are held only while LowTube plays sound without a video window.
    internal sealed class MediaKeyHolder {
        internal const int Message=0x0312,FirstId=0x4C54;
        static readonly MediaKey[] keys={MediaKey.Next,MediaKey.Previous,MediaKey.Stop,MediaKey.PlayPause}; // from VK 0xB0
        [DllImport("user32.dll",EntryPoint="RegisterHotKey")]static extern bool NativeRegister(IntPtr window,int id,uint modifiers,uint key);
        [DllImport("user32.dll",EntryPoint="UnregisterHotKey")]static extern bool NativeUnregister(IntPtr window,int id);
        internal Func<IntPtr,int,uint,bool> Register=(window,id,key)=>NativeRegister(window,id,0x4000,key); // no repeat
        internal Func<IntPtr,int,bool> Unregister=(window,id)=>NativeUnregister(window,id);
        IntPtr owner;readonly bool[] held=new bool[4];
        internal bool Held {get{return owner!=IntPtr.Zero;}}
        // Returns false when another program has all of the keys.
        internal bool Hold(IntPtr window){
            if(owner==window)return true;
            Release();for(int i=0;i<keys.Length;i++)held[i]=Register(window,FirstId+i,(uint)(0xB0+i));
            owner=window;return held.Any(x=>x);
        }
        internal void Release(){
            if(owner==IntPtr.Zero)return;
            for(int i=0;i<keys.Length;i++)if(held[i]){Unregister(owner,FirstId+i);held[i]=false;}
            owner=IntPtr.Zero;
        }
        internal static MediaKey For(int message,IntPtr id){long i=(long)id-FirstId;return message==Message && i>=0 && i<keys.Length?keys[(int)i]:MediaKey.None;}
    }
    public sealed partial class MainForm {
        internal readonly MediaKeyHolder mediaKeys=new MediaKeyHolder();
        bool mediaKeysRefused;
        void UpdateMediaKeys(){
            bool wanted=settings.MediaKeys && !closing && !closePending && IsHandleCreated && mediaAudio && miniPlayerVisible && (player.Running || CanReopenInterrupted);
            if(!wanted){mediaKeys.Release();return;}
            if(mediaKeys.Hold(Handle)){mediaKeysRefused=false;return;}
            if(!mediaKeysRefused){mediaKeysRefused=true;Append(L.T("Another program uses the media keys."));}
        }
        async void TogglePause(){if(CanReopenInterrupted)await ReopenInterrupted();else await Control("cycle","pause");}
        async void RunMediaKey(MediaKey key){
            try{
                if(!mediaAudio || !miniPlayerVisible)return;
                if(key==MediaKey.PlayPause)TogglePause();
                else if(key==MediaKey.Next)await AdvanceQueue(true);
                else if(key==MediaKey.Previous)await RestartPlayback();
                else if(key==MediaKey.Stop)StopPlayer();
            }catch(Exception e){Error(e);}
        }
        protected override void WndProc(ref Message m){
            var key=MediaKeyHolder.For(m.Msg,m.WParam);if(key!=MediaKey.None){RunMediaKey(key);return;}
            base.WndProc(ref m);
        }
        protected override void OnHandleDestroyed(EventArgs e){mediaKeys.Release();base.OnHandleDestroyed(e);}
    }
}
