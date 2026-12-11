import dev.tongyu.bilifilter.engine.*;
import dev.tongyu.bilifilter.hook.*;
import dev.tongyu.bilifilter.config.TombstoneFrames;
import dev.tongyu.bilifilter.config.LocalNativeTrace;
import dev.tongyu.bilifilter.config.VisibleRun;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class NativeRegression {
    static int checks;
    static void verify(boolean ok, String what) { if (!ok) throw new AssertionError(what); checks++; }
    public record Badge(String text) { public String getText(){return text;} }
    public record Ad(boolean marked, boolean slot) { public boolean isAd(){return marked;} public boolean isAdLoc(){return slot;} }
    public record Button(String text, String uri) { public String getText(){return text;} public String getUri(){return uri;} }
    public static class Card {
        String type="av", uri="", title="正常视频"; Badge badge; Ad info; Button button;
        public String getCardGoto(){return type;} public String getGoTo(){return type;}
        public String getUri(){return uri;} public String getTitle(){return title;}
        public Object getArgs(){return null;} public Object getUpArgs(){return null;}
        public Badge getRcmdReasonStyle(){return badge;} public Ad getAdInfo(){return info;}
        public Button getDescButton(){return button;}
    }
    public static class OldStyle { public Badge badge_style; }
    public record Page(List<?> items, String cursor, int pageIndex) {
        public List<?> getItems(){return items;}
        public static Page copy$default(Page p,List<?> items,String cursor,int index,int mask,Object unused){
            verify(mask==-2,"page copy preserves all fields except cards"); return new Page(items,p.cursor,p.pageIndex);
        }
    }
    public record Wrap(Page response,Object id,boolean success) {
        public Page getResponse(){return response;} public boolean getSuccess(){return success;} public Object getRequestPram(){return id;}
        public static Wrap copy$default(Wrap p,Page page,Object id,boolean success,int mask,Object unused){
            verify(mask==-2,"request copy preserves cursor and success");return new Wrap(page,p.id,p.success);
        }
    }
    public record Owner(String name){public String getName(){return name;}}
    public record Power(boolean locked, Badge label){public boolean getShowPaywall(){return locked;}public Badge getSpaceArchiveBadge(){return label;}}
    public static class Detail {
        final int id; final String kind; String title="正常视频"; Power power;
        Detail(int id,String kind){this.id=id;this.kind=kind;}
        public long getAid(){return id;} public String getBvid(){return "BV"+id;} public String getTitle(){return title;}
        public Owner getOwner(){return new Owner("普通作者");}
        public boolean isLive(){return kind.equals("live");} public boolean isAdLive(){return kind.equals("ad-live");}
        public boolean isAdImage(){return kind.equals("ad-image");} public boolean isImage(){return kind.equals("photo");}
        public boolean isPlayableVideo(){return !isImage();} public boolean isAd(){return kind.equals("ad");}
        public boolean getGotoIsAd(){return kind.equals("goto-ad");} public boolean isNaturalAd(){return kind.equals("natural-ad");}
        public boolean isChargePreviewVideo(){return kind.equals("charge");} public Power getUpowerInfo(){return power;}
    }
    static FilterEngine rules(boolean enabled,boolean home,boolean story,int homeMask,int storyMask,int request){
        return new FilterEngine(new Rules(enabled,home,story,List.of(),List.of(),List.of(),false,3,request,homeMask,storyMask));
    }
    static void feeds() {
        Card ordinary=new Card();ordinary.title="会员购、广告和课堂：怎么选充电器？";
        Card live=new Card();live.type="inline_live";
        Card ad=new Card();ad.info=new Ad(true,false);
        Card course=new Card();course.badge=new Badge("课堂");
        Card mall=new Card();mall.button=new Button("会员购","bilibili://mall/detail/7");
        Card marked=new Card();marked.badge=new Badge("广告");
        Card shopBadge=new Card();shopBadge.badge=new Badge("会员购");
        Card publicityMetrics=new Card();publicityMetrics.info=new Ad(false,false);
        Card name=new Card();name.button=new Button("课堂","bilibili://space/991");
        Card talk=new Card();talk.title="今日上新，67万人感兴趣";
        OldStyle old=new OldStyle();old.badge_style=new Badge("课堂");
        var raw=List.of(ordinary,live,ad,course,mall,marked,shopBadge,publicityMetrics,name,talk,old);
        var req=new Object();var src=new Wrap(new Page(raw,"next",43),req,true);
        var home=new HomeBatch(Wrap.class);
        var selected=rules(true,true,true,15,19,7);
        var output=home.filter(src,selected);var copy=(Wrap)output.getWrapper();
        verify(output.getRaw()==11 && output.getRemoved()==7,"raw counted before drops");
        verify(copy.response.items.equals(List.of(ordinary,publicityMetrics,name,talk)),"pink labels, ad flag, real destination");
        verify(src.response.items==raw && raw.size()==11 && copy.id==req && copy.response.pageIndex==43 && copy.response.cursor.equals("next"),"identity, order and cursor preserved");
        verify(home.filter(new Wrap(null,req,false),selected)==null,"failed response pass through");
        verify(home.filter(new Wrap(null,req,true),selected)==null,"null model pass through");
        verify(home.filter(new Wrap(new Page(List.of(), "end",1),req,true),selected).getRaw()==0,"empty page");
        for(int bit:new int[]{1,2,4,8}){
            var result=home.filter(src,rules(true,true,true,bit,0,7));
            verify(result.getRemoved()==(bit==1?1:2),"individual home switch "+bit);
        }
        verify(home.filter(src,rules(false,true,true,15,19,7)).getWrapper()==src,"master off");
        verify(home.filter(src,rules(true,false,true,15,19,7)).getWrapper()==src,"home off");
        var all=home.filter(new Wrap(new Page(List.of(ad,ad),"n",1),req,true),selected);
        verify(all.getRaw()==2 && all.getRemoved()==2 && ((Wrap)all.getWrapper()).response.items.isEmpty(),"all hidden page and repeat entries");
        Card route=new Card();route.uri="https://www.bilibili.com/cheese/play/ep231";
        verify(HostCardSignals.INSTANCE.home(route)==4,"course URL");
        route.uri="https://mall.bilibili.com.example.invalid/p";
        verify(HostCardSignals.INSTANCE.home(route)==0,"lookalike domain passes");
        Detail d=new Detail(1,"normal");d.power=new Power(false,null);d.title="充电器、直播课堂与广告原理";
        Detail l=new Detail(2,"live"),a=new Detail(3,"natural-ad"),p=new Detail(4,"charge"),liveAd=new Detail(5,"ad-live");
        Detail adImage=new Detail(6,"ad-image"),ordinaryImage=new Detail(7,"photo"),paid=new Detail(8,"normal"),paidBadge=new Detail(9,"normal");
        paid.power=new Power(true,null);paidBadge.power=new Power(false,new Badge("充电专属"));
        var story=new StoryItems(Detail.class);
        var detail=List.of(d,l,a,p,liveAd,adImage,ordinaryImage,paid,paidBadge);
        verify(story.filter(detail,selected,null).equals(List.of(d,ordinaryImage)) && detail.size()==9,"native Story identities preserved");
        verify(story.filter(detail,selected,new StoryVideoId(4L,null)).equals(List.of(d,ordinaryImage)),"explicit paid category on selected entry");
        verify(story.filter(detail,selected,null,true).equals(List.of(d,ordinaryImage)),"first preload category filter");
        for(int bit:new int[]{1,2,16}){
            var filtered=story.filter(detail,rules(true,true,true,0,bit,7),null);
            verify(detail.size()-filtered.size()==(bit==1?2:3),"independent Story switch "+bit);
        }
        verify(story.filter(detail,rules(true,true,false,15,19,7),null)==detail,"Story disabled");
        for(int type:new int[]{1,7,12,25,100}){
            var filtered=home.filter(src,rules(true,true,true,15,19,type));
            verify(filtered.getRaw()==11 && filtered.getRemoved()==7,"visible count independent from requested size "+type);
        }
        var regex=new FilterEngine(new Rules(true,true,true,List.of(),List.of(".+"),List.of(),false,3,12,0,0));
        verify(((Wrap)home.filter(src,regex).getWrapper()).response.items.equals(List.of(live,old)),"legacy title rule");
        verify(story.filter(List.of(d),regex,new StoryVideoId(1L,null)).equals(List.of(d)),"selected entry keyword semantics");
        verify(story.filter(List.of(d),regex,null).isEmpty(),"normal Story recommendation keyword");
        for(String type:List.of("ad","goto-ad")) verify(HostCardSignals.INSTANCE.story(new Detail(10,type))==2,type);
        var empty=new RawBudget(25);empty.receive(0);empty.receive(10);
        verify(empty.getStopped() && empty.getFetched()==0,"empty network page stops");
        var b=new RawBudget(25);for(int n:new int[]{10,10}) b.receive(n);
        verify(b.getRemaining()==5,"requested remainder uses raw count");
        b.receive(10);b.receive(10);
        verify(b.getStopped() && b.getFetched()==30 && b.getRemaining()==0,"over-returned last page counted exactly once");
        var small=new RawBudget(7);small.receive(10);
        verify(small.getStopped() && small.getFetched()==10,"single page can overrun target");
        var cursor=HomeCursor.Companion.from(Map.of("idx","25","pull","false","flush","5"));
        verify(new HomeCursor(25,false).equals(cursor),"native append keyed to its own cursor");
        verify(!cursor.equals(new HomeCursor(25,true)) && !cursor.equals(new HomeCursor(50,false)),"different native requests stay independent");
        verify(HomeCursor.Companion.from(Map.of("idx","1","flush","2","pull","yes"))==null,"invalid pull flag");
        verify(HomeCursor.Companion.from(Map.of("action","1","device_type","1"))==null,"interest preferences endpoint keeps its own parameters");
        verify(new HomeCursor(0,true).equals(HomeCursor.Companion.from(Map.of("idx","0","pull","1","flush","0"))),"numeric refresh flag");
        var seen=new SeenStoryVideos();seen.remember(new StoryVideoId(1L,"BV1"));
        verify(seen.alreadySeen(new StoryVideoId(null,"BV1")) && !seen.alreadySeen(new StoryVideoId(2L,null)),"Story budget handles AV/BV aliases");
    }
    static byte[] varint(long v) {var out=new ByteArrayOutputStream(); while((v&~127L)!=0){out.write((int)v&127|128);v>>>=7;}out.write((int)v);return out.toByteArray();}
    static byte[] cat(byte[]... parts){var out=new ByteArrayOutputStream();for(var p:parts)out.writeBytes(p);return out.toByteArray();}
    static byte[] n(int tag,long v){return cat(varint((long)tag<<3),varint(v));}
    static byte[] part(int tag,byte[] data){return cat(varint(((long)tag<<3)|2),varint(data.length),data);}
    static byte[] string(int tag,String s){return part(tag,s.getBytes(StandardCharsets.UTF_8));}
    static void exits() {
        var visit=new VisibleRun(11555,200L,100L,3);
        verify(visit.precedes(300L,100L,3),"previous foreground visit belongs to the same boot and install");
        verify(visit.contains(11555,250L,300L) && !visit.contains(12576,290L,300L),
            "later clean background exit cannot replace foreground exit");
        verify(!visit.contains(11555,150L,300L) && !visit.contains(11555,310L,300L),"exclude recycled PID and future events");
        verify(!visit.precedes(300L,275L,3) && !visit.precedes(300L,100L,4),"exclude upgrades and old boots");
        verify(!visit.precedes(150L,100L,3) && !new VisibleRun(-1,0,0,-1).precedes(300L,0,-1),"missing visit and clock rollback");
        String app="dev.tongyu.bilifilter.client";
        String nativeLog="private entries\npid: 11555, tid: 32, name: worker  >>> "+app+" <<<\r\n"
            +"signal 11 (SIGSEGV), code 1\nbacktrace:\n    #00 pc 0000a9c0 /data/app/private/lib/arm64/libexample.so (debug details)\n"
            +"    #01 pc 0000a9c4 /private/account-id.txt\nregisters:\n    #02 pc 00001234 /private/wrong.so\n";
        String parsed=LocalNativeTrace.INSTANCE.read(new StringReader(nativeLog),app,11555);
        verify("客户端原生记录 SIGSEGV\nlibexample.so +0xa9c0".equals(parsed),"first stack only with no private paths or registers");
        verify(LocalNativeTrace.INSTANCE.read(new StringReader(nativeLog),app,999)==null,"ignore a different process ID");
        verify(LocalNativeTrace.INSTANCE.read(new StringReader(nativeLog),app+".other",11555)==null,"ignore a different package");
        verify(LocalNativeTrace.INSTANCE.read(new StringReader(nativeLog.replace("backtrace:", "stack unavailable:")),app,11555)==null,
            "do not label unrelated text as a native stack");
        String reporting="--- Bugly NDK ---\npid: 18208, tid: 18888, name: crash_trace_dp  >>> "+app+" <<<\n"
            +"signal: 11 (SIGSEGV), code: 2 (SEGV_ACCERR)\nregisters:\n";
        verify("无响应转储线程收到 SIGSEGV，未记录首发故障的调用栈".equals(
            LocalNativeTrace.INSTANCE.read(new StringReader(reporting),app,18208)),"distinguish a secondary fault from an initiating stack");
        verify(LocalNativeTrace.INSTANCE.read(new StringReader(reporting),app,19707)==null,"exclude another visit's reporting thread");
        String bare=reporting.replace("crash_trace_dp","CRON.Main")
            +"        #00    pc 00000000002327ac    /hidden/libchronos.so [arm64-v8a::example]\n";
        verify("客户端原生记录 SIGSEGV\nlibchronos.so +0x2327ac".equals(LocalNativeTrace.INSTANCE.read(
            new StringReader(bare),app,18208)),"Bugly NDK frames follow registers without a section heading");
        verify(LocalNativeTrace.INSTANCE.read(new StringReader("x".repeat(50*1024)+"\n"+nativeLog),app,11555)==null,
            "bound the amount read from a crash file");
        byte[] frame=cat(n(1,0x45a),string(6,"/data/app/random/lib/arm64/libexample.so"));
        byte[] t=part(2,cat(n(1,29),part(4,frame),string(5,"private buffer")));
        byte[] raw=cat(n(6,29),part(16,cat(n(1,51),part(2,part(4,string(6,"other.so"))))),part(25,cat(n(1,29),t)));
        String summary=TombstoneFrames.INSTANCE.read(new ByteArrayInputStream(raw));
        verify("转译栈\nlibexample.so +0x45a".equals(summary),"native stack contains only matching thread, relative PC and library");
        verify(TombstoneFrames.INSTANCE.read(new ByteArrayInputStream(n(6,31)))==null,"system report has no matching frames");
        try { TombstoneFrames.INSTANCE.read(new ByteArrayInputStream(new byte[]{(byte)0x82}));throw new AssertionError("malformed trace"); }
        catch(IllegalArgumentException ok){checks++;}
    }
    public static void main(String[] args){feeds();exits();System.out.println(checks+" native integration checks passed");}
}
