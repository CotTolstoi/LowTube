using System;
using System.Collections.Generic;
using System.Linq;
using LowTube;

// When LowTube says that this PC skips most frames. No player and no network.
public static class SlowPlaybackRegressionTests {
    static void Check(bool ok,string name){if(!ok)throw new Exception("FAIL: "+name);Console.WriteLine("PASS: "+name);}
    static Dictionary<string,object> Sample(double at,double lost,params object[] extra){
        var s=new Dictionary<string,object>{{"session","a"},{"time-pos",at},{"container-fps",60.0},{"frame-drop-count",lost},{"decoder-frame-drop-count",0},{"speed",1.0},{"pause",false},{"seeking",false},{"paused-for-cache",false}};
        for(int i=0;i<extra.Length;i+=2)s[(string)extra[i]]=extra[i+1];return s;
    }
    // Seconds of playback until the first message, or -1.
    static double Run(SlowPlaybackWatch w,double share,double step,double from,double length,params object[] extra){
        for(double t=0;t<=length;t+=step)if(w.Add(Sample(from+t,t*60*share,extra)))return t;return -1;
    }
    static int Main(){try{
        Check(Run(new SlowPlaybackWatch(),0.8,5,0,300)==20,"most frames lost for 20 seconds are reported");
        Check(Run(new SlowPlaybackWatch(),0.8,1,0,300)==20,"the rate of the samples does not matter");
        Check(Run(new SlowPlaybackWatch(),0.5,5,0,600)<0,"60 FPS on a 30 Hz display is not reported");
        Check(Run(new SlowPlaybackWatch(),0.05,5,0,600)<0,"a few lost frames are not reported");
        foreach(var state in new[]{"pause","seeking","paused-for-cache"})Check(Run(new SlowPlaybackWatch(),0.9,5,0,300,state,true)<0,state+" does not count");
        Check(Run(new SlowPlaybackWatch(),0.9,5,0,300,"speed",2.0)<0 && Run(new SlowPlaybackWatch(),0.9,5,0,300,"speed",0.75)==20,"only a higher speed is left out");
        Check(Run(new SlowPlaybackWatch(),0.9,5,0,300,"container-fps",0.0)<0,"an unknown frame rate is not judged");
        var w=new SlowPlaybackWatch();Check(Run(w,0.9,5,0,15)<0 && !w.Add(Sample(500,15*60*0.9)) && !w.Add(Sample(505,20*60*0.9)),"a jump starts the measurement again");
        w=new SlowPlaybackWatch();Check(Run(w,0.9,5,0,60)==20 && Run(w,0.9,5,100,300)<0,"one message per video");
        Check(Run(w,0.9,5,0,60,"session","b")==20,"the next video is judged anew");
        w=new SlowPlaybackWatch();for(int t=0;t<=20;t+=5)w.Add(Sample(t,t==5?1200:t>5?1200:0));Check(!w.Add(Sample(25,1200)) && !w.Add(Sample(30,1200)),"one slow moment is forgotten");
        Func<double,double,int> lower=(a,b)=>SlowPlaybackWatch.Lower(new Dictionary<string,object>{{"video-params/w",a},{"video-params/h",b}});
        Check(lower(1920,1080)==720 && lower(1920,804)==720 && lower(1080,1920)==720 && lower(1280,720)==480 && lower(256,144)==0 && lower(0,0)==0,"the next lower quality, also for wide and portrait videos");
        return 0;
    }catch(Exception e){Console.WriteLine(e);return 1;}}
}
