import com.dsh.autoledger.OcrMatcher;
import com.dsh.autoledger.Txn;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 截图去重匹配测试：同图/交易号/精确/弱匹配/每条已有记录只用一次。 */
public class OcrMatcherTest {

    static int pass = 0, fail = 0;

    static void check(String name, Object actual, Object expected) {
        boolean ok = actual == null ? expected == null : actual.equals(expected);
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name);
        } else {
            fail++;
            System.out.println("  FAIL  " + name + "  expected=" + expected + "  actual=" + actual);
        }
    }

    static Txn txn(long id, long ts, long cents, int kind, String merchant, String raw, String tradeNo) {
        Txn t = new Txn();
        t.id = id;
        t.ts = ts;
        t.cents = cents;
        t.kind = kind;
        t.merchant = merchant;
        t.raw = raw == null ? "" : raw;
        t.tradeNo = tradeNo == null ? "" : tradeNo;
        return t;
    }

    public static void main(String[] args) {
        String digest = "abcdef123456";
        Txn imageExisting = txn(1, 1000, 1200, 0, "旧店", "ocr:bill|img=" + digest + "|row=2", "");
        Txn candImage = txn(0, 9999, 9999, 1, "新店", OcrMatcher.rawFor("ocr:bill", digest, 2), "");
        check("raw 生成", candImage.raw, "ocr:bill|img=" + digest + "|row=2");
        check("同图标记提取", OcrMatcher.imageMarker(imageExisting.raw), "|img=" + digest + "|row=2");
        OcrMatcher.Match mi = OcrMatcher.find(candImage, list(imageExisting), new HashSet<Long>());
        check("同图命中", mi != null, true);
        check("同图原因", mi == null ? "" : mi.reason, OcrMatcher.R_IMAGE);
        check("同图强度", mi != null && mi.strong, true);

        Txn tradeExisting = txn(2, 2000, 500, 0, "A", "", "WX123456");
        Txn candTrade = txn(0, 2000, 500, 0, "B", "", "WX123456");
        OcrMatcher.Match mt = OcrMatcher.find(candTrade, list(tradeExisting), new HashSet<Long>());
        check("交易号命中", mt != null, true);
        check("交易号原因", mt == null ? "" : mt.reason, OcrMatcher.R_TRADE);
        check("交易号强度", mt != null && mt.strong, true);

        Txn exactExisting = txn(3, 5000, 700, 0, " 示例商户 ", "", "");
        Txn candExact = txn(0, 5000, 700, 0, "示例商户", "", "");
        OcrMatcher.Match me = OcrMatcher.find(candExact, list(exactExisting), new HashSet<Long>());
        check("精确命中", me != null, true);
        check("精确原因", me == null ? "" : me.reason, OcrMatcher.R_EXACT);

        Txn weakExisting = txn(4, 8000, 800, 0, "另一家", "", "");
        Txn candWeak = txn(0, 8000 + 120000, 800, 0, "示例商户", "", "");
        OcrMatcher.Match mw = OcrMatcher.find(candWeak, list(weakExisting), new HashSet<Long>());
        check("弱匹配命中", mw != null, true);
        check("弱匹配原因", mw == null ? "" : mw.reason, OcrMatcher.R_WEAK);
        check("弱匹配不强", mw != null && !mw.strong, true);

        // 同图/交易号/精确都未命中时，同一已有记录只能被第一笔使用；
        // 同图两笔同额同商户、原账本仅一笔，第二笔允许补录。
        Txn only = txn(9, 9000, 900, 0, "同商户", "", "");
        Txn a = txn(0, 9000, 900, 0, "同商户", "", "");
        Txn b = txn(0, 9000, 900, 0, "同商户", "", "");
        List<Txn> existing = list(only);
        Set<Long> used = new HashSet<Long>();
        OcrMatcher.Match m1 = OcrMatcher.find(a, existing, used);
        check("第一笔命中已有", m1 != null, true);
        if (m1 != null) used.add(m1.existing.id);
        OcrMatcher.Match m2 = OcrMatcher.find(b, existing, used);
        check("已有只用一次", m2 == null, true);

        // 删除已有记录后允许重新导入。
        check("删除后不再命中", OcrMatcher.find(a, new ArrayList<Txn>(), used), null);

        // 同图不同行：即使字段完全一样，也不能把第二行当成第一行的重复。
        Txn importedRow0 = txn(20, 12000, 1000, 0, "同图同额店",
                "ocr:bill|img=" + digest + "|row=0", "TRADE-SAME");
        Txn candRow1 = txn(0, 12000, 1000, 0, "同图同额店",
                "ocr:bill|img=" + digest + "|row=1", "TRADE-SAME");
        check("同图不同行不精确命中", OcrMatcher.find(candRow1, list(importedRow0),
                new HashSet<Long>()), null);
        check("同图不同行不弱命中", OcrMatcher.find(candRow1, list(importedRow0),
                new HashSet<Long>()), null);
        Txn candRow0 = txn(0, 12000, 1000, 0, "同图同额店",
                "ocr:bill|img=" + digest + "|row=0", "TRADE-SAME");
        OcrMatcher.Match msame = OcrMatcher.find(candRow0, list(importedRow0),
                new HashSet<Long>());
        check("同图同行仍命中", msame != null && OcrMatcher.R_IMAGE.equals(msame.reason), true);

        System.out.println("\n--------------------------------");
        System.out.println("PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }

    static List<Txn> list(Txn... items) {
        List<Txn> out = new ArrayList<Txn>();
        for (Txn t : items) out.add(t);
        return out;
    }
}
