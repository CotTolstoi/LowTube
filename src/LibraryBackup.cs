using System;
using System.Collections.Generic;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
namespace LowTube {
    // Local playlists and locally subscribed channels in one file that the user keeps or moves to another PC.
    public sealed class LibraryBackup {
        public string Format="";
        public int Version;
        public List<LocalPlaylist> Playlists;
        public List<LocalChannel> Channels;

        internal const string FormatName="LowTube library";
        internal const int CurrentVersion=1,MaxPlaylists=200,MaxVideos=1000,MaxChannels=100,MaxBytes=32*1024*1024;
        static readonly string[] LiveStates={"is_live","is_upcoming","was_live","post_live"};
        public sealed class Header {public string Format="";public int Version;}
        internal int Invalid;

        public static string Write(IEnumerable<LocalPlaylist> playlists,IEnumerable<LocalChannel> channels){
            return Serialize(new LibraryBackup{Format=FormatName,Version=CurrentVersion,Channels=LocalFeeds.Normalize(channels),
                Playlists=playlists.Select(p=>new LocalPlaylist{Id=p.Id,Name=p.Name,Items=p.Items.Select(Clean).Where(v=>v!=null).ToList()}).ToList()});
        }
        // Checked in bytes, as the readers do: a larger file could be saved, but never opened again.
        internal static string Serialize(object value){
            string text=null;try{text=Json.Serializer().Serialize(value);}catch(ArgumentException){}
            if(text==null || Encoding.UTF8.GetByteCount(text)>MaxBytes)throw new InvalidOperationException(L.T("The library is too large for one file."));
            return text;
        }
        // text is null when the file exceeds the size limit.
        public static LibraryBackup Read(string text){
            LibraryBackup file=null;
            try{
                if(text!=null){
                    // The header first: a newer version may store the rest in another way.
                    var header=Json.Serializer().Deserialize<Header>(text);
                    if(header!=null && header.Format==FormatName && header.Version>CurrentVersion)
                        throw new NotSupportedException(L.T("This file was made by a newer version of LowTube. Update LowTube to import it."));
                    if(header!=null && header.Format==FormatName && header.Version==CurrentVersion)file=Json.Serializer().Deserialize<LibraryBackup>(text);
                }
            }catch(ArgumentException){}
            if(file==null || file.Playlists==null || file.Channels==null)throw new FormatException(L.T("This is not a LowTube library file, or it is damaged."));
            var playlists=new List<LocalPlaylist>();var ids=new HashSet<string>();
            foreach(var p in file.Playlists){
                if(p==null){file.Invalid++;continue;}
                var source=p.Items??new List<Video>();
                try{p.Name=LocalPlaylistRules.Name(p.Name);}catch(ArgumentException){file.Invalid+=1+source.Count;continue;}
                if(!Regex.IsMatch(p.Id??"",@"\A[A-Za-z0-9_-]{1,64}\z") || !ids.Add(p.Id))p.Id=Guid.NewGuid().ToString("N");
                p.Items=source.Select(Clean).Where(v=>v!=null).ToList();file.Invalid+=source.Count-p.Items.Count;playlists.Add(p);
            }
            var channels=new List<LocalChannel>();ids.Clear();
            foreach(var c in file.Channels){var valid=LocalFeeds.Normalize(new[]{c});if(valid.Count==0)file.Invalid++;else if(ids.Add(valid[0].Id))channels.Add(valid[0]);}
            file.Playlists=playlists;file.Channels=channels;return file;
        }
        // Copies only known fields, so whatever Video gains later stays out of the file until it is added here.
        static Video Clean(Video v){
            string key=v==null?"":ResumeRules.Key(v.Url),url;if(key.Length==0 || v.Url.Length>2048)return null;
            try{url=Rules.YouTubeUrl(v.Url);}catch(ArgumentException){return null;}
            return new Video{Id=key,Url=url,Title=String.IsNullOrWhiteSpace(v.Title)?url:Short(v.Title),Channel=Short(v.Channel),
                ChannelId=LocalFeeds.ValidChannelId(v.ChannelId)?v.ChannelId:"",ChannelUrl=InnerTubeJson.NormalizeChannelUrl(v.ChannelUrl),
                Kind=v.Kind=="shorts" || v.Kind=="live"?v.Kind:"video",LiveStatus=LiveStates.Contains(v.LiveStatus)?v.LiveStatus:"",
                Published=Short(v.Published),Date=Short(v.Date),Duration=Short(v.Duration)};
        }
        static string Short(string value){value=value??"";return value.Length>2048?value.Substring(0,2048):value;}

