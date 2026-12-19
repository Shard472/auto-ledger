import com.dsh.autoledger.Csv;
import com.dsh.autoledger.Txn;
import com.dsh.autoledger.Xlsx;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 桌面 JVM 上验证 .xlsx 导入。 */
public class XlsxTest {

    static int pass = 0;
    static int fail = 0;

    static void check(String name, Object actual, Object expected) {
        boolean ok = (actual == null ? expected == null : actual.equals(expected));
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name);
        } else {
            fail++;
            System.out.println("  FAIL  " + name + "  expected=" + expected + "  actual=" + actual);
        }
    }

    static byte[] read(String path) throws Exception {
        return Files.readAllBytes(Paths.get(path));
    }

    static String fmt(long ts) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(ts));
    }

    public static void main(String[] args) throws Exception {
        String dir = args.length > 0 ? args[0] : ".";

        System.out.println("== 微信风格 xlsx（说明行 + 文本日期 + 数字金额）");
        byte[] w = read(dir + "\\wechat_style.xlsx");
        check("识别为 xlsx", Xlsx.looksLikeXlsx(w), true);
        Csv.Parsed p = Xlsx.parse(w);
        check("无错误", p.error, "");
        check("跳过退款行后的条数", p.items.size(), 4);
        check("跳过行数", p.skippedRows, 1);
        Txn t0 = p.items.get(0);
        check("金额(19.9)", t0.cents, 1990L);
        check("商户", t0.merchant, "星砂咖啡");
        check("分类=餐饮", t0.category, "餐饮");
        check("方向=支出", t0.kind, 0);
        check("时间", fmt(t0.ts), "2026-11-03 12:30:15");
        check("来源=导入", t0.source, 2);
        check("第2条金额(23.5)", p.items.get(1).cents, 2350L);
        check("第3条=收入", p.items.get(2).kind, 1);
        check("星砂便利店=购物", p.items.get(3).category, "购物");

        System.out.println("\n== 支付宝风格 xlsx（日期是 Excel 序列号）");
        byte[] a = read(dir + "\\serial_dates.xlsx");
        Csv.Parsed q = Xlsx.parse(a);
        check("无错误", q.error, "");
        check("条数", q.items.size(), 3);
        check("序列号日期还原", fmt(q.items.get(0).ts), "2026-11-08 19:20:00");
        check("金额(366)", q.items.get(0).cents, 36600L);
        check("官方分类→餐饮", q.items.get(0).category, "餐饮");
        check("地铁=交通", q.items.get(1).category, "交通");
        check("序列号日期2", fmt(q.items.get(1).ts), "2026-11-09 07:45:30");
        check("日用百货=购物", q.items.get(2).category, "购物");

        System.out.println("\n== 异常输入");
        byte[] notZip = "not a zip".getBytes("UTF-8");
        check("非 zip 被识别", Xlsx.looksLikeXlsx(notZip), false);
        try {
            Csv.Parsed np = Xlsx.parse(notZip);
            check("非 zip 优雅报错（不崩）", np.error.isEmpty(), false);
        } catch (Exception e) {
            check("非 zip 优雅报错（不崩）", "threw:" + e.getClass().getSimpleName(), "graceful");
        }

        System.out.println("\n--------------------------------");
        System.out.println("PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
