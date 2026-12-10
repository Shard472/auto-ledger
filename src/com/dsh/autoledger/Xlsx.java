package com.dsh.autoledger;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * .xlsx 账单读取（微信「用于个人对账」导出的就是 Excel）。
 * 纯 Java：解 zip + 读 OOXML，不引第三方库；解析成行列后交给 Csv 那套表头识别。
 */
public final class Xlsx {

    private static final long MAX_ENTRY = 20L * 1024 * 1024;
    private static final long MAX_TOTAL = 40L * 1024 * 1024;

    /** xlsx 本质是 zip，看头就是 PK。 */
    public static boolean looksLikeXlsx(byte[] data) {
        return data != null && data.length > 4 && data[0] == 'P' && data[1] == 'K';
    }

    public static Csv.Parsed parse(byte[] data) throws IOException {
        Csv.Parsed out = new Csv.Parsed();
        Map<String, byte[]> files = unzip(data);
        String sheet = pickSheet(files);
        if (sheet == null) {
            out.error = "这个 Excel 文件里没找到工作表";
            return out;
        }
        List<String> shared = new ArrayList<String>();
        byte[] sharedXml = files.get("xl/sharedStrings.xml");
        if (sharedXml != null) shared = readSharedStrings(sharedXml);

        List<List<String>> rows;
        try {
            rows = readSheet(files.get(sheet), shared);
        } catch (Throwable t) {
            out.error = "解析 Excel 工作表失败：" + t.getClass().getSimpleName();
            return out;
        }
        if (rows.isEmpty()) {
            out.error = "Excel 里没有数据";
            return out;
        }
        return Csv.consume(rows, out);
    }

    // ---------------- zip ----------------

    private static Map<String, byte[]> unzip(byte[] data) throws IOException {
        Map<String, byte[]> out = new HashMap<String, byte[]>();
        ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(data));
        long total = 0;
        try {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String name = e.getName();
                if (!name.startsWith("xl/")) continue;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                long size = 0;
                while ((n = zis.read(buf)) > 0) {
                    size += n;
                    total += n;
                    if (size > MAX_ENTRY || total > MAX_TOTAL) {
                        throw new IOException("文件过大");
                    }
                    bos.write(buf, 0, n);
                }
                out.put(name, bos.toByteArray());
            }
        } finally {
            try {
                zis.close();
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    private static String pickSheet(Map<String, byte[]> files) {
        String best = null;
        int bestIdx = Integer.MAX_VALUE;
        for (String name : files.keySet()) {
            if (!name.startsWith("xl/worksheets/sheet") || !name.endsWith(".xml")) continue;
            String num = name.substring("xl/worksheets/sheet".length(), name.length() - 4);
            try {
                int i = Integer.parseInt(num);
                if (i < bestIdx) {
                    bestIdx = i;
                    best = name;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return best;
    }

    // ---------------- XML ----------------

    private static Document doc(byte[] xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        try {
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Throwable ignored) {
        }
        try {
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        } catch (Throwable ignored) {
        }
        f.setExpandEntityReferences(false);
        f.setNamespaceAware(false);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
    }

    private static List<String> readSharedStrings(byte[] xml) {
        List<String> out = new ArrayList<String>();
        try {
            Document d = doc(xml);
            NodeList sis = d.getElementsByTagName("si");
            for (int i = 0; i < sis.getLength(); i++) {
                out.add(textOf(sis.item(i)));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static List<List<String>> readSheet(byte[] xml, List<String> shared) throws Exception {
        List<List<String>> rows = new ArrayList<List<String>>();
        Document d = doc(xml);
        NodeList rowNodes = d.getElementsByTagName("row");
        for (int i = 0; i < rowNodes.getLength(); i++) {
            Element rn = (Element) rowNodes.item(i);
            List<String> row = new ArrayList<String>();
            NodeList cells = rn.getElementsByTagName("c");
            for (int j = 0; j < cells.getLength(); j++) {
                Element c = (Element) cells.item(j);
                int col = colIndex(c.getAttribute("r"));
                if (col < 0) {
                    col = row.size();
                }
                String type = c.getAttribute("t");
                String val = "";
                if ("inlineStr".equals(type)) {
                    val = textOf(c);
                } else {
                    String v = childText(c, "v");
                    if ("s".equals(type)) {
                        try {
                            int idx = Integer.parseInt(v.trim());
                            if (idx >= 0 && idx < shared.size()) val = shared.get(idx);
                        } catch (Exception ignored) {
                        }
                    } else {
                        val = v;
                    }
                }
                while (row.size() <= col) row.add("");
                row.set(col, val == null ? "" : val.trim());
            }
            rows.add(row);
        }
        return rows;
    }

    private static String textOf(Node n) {
        StringBuilder sb = new StringBuilder();
        if (!(n instanceof Element)) return "";
        NodeList ts = ((Element) n).getElementsByTagName("t");
        for (int i = 0; i < ts.getLength(); i++) {
            sb.append(ts.item(i).getTextContent());
        }
        return sb.toString();
    }

    private static String childText(Element e, String tag) {
        NodeList nl = e.getElementsByTagName(tag);
        if (nl.getLength() == 0) return "";
        return nl.item(0).getTextContent();
    }

    /** "B12" -> 1（0 基列号） */
    static int colIndex(String ref) {
        if (ref == null || ref.isEmpty()) return -1;
        int col = 0;
        int i = 0;
        while (i < ref.length()) {
            char ch = ref.charAt(i);
            if (ch >= 'A' && ch <= 'Z') col = col * 26 + (ch - 'A' + 1);
            else if (ch >= 'a' && ch <= 'z') col = col * 26 + (ch - 'a' + 1);
            else break;
            i++;
        }
        return col - 1;
    }
}
