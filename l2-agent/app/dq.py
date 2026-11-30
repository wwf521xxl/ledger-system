"""Data-quality checks over the semantic layer.

Rules are intentionally simple and explainable:
- coverage, month mismatch, duplicates, negative net, zero orders,
  row-count deviation, amount outliers.
Each rule returns value/threshold/detail so the UI can explain *why*.
"""
from __future__ import annotations

import statistics
import time
from typing import Any

RULES = {
    "coverage": ("店铺覆盖率", "high", 1.0),
    "month_mismatch": ("月份一致性", "high", 0),
    "duplicate_rate": ("流水重复率", "high", 0.0),
    "negative_net": ("净额为负", "medium", 0),
    "zero_orders": ("断流无单", "medium", 0),
    "row_deviation": ("行数突变", "medium", 0.5),
    "amount_outlier": ("金额离群", "low", 0),
}

SEVERITY_PENALTY = {"high": 20, "medium": 10, "low": 3}


def _one(conn, sql: str, params=()):
    row = conn.execute(sql, params).fetchone()
    if row is None:
        return 0
    if isinstance(row, dict):
        return list(row.values())[0]
    try:
        return row[0]
    except Exception:
        return 0


def _median(values: list[float]) -> float:
    vals = [float(v) for v in values if v is not None]
    return statistics.median(vals) if vals else 0.0


def run_dq(conn, period: str, write: bool = True) -> dict[str, Any]:
    run_id = time.strftime("%Y%m%d_%H%M%S")
    total_stores = int(_one(conn, "SELECT COUNT(*) FROM stores") or 0)
    uploaded = int(_one(
        conn,
        "SELECT COUNT(DISTINCT store_id) FROM v_store_period_metric WHERE period=? AND days>0",
        (period,),
    ) or 0)
    rows = int(_one(conn, "SELECT COUNT(*) FROM v_flow_fact WHERE period=?", (period,)) or 0)
    month_mismatch = int(_one(
        conn,
        "SELECT COUNT(*) FROM v_flow_fact WHERE period=? AND month <> substr(period,1,7)",
        (period,),
    ) or 0)
    duplicates = int(_one(
        conn,
        "SELECT COUNT(*) FROM (SELECT store_id, flow_hash, COUNT(*) c FROM v_flow_fact "
        "WHERE period=? GROUP BY store_id, flow_hash HAVING c > 1)",
        (period,),
    ) or 0)
    negative = int(_one(
        conn,
        "SELECT COUNT(*) FROM v_store_period_metric WHERE period=? AND net < 0",
        (period,),
    ) or 0)
    zero_orders = int(_one(
        conn,
        "SELECT COUNT(*) FROM v_store_period_metric WHERE period=? AND days > 0 AND orders = 0",
        (period,),
    ) or 0)

    prev = conn.execute(
        "SELECT period, COUNT(*) c FROM v_flow_fact WHERE period < ? "
        "GROUP BY period ORDER BY period DESC LIMIT 6",
        (period,),
    ).fetchall()
    prev_counts = []
    for row in prev:
        try:
            prev_counts.append(float(row[1] if not isinstance(row, dict) else list(row.values())[1]))
        except Exception:
            continue
    baseline_rows = _median(prev_counts)
    deviation = abs(rows - baseline_rows) / baseline_rows if baseline_rows else 0.0

    abs_nets = []
    for row in conn.execute(
        "SELECT ABS(net) FROM v_flow_fact WHERE period=? AND abs(net) > 0 LIMIT 200000",
        (period,),
    ):
        try:
            abs_nets.append(float(row[0] if not isinstance(row, dict) else list(row.values())[0]))
        except Exception:
            pass
    med_abs = _median(abs_nets)
    amount_outlier = int(_one(
        conn,
        "SELECT COUNT(*) FROM v_flow_fact WHERE period=? AND ABS(net) > ?",
        (period, med_abs * 10 if med_abs else 1e18),
    ) or 0)

    findings = [
        {
            "rule_key": "coverage", "name": RULES["coverage"][0], "severity": "high",
            "passed": uploaded >= total_stores, "value": uploaded / total_stores if total_stores else 0,
            "threshold": 1.0, "detail": f"{uploaded}/{total_stores} 家店有数据",
        },
        {
            "rule_key": "month_mismatch", "name": RULES["month_mismatch"][0], "severity": "high",
            "passed": month_mismatch == 0, "value": month_mismatch, "threshold": 0,
            "detail": f"{month_mismatch} 行日期月份与周期不一致",
        },
        {
            "rule_key": "duplicate_rate", "name": RULES["duplicate_rate"][0], "severity": "high",
            "passed": duplicates == 0, "value": duplicates / rows if rows else 0, "threshold": 0.0,
            "detail": f"{duplicates} 组重复流水 / {rows} 行",
        },
        {
            "rule_key": "negative_net", "name": RULES["negative_net"][0], "severity": "medium",
            "passed": negative == 0, "value": negative, "threshold": 0,
            "detail": f"{negative} 家店经营净额为负",
        },
        {
            "rule_key": "zero_orders", "name": RULES["zero_orders"][0], "severity": "medium",
            "passed": zero_orders == 0, "value": zero_orders, "threshold": 0,
            "detail": f"{zero_orders} 家店有数据但无订单",
        },
        {
            "rule_key": "row_deviation", "name": RULES["row_deviation"][0], "severity": "medium",
            "passed": deviation <= 0.5, "value": round(deviation, 4), "threshold": 0.5,
            "detail": f"本旬 {rows} 行，历史中位数 {baseline_rows:.0f} 行，偏离 {deviation:.1%}",
        },
        {
            "rule_key": "amount_outlier", "name": RULES["amount_outlier"][0], "severity": "low",
            "passed": amount_outlier <= max(20, rows * 0.02), "value": amount_outlier,
            "threshold": max(20, round(rows * 0.02)),
            "detail": f"{amount_outlier} 行 |net| 超过中位数 10 倍（中位数 {med_abs:.2f}）",
        },
    ]

    score = 100
    for f in findings:
        if not f["passed"]:
            score -= SEVERITY_PENALTY.get(f["severity"], 5)
    result = {
        "run_id": run_id,
        "period": period,
        "score": max(0, score),
        "rows": rows,
        "stores": total_stores,
        "uploaded": uploaded,
        "findings": findings,
        "failed": [f["rule_key"] for f in findings if not f["passed"]],
    }

    if write:
        try:
            conn.executemany(
                "INSERT OR REPLACE INTO dq_results(run_id,period,rule_key,severity,passed,value,threshold,detail,created_at) "
                "VALUES(?,?,?,?,?,?,?,?,?)",
                [(run_id, period, f["rule_key"], f["severity"], 1 if f["passed"] else 0,
                  float(f["value"] or 0), float(f["threshold"] or 0), f["detail"],
                  time.strftime("%Y-%m-%dT%H:%M:%S")) for f in findings],
            )
            conn.commit()
        except Exception:
            # PostgreSQL read-only user or missing table: report-only mode.
            pass
    return result