        // Only adds, and leaves the given lists as they are. Running it again on the result adds nothing.
        public LibraryImport Merge(List<LocalPlaylist> playlists,List<LocalChannel> channels){
            var result=new LibraryImport{Invalid=Invalid,Channels=new List<LocalChannel>(channels),
                Playlists=playlists.Select(p=>new LocalPlaylist{Id=p.Id,Name=p.Name,Items=new List<Video>(p.Items)}).ToList()};
            // Each existing playlist takes one from the file, so two lists with the same name stay apart.
            var free=result.Playlists.ToList();var targets=new LocalPlaylist[Playlists.Count];
            for(int pass=0;pass<2;pass++)for(int i=0;i<targets.Length;i++)if(targets[i]==null){
                var p=Playlists[i];targets[i]=free.FirstOrDefault(x=>pass==0?x.Id==p.Id:x.Name==p.Name);free.Remove(targets[i]);
            }
            for(int i=0;i<targets.Length;i++){
                var p=Playlists[i];var target=targets[i];var present=new HashSet<string>();
                if(target!=null){result.KnownPlaylists++;foreach(var v in target.Items)present.Add(ResumeRules.Key(v.Url));}
                else if(result.Playlists.Count<MaxPlaylists){result.NewPlaylists++;result.Playlists.Add(target=new LocalPlaylist{Id=p.Id,Name=p.Name});}
                else{result.ExtraPlaylists++;result.ExtraVideos+=p.Items.Count;continue;}
                foreach(var v in p.Items){
                    // A new playlist is copied as it is, with its repeated videos.
                    if(targets[i]!=null && present.Contains(v.Id))result.KnownVideos++;
                    else if(target.Items.Count>=MaxVideos)result.ExtraVideos++;
                    else{target.Items.Add(v);present.Add(v.Id);result.NewVideos++;}
                }
            }
            foreach(var c in Channels){
                if(channels.Any(x=>x.Id==c.Id))result.KnownChannels++;
                else if(result.Channels.Count>=MaxChannels)result.ExtraChannels++;
                else{LocalFeeds.Add(result.Channels,c);result.NewChannels.Add(c);}
            }
            return result;
        }
    }
    public sealed class LibraryImport {
        public List<LocalPlaylist> Playlists;
        public List<LocalChannel> Channels,NewChannels=new List<LocalChannel>();
        public int NewPlaylists,NewVideos,KnownPlaylists,KnownVideos,KnownChannels,ExtraPlaylists,ExtraVideos,ExtraChannels,Invalid;
        public bool ChangesPlaylists {get{return NewPlaylists+NewVideos>0;}}
        public bool ChangesChannels {get{return NewChannels.Count>0;}}
        public string Summary(){
            var lines=new List<string>();
            if(ChangesPlaylists || ChangesChannels)lines.Add(L.T("Will be added — playlists: {0}, videos: {1}, channels: {2}.",NewPlaylists,NewVideos,NewChannels.Count));
            else lines.Add(L.T("There is nothing to add."));
            if(KnownPlaylists+KnownChannels>0)lines.Add(L.T("Already here — playlists: {0}, videos: {1}, channels: {2}.",KnownPlaylists,KnownVideos,KnownChannels));
            if(ExtraPlaylists+ExtraVideos+ExtraChannels>0)lines.Add(L.T("Does not fit — playlists: {0}, videos: {1}, channels: {2}. The limits are 200 playlists, 1000 videos in a playlist and 100 channels.",ExtraPlaylists,ExtraVideos,ExtraChannels));
            if(Invalid>0)lines.Add(L.T("Invalid entries that are skipped: {0}.",Invalid));
            return String.Join("\n\n",lines);
        }
    }
}
