using System;
using System.Collections.Generic;
using System.Reflection;
using LowTube;
public static class PlaybackSelectionTests {
 static int count;
 static void Check(bool ok,string name){if(!ok)throw new Exception(name);count++;Console.WriteLine("PASS: "+name);}
 static Dictionary<string,object> Video(string id,int height,bool combined=false,string codec="avc1",int fps=30){return new Dictionary<string,object>{{"format_id",id},{"height",height},{"vcodec",codec},{"acodec",combined?"aac":"none"},{"fps",fps},{"url","https://example.invalid/"+id}};}
 static Dictionary<string,object> Root(params Dictionary<string,object>[] items){return new Dictionary<string,object>{{"formats",items}};}
 static string Pick(Dictionary<string,object> root,Settings settings){return Json.Str(FormatPicker.Select(root,settings,false),"format_id");}
 public static int Main(){try{
  L.Set("en");var audio=new Dictionary<string,object>{{"format_id","a"},{"vcodec","none"},{"acodec","aac"},{"ext","m4a"},{"url","https://example.invalid/a"}};
  var root=Root(audio,Video("1080",1080),Video("360",360),Video("720",720),Video("480",480));
  var settings=new Settings{Height=1440,Fps30=true,H264=true};
  Check(Pick(root,settings)=="1080+a","unsupported 1440p chooses nearest lower 1080p despite format order");
  settings.Height=720;Check(Pick(root,settings)=="720+a","exact available resolution wins");
  settings.Height=2160;Check(Pick(root,settings)=="1080+a","unsupported 2160p falls back without exceeding available quality");
  settings.Height=1080;
  Check(Pick(Root(audio,Video("480",480),Video("720",720,true)),settings)=="720","higher combined stream beats lower separate video");
  Check(Pick(Root(audio,Video("720s",720),Video("720c",720,true)),settings)=="720s+a","same-height separate stream keeps separate-audio preference");
  Check(Pick(Root(Video("1080silent",1080),Video("360c",360,true)),settings)=="360c","without audio track fallback selects a playable combined stream");
  Check(Pick(Root(audio,Video("480",480),Video("720fps",720,false,"avc1",60),Video("1080av1",1080,false,"av01")),settings)=="480+a","lower fallback preserves H264 and 30 FPS caps");
  settings.H264=false;Check(Pick(Root(audio,Video("480",480),Video("1080av1",1080,false,"av01")),settings)=="1080av1+a","codec preference is retained when H264 limit is disabled");
  settings.H264=true;settings.Fps30=false;Check(Pick(Root(audio,Video("480",480),Video("720fps",720,false,"avc1",60)),settings)=="720fps+a","60 FPS remains available when cap is disabled");
  settings.Fps30=true;settings.Height=720;bool fpsExplained=false;try{Pick(Root(audio,Video("720fps",720,false,"avc1",60)),settings);}catch(FormatSelectionException e){fpsExplained=!e.CanRefresh && e.Message.Contains("30 FPS");}Check(fpsExplained,"listed formats rejected by FPS policy are explained without pointless metadata refresh");
  settings.Fps30=false;settings.H264=true;bool codecExplained=false;try{Pick(Root(audio,Video("720av1",720,false,"av01",30)),settings);}catch(FormatSelectionException e){codecExplained=!e.CanRefresh && e.Message.Contains("H.264");}Check(codecExplained,"listed formats rejected by H264 policy are explained without pointless metadata refresh");
  bool emptyRefresh=false;try{Pick(Root(audio),settings);}catch(FormatSelectionException e){emptyRefresh=e.CanRefresh;}Check(emptyRefresh,"missing usable video stream is eligible for one fresh metadata attempt");
  settings.Height=240;bool rejected=false;try{Pick(root,settings);}catch(InvalidOperationException){rejected=true;}Check(rejected,"no lower stream fails visibly rather than raising resolution");
  settings.Height=1080;var invalid=Video("invalid",1080);invalid["height"]=Double.NaN;
  var drm=Video("drm",1080);drm["has_drm"]=true;
  Check(Pick(Root(audio,Video("360",360),invalid,drm,Video("zero",0)),settings)=="360+a","invalid heights and DRM cannot displace lower playable stream");
  Check(settings.Height==1080 && settings.H264 && !settings.Fps30 && !root.ContainsKey("requested_formats"),"fallback preserves saved settings and cached metadata");
  var backend=typeof(Backend);
  var retry=backend.GetMethod("ShouldRetryFullExtraction",BindingFlags.NonPublic|BindingFlags.Static);
  var guest=backend.GetMethod("ResolveGuestStages",BindingFlags.NonPublic|BindingFlags.Static);
  settings.Height=720;
  var fpsMiss=Root(audio,Video("720fps",720,false,"avc1",60));
  settings.Fps30=true;
  FormatSelectionException miss=null;
  try{Pick(fpsMiss,settings);}catch(FormatSelectionException e){miss=e;}
  Check(miss!=null && !(bool)retry.Invoke(null,new object[]{miss,false}),"full extraction format-policy miss skips redundant retry");
  Check((bool)retry.Invoke(null,new object[]{new FormatSelectionException("missing",true),false}) &&
      !(bool)retry.Invoke(null,new object[]{new FormatSelectionException("missing",true),true}),"missing formats allow exactly one full refresh");
  Func<System.Threading.Tasks.Task<Dictionary<string,object>>> noJs=()=>System.Threading.Tasks.Task.FromResult(FormatPicker.Select(fpsMiss,settings,false));
  int nodeCalls=0;
  Func<System.Threading.Tasks.Task<Dictionary<string,object>>> node=()=>{nodeCalls++;return System.Threading.Tasks.Task.FromResult(FormatPicker.Select(Root(audio,Video("720node",720)),settings,false));};
  var playback=(System.Threading.Tasks.Task<Dictionary<string,object>>)guest.Invoke(null,new object[]{noJs,node,System.Threading.CancellationToken.None});
  Check(Json.Str(playback.GetAwaiter().GetResult(),"format_id")=="720node+a" && nodeCalls==1,"guest no-JS policy miss escalates to Node.js once");
  settings.Height=1080;settings.Auth="saved";settings.AuthMedia=true;
  var direct=Video("137",1080);direct["protocol"]="https";
  audio["protocol"]="https";audio["format_id"]="140";
  var hls=Video("230",720);hls["protocol"]="m3u8";
  var hlsAudio=new Dictionary<string,object>(audio);hlsAudio["format_id"]="234";hlsAudio["protocol"]="m3u8";
  var select=typeof(FormatPicker).GetMethod("Select",BindingFlags.NonPublic|BindingFlags.Static);
  var complete=Root(audio,direct,hls,hlsAudio);
  var selected=(Dictionary<string,object>)select.Invoke(null,new object[]{complete,settings,false,true,null,true});
  Check(Json.Str(selected,"format_id")=="137+140","saved mode preserves higher direct resolution");
  var alternate=backend.GetMethod("AlternatePlayback",BindingFlags.Instance|BindingFlags.NonPublic);
  var resolver=new Backend(settings);
  Check(Json.Str((Dictionary<string,object>)alternate.Invoke(resolver,new object[]{selected,false}),"format_id")=="230+234","saved mode falls back to complete HLS");
  var incomplete=Root(audio,direct,hls);
  selected=(Dictionary<string,object>)select.Invoke(null,new object[]{incomplete,settings,false,true,null,true});
  Check(alternate.Invoke(resolver,new object[]{selected,false})==null,"HLS fallback rejects 230+140");
  direct["height"]=720;
  selected=(Dictionary<string,object>)select.Invoke(null,new object[]{complete,settings,false,true,null,true});
  Check(Json.Str(selected,"format_id")=="230+234","equal quality prefers complete HLS");
  var loadOptions=typeof(Player).GetMethod("LoadOptions",BindingFlags.NonPublic|BindingFlags.Static);
  var options=(Dictionary<string,object>)loadOptions.Invoke(null,new object[]{new Settings(),new Media{AudioUrl="https://example.invalid/audio"},false,0d,false,1d});
  Check(!options.ContainsKey("volume") && !options.ContainsKey("audio-files"),"IPC file options leave volume global and audio attachment to the Lua load hook");
  Console.WriteLine("TOTAL: "+count+" playback selection checks passed");return 0;
 }catch(Exception e){Console.Error.WriteLine(e);return 1;}}
}
