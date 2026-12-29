using System;
using System.Collections.Generic;
using System.Linq;

namespace LowTube {
    // Decides from ordinary playback samples that this PC shows only a minority of the frames. Speaks once per video.
    internal sealed class SlowPlaybackWatch {
        const double WindowSeconds=20,LostShare=0.6; // a 60 FPS video on a 30 Hz display loses half of its frames and still looks fine
        static readonly int[] heights={144,240,360,480,720,1080,1440,2160};
        sealed class Part { public double Seconds,Lost,Expected; }
        readonly Queue<Part> parts=new Queue<Part>();
        string session="";double position=-1,dropped;bool said;

        internal bool Add(Dictionary<string,object> sample){
            string own=Json.Str(sample,"session");
            if(own!=session){session=own;said=false;Reset();}
            double at=Number(sample,"time-pos",-1),fps=Number(sample,"container-fps",0),lost=Number(sample,"frame-drop-count",0)+Number(sample,"decoder-frame-drop-count",0);
            // Only ordinary playback counts: seeking and buffering lose frames on any PC, and a higher speed asks for more of them.
            if(said || own.Length==0 || at<0 || fps<10 || Number(sample,"speed",1)>1.01 || On(sample,"pause") || On(sample,"seeking") || On(sample,"paused-for-cache")){Reset();return false;}
            double step=at-position,more=lost-dropped;bool first=position<0;position=at;dropped=lost;
            if(first)return false;
            if(step<=0 || step>12 || more<0){parts.Clear();return false;}
            parts.Enqueue(new Part{Seconds=step,Lost=more,Expected=step*fps});
            while(parts.Sum(x=>x.Seconds)-parts.Peek().Seconds>=WindowSeconds)parts.Dequeue();
            if(parts.Sum(x=>x.Seconds)<WindowSeconds || parts.Sum(x=>x.Lost)<LostShare*parts.Sum(x=>x.Expected))return false;
            return said=true;
        }
        void Reset(){parts.Clear();position=-1;}
        // The next lower quality of the menu, or 0. Portrait videos are named by their width.
        internal static int Lower(Dictionary<string,object> sample){
            double shown=Math.Min(Number(sample,"video-params/w",0),Number(sample,"video-params/h",0));
            return heights.LastOrDefault(x=>x<shown*0.9);
        }
        static bool On(Dictionary<string,object> s,string key){return Json.Str(s,key).Equals("true",StringComparison.OrdinalIgnoreCase);}
        static double Number(Dictionary<string,object> s,string key,double missing){double value;return Double.TryParse(Json.Str(s,key),System.Globalization.NumberStyles.Float,System.Globalization.CultureInfo.InvariantCulture,out value)?value:missing;}
    }
    public sealed partial class MainForm {
        readonly SlowPlaybackWatch slowPlayback=new SlowPlaybackWatch();
        async void CheckSlowPlayback(Dictionary<string,object> sample){
            if(mediaAudio || !slowPlayback.Add(sample))return;
            int height=SlowPlaybackWatch.Lower(sample);
            string text=L.T("This PC skips most frames of the video.");
            Append(text+" "+(height>0?L.T("Choose {0}p or lower in the video settings.",height):""));Notify(text);
            if(height==0)return;
            try{await player.Command("script-message","lowtube-offer-quality",height.ToString(),text+"\n"+L.T("Press Enter for {0}p.",height));}catch(Exception){}
        }
    }
}
