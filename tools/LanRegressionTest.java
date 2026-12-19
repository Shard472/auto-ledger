import com.dsh.autoledger.PaymentSource;
import com.dsh.autoledger.Rules;
import com.dsh.autoledger.recon.*;
import java.util.*;

public final class LanRegressionTest {
    static int count;
    static void check(boolean ok, String tag) {
        if (!ok) throw new AssertionError(tag);
        count++;
    }
    static void repair(int action, int mode) {
        ReconcileTestKit.MemLedger ledger = ReconcileTestKit.t20Ledger();
        ReconcileTestKit.MemLinks links = new ReconcileTestKit.MemLinks();
        ReconFile file = ReconcileTestKit.parse(ReconcileTestKit.t20Csv(), "demo.csv");
        ReconResult preview = ReconEngine.analyze(file, ledger.snapshot(), links);
        ReconResult.RowResult row = ReconcileTestKit.bySeq(preview, 3);
        ReconCommit.Request req = new ReconCommit.Request();
        req.file = file; req.preview = preview;
        req.decisions = ReconcileTestKit.decisions(row, ReconAction.Decision.of(action));
        links.failRowFp = row.row.rowFp;
        links.failRemaining = 2;
        ReconCommit.Result r = ReconEngine.commit(req, ledger, links);
        check(r.added==1 && r.failed==0 && r.missingLinks.size()==1, "partial insert");
        check(r.addedExpenseCents==2300 && ledger.expense()==10900, "actual total");
        check(r.total()==5 && r.failedRows.isEmpty(), "never retry ledger");
        long id=r.missingLinks.get(0).ledgerId;
        check(ReconEngine.repairLinks(r.missingLinks,ledger,links).size()==1,"transient error");
        if(mode==1) ledger.editAmount(id, 700);
        if(mode==2) ledger.delete(id);
        int before=ledger.count();
        long cost=ledger.expense();
        check(ReconEngine.repairLinks(r.missingLinks,ledger,links).size()==(mode==0?0:1),"repair");
        check(ledger.count()==before && ledger.expense()==cost,"no duplicate insert");
        check(links.loadAll().containsKey(row.row.rowFp)==(mode==0),"no stale link");
        if(mode==0) {
            check(ReconEngine.repairLinks(r.missingLinks,ledger,links).isEmpty(),"idempotent repair");
            req.preview=ReconEngine.analyze(file, ledger.snapshot(), links);
            req.decisions=Collections.emptyMap();
            check(ReconEngine.commit(req,ledger,links).added==0,"reimport");
        }
    }
    public static void main(String[] args) {
        String wx="com.tencent.mm", ali="com.eg.android.AlipayGphone";
        for (String pkg:new String[]{null,"","com.android.shell","com.example.note","com.tencent.mm.copy","com.eg.android.demo","com.icbc.bad"})
            check(!PaymentSource.acceptsTitle(pkg,"微信支付",false),"ordinary app");
        check(!PaymentSource.acceptsTitle(wx,"示例好友",true),"chat");
        check(!PaymentSource.acceptsTitle(ali,"群聊",false),"ali chat");
        check(PaymentSource.acceptsTitle(wx,"微信支付",true),"wx");
        check(PaymentSource.acceptsTitle(ali,"支付宝",false),"ali");
        check(Rules.parse(ali,"支付宝","支付失败19.37元")==null,"failed");
        for(int a:new int[]{ReconAction.ADD,ReconAction.KEEP})
            for(int mode=0;mode<3;mode++) repair(a,mode);
        System.out.println("LanRegressionTest PASS="+count+" FAIL=0");
    }
}
