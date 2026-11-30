package com.ledger.importer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class LedgerParserTest {
    private final LedgerParser parser = new LedgerParser();
    private final Path fixtures = Path.of("..", "tests", "fixtures");

    @Test
    void parsesUtf8AndGbk() throws Exception {
        ParseResult u = parser.parse(fixtures.resolve("sample_utf8.csv"));
        ParseResult g = parser.parse(fixtures.resolve("sample_gbk.csv"));
        assertEquals(3, u.rows().size());
        assertEquals(3, g.rows().size());
        assertEquals(20.0, u.rows().stream().mapToDouble(FlowRow::income).sum(), 0.001);
        assertEquals(-2.0, u.rows().stream().mapToDouble(FlowRow::expense).sum(), 0.001);
        assertEquals(u.rows().get(0).hash(), g.rows().get(0).hash());
    }

    @Test
    void parsesXlsx() throws Exception {
        ParseResult r = parser.parse(fixtures.resolve("sample.xlsx"));
        assertEquals(3, r.rows().size());
        assertEquals(18.0, r.rows().stream().mapToDouble(FlowRow::net).sum(), 0.001);
    }

    @Test
    void duplicateOrderHasSameHash() throws Exception {
        ParseResult r = parser.parse(fixtures.resolve("sample_utf8.csv"));
        var first = r.rows().stream().filter(x -> x.orderNo().equals("1001")).findFirst().orElseThrow();
        var second = r.rows().stream().filter(x -> x.orderNo().equals("1001")).skip(1).findFirst().orElseThrow();
        assertEquals(first.hash(), second.hash());
        // Stable key: order|timestamp|type|income|expense|meaningful-desc.
        assertEquals("1001|2026-01-01T10:00:00|交易收入|10.00|0.00|", first.hash());
    }

    @Test
    void rejectsMissingHeader() throws Exception {
        ParseResult r = parser.parse(fixtures.resolve("missing_header.csv"));
        assertTrue(r.rows().isEmpty());
        assertFalse(r.errors().isEmpty());
    }

    @Test
    void rejectsEmptyAmount() throws Exception {
        ParseResult r = parser.parse(fixtures.resolve("empty_amount.csv"));
        assertTrue(r.rows().isEmpty());
        assertTrue(r.errors().stream().anyMatch(e -> e.contains("金额为空")));
    }

    @Test
    void parsesZipAndIgnoresMutableDescInHash(@TempDir Path tmp) throws Exception {
        String csv = "商户订单号,发生时间,收入金额（+元）,支出金额（-元）,账务类型,备注,业务描述\n"
                + "1001,2026-01-01 10:00:00,10,0,交易收入,,描述A\n"
                + "1001,2026-01-01 10:00:00,10,0,交易收入,,描述B\n";
        Path zip = tmp.resolve("bill.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            zos.putNextEntry(new ZipEntry("bill.csv"));
            zos.write(csv.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        ParseResult r = parser.parse(zip);
        assertEquals(2, r.rows().size(), r.errors().toString());
        assertEquals(r.rows().get(0).hash(), r.rows().get(1).hash());
    }
}
