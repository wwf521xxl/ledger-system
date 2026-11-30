package com.ledger.importer;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.eventusermodel.XSSFSheetXMLHandler;
import org.apache.poi.xssf.model.SharedStrings;
import org.apache.poi.xssf.model.Styles;
import org.springframework.stereotype.Component;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;

import javax.xml.parsers.SAXParserFactory;
import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Streaming parser for pdd bill exports.
 *
 * <p>CSV/ZIP are read row-by-row; XLSX uses POI's SAX event API instead of
 * loading the whole workbook. The legacy .xls path falls back to WorkbookFactory
 * because it is rare and the upload UI only accepts .xlsx.</p>
 */
@Component
public class LedgerParser {
    private static final Charset GB18030 = Charset.forName("GB18030");
    private static final Pattern TS = Pattern.compile("^(\\d{4})-(\\d{1,2})-(\\d{1,2})(?:[ T](\\d{1,2}):(\\d{2})(?::(\\d{2}))?)?");
    private static final Pattern TRANSFER = Pattern.compile("提现|转账|保证金|充值|资金划转");
    private static final int HEADER_SCAN_LIMIT = 100;
    private static final int CHARSET_SAMPLE = 1024 * 1024;

    private record Header(int order, int time, int income, int expense, int type, int desc) {
    }

    public ParseResult parse(Path file) throws IOException {
        List<FlowRow> rows = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        stream(file, rows::add, errors::add);
        return new ParseResult(rows, errors);
    }

