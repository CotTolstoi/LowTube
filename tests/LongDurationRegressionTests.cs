using System;
using System.Collections.Generic;
using LowTube;

public static class LongDurationRegressionTests {
    static void Check(bool ok,string name){
        if(!ok)throw new Exception("FAIL: "+name);
        Console.WriteLine("PASS: "+name);
    }
    static string From(string seconds){return Video.From(Json.Object("{\"id\":\"abcdefghijk\",\"duration\":"+seconds+"}")).Duration;}
    static string Listed(string seconds){
        return InnerTubeJson.Parse(Json.Object("{\"contents\":{\"richGridRenderer\":{\"contents\":[{\"videoRenderer\":{\"videoId\":\"abcdefghijk\",\"title\":{\"simpleText\":\"t\"},\"lengthSeconds\":\""+seconds+"\"}}]}}}")).Items[0].Duration;
    }
    public static int Main(){
        try{
            Check(From("86400")=="24:00:00" && From("90000")=="25:00:00","video metadata keeps the hours of a day-long video");
            Check(Listed("86400")=="24:00:00" && Listed("90000")=="25:00:00","catalogue fallback duration keeps the hours of a day-long video");
            Check(From("86399")=="23:59:59" && From("3600")=="1:00:00" && From("59.9")=="0:59" && Listed("150")=="2:30","shorter durations are unchanged");
            Check(From("0")=="—" && From("null")=="—" && Listed("0")=="—","unknown durations still show a dash");
            return 0;
        }catch(Exception e){Console.WriteLine(e);return 1;}
    }
}
