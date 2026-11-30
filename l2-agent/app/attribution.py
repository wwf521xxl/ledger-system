"""Deterministic attribution and statistical anomaly detection.

Everything here is computed in SQL/Python, never by the LLM. The agent only
chooses these tools and narrates their output.
"""
from __future__ import annotations

import statistics
from typing import Any

from .periods import period_range

METRIC_EXPR = {
    "gmv": "CASE WHEN type='交易收入' AND is_transfer=0 THEN income ELSE 0 END",
    "net": "CASE WHEN is_transfer=0 THEN net ELSE 0 END",
    "refund": "CASE WHEN type='退款' AND is_transfer=0 THEN ABS(expense) ELSE 0 END",
    "orders": "CASE WHEN type='交易收入' AND is_transfer=0 THEN 1 ELSE 0 END",
}
METRIC_LABEL = {"gmv": "GMV", "net": "经营净额", "refund": "退款", "orders": "订单数"}


def _rows(conn, sql: str, params=()) -> list[dict]:
    cur = conn.execute(sql, params)
    rows = cur.fetchall()
    if not rows:
        return []
    if isinstance(rows[0], dict):
        return [dict(r) for r in rows]
    cols = [d[0] for d in cur.description]
    return [dict(zip(cols, r)) for r in rows]


def _one(conn, sql: str, params=()) -> dict:
    cur = conn.execute(sql, params)
    row = cur.fetchone()
    if row is None:
        return {}
    if isinstance(row, dict):
        return dict(row)
    cols = [d[0] for d in cur.description]
    return dict(zip(cols, row))


def _r2(v) -> float:
    return round(float(v or 0) + 1e-9, 2)


def coverage(conn, period: str) -> dict:
    total = int(_one(conn, "SELECT COUNT(*) c FROM stores").get("c", 0) or 0)
    rows = _rows(
        conn,
        "SELECT store_id FROM v_store_period_metric WHERE period=? AND days>0",
        (period,),
    )
    uploaded = len({r["store_id"] for r in rows})
    names = {r["id"]: r["name"] for r in _rows(conn, "SELECT id,name FROM stores")}
    missing = [names[i] for i in names if i not in {r["store_id"] for r in rows}]
    period_days = int(period_range(period)[2])
    incomplete = _rows(
        conn,
        "SELECT store_id, days FROM v_store_period_metric WHERE period=? AND days>0 AND days<?",
        (period, period_days),
    )
    return {
        "total": total,
        "uploaded": uploaded,
        "missing": len(missing),
        "missing_stores": missing,
        "incomplete": len(incomplete),
        "incomplete_stores": [
            {"store": names.get(r["store_id"], str(r["store_id"])), "days": int(r["days"])}
            for r in incomplete
        ],
        "period_days": period_days,
        "partial": len(missing) > 0,
    }


def explain_change(conn, period_a: str, period_b: str, metric: str = "gmv",
                   top_n: int = 5) -> dict:
    """Decompose the change between two periods by store and by biz type."""
    metric = metric if metric in METRIC_EXPR else "gmv"
    expr = METRIC_EXPR[metric]
    rows = _rows(
        conn,
        f"""SELECT store_id, store_name,
                  SUM(CASE WHEN period=? THEN {expr} ELSE 0 END) a,
                  SUM(CASE WHEN period=? THEN {expr} ELSE 0 END) b
            FROM v_flow_fact
            WHERE period IN (?,?)
            GROUP BY store_id, store_name""",
        (period_a, period_b, period_a, period_b),
    )
    cov_a, cov_b = coverage(conn, period_a), coverage(conn, period_b)
    same_store = cov_a["partial"] or cov_b["partial"]
    all_keys = {r["store_id"] for r in rows}
    if same_store:
        rows = [r for r in rows if float(r["a"] or 0) != 0 and float(r["b"] or 0) != 0]
        mode = "same_store"
    else:
        mode = "total"
    total_a = sum(float(r["a"] or 0) for r in rows)
    total_b = sum(float(r["b"] or 0) for r in rows)
    delta = total_a - total_b
    drivers = []
    for r in rows:
        a, b = float(r["a"] or 0), float(r["b"] or 0)
        d = a - b
        if abs(d) < 0.005:
            continue
        drivers.append({
            "store_id": int(r["store_id"]),
            "store": r["store_name"],
            "a": _r2(a), "b": _r2(b), "delta": _r2(d),
            "share": round(d / delta, 6) if abs(delta) > 0.005 else None,
            "direction": "up" if d > 0 else "down",
        })
    drivers.sort(key=lambda x: abs(x["delta"]), reverse=True)
    drivers = drivers[: max(1, min(int(top_n or 5), 20))]

    types = _rows(
        conn,
        f"""SELECT type,
                  SUM(CASE WHEN period=? THEN {expr} ELSE 0 END) a,
                  SUM(CASE WHEN period=? THEN {expr} ELSE 0 END) b
            FROM v_flow_fact
            WHERE period IN (?,?)
            GROUP BY type ORDER BY ABS(SUM(CASE WHEN period=? THEN {expr} ELSE 0 END)
                                      - SUM(CASE WHEN period=? THEN {expr} ELSE 0 END)) DESC""",
        (period_a, period_b, period_a, period_b, period_a, period_b),
    )
    type_breakdown = [{
        "type": t.get("type") or t.get("biz_type"),
        "a": _r2(t["a"]), "b": _r2(t["b"]),
        "delta": _r2(float(t["a"] or 0) - float(t["b"] or 0)),
    } for t in types if abs(float(t["a"] or 0) - float(t["b"] or 0)) > 0.005][:10]

    evidence = []
    if drivers:
        top = drivers[0]
        if metric in ("gmv", "orders"):
            extra = "AND type='交易收入' AND is_transfer=0"
            order_col = "income"
        elif metric == "refund":
            extra = "AND type='退款' AND is_transfer=0"
            order_col = "expense"
        else:
            extra = "AND is_transfer=0"
            order_col = "net"
        evidence = _rows(
            conn,
            f"""SELECT period, date, type, biz_desc AS description, order_no,
                       income, expense, net
                FROM v_flow_fact
                WHERE store_id=? AND period IN (?,?) {extra}
                ORDER BY ABS({order_col}) DESC LIMIT 10""",
            (top["store_id"], period_a, period_b),
        )
        for e in evidence:
            e["income"] = _r2(e["income"])
            e["expense"] = _r2(e["expense"])
            e["net"] = _r2(e["net"])

    return {
        "period_a": period_a,
        "period_b": period_b,
        "metric": metric,
        "metric_label": METRIC_LABEL[metric],
        "mode": mode,
        "total_a": _r2(total_a),
        "total_b": _r2(total_b),
        "delta": _r2(delta),
        "change": round(delta / total_b, 6) if abs(total_b) > 0.005 else None,
        "drivers": drivers,
        "type_breakdown": type_breakdown,
        "evidence": evidence,
        "coverage": cov_a if cov_a["partial"] else cov_b,
        "method": "store×type decomposition; same_store when coverage is partial",
    }