    /** Stream rows to the sink; errors are reported separately. */
    public void stream(Path file, Consumer<FlowRow> sink, Consumer<String> errorSink) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".zip")) {
            streamZip(file, sink, errorSink);
        } else if (name.endsWith(".csv")) {
            try (InputStream in = Files.newInputStream(file)) {
                streamCsv(in, true, sink, errorSink, name);
            }
        } else if (name.endsWith(".xlsx")) {
            try (InputStream in = Files.newInputStream(file)) {
                streamXlsx(in, true, sink, errorSink, name);
            }
        } else if (name.endsWith(".xls")) {
            try (InputStream in = Files.newInputStream(file)) {
                streamXlsLegacy(in, sink, errorSink, name);
            }
        } else {
            errorSink.accept("不支持的文件类型：" + file.getFileName());
        }
    }

    private void streamZip(Path file, Consumer<FlowRow> sink, Consumer<String> errorSink) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(Files.newInputStream(file), 64 * 1024))) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = entry.getName().toLowerCase(Locale.ROOT);
                if (name.contains("__macosx")) continue;
                try {
                    if (name.endsWith(".csv")) {
                        streamCsv(zin, false, sink, errorSink, entry.getName());
                    } else if (name.endsWith(".xlsx")) {
                        streamXlsx(zin, false, sink, errorSink, entry.getName());
                    } else if (name.endsWith(".xls")) {
                        streamXlsLegacy(zin, sink, errorSink, entry.getName());
                    }
                } catch (Exception e) {
                    errorSink.accept(entry.getName() + "：解析失败 " + e.getMessage());
                }
                zin.closeEntry();
            }
        }
    }

    private void streamCsv(InputStream raw, boolean closeRaw, Consumer<FlowRow> sink,
                           Consumer<String> errorSink, String label) throws IOException {
        try (InputStream base = closeRaw ? raw : new NoCloseInputStream(raw);
             BufferedInputStream in = new BufferedInputStream(base, 64 * 1024)) {
            Charset charset = detectCharset(in);
            try (Reader reader = new InputStreamReader(in, charset);
                 CSVParser parser = CSVParser.parse(reader, CSVFormat.DEFAULT)) {
                Header header = null;
                int scanned = 0;
                for (CSVRecord rec : parser) {
                    List<String> cells = new ArrayList<>();
                    for (String v : rec) cells.add(v);
                    if (!cells.isEmpty() && !cells.get(0).isEmpty() && cells.get(0).charAt(0) == '\uFEFF') {
                        cells.set(0, cells.get(0).substring(1));
                    }
                    if (header == null) {
                        Header h = headerOf(cells);
                        if (h != null) {
                            header = h;
                        } else if (++scanned > HEADER_SCAN_LIMIT) {
                            errorSink.accept(label + "：没找到表头（订单号 + 发生时间）");
                            return;
                        }
                        continue;
                    }
                    FlowRow row = parseDataRow(cells, header, (int) rec.getRecordNumber(), errorSink);
                    if (row != null) sink.accept(row);
                }
                if (header == null) {
                    errorSink.accept(label + "：没找到表头（订单号 + 发生时间）");
                }
            }
        }
    }

    private void streamXlsx(InputStream raw, boolean closeRaw, Consumer<FlowRow> sink,
                            Consumer<String> errorSink, String label) throws IOException {
        try (InputStream base = closeRaw ? raw : new NoCloseInputStream(raw);
             OPCPackage pkg = OPCPackage.open(base)) {
            XSSFReader reader = new XSSFReader(pkg);
            Styles styles = reader.getStylesTable();
            SharedStrings strings = null;
            try {
                strings = reader.getSharedStringsTable();
            } catch (Exception ignored) {
                // Inline-string workbooks have no sharedStrings.xml.
            }
            Iterator<InputStream> sheets = reader.getSheetsData();
            if (!sheets.hasNext()) {
                errorSink.accept(label + "：XLSX 没有工作表");
                return;
            }
            try (InputStream sheet = sheets.next()) {
                SheetHandler handler = new SheetHandler(sink, errorSink);
                XSSFSheetXMLHandler xml = new XSSFSheetXMLHandler(
                        styles, strings, handler, new DataFormatter(Locale.CHINA), false);
                SAXParserFactory factory = SAXParserFactory.newInstance();
                factory.setNamespaceAware(true);
                XMLReader parser = factory.newSAXParser().getXMLReader();
                parser.setContentHandler(xml);
                parser.parse(new InputSource(sheet));
                handler.finish(label);
            }
        } catch (Exception e) {
            errorSink.accept(label + "：XLSX 解析失败 " + e.getMessage());
        }
    }

    /** .xls is rare and not accepted by the upload UI; keep the legacy path. */
    private void streamXlsLegacy(InputStream raw, Consumer<FlowRow> sink,
                                 Consumer<String> errorSink, String label) {
        try (Workbook wb = WorkbookFactory.create(raw)) {
            Sheet sheet = wb.getSheetAt(0);
            DataFormatter fmt = new DataFormatter(Locale.CHINA);
            List<List<String>> rows = new ArrayList<>();
            for (Row row : sheet) {
                List<String> cells = new ArrayList<>();
                for (int i = 0; i < row.getLastCellNum(); i++) {
                    Cell c = row.getCell(i, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
                    if (c == null) {
                        cells.add("");
                    } else if (c.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(c)) {
                        LocalDate d = c.getLocalDateTimeCellValue().toLocalDate();
                        cells.add(d.format(DateTimeFormatter.ISO_LOCAL_DATE));
                    } else {
                        cells.add(fmt.formatCellValue(c));
                    }
                }
                rows.add(cells);
            }
            ParseResult r = parseRows(rows);
            r.rows().forEach(sink);
            r.errors().forEach(errorSink);
        } catch (Exception e) {
            errorSink.accept(label + "：XLS 解析失败 " + e.getMessage());
        }
    }

    private final class SheetHandler implements XSSFSheetXMLHandler.SheetContentsHandler {
        private final Consumer<FlowRow> sink;
        private final Consumer<String> errorSink;
        private List<String> cells = new ArrayList<>();
        private Header header;
        private int scanned = 0;
        private boolean headerMissing = false;

        private SheetHandler(Consumer<FlowRow> sink, Consumer<String> errorSink) {
            this.sink = sink;
            this.errorSink = errorSink;
        }

        @Override
        public void startRow(int rowNum) {
            cells = new ArrayList<>();
        }

        @Override
        public void endRow(int rowNum) {
            if (header == null) {
                Header h = headerOf(cells);
                if (h != null) {
                    header = h;
                } else if (!headerMissing && ++scanned > HEADER_SCAN_LIMIT) {
                    headerMissing = true;
                    errorSink.accept("XLSX：没找到表头（订单号 + 发生时间）");
                }
                return;
            }
            FlowRow row = parseDataRow(cells, header, rowNum + 1, errorSink);
            if (row != null) sink.accept(row);
        }

        @Override
        public void cell(String cellReference, String formattedValue,
                         org.apache.poi.xssf.usermodel.XSSFComment comment) {
            if (cellReference == null) return;
            int col = columnIndex(cellReference);
            while (cells.size() <= col) cells.add("");
            cells.set(col, formattedValue == null ? "" : formattedValue);
        }

        private void finish(String label) {
            if (header == null && !headerMissing) {
                errorSink.accept(label + "：没找到表头（订单号 + 发生时间）");
            }
        }
    }

    private static int columnIndex(String reference) {
        int col = 0;
        for (int i = 0; i < reference.length(); i++) {
            char ch = reference.charAt(i);
            if (ch >= 'A' && ch <= 'Z') {
                col = col * 26 + (ch - 'A' + 1);
            } else if (ch >= 'a' && ch <= 'z') {
                col = col * 26 + (ch - 'a' + 1);
            } else {
                break;
            }
        }
        return Math.max(0, col - 1);
    }

    private static Charset detectCharset(BufferedInputStream in) throws IOException {
        in.mark(CHARSET_SAMPLE);
        byte[] prefix = in.readNBytes(CHARSET_SAMPLE);
        in.reset();
        if (prefix.length >= 3 && (prefix[0] & 0xFF) == 0xEF
                && (prefix[1] & 0xFF) == 0xBB && (prefix[2] & 0xFF) == 0xBF) {
            return StandardCharsets.UTF_8;
        }
        // Drop a possibly truncated trailing multi-byte character before checking.
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            // endOfInput=false: a truncated multi-byte char at the 64KB boundary is
            // an underflow, not malformed input; real GBK bytes are malformed.
            java.nio.CharBuffer chars = java.nio.CharBuffer.allocate(prefix.length + 1);
            java.nio.charset.CoderResult cr = decoder.decode(ByteBuffer.wrap(prefix), chars, false);
            if (cr.isMalformed() || cr.isUnmappable()) {
                return GB18030;
            }
            return StandardCharsets.UTF_8;
        } catch (Exception e) {
            return GB18030;
        }
    }

    public ParseResult parseRows(List<List<String>> rows) {
        Header header = null;
        int headerIndex = -1;
        for (int i = 0; i < Math.min(rows.size(), HEADER_SCAN_LIMIT); i++) {
            Header h = headerOf(rows.get(i));
            if (h != null) {
                header = h;
                headerIndex = i;
                break;
            }
        }
        if (header == null) {
            return new ParseResult(List.of(), List.of("没找到表头（订单号 + 发生时间）"));
        }
        List<FlowRow> out = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (int i = headerIndex + 1; i < rows.size(); i++) {
            FlowRow row = parseDataRow(rows.get(i), header, i + 1, errors::add);
            if (row != null) out.add(row);
        }
        return new ParseResult(out, errors);
    }

    private static Header headerOf(List<String> cells) {
        if (cells == null) return null;
        boolean hasOrder = cells.stream().anyMatch(c -> c != null && c.contains("订单号"));
        boolean hasTime = cells.stream().anyMatch(c -> c != null && c.contains("发生时间"));
        if (!hasOrder || !hasTime) return null;
        int ixOrder = find(cells, "商户订单号", "账户订单号");
        int ixTime = find(cells, "发生时间");
        int ixIncome = find(cells, "收入");
        int ixExpense = find(cells, "支出");
        int ixType = find(cells, "账务类型");
        int ixDesc = find(cells, "业务描述");
        if (ixTime < 0 || ixIncome < 0 || ixExpense < 0 || ixType < 0) return null;
        return new Header(ixOrder, ixTime, ixIncome, ixExpense, ixType, ixDesc);
    }

    private static FlowRow parseDataRow(List<String> row, Header h, int rowNo,
                                        Consumer<String> errorSink) {
        if (row == null || row.stream().allMatch(v -> v == null || v.isBlank())) return null;
        String first = row.isEmpty() ? "" : safe(row, 0);
        if (first.startsWith("#")) return null;

        String rawTime = safe(row, h.time());
        String[] parsed = parseTimestamp(rawTime);
        if (parsed == null) {
            errorSink.accept("第 " + rowNo + " 行：发生时间格式不对");
            return null;
        }
        String rawIncome = safe(row, h.income());
        String rawExpense = safe(row, h.expense());
        if (rawIncome.isBlank() && rawExpense.isBlank()) {
            errorSink.accept("第 " + rowNo + " 行：收入/支出金额为空");
            return null;
        }
        Double inc = amount(rawIncome);
        Double exp = amount(rawExpense);
        if (inc == null || exp == null) {
            errorSink.accept("第 " + rowNo + " 行：金额格式不对");
            return null;
        }
        inc = Math.abs(inc);
        if (inc == 0.0) inc = 0.0; // avoid -0.00 in the hash
        exp = -Math.abs(exp);
        if (exp == 0.0) exp = 0.0; // SQL to_char(0) is "0.00", keep both sides identical
        String order = safe(row, h.order());
        String type = safe(row, h.type());
        if (type.isBlank()) type = "其他";
        String desc = h.desc() >= 0 ? safe(row, h.desc()).replaceFirst("^\\s*\\d+\\s*\\|", "") : "";
        boolean transfer = TRANSFER.matcher(type + " " + desc).find();
        String date = parsed[0];
        String ts = parsed[1];
        // Stable key: timestamp is stored separately; description is only used
        // where it carries meaning (blank order or fee subtype), never for normal orders.
        boolean keepDesc = order.isBlank() || type.equals("技术服务费")
                || type.equals("扣款") || type.equals("其他扣费");
        String hash = String.join("|", order, ts, type,
                String.format(Locale.ROOT, "%.2f", inc),
                String.format(Locale.ROOT, "%.2f", exp),
                keepDesc ? desc : "");
        int day = Integer.parseInt(date.substring(8, 10));
        String period = date.substring(0, 7) + "-" + (day <= 10 ? "P1" : day <= 20 ? "P2" : "P3");
        return new FlowRow(date, ts, date.substring(0, 7), period, order, type, desc,
                inc, exp, inc + exp, transfer, hash, rowNo);
    }

    private static int find(List<String> header, String... names) {
        for (int i = 0; i < header.size(); i++) {
            for (String n : names) {
                if (header.get(i) != null && header.get(i).contains(n)) return i;
            }
        }
        return -1;
    }

    private static String safe(List<String> row, int i) {
        return i >= 0 && i < row.size() && row.get(i) != null ? row.get(i).trim() : "";
    }

    private static String[] parseTimestamp(String raw) {
        String s = raw.replace('/', '-').trim();
        Matcher m = TS.matcher(s);
        if (!m.find()) return null;
        int y = Integer.parseInt(m.group(1));
        int mo = Integer.parseInt(m.group(2));
        int d = Integer.parseInt(m.group(3));
        int hh = m.group(4) == null ? 0 : Integer.parseInt(m.group(4));
        int mm = m.group(5) == null ? 0 : Integer.parseInt(m.group(5));
        int ss = m.group(6) == null ? 0 : Integer.parseInt(m.group(6));
        String date = String.format(Locale.ROOT, "%04d-%02d-%02d", y, mo, d);
        String ts = String.format(Locale.ROOT, "%sT%02d:%02d:%02d", date, hh, mm, ss);
        return new String[]{date, ts};
    }

    private static Double amount(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isBlank() || s.equals("-") || s.equals("—")) return 0.0;
        boolean neg = false;
        s = s.replace(",", "").replace("，", "").replace("￥", "").replace("¥", "").replace("元", "").replace(" ", "");
        if (s.startsWith("(") && s.endsWith(")")) {
            neg = true;
            s = s.substring(1, s.length() - 1);
        }
        if (s.endsWith("-")) {
            neg = true;
            s = s.substring(0, s.length() - 1);
        }
        try {
            double v = Double.parseDouble(s);
            return neg ? -Math.abs(v) : v;
        } catch (Exception e) {
            return null;
        }
    }

    private static final class NoCloseInputStream extends FilterInputStream {
        private NoCloseInputStream(InputStream in) {
            super(in);
        }

        @Override
        public void close() {
            // The enclosing ZipInputStream owns the lifecycle.
        }
    }
}
