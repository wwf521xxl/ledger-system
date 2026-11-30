package com.ledger.importer;

import java.util.List;

public record ParseResult(List<FlowRow> rows, List<String> errors) {
}
