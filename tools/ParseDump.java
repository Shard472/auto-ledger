import com.dsh.autoledger.Csv;
import com.dsh.autoledger.Txn;
import com.dsh.autoledger.Xlsx;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 用 App 里的解析器跑一份账单，输出 TSV，供对账脚本比较。 */
public class ParseDump {
    public static void main(String[] args) throws Exception {
        byte[] data = Files.readAllBytes(Paths.get(args[0]));
        Csv.Parsed p = Xlsx.looksLikeXlsx(data) ? Xlsx.parse(data) : Csv.parseBytes(data);
        System.out.println("#format=" + p.format + "\terror=" + p.error
                + "\tskipped=" + p.skippedRows + "\titems=" + p.items.size());
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        for (Txn t : p.items) {
            System.out.println(f.format(new Date(t.ts)) + "\t" + t.cents + "\t" + t.kind + "\t"
                    + t.category + "\t" + t.merchant + "\t" + t.note + "\t" + t.source);
        }
    }
}
