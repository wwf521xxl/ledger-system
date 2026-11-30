package com.ledger.importer;

public record FlowRow(
        String date,
        String timestamp,
        String month,
        String period,
        String orderNo,
        String type,
        String desc,
        double income,
        double expense,
        double net,
        boolean transfer,
        String hash,
        int rowNo
) {
}
