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

  // 1080p guest-fast eligibility, target-height guard (zero silent downgrade), and recovery tests
  Backend.ClearMetadataCache();
  var canFast=backend.GetMethod("CanTryGuestFast",BindingFlags.Instance|BindingFlags.NonPublic);
  var meetsTarget=typeof(FormatPicker).GetMethod("MeetsTargetHeight",BindingFlags.NonPublic|BindingFlags.Static);
  var guest1080=new Settings{Height=1080,AutoRecover=true,Auth="none",AuthMedia=false,H264=true,Fps30=true};
  var b1080=new Backend(guest1080);
  Check((bool)canFast.Invoke(b1080,new object[]{"https://www.youtube.com/watch?v=rMW2sfAWIJU",false}),"CanTryGuestFast admits 1080p guest VOD");
  Check(!(bool)canFast.Invoke(b1080,new object[]{"https://www.youtube.com/watch?v=rMW2sfAWIJU",true}),"CanTryGuestFast excludes audio-only");
  Check(!(bool)canFast.Invoke(b1080,new object[]{"https://www.youtube.com/live/rMW2sfAWIJU",false}),"CanTryGuestFast excludes /live/ URLs");
  var guest1440=new Settings{Height=1440,AutoRecover=true,Auth="none",AuthMedia=false};
  Check(!(bool)canFast.Invoke(new Backend(guest1440),new object[]{"https://www.youtube.com/watch?v=rMW2sfAWIJU",false}),"CanTryGuestFast excludes >1080p caps to avoid double-fetch on 1080p-max uploads");

  var v1080Exact=Video("137",1080);v1080Exact["width"]=1920;v1080Exact["protocol"]="https";
  var v1080Ultra=Video("137u",816);v1080Ultra["width"]=1920;v1080Ultra["protocol"]="https";
  var v1080Cropped=Video("137c",1078);v1080Cropped["width"]=1916;v1080Cropped["protocol"]="https";
  var v720Only=Video("136",720);v720Only["width"]=1280;v720Only["protocol"]="https";
  Check((bool)meetsTarget.Invoke(null,new object[]{v1080Exact,1080}),"MeetsTargetHeight accepts standard 1920x1080");
  Check((bool)meetsTarget.Invoke(null,new object[]{v1080Ultra,1080}),"MeetsTargetHeight accepts ultrawide 1920x816 for 1080p");
  Check((bool)meetsTarget.Invoke(null,new object[]{v1080Cropped,1080}),"MeetsTargetHeight accepts 2px-cropped 1916x1078 1080p tier");
  Check(!(bool)meetsTarget.Invoke(null,new object[]{v720Only,1080}),"MeetsTargetHeight rejects 720p when 1080p was requested (zero silent downgrade)");

  // Simulate ResolveGuestStages when no-js returns only 720p for a 1080p request:
  // Case A: 1080p exists behind Node.js -> escalates once and returns 1080p.
  int nodeEscalations=0;
  Func<System.Threading.Tasks.Task<Dictionary<string,object>>> fast720Only=delegate{
   var sel=FormatPicker.Select(Root(audio,v720Only),guest1080,false);
   var first=System.Linq.Enumerable.FirstOrDefault(Json.Items(sel,"requested_formats"));
   return System.Threading.Tasks.Task.FromResult((bool)meetsTarget.Invoke(null,new object[]{first,guest1080.Height})?sel:null);
  };
  Func<System.Threading.Tasks.Task<Dictionary<string,object>>> nodeHas1080=delegate{
   nodeEscalations++;
   return System.Threading.Tasks.Task.FromResult(FormatPicker.Select(Root(audio,v720Only,v1080Exact),guest1080,false));
  };
  var escalated1080=((System.Threading.Tasks.Task<Dictionary<string,object>>)guest.Invoke(null,new object[]{fast720Only,nodeHas1080,System.Threading.CancellationToken.None})).GetAwaiter().GetResult();
  Check(Json.Str(escalated1080,"format_id")=="137+140" && nodeEscalations==1,"1080p missing in no-JS escalates once to Node.js and delivers 1080p");

  // Case B: Genuinely 720p-max video when 1080p requested -> escalates once to verify, then plays 720p cleanly.
  nodeEscalations=0;
  Func<System.Threading.Tasks.Task<Dictionary<string,object>>> nodeMax720=delegate{
   nodeEscalations++;
   return System.Threading.Tasks.Task.FromResult(FormatPicker.Select(Root(audio,v720Only),guest1080,false));
  };
  var verified720=((System.Threading.Tasks.Task<Dictionary<string,object>>)guest.Invoke(null,new object[]{fast720Only,nodeMax720,System.Threading.CancellationToken.None})).GetAwaiter().GetResult();
  Check(Json.Str(verified720,"format_id")=="136+140" && nodeEscalations==1,"genuinely 720p-max video escalates once to Node.js and plays 720p without error");

  // Case C: 1080p present in no-JS -> returns immediately with 0 Node.js escalations.
  nodeEscalations=0;
  Func<System.Threading.Tasks.Task<Dictionary<string,object>>> fastHas1080=delegate{
   var sel=FormatPicker.Select(Root(audio,v720Only,v1080Exact),guest1080,false);
   var first=System.Linq.Enumerable.FirstOrDefault(Json.Items(sel,"requested_formats"));
   if((bool)meetsTarget.Invoke(null,new object[]{first,guest1080.Height})){sel["_lowtube_guest_nojs"]=true;return System.Threading.Tasks.Task.FromResult(sel);}
   return System.Threading.Tasks.Task.FromResult<Dictionary<string,object>>(null);
  };
  var direct1080=((System.Threading.Tasks.Task<Dictionary<string,object>>)guest.Invoke(null,new object[]{fastHas1080,nodeHas1080,System.Threading.CancellationToken.None})).GetAwaiter().GetResult();
  var canRefreshProp=backend.GetProperty("CanRefreshPlayback",BindingFlags.Instance|BindingFlags.NonPublic);
  Check(Json.Str(direct1080,"format_id")=="137+140" && nodeEscalations==0 && Object.Equals(direct1080["_lowtube_guest_nojs"],true) && (bool)canRefreshProp.GetValue(b1080,null),"1080p present in no-JS skips Node.js and retains single refresh budget for StreamOpenRecovery");

  var satisfiesTarget=typeof(FormatPicker).GetMethod("GuestFastSatisfiesTarget",BindingFlags.NonPublic|BindingFlags.Static);
  var v1080Fps60=Video("299",1080,false,"avc1",60);v1080Fps60["width"]=1920;v1080Fps60["protocol"]="https";
  var root60FpsUpload=Root(audio,v720Only,v1080Fps60);
  Check((bool)satisfiesTarget.Invoke(null,new object[]{root60FpsUpload,v720Only,guest1080}),"GuestFastSatisfiesTarget accepts 720p30 without Node.js escalation when 1080p60 H.264 proves upload is 60fps-only at 1080p");
  Check(!(bool)satisfiesTarget.Invoke(null,new object[]{Root(audio,v720Only),v720Only,guest1080}),"GuestFastSatisfiesTarget still escalates to Node.js when no 1080p stream is visible in no-JS");

  // Livestream HLS audio-only renditions with unset acodec (yt-dlp itag 233/234 on m3u8_native)
  var liveAudLow=new Dictionary<string,object>{{"format_id","233"},{"vcodec","none"},{"acodec",null},{"ext","mp4"},{"protocol","m3u8_native"},{"url","https://example.invalid/live233.m3u8"}};
  var liveAudHigh=new Dictionary<string,object>{{"format_id","234"},{"vcodec","none"},{"acodec",null},{"ext","mp4"},{"protocol","m3u8_native"},{"url","https://example.invalid/live234.m3u8"}};
  var live720=Video("232",720,false,"avc1.4D401F",30);live720["protocol"]="m3u8_native";
  var live1080=Video("270",1080,false,"avc1.640028",30);live1080["protocol"]="m3u8_native";
  var liveRoot=Root(liveAudLow,liveAudHigh,live720,live1080);liveRoot["is_live"]=true;liveRoot["live_status"]="is_live";liveRoot["title"]="Live Test";

  foreach(int h in new[]{720,1080})
  foreach(bool h264 in new[]{false,true})
  foreach(bool fps30 in new[]{false,true}){
   var liveCfg=new Settings{Height=h,H264=h264,Fps30=fps30};
   var liveSel=FormatPicker.Select(liveRoot,liveCfg,false);
   string expectedId=(h==1080?"270":"232")+"+234";
   Check(Json.Str(liveSel,"format_id")==expectedId,"livestream selects "+expectedId+" with unset-acodec HLS audio (h="+h+",h264="+h264+",fps30="+fps30+")");
   var liveMedia=Media.From(liveSel,false);
   Check(liveMedia.IsLive && liveMedia.VideoUrl.EndsWith("/"+(h==1080?"270":"232")) && liveMedia.AudioUrl=="https://example.invalid/live234.m3u8","Media.From preserves live HLS video and unset-acodec HLS audio URLs (h="+h+")");
  }
  var liveAudioOnly=FormatPicker.Select(liveRoot,new Settings{Height=720},true);
  Check(Json.Str(System.Linq.Enumerable.First(Json.Items(liveAudioOnly,"requested_formats")),"format_id")=="234","audio-only livestream selects highest HLS audio rendition 234");
  var liveAudioMedia=Media.From(liveAudioOnly,true);
  Check(liveAudioMedia.IsLive && liveAudioMedia.VideoUrl=="https://example.invalid/live234.m3u8","Media.From resolves audio-only livestream URL for unset-acodec HLS audio");

  // Live stream on no-js (skip=hls -> 0 formats, is_live=true) escalates cleanly to node without throwing no-audio error
  int liveNodeCalls=0;
  var isLiveMethod=typeof(FormatPicker).GetMethod("IsLive",BindingFlags.NonPublic|BindingFlags.Static);
  var liveNoJsEmpty=new Dictionary<string,object>{{"is_live",true},{"live_status","is_live"},{"formats",new object[0]}};
  Func<System.Threading.Tasks.Task<Dictionary<string,object>>> fastLive=()=>{
   if(!(bool)isLiveMethod.Invoke(null,new object[]{liveNoJsEmpty}))return System.Threading.Tasks.Task.FromResult(FormatPicker.Select(liveNoJsEmpty,guest1080,false));
   return System.Threading.Tasks.Task.FromResult<Dictionary<string,object>>(null);
  };
  Func<System.Threading.Tasks.Task<Dictionary<string,object>>> nodeLive=()=>{
   liveNodeCalls++;
   return System.Threading.Tasks.Task.FromResult(FormatPicker.Select(liveRoot,guest1080,false));
  };
  var escalatedLive=((System.Threading.Tasks.Task<Dictionary<string,object>>)guest.Invoke(null,new object[]{fastLive,nodeLive,System.Threading.CancellationToken.None})).GetAwaiter().GetResult();
  Check(Json.Str(escalatedLive,"format_id")=="270+234" && liveNodeCalls==1,"live stream on no-JS skip=hls escalates once to Node.js and selects 270+234");

  Console.WriteLine("TOTAL: "+count+" playback selection checks passed");return 0;
 }catch(Exception e){Console.Error.WriteLine(e);return 1;}}
}
