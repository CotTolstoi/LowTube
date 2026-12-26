using System;
using System.Collections;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using LowTube;

public static class FeedOrderRegressionTests {
    const BindingFlags Any=BindingFlags.Instance|BindingFlags.Static|BindingFlags.Public|BindingFlags.NonPublic;
    const string A="UCaaaaaaaaaaaaaaaaaaaaaa",B="UCbbbbbbbbbbbbbbbbbbbbbb";
    static string data;
    static void Check(bool ok,string name){
        if(!ok)throw new Exception("FAIL: "+name);
        Console.WriteLine("PASS: "+name);
    }
    static string Id(string name){return (name+"___________").Substring(0,11);}
    // What Backend.ChannelBatch returns: the real renderer parser, then channel and kind.
    static List<Video> Fetch(string channel,string kind,params string[] rows){
        var items=rows.Select(row=>{
            var part=row.Split('|');
            if(kind=="playlist")return "{\"lockupViewModel\":{\"contentType\":\"LOCKUP_CONTENT_TYPE_PLAYLIST\",\"contentId\":\""+part[0]+"\",\"metadata\":{\"lockupMetadataViewModel\":{\"metadata\":{\"contentMetadataViewModel\":{\"metadataRows\":[{\"metadataParts\":[{\"text\":{\"content\":\""+part[1]+"\"}}]}]}}}}}}";
            return kind=="shorts"
                ?"{\"shortsLockupViewModel\":{\"onTap\":{\"innertubeCommand\":{\"reelWatchEndpoint\":{\"videoId\":\""+Id(part[0])+"\"}}}}}"
                :"{\"videoRenderer\":{\"videoId\":\""+Id(part[0])+"\",\"title\":{\"simpleText\":\"t\"},"+(part[1]=="upcoming"?"\"upcomingEventData\":{}":part[1]=="live"?"\"badges\":[{\"metadataBadgeRenderer\":{\"style\":\"BADGE_STYLE_TYPE_LIVE_NOW\"}}]":"\"publishedTimeText\":{\"simpleText\":\""+part[1]+"\"}")+"}}";
        });
        var page=InnerTubeJson.Parse(Json.Object("{\"contents\":{\"richGridRenderer\":{\"contents\":["+String.Join(",",items)+"]}}}")).Items;
        if(page.Count!=rows.Length)throw new Exception("fixture was not parsed");
        foreach(var v in page){v.ChannelId=channel;v.Kind=kind;}
        return page;
    }
    static string Order(IEnumerable<Video> rows){return String.Join(" ",rows.Select(v=>v.Id.TrimEnd('_')));}
    static string Read(FeedCache cache,string kind="all"){return Order(cache.Read("local",new[]{A,B},kind));}

