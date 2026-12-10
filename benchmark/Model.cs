using System;
using System.Collections.Generic;
using System.Linq;
using System.Globalization;
namespace LowTube {
 public sealed class BenchCase {
  public string Name;public Settings Options;
  public BenchCase(string name,Settings options){Name=name;Options=options;}
 }
 public static class BenchPlan {
  public static Settings Clone(Settings s){return Json.Serializer().Deserialize<Settings>(Json.Serializer().Serialize(s));}
  public static List<BenchCase> Base(Settings user){return Base(user,BenchOptions.FromPreset(BenchPreset.Full));}
  public static List<BenchCase> Base(Settings user,BenchOptions options){
   var effective=options??BenchOptions.FromPreset(BenchPreset.Full);
   var result=new List<BenchCase>();
   var clean=new Settings{Equalizer=new EqualizerSettings(),Height=1080,H264=false,Fps30=false,PlayerOnTop=false,SafeSeeking=false};
   var selectedDecoders=new HashSet<string>(effective.Decoders.Select(x=>x.ToLowerInvariant()),StringComparer.Ordinal);
   var selectedRenderers=new HashSet<string>(effective.Renderers.Select(x=>x.ToLowerInvariant()),StringComparer.Ordinal);
   foreach(string dec in BenchOptions.AllDecoders){
    if(!selectedDecoders.Contains(dec))continue;
    foreach(string renderer in BenchOptions.AllRenderers){
     if(!selectedRenderers.Contains(renderer))continue;
     if(Rules.CompatibleRenderer(dec,renderer)!=renderer)continue;
     var s=Clone(clean);s.Decoder=dec;s.Renderer=renderer;result.Add(new BenchCase(dec+" / "+renderer,s));
    }
   }
   if(effective.IncludeBaseline){
    var current=Clone(user);current.Equalizer=new EqualizerSettings();current.PlayerOnTop=false;current.PlayerBorderless=false;current.SafeSeeking=false;
    result.Insert(0,new BenchCase("Current LowTube settings (EQ disabled)",current));
   }
   return result;
  }
  public static List<BenchCase> Advanced(Settings source){
   var result=new List<BenchCase>();
   Action<string,Action<Settings>> add=delegate(string name,Action<Settings> change){var s=Clone(source);change(s);result.Add(new BenchCase(name,s));};
   if(source.Renderer=="d3d11"){
    add("D3D11 flip OFF",s=>s.D3D11Flip=false);add("D3D11 flip ON",s=>s.D3D11Flip=true);
    if(source.Decoder!="no"){add("D3D11 zero-copy OFF",s=>s.D3D11ZeroCopy=false);add("D3D11 zero-copy ON",s=>s.D3D11ZeroCopy=true);}
   }
   foreach(int n in new[]{0,1,2,4,8,16}){int v=n;add("CPU decoder threads="+n,s=>s.DecodeThreads=v);}
   foreach(string x in PlayerTuning.Scales){string v=x;add("Scaling="+x,s=>s.VideoScale=v);}
   foreach(string x in PlayerTuning.Drops){string v=x;add("Frame drop="+x,s=>s.FrameDrop=v);}
   foreach(string x in PlayerTuning.Syncs){string v=x;add("Synchronization="+x,s=>s.VideoSync=v);}
   add("Interpolation ON + display-resample",s=>{s.VideoInterpolation=true;s.VideoSync="display-resample";});
   add("Debanding ON",s=>s.VideoDeband=true);add("Deinterlacing ON",s=>s.VideoDeinterlace=true);
   // Test playback-speed pitch processing at the same 1x speed: its effect may be nil.
   add("Audio pitch correction OFF (1x)",s=>s.AudioPitchCorrection=false);
   var seen=new HashSet<string>{PlayerTuning.Signature(source)};
   return result.Where(c=>seen.Add(PlayerTuning.Signature(c.Options))).ToList();
  }
  public static List<BenchCase> Advanced(Settings source,BenchOptions options){
   if(options!=null && !options.AdvancedSweep)return new List<BenchCase>();
   return Advanced(source);
  }
  public static string FormatKey(Dictionary<string,object> f){return String.Join("|",new[]{NormalizeCodec(Json.Str(f,"vcodec")),Json.Str(f,"width"),Json.Str(f,"height"),Json.Str(f,"fps"),Json.Str(f,"dynamic_range"),Json.Str(f,"acodec")=="none"?"separate audio":"combined audio"});}
  public static string NormalizeCodec(string codec){
   // Only profile 0 / 8-bit VP9 is equivalent to yt-dlp's short vp9 spelling.
   if(codec=="vp9" || (codec.StartsWith("vp09.00.",StringComparison.Ordinal) && codec.Split('.').Length>=4 && codec.Split('.')[3]=="08"))return "vp9-profile0-8bit";
   return codec;
  }
  public static string CodecFamily(string codec){
   string c=(codec??"").Trim().ToLowerInvariant();
   if(c=="h264" || c=="h.264" || c.StartsWith("avc1",StringComparison.Ordinal))return "h264";
   if(c=="vp9" || c.StartsWith("vp09",StringComparison.Ordinal) || c.StartsWith("vp9",StringComparison.Ordinal))return "vp9";
   if(c=="av1" || c.StartsWith("av01",StringComparison.Ordinal))return "av1";
   return "other";
  }
  public static string NormalizeKey(string key){var parts=key.Split('|');if(parts.Length>0)parts[0]=NormalizeCodec(parts[0]);return String.Join("|",parts);}
  public static bool EligibleFormat(Dictionary<string,object> f){return EligibleFormat(f,BenchOptions.FromPreset(BenchPreset.Full));}
  public static bool EligibleFormat(Dictionary<string,object> f,BenchOptions options){
   if(!VideoFormat(f))return false;
   var effective=options??BenchOptions.FromPreset(BenchPreset.Full);
   string family=CodecFamily(Json.Str(f,"vcodec"));
   if(!effective.Codecs.Contains(family,StringComparer.OrdinalIgnoreCase))return false;
   int tier=Rules.DownloadTier(f);
   if(!effective.Heights.Contains(tier))return false;
   double fps=Rules.Number(f,"fps");
   if(effective.FpsMode==BenchFpsMode.Max30 && fps>30.5)return false;
   if(effective.FpsMode==BenchFpsMode.HighFps && fps<=30.5)return false;
   return true;
  }
  public static string CaseKey(string formatKey,BenchCase test,int repeatIndex,int totalRepeats){
   string baseKey=formatKey+"::"+test.Name+"::"+BenchCheckpoint.Key(Json.Serializer().Serialize(test.Options));
   return totalRepeats>1?baseKey+"#r"+repeatIndex:baseKey;
  }
  public static int ProtocolRank(Dictionary<string,object> f){
   string p=Json.Str(f,"protocol").ToLowerInvariant();
   if(p=="https" || p=="http")return 0;
   if(p.Contains("m3u8"))return 2;
   return 1;
  }
  public static Dictionary<string,object> SelectRepresentative(IEnumerable<Dictionary<string,object>> group){
   return group.OrderBy(ProtocolRank).ThenByDescending(f=>Rules.Number(f,"tbr")).First();
  }
  public static bool VideoFormat(Dictionary<string,object> f){string c=Json.Str(f,"vcodec");return c!="" && c!="none" && c!="images" && Rules.Number(f,"height")>0 && Json.Str(f,"url")!="" && !Object.Equals(Get(f,"has_drm"),true);}
  public static object Get(Dictionary<string,object> d,string key){object v;return d.TryGetValue(key,out v)?v:null;}
  public static string Status(string requested,string actual){
   if(String.IsNullOrEmpty(actual) || actual=="unknown")return "UNKNOWN";
   if(requested=="no")return actual=="no"?"SOFTWARE":"UNEXPECTED_HARDWARE";
   if(requested=="auto" || requested=="auto-copy")return actual=="no"?"AUTO_SOFTWARE":"AUTO_HARDWARE";
   return requested==actual?"HARDWARE":"FALLBACK (requested "+requested+", actual "+actual+")";
  }
 }
}
