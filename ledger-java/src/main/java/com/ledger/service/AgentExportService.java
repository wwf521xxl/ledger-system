package com.ledger.service;

import com.lowagie.text.Document;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfWriter;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

@Service
public class AgentExportService {
    public byte[] excel(Map<String, Object> data) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("AI分析");
            sheet.setColumnWidth(0, 50 * 256);
            sheet.setColumnWidth(1, 90 * 256);
            CellStyle wrap = wb.createCellStyle();
            wrap.setWrapText(true);
            wrap.setVerticalAlignment(VerticalAlignment.TOP);
            int r = 0;
            r = row(sheet, r, "老板 AI 经营分析", "", true, wrap);
            r = row(sheet, r, "生成时间", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")), false, wrap);
            r = row(sheet, r, "问题", str(data.get("question")), false, wrap);
            r = row(sheet, r, "结论", str(data.get("answer")), false, wrap);
            r = row(sheet, r, "数据覆盖", coverage(data.get("coverage")), false, wrap);
            r = row(sheet, r, "相关店铺", join(data.get("related_stores")), false, wrap);
            r = row(sheet, r, "工具调用", tools(data.get("trace")), false, wrap);
            r = row(sheet, r, "状态", str(data.get("status")), false, wrap);
            for (int i = 0; i < r; i++) sheet.getRow(i).setHeight((short) -1);
            wb.write(out);
            return out.toByteArray();
        }
    }

    public byte[] pdf(Map<String, Object> data) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 36, 36, 36, 36);
        PdfWriter.getInstance(doc, out);
        doc.open();
        BaseFont bf = BaseFont.createFont("C:\\Windows\\Fonts\\simhei.ttf",
                BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
        Font title = new Font(bf, 16, Font.BOLD);
        Font body = new Font(bf, 10);
        doc.add(new Paragraph("老板 AI 经营分析", title));
        doc.add(new Paragraph("生成时间：" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")), body));
        doc.add(new Paragraph("问题：" + str(data.get("question")), body));
        doc.add(new Paragraph(" ", body));
        doc.add(new Paragraph("结论：", body));
        for (String line : str(data.get("answer")).split("\\R")) {
            doc.add(new Paragraph(line, body));
        }
        doc.add(new Paragraph(" ", body));
        doc.add(new Paragraph("数据覆盖：" + coverage(data.get("coverage")), body));
        doc.add(new Paragraph("相关店铺：" + join(data.get("related_stores")), body));
        doc.add(new Paragraph("工具调用：" + tools(data.get("trace")), body));
        doc.close();
        return out.toByteArray();
    }

    private static int row(Sheet sheet, int r, String key, String value, boolean bold, CellStyle wrap) {
        Row row = sheet.createRow(r);
        Cell a = row.createCell(0);
        a.setCellValue(key);
        Cell b = row.createCell(1);
        b.setCellValue(value == null ? "" : value);
        b.setCellStyle(wrap);
        if (bold) {
            CellStyle s = sheet.getWorkbook().createCellStyle();
            org.apache.poi.ss.usermodel.Font f = sheet.getWorkbook().createFont();
            f.setBold(true);
            f.setFontHeightInPoints((short) 14);
            s.setFont(f);
            a.setCellStyle(s);
            b.setCellStyle(s);
        }
        return r + 1;
    }

    private static String coverage(Object cov) {
        if (!(cov instanceof Map<?, ?> m)) return "—";
        Object u = m.get("uploaded"), t = m.get("total"), miss = m.get("missing");
        return "已上传 " + (u == null ? "—" : u) + "/" + (t == null ? "—" : t)
                + (miss == null ? "" : "，缺 " + miss + " 家");
    }

    private static String join(Object value) {
        if (!(value instanceof List<?> list)) return "—";
        return String.join("、", list.stream().map(String::valueOf).toList());
    }

    private static String tools(Object value) {
        if (!(value instanceof List<?> list)) return "—";
        return String.join("、", list.stream().map(x -> {
            if (x instanceof Map<?, ?> m) return String.valueOf(m.get("tool"));
            return String.valueOf(x);
        }).toList());
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }
}
