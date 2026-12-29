using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.RegularExpressions;

namespace LowTube {
    // What a finished download left on the disk: the media file yt-dlp reports and the subtitles beside it.
    public static class DownloadFiles {
        const string Report="LowTube file: ";
        // yt-dlp prints this after the last conversion and move. JSON keeps any file name on one ASCII line.
        public static readonly string[] ReportArgs={"--print","after_move:"+Report+"%(filepath)j"};
        public static string Reported(string output) {
            string line=(output??"").Split('\r','\n').LastOrDefault(x=>x.StartsWith(Report,StringComparison.Ordinal));
            if(line==null)return "";
            try{return Json.Serializer().Deserialize<string>(line.Substring(Report.Length))??"";}catch(ArgumentException){return "";}
        }
        public static string WithoutReport(string text) { return Regex.Replace(text??"","(?m)^"+Report+"[^\r\n]*",""); }

        // yt-dlp cannot put a picture into WebM, and into Opus only with a library that LowTube does not have.
        public static bool CanHoldCover(string kind) { return kind=="MP4" || kind=="MKV" || kind=="M4A" || kind=="MP3"; }
        public static List<string> EmbedArgs(string kind) {
            var a=new List<string>{"--embed-metadata","--embed-chapters"};
            if(!CanHoldCover(kind))return a;
            a.AddRange(new[]{"--embed-thumbnail","--convert-thumbnails","jpg"});
            // yt-dlp counts the stream of the chapters too and marks the wrong one, so the picture would be a second video or an error.
            // Writing the title into an MP4 that already has a cover, as a repeated download does, damages the times of its chapters.
            if(kind=="MP4")a.AddRange(new[]{"--ppa","EmbedThumbnail+ffmpeg_o:-disposition:v:1 attached_pic","--ppa","Metadata+ffmpeg_o:-map -0:v:1?"});
            if(kind=="M4A")a.AddRange(new[]{"--ppa","EmbedThumbnail+ffmpeg_o:-disposition:v:0 attached_pic"});
            return a;
        }

        // downloads.json can be edited by other programs, so only a media file of this job in its own folder is opened.
        public static string Existing(DownloadJob job) {
            string file=null;
            try{
                if(!String.IsNullOrEmpty(job.FilePath) && Path.IsPathRooted(job.FilePath)){
                    string full=Path.GetFullPath(job.FilePath);
                    string kind=job.Selection.Kind;
                    if(Rules.KindCode(kind)==kind && Path.GetExtension(full).Equals("."+kind,StringComparison.OrdinalIgnoreCase) && SameFolder(Path.GetDirectoryName(full),Path.GetFullPath(job.Folder)))file=full;
                }
            }catch(ArgumentException){}catch(NotSupportedException){}catch(PathTooLongException){}
            if(file==null)throw new InvalidOperationException(L.T("LowTube does not know which file belongs to this download. Use “Open folder”."));
            if(!File.Exists(file))throw new FileNotFoundException(L.T("The file was moved, renamed or deleted:")+Environment.NewLine+file);
            return file;
        }
        static bool SameFolder(string a,string b) { return a!=null && a.TrimEnd('\\').Equals(b.TrimEnd('\\'),StringComparison.OrdinalIgnoreCase); }

        public static bool ValidSubtitle(string key) { return Regex.IsMatch(key??"",@"^[A-Za-z0-9][A-Za-z0-9_-]{0,63}\z"); }
        // Players find subtitles by the name of the video.
        public static string SubtitlePath(string video,string key) {
            return Path.Combine(Path.GetDirectoryName(video),Path.GetFileNameWithoutExtension(video)+"."+TrackSelection.HumanSubtitleLanguage(key)+".srt");
        }
        public static List<string> SubtitleArgs(string key,string folder) {
            if(!ValidSubtitle(key))throw new ArgumentException(L.T("YouTube did not provide them."));
            return new List<string>{"--no-playlist","--skip-download","--ignore-no-formats-error","--write-subs","--sub-langs",key,"--sub-format","srt/vtt/best","--convert-subs","srt","--paths",folder,"--output","subtitles.%(ext)s"};
        }
    }
}