def _median(values: list[float]) -> float:
    return statistics.median(values) if values else 0.0


def _mad(values: list[float], med: float) -> float:
    if not values:
        return 0.0
    return statistics.median([abs(v - med) for v in values])


def _z(value: float, med: float, mad: float) -> float:
    if mad <= 1e-9:
        return 0.0
    return round(0.6745 * (value - med) / mad, 2)


def detect_anomalies(conn, period: str, history: int = 6) -> dict:
    """Median/MAD baseline per store, with explainable tags."""
    period_days = int(period_range(period)[2])
    stores = _rows(conn, "SELECT id, name FROM stores ORDER BY id")
    current = {r["store_id"]: r for r in _rows(
        conn, "SELECT * FROM v_store_period_metric WHERE period=?", (period,))}
    hist = _rows(
        conn,
        "SELECT * FROM v_store_period_metric WHERE period < ? ORDER BY period DESC",
        (period,),
    )
    by_store: dict[int, list[dict]] = {}
    for h in hist:
        by_store.setdefault(int(h["store_id"]), []).append(h)

    items = []
    for s in stores:
        sid = int(s["id"])
        cur = current.get(sid) or {}
        gmv = float(cur.get("gmv") or 0)
        orders = int(cur.get("orders") or 0)
        refund = float(cur.get("refund") or 0)
        net = float(cur.get("net") or 0)
        days = int(cur.get("days") or 0)
        refund_rate = float(cur.get("refund_rate") or 0)

        prev = by_store.get(sid, [])[:history]
        base_gmv = _median([float(x["gmv"] or 0) for x in prev])
        base_net = _median([float(x["net"] or 0) for x in prev])
        base_refund = _median([float(x["refund_rate"] or 0) for x in prev])
        mad_gmv = _mad([float(x["gmv"] or 0) for x in prev], base_gmv)
        mad_refund = _mad([float(x["refund_rate"] or 0) for x in prev], base_refund)
        z_gmv = _z(gmv, base_gmv, mad_gmv)
        z_refund = _z(refund_rate, base_refund, mad_refund)

        tags = []
        reasons = []
        if days == 0:
            tags.append("无数据")
            reasons.append("本期没有经营流水")
        if days > 0 and orders == 0:
            tags.append("断流无单")
            reasons.append("有流水但没有成交订单")
        if days > 0 and days < period_days:
            tags.append(f"缺数{period_days - days}天")
            reasons.append(f"仅 {days}/{period_days} 天有数据")
        if gmv > 0 and refund_rate > 0.30:
            tags.append("高退款")
            reasons.append(f"退款率 {refund_rate:.1%} > 30%")
        if prev and base_gmv > 0 and gmv < base_gmv * 0.60:
            tags.append("GMV暴跌")
            reasons.append(f"GMV {gmv:.0f}，同店基线中位数 {base_gmv:.0f}")
        if prev and z_refund > 3 and refund_rate > base_refund:
            tags.append("退款突增")
            reasons.append(f"退款率 z={z_refund}，基线 {base_refund:.1%}")
        if net < 0:
            tags.append("净额为负")
            reasons.append(f"经营净额 {net:.0f}")

        if tags:
            items.append({
                "store": s["name"], "store_id": sid, "tags": tags,
                "gmv": _r2(gmv), "orders": orders, "refund": _r2(refund),
                "refund_rate": _r2(refund_rate), "net": _r2(net), "days": days,
                "baseline_gmv": _r2(base_gmv), "baseline_net": _r2(base_net),
                "baseline_refund_rate": _r2(base_refund),
                "z_gmv": z_gmv, "z_refund": z_refund,
                "reason": "；".join(reasons),
            })

    items.sort(key=lambda x: (len(x["tags"]), abs(x["gmv"] - x["baseline_gmv"])), reverse=True)
    return {
        "period": period,
        "period_days": period_days,
        "total_stores": len(stores),
        "anomaly_count": len(items),
        "items": items,
        "method": "median/MAD baseline, last %d periods" % history,
        "history_periods": history,
    }