    static void Sorting(){
        string path=Path.Combine(data,"cache.json");var cache=new FeedCache(path);cache.Load();
        cache.Add("local",B,"video",0,Fetch(B,"video","Bnew|2 hours ago","Bold|1 year ago"));
        cache.Add("local",A,"video",0,Fetch(A,"video","Amid|3 weeks ago","Astream|Streamed 5 months ago","Aold|4 years ago"));
        Check(Read(cache)=="Bnew Amid Astream Bold Aold","relative dates of several channels are mixed newest first");
        Check(cache.Read("local",new[]{A,B},"all").All(v=>v.Published==""),"no exact publication time is invented");
        cache.Enrich(Id("Aold"),new Video{Published="2022-12-01T00:00:00Z",Date="2022-12-01"});
        Check(Read(cache)=="Bnew Amid Astream Bold Aold","an exact date of an old video does not lift it above new uploads");
        var restored=new FeedCache(path);restored.Load();
        Check(Read(restored)=="Bnew Amid Astream Bold Aold","the order survives a restart");

        cache.Add("local",B,"shorts",0,Fetch(B,"shorts","Bs1","Bs2"));
        string mixed=Read(cache);Func<string,int> at=id=>mixed.IndexOf(id,StringComparison.Ordinal);
        Check(at("Bs1")<at("Amid") && at("Bs2")>at("Bs1") && at("Bs2")<at("Amid"),"undated Shorts follow the videos of their channel instead of sinking to the end");
        cache.Add("local",B,"shorts",0,Fetch(B,"shorts","Bs0","Bs1","Bs2"));
        Check(Read(cache).StartsWith("Bs0 ",StringComparison.Ordinal),"a Short that appears above known ones is sorted as new");
        Check(Read(cache,"shorts")=="Bs0 Bs1 Bs2","Shorts keep their channel order");
        cache.Enrich(Id("Bs1"),new Video{Published=DateTime.UtcNow.AddDays(-40).ToString("yyyy-MM-ddTHH:mm:ssZ"),Date="x"});
        Check(Read(cache,"shorts")=="Bs0 Bs1 Bs2","one exact date keeps the channel order around it");

        var again=Fetch(A,"video","Atop|1 minute ago","Amid|1 month ago");
        cache.Add("local",A,"video",0,again);
        Check(Read(cache,"video")=="Atop Bnew Amid Astream Bold Aold","a repeated fetch keeps the closer estimate");
    }
    // The same cache some time later: every stored time moves back.
    static FeedCache After(string path,TimeSpan time){
        var saved=Json.Load(path,new List<ChannelCacheEntry>());Func<string,string> back=x=>x.Length==0?x:DateTimeOffset.Parse(x).UtcDateTime.Subtract(time).ToString("yyyy-MM-ddTHH:mm:ssZ");
        foreach(var entry in saved){entry.Checked-=time.Ticks;foreach(var v in entry.Rows){v.SortTime=back(v.SortTime);v.Published=back(v.Published);}}
        Json.Save(path,saved);var cache=new FeedCache(path);cache.Load();return cache;
    }
    static List<Video> Shown(FeedCache cache){var rows=cache.Read("local",new[]{A,B},"all");FeedDates.RefreshText(rows,DateTime.UtcNow);return rows;}
    static void Broadcasts(){
        string path=Path.Combine(data,"live.json");var cache=new FeedCache(path);cache.Load();
        cache.Add("local",A,"live",0,Fetch(A,"live","Aplan|upcoming","Anext|upcoming","Aold|Streamed 3 weeks ago"));
        cache=After(path,TimeSpan.FromDays(10));cache.Add("local",B,"video",0,Fetch(B,"video","Bvideo|2 weeks ago"));
        cache.Add("local",A,"live",0,Fetch(A,"live","Anext|live","Aplan|Streamed 2 hours ago","Aold|Streamed 1 month ago"));
        var rows=Shown(cache);
        Check(Order(rows)=="Anext Aplan Bvideo Aold","a scheduled stream moves up when it starts and stays there after it has aired");
        Check(rows[1].Date=="Streamed 2 hours ago","an aired stream shows the date that was received");
        cache=After(path,TimeSpan.FromHours(13));cache.Add("local",A,"live",0,Fetch(A,"live","Anext|Streamed 1 hour ago","Aplan|Streamed 15 hours ago"));
        rows=Shown(cache);
        Check(Order(rows)=="Anext Aplan Bvideo Aold" && rows[0].Date=="Streamed 1 hour ago","a finished stream is dated from its end, not from when it was first seen live");
        // A premiere can be saved under one tab as planned and under another as published.
        cache.Add("local",B,"live",0,Fetch(B,"live","Bshow|upcoming","Bpast|Streamed 2 years ago"));cache.Add("local",B,"video",0,Fetch(B,"video","Bshow|Premiered 3 hours ago"));
        Check(Read(cache)=="Anext Bshow Aplan Bvideo Aold Bpast","a premiere saved in two lists uses its real date");
        // Rows of the fallback extractor have no dates at all.
        path=Path.Combine(data,"undated.json");cache=new FeedCache(path);cache.Load();
        var plain=Fetch(A,"video","A1|x","A2|x","A3|x");foreach(var v in plain)v.Date="";cache.Add("local",A,"video",0,plain);
        cache.Add("local",A,"video",0,Fetch(A,"video","A1|1 hour ago","A2|2 hours ago","A3|3 hours ago"));cache.Add("local",B,"video",0,Fetch(B,"video","Bday|5 hours ago"));
        Check(Order(Shown(cache))=="A1 A2 A3 Bday","a received date replaces a guessed one");
    }
    // What BackgroundFeeds passes to Enrich: the real player response parser, then Video.From.
    static Video Exact(string id,DateTime published,string live){
        return Video.From(InnerTubeJson.Metadata(Json.Object("{\"videoDetails\":{\"videoId\":\""+Id(id)+"\""+(live=="is_live"?",\"isLive\":true":"")+"},\"microformat\":{\"playerMicroformatRenderer\":{\"publishDate\":\""+published.ToString("yyyy-MM-ddTHH:mm:ssZ")+"\""+(live.Length>0?",\"liveBroadcastDetails\":{}":"")+"}}}")));
    }
    static void LongStreams(){
        var now=DateTime.UtcNow;string path=Path.Combine(data,"radio.json");var cache=new FeedCache(path);cache.Load();
        cache.Add("local",A,"live",0,Fetch(A,"live","Aradio|live","Aother|live","Anews|Streamed 2 hours ago","Aday|Streamed 1 day ago"));
        cache.Add("local",B,"video",0,Fetch(B,"video","B1|3 weeks ago","B2|1 year ago"));
        var info=Exact("Aradio",now.AddDays(-1600),"is_live");
        if(info.LiveStatus!="is_live" || info.Published=="")throw new Exception("live metadata fixture was not parsed");
        cache.Enrich(Id("Aradio"),info);var rows=Shown(cache);
        Check(Order(rows.Where(v=>v.Id!=Id("Aradio")))=="Aother Anews Aday B1 B2","the start date of a running stream does not move the other streams of its channel");
        Check(rows.First(v=>v.Id==Id("Anews")).Date=="Streamed 2 hours ago" && rows.First(v=>v.Id==Id("Aday")).Date=="Streamed 1 day ago","the other streams keep the dates that were received");
        // The same stream once it has ended: its publication date is still its start.
        cache=new FeedCache(Path.Combine(data,"ended.json"));cache.Load();
        cache.Add("local",A,"live",0,Fetch(A,"live","Aradio|Streamed 1 hour ago","Aother|live","Anews|Streamed 2 hours ago","Aday|Streamed 1 day ago"));
        cache.Add("local",B,"video",0,Fetch(B,"video","B1|3 weeks ago","B2|1 year ago"));
        cache.Enrich(Id("Aradio"),Exact("Aradio",now.AddDays(-1600),"was_live"));rows=Shown(cache);
        Check(Order(rows.Where(v=>v.Id!=Id("Aradio")))=="Aother Anews Aday B1 B2" && rows.First(v=>v.Id==Id("Anews")).Date=="Streamed 2 hours ago","the start date of a long finished stream does not move them either");
        // Rows with the same text are still ordered around an exact date inside that text.
        cache=new FeedCache(Path.Combine(data,"weeks.json"));cache.Load();
        cache.Add("local",A,"video",0,Fetch(A,"video","A1|3 weeks ago","A2|3 weeks ago","A3|10 months ago","A4|10 months ago","A5|11 months ago"));
        cache.Enrich(Id("A1"),Exact("A1",now.AddDays(-27),""));cache.Enrich(Id("A3"),Exact("A3",now.AddDays(-333),""));
        Check(Read(cache)=="A1 A2 A3 A4 A5","an exact date keeps the channel order among rows with the same relative date");
    }
    static void ShortsOnly(){
        var cache=new FeedCache(Path.Combine(data,"shorts.json"));cache.Load();
        cache.Add("local",A,"video",0,Fetch(A,"video","Alast|6 years ago"));cache.Add("local",A,"shorts",0,Fetch(A,"shorts","As1","As2","As3"));
        cache.Add("local",B,"video",0,Fetch(B,"video","Bnew|1 hour ago","Bold|5 years ago"));cache.Add("local",B,"shorts",0,Fetch(B,"shorts","Bs1","Bs2"));
        string mixed=Read(cache);int old=mixed.IndexOf("Bold",StringComparison.Ordinal);
        Check(new[]{"As1","As2","As3","Bs2"}.All(id=>mixed.IndexOf(id,StringComparison.Ordinal)<old),"Shorts of a channel with old videos are not dated years back");
        Check(String.CompareOrdinal(cache.Read("local",new[]{A},"shorts")[2].SortTime,DateTime.UtcNow.AddDays(-10).ToString("yyyy-MM-ddTHH:mm:ssZ"))<0,"they do not fill the last days either");
        cache=new FeedCache(Path.Combine(data,"pace.json"));cache.Load();
        cache.Add("local",A,"video",0,Fetch(A,"video","A1|1 hour ago","A2|5 hours ago","A3|2 days ago"));cache.Add("local",A,"shorts",0,Fetch(A,"shorts","As1","As2","As3"));
        cache.Add("local",B,"video",0,Fetch(B,"video","B1|3 hours ago","B2|1 day ago","B3|3 days ago"));
        Check(Order(cache.Read("local",new[]{A,B},"all").Where(v=>v.Kind=="shorts" || v.ChannelId==B))=="As1 B1 As2 B2 As3 B3","Shorts keep the pace of a channel with frequent videos");
    }
    static void OldCache(){
        string path=Path.Combine(data,"old.json");var saved=DateTime.UtcNow.AddDays(-10);
        Func<string,string,string> row=(id,date)=>"{\"Id\":\""+Id(id)+"\",\"Url\":\"u"+id+"\",\"Date\":\""+date+"\"}";
        File.WriteAllText(path,"[{\"Scope\":\"local\",\"Channel\":\""+A+"\",\"Kind\":\"video\",\"Checked\":"+saved.Ticks+",\"Rows\":["+row("saved","2 hours ago")+","+row("older","2 months ago")+"]}]");
        var cache=new FeedCache(path);cache.Load();cache.Add("local",B,"video",0,Fetch(B,"video","Bweek|1 week ago"));
        Check(Read(cache)=="Bweek saved older","a cache from an earlier version is dated from its last check");
        var rows=cache.Read("local",new[]{A,B},"all");FeedDates.RefreshText(rows,DateTime.UtcNow);
        Check(rows[1].Date=="1 week ago" && rows[0].Date=="1 week ago","a saved relative date ages with the cache");
        var one=new List<Video>{new Video{Id="x",Url="x",Date="Streamed 3 hours ago"}};var now=DateTime.UtcNow;
        FeedDates.Estimate(one,now);FeedDates.RefreshText(one,now.AddMinutes(30));string fresh=one[0].Date;FeedDates.RefreshText(one,now.AddDays(1));
        Check(fresh=="Streamed 3 hours ago" && one[0].Date=="Streamed 1 day ago","fresh text is untouched and its prefix is kept");
    }
    static void Playlists(){
        string path=Path.Combine(data,"playlists.json");var cache=new FeedCache(path);cache.Load();
        const string full="|View full playlist";
        cache.Add("local",A,"video",0,Fetch(A,"video","A1|2 days ago","A2|1 week ago","A3|3 years ago"));cache.Add("local",B,"video",0,Fetch(B,"video","B1|3 days ago","B2|2 weeks ago","B3|4 years ago"));
        cache.Add("local",B,"playlist",0,Fetch(B,"playlist","PLb1"+full,"PLb2"+full));cache.Add("local",A,"playlist",0,Fetch(A,"playlist","PLa1|Updated 10 days ago","PLa2"+full,"PLa3"+full));
        Func<string> all=()=>Order(Shown(cache));
        Check(all()=="A1 B1 A2 B2 A3 B3 PLa1 PLa2 PLa3 PLb1 PLb2","playlists without a publication time do not push videos down");
        cache.Add("local",A,"playlist",0,Fetch(A,"playlist","PLa3|Updated 1 day ago","PLa1|Updated 1 day ago","PLa2"+full));
        Check(Order(cache.Read("local",new[]{A},"playlist"))=="PLa3 PLa1 PLa2","the Playlists view keeps the channel order that was received last");
        Check(Shown(cache).First(v=>v.Id=="PLa1").Date=="Updated 1 day ago","a playlist that was updated again shows the new date");
        // Guesses saved by earlier builds.
        var saved=Json.Load(path,new List<ChannelCacheEntry>());foreach(var v in saved.SelectMany(e=>e.Rows).Where(v=>v.Kind=="playlist"))v.SortTime=DateTime.UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ");
        Json.Save(path,saved);cache=new FeedCache(path);cache.Load();
        Check(all().StartsWith("A1 B1 A2 B2 A3 B3 PL",StringComparison.Ordinal) && Order(cache.Read("local",new[]{A},"playlist"))=="PLa3 PLa1 PLa2","a guessed playlist time that was already saved is dropped");
        var mixed=Fetch(A,"playlist","PLold|Updated 5 years ago").Concat(Fetch(A,"shorts","As1")).Concat(Fetch(A,"video","A1|1 hour ago")).ToList();
        FeedDates.Estimate(mixed,DateTime.UtcNow);
        Check(mixed[0].SortTime=="" && mixed[1].SortTime==mixed[2].SortTime,"a playlist does not pass its date to the rows around it");
    }
    // The file exactly as v1.3.0 wrote it: no Format, no SortTime, every row stamped with the kind of its list,
    // exactly dated rows first. Rows are "id|text|state|address"; seen is the last check, or zero.
    static string Saved130(string channel,string kind,DateTime seen,DateTime used,params string[] rows){
        Func<string,string> row=text=>{
            var p=(text+"|||").Split('|');bool exact=p[1].StartsWith("20",StringComparison.Ordinal);string id=p[3]=="list"?p[0]:Id(p[0]);
            return "{\"Id\":\""+id+"\",\"Title\":\"t\",\"Channel\":\"c\",\"ChannelId\":\""+channel+"\",\"ChannelUrl\":\"\",\"ChannelAvatarUrl\":\"\",\"Published\":\""+(exact?p[1]:"")+"\",\"Kind\":\""+kind+"\",\"LiveStatus\":\""+p[2]+"\",\"Url\":\"https://www.youtube.com/"+(p[3]=="list"?"playlist?list=":p[3]=="short"?"shorts/":"watch?v=")+id+"\",\"Duration\":\"\u2014\",\"Date\":\""+(exact?p[1].Substring(0,10):p[1])+"\"}";
        };
        return "{\"Scope\":\"local\",\"Channel\":\""+channel+"\",\"Kind\":\""+kind+"\",\"Depth\":1,\"Checked\":"+(seen==DateTime.MinValue?0:seen.Ticks)+",\"Used\":"+used.Ticks+",\"End\":true,\"Rows\":["+String.Join(",",rows.Select(row))+"]}";
    }
    static void Upgrade(){
        string path=Path.Combine(data,"v130.json");var now=DateTime.UtcNow;var seen=now.AddHours(-3);Func<double,string> exact=days=>now.AddDays(-days).ToString("yyyy-MM-ddTHH:mm:ssZ");
        const string playlist="View full playlist||list",home="|2 months ago";
        File.WriteAllText(path,"["+String.Join(",",new[]{
            // Channel A: every list also holds rows of its Home tab.
            Saved130(A,"video",seen,seen,"Avexact|"+exact(4),"Avhour|2 hours ago","PLvideo|"+playlist,"Avday|1 day ago","Avshort|||short","Avweek|1 week ago","Avnone|"),
            Saved130(A,"shorts",seen,seen,"Asexact|"+exact(2)+"||short","Avhour|2 hours ago","As1|||short","Asday|5 days ago||short","PLshort|"+playlist,"As2|||short"),
            Saved130(A,"live",seen,seen,"Alexact|"+exact(20)+"|was_live","Alnow||is_live","Ahome"+home,"Alday|Streamed 1 day ago|was_live","Alnone||was_live","Alfour|Streamed 4 days ago|was_live","PLlive|"+playlist),
            Saved130(A,"playlist",seen,seen,"Ahome"+home,"PLa1|"+playlist,"PLa2|Updated 3 days ago||list","PLa3|||list"),
            // Channel B: correct lists. Its Shorts were only ever loaded from a later page.
            Saved130(B,"video",seen,seen,"Bvexact|"+exact(6),"Bvday|2 days ago","Bvnone|","Bvyear|5 years ago"),
            Saved130(B,"shorts",DateTime.MinValue,seen,"Bsday|1 day ago||short","Bs2|||short"),
            Saved130(B,"live",seen,seen,"Blnow||is_live","Blplan||is_upcoming","Blyear|Streamed 3 years ago|was_live"),
            Saved130(B,"playlist",seen,seen,"PLb1|Updated 1 day ago||list","PLb2|"+playlist)})+"]");
        const string videos="Avhour Avday Bvday Bvnone Avexact Bvexact Avweek Avnone Bvyear",lives="Alnow Blnow Blplan Alday Alnone Alfour Alexact Blyear";
        Action<FeedCache,string> check=(cache,when)=>{
            var all=cache.Read("local",new[]{A,B},"all");var latest=DateTime.UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ");
            Check(all.Where(v=>v.SortTime!="").All(v=>String.CompareOrdinal(v.SortTime,"2005")>=0 && String.CompareOrdinal(v.SortTime,latest)<=0) && all.All(v=>v.Kind=="playlist"?v.SortTime=="":FeedDates.Time(v)!=""),when+": every video has a sort time between 2005 and now");
            Check(Read(cache,"video")==videos,when+": videos are newest first");
            Check(Read(cache,"shorts")=="Bsday Bs2 Asexact As1 Asday As2",when+": Shorts are newest first");
            Check(Read(cache,"live")==lives,when+": streams are newest first");
            Check(Read(cache,"playlist")=="PLa1 PLa2 PLa3 PLb1 PLb2",when+": playlists keep their channel order");
            string mixed=Order(all);
            Check(all.Count==9+6+8+5 && mixed.IndexOf("Bvyear",StringComparison.Ordinal)<mixed.IndexOf("PL",StringComparison.Ordinal) && all.Take(23).All(v=>v.Kind!="playlist"),when+": misfiled rows are gone and playlists follow the videos");
            var shown=Shown(cache).ToDictionary(v=>v.Id.TrimEnd('_'),v=>v.Date);
            Check(shown["Avhour"]=="5 hours ago" && shown["Avday"]=="1 day ago" && shown["Avweek"]=="1 week ago" && shown["Alday"]=="Streamed 1 day ago" && shown["Alfour"]=="Streamed 4 days ago" && shown["Bsday"]=="1 day ago" && shown["PLa2"]=="Updated 3 days ago",when+": the shown dates count from the last check");
        };
        var upgraded=new FeedCache(path);upgraded.Load();check(upgraded,"after an upgrade from v1.3.0");
        Check(!upgraded.Fresh("local",A,"video",15) && upgraded.Depth("local",A,"video")==0 && upgraded.Depth("local",B,"video")==1,"repaired lists are still loaded again");
        upgraded.Add("local",A,"video",0,Fetch(A,"video","Avhour|5 hours ago","Avday|1 day ago"));
        upgraded.Add("local",A,"live",0,Fetch(A,"live","Alnow|live","Alday|Streamed 1 day ago","Alfour|Streamed 4 days ago"));
        check(upgraded,"after the next refresh");
        upgraded=new FeedCache(path);upgraded.Load();check(upgraded,"after a restart");
    }
    // v1.3.0 refreshed only the first page: the text of older rows still counts from the day they were fetched.
    static void OldTexts(){
        string path=Path.Combine(data,"v130-texts.json");var seen=DateTime.UtcNow.AddMinutes(-5);
        File.WriteAllText(path,"["+String.Join(",",new[]{
            Saved130(A,"video",seen,seen,"Aexact|"+seen.AddDays(-9).ToString("yyyy-MM-ddTHH:mm:ssZ"),"Anew|3 hours ago","Aday|2 days ago","Aweek|3 weeks ago","Astale|2 hours ago","Aold|2 months ago","Astale2|1 day ago"),
            Saved130(B,"video",seen,seen,"Bnew|1 hour ago","Bday|1 day ago","Bweek|1 week ago")})+"]");
        const string order="Bnew Anew Bday Aday Bweek Aexact Aweek Astale Astale2 Aold";
        var cache=new FeedCache(path);cache.Load();
        Check(Read(cache,"video")==order,"old rows with an outdated text stay below the newer rows of their channel");
        Check(Shown(cache).Where(v=>v.Id.StartsWith("Astale",StringComparison.Ordinal)).All(v=>v.Date=="3 weeks ago"),"an outdated text is not shown as a recent date");
        cache.Flush();cache=new FeedCache(path);cache.Load();
        Check(Read(cache,"video")==order,"the corrected order survives a restart");
        // More than one page of new uploads: v1.3.0 appended the second page below the rows it already had.
        // The rows without an exact date can continue straight from the first page to those old rows.
        foreach(int dated in new[]{0,3}){
            path=Path.Combine(data,"v130-gap"+dated+".json");
            var rows=Enumerable.Range(0,dated).Select(i=>"Ae"+i+"|"+seen.AddMinutes(-i-1).ToString("yyyy-MM-ddTHH:mm:ssZ")).Concat(Enumerable.Range(1,25-dated).Select(i=>"An"+i+"|"+(i+20)+" hours ago"));
            File.WriteAllText(path,"["+Saved130(A,"video",seen,seen,rows.Concat(new[]{"Aold|5 months ago","Aolder|7 months ago","Agap|3 days ago","Agap2|1 week ago","Astale|1 hour ago"}).ToArray())+"]");
            cache=new FeedCache(path);cache.Load();string read=Read(cache,"video");
            Check(read.EndsWith("Astale Agap Agap2 Aold Aolder",StringComparison.Ordinal) && Shown(cache).First(v=>v.Id.StartsWith("Agap2",StringComparison.Ordinal)).Date=="1 week ago","new rows below old ones keep their own dates, "+dated+" exact dates");
        }
    }
    // v1.3.0 wrote the session, downloaded the list, and rewrote the list file at every later start.
    static void Snapshot130(){
        var synced=DateTime.UtcNow.AddDays(-3);string session=Path.Combine(data,"youtube-session.bin"),list=ContentFeeds.Store;
        File.WriteAllBytes(session,new byte[]{1});File.SetLastWriteTimeUtc(session,synced);
        Action<string,DateTime> write=(stamp,time)=>{
            File.WriteAllText(list,"{\"SessionStamp\":\""+stamp+"\",\"Channels\":[],\"Subscriptions\":[{\"Id\":\"Shour\",\"Url\":\"https://www.youtube.com/watch?v=Shour\",\"Kind\":\"video\",\"Date\":\"2 hours ago\"}]}");
            File.SetLastWriteTimeUtc(list,time);
        };
        Func<DateTime,bool> dated=time=>{var rows=ContentFeeds.Load().Subscriptions;return rows.Count==1 && Math.Abs((DateTime.Parse(rows[0].SortTime).ToUniversalTime()-time.AddHours(-2)).TotalMinutes)<1;};
        try{
            write(SavedSession.Stamp,DateTime.UtcNow.AddMinutes(-10));
            Check(dated(synced),"a list from v1.3.0 is dated from its download, not from the last start");
            ContentFeeds.RemoveLegacyRecommendations();
            Check(dated(synced),"the date stays after the list is saved again");
            var written=DateTime.UtcNow.AddDays(-5);write(SavedSession.Stamp,written);
            Check(dated(written),"a list file older than the session keeps its own time");
            File.Delete(session);write("missing",written);
            Check(dated(written),"a list without a session is dated from its file");
        }finally{File.Delete(session);File.Delete(list);}
    }
    static object Field(object o,string name){return o.GetType().GetField(name,Any).GetValue(o);}
    static void Set(object o,string name,object value){o.GetType().GetField(name,Any).SetValue(o,value);}
    static object Call(object o,string name,params object[] args){return o.GetType().GetMethod(name,Any).Invoke(o,args);}
    // Offline run on the real scheduler; only the clock of the allowance is moved.
    static async Task Scheduler(int channels){
        int dates=0,lists=0;
        var client=new InnerTubeClient(new Settings(),false,"en",(request,ct)=>{
            if(request.Path.Contains("watch?v=")){dates++;throw new InvalidOperationException("offline");}
            if(request.Body==null)return Task.FromResult("ytcfg.set({\"INNERTUBE_CLIENT_VERSION\":\"x\",\"LOGGED_IN\":false});");
            throw new InvalidOperationException("offline");
        });
        InnerTubeClient.ClearCache();var clients=(IDictionary)typeof(InnerTubeClient).GetField("clients",Any).GetValue(null);
        clients["en|guest"]=clients["any|guest"]=client;
        LocalFeeds.Save(Enumerable.Range(0,channels).Select(i=>new LocalChannel{Id="UC"+i.ToString("0000000000000000000000"),Title="c"+i}).ToList());
        using(var form=new MainForm()){
            var handle=form.Handle;Set(form,"initializing",false);Set(form,"feedsReady",true);
            var jobs=(IList)Field(form,"feedJobs");object budget=Field(form,"feedBudget");
            for(int window=0;window<12;window++){
                Call(form,"QueueFeedRefresh");
                Call(form,"QueueMissingDates",Enumerable.Range(0,25).Select(i=>new Video{Id="v"+window.ToString("00000")+i.ToString("00000"),Url="https://www.youtube.com/watch?v=v"+window.ToString("00000")+i.ToString("00000"),Date="1 day ago"}),"local",3);
                int started=0;
                while(true){
                    Set(form,"nextFeedJob",DateTime.MinValue);int before=jobs.Count,seen=dates;
                    await (Task)Call(form,"RunFeedJob");if(jobs.Count==before)break;
                    started++;if(dates==seen)lists++;
                }
                if(started>4)throw new Exception("FAIL: more than four background starts in one interval");
                Set(budget,"window",DateTime.MinValue);
            }
        }
        Check(dates==12 && lists==12*3,channels+" channels: each interval has one date lookup and three list batches");
    }
    static async Task ListsOnly(){
        using(var form=new MainForm()){
            var handle=form.Handle;Set(form,"initializing",false);Set(form,"feedsReady",true);
            var jobs=(IList)Field(form,"feedJobs");Call(form,"QueueFeedRefresh");int total=jobs.Count,ran=0;
            while(true){Set(form,"nextFeedJob",DateTime.MinValue);int before=jobs.Count;await (Task)Call(form,"RunFeedJob");if(jobs.Count==before)break;ran++;}
            Check(total>=4 && ran==4,"without pending dates all four starts stay available to lists");
        }
    }
    [STAThread] public static int Main(){
        data=Path.Combine(Path.GetTempPath(),"lowtube-order-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(data);
        typeof(Paths).GetField("Data").SetValue(null,data);WebRequest.DefaultWebProxy=new WebProxy("http://127.0.0.1:9");
        int code=1;
        try{
            if(Paths.Data!=data)throw new Exception("profile is not isolated");
            L.Set("en");Sorting();Broadcasts();LongStreams();ShortsOnly();OldCache();Playlists();Upgrade();OldTexts();Snapshot130();
            Exception failure=null;var start=new System.Windows.Forms.Timer{Interval=1};
            start.Tick+=async delegate{start.Stop();try{await Schedule();}catch(Exception e){failure=e;}Application.ExitThread();};
            start.Start();Application.Run();if(failure!=null)throw failure;code=0;
        }catch(Exception e){Console.WriteLine(e);}
        finally{Directory.Delete(data,true);}
        return code;
    }
    static async Task Schedule(){await Scheduler(1);await Scheduler(10);await ListsOnly();}
}
