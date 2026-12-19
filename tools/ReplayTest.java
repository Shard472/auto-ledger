import com.dsh.autoledger.*;
import java.util.*;
public class ReplayTest {
    static int checks,failed;
    static AutoDedup.Event make(String app,boolean screen,long time,String no){
        AutoDedup.Event e=new AutoDedup.Event();
        e.ts=time;e.merchant="虚构星云小铺";e.cents=937;e.kind=0;e.appCat=app;
        e.origin=screen?AutoDedup.ORIGIN_SCREEN:AutoDedup.ORIGIN_NOTIFY;
        e.eventId=(screen?"s|":"n|")+app+"|"+time;
        e.tradeNo=no;
        return e;
    }
    static AutoDedup.Row row(AutoDedup.Event e){
        AutoDedup.Row r=new AutoDedup.Row();
        r.id=1;r.ts=e.ts;r.merchant=e.merchant;r.cents=e.cents;r.kind=e.kind;r.appCat=e.appCat;
        r.tradeNo=e.tradeNo;r.origin=e.origin;r.eventId=e.eventId;return r;
    }
    static void expect(String title,AutoDedup.Event e,AutoDedup.Row r,int expected){
        List<AutoDedup.Row> all=Collections.singletonList(r);
        AutoDedup.Decision d=AutoDedup.decide(e,e.eventId.equals(r.eventId)?all:null,
            !e.tradeNo.isEmpty() && e.tradeNo.equals(r.tradeNo)?all:null,all);
        checks++;
        if(d.action!=expected){failed++;System.out.println(title+" "+e.appCat+" "+e.origin+" "+d.reason);}
    }
    public static void main(String[] args){
        for(String app:new String[]{Diag.APP_ALIPAY,Diag.APP_WECHAT}) for(boolean screen:new boolean[]{true,false}){
            AutoDedup.Row first=row(make(app,screen,5000,""));
            for(int i=0;i<10;i++) expect("replay",make(app,screen,5000,""),first,AutoDedup.ACTION_DUPLICATE);
            expect("new timestamp",make(app,screen,5810,""),first,AutoDedup.ACTION_PENDING);
            expect("second purchase uncertain",make(app,screen,35000,""),first,AutoDedup.ACTION_PENDING);
            expect("outside",make(app,screen,185001,""),first,AutoDedup.ACTION_NEW);
            expect("other source",make(app,!screen,5500,""),first,AutoDedup.ACTION_DUPLICATE);
            AutoDedup.Row known=row(make(app,screen,5000,"FAKE-ORDER-A"));
            expect("distinct",make(app,!screen,5030,"FAKE-ORDER-B"),known,AutoDedup.ACTION_NEW);
            expect("reopen",make(app,screen,905000,"FAKE-ORDER-A"),known,AutoDedup.ACTION_DUPLICATE);
            AutoDedup.Event other=make(app,screen,5100,"");
            other.merchant="虚构白云小铺";expect("other shop",other,first,AutoDedup.ACTION_NEW);
            AutoDedup.Event blank=make(app,screen,5200,"");blank.merchant="";
            expect("missing shop",blank,first,AutoDedup.ACTION_PENDING);
            AutoDedup.Event wallet=make(app.equals(Diag.APP_WECHAT)?Diag.APP_ALIPAY:Diag.APP_WECHAT,!screen,5100,"");
            expect("other wallet",wallet,first,AutoDedup.ACTION_PENDING);
        }
        System.out.println("PASS="+(checks-failed)+" FAIL="+failed);
        if(failed>0)System.exit(1);
    }
}
