"""A small, allow-listed query DSL.

The LLM never writes SQL. It chooses a metric + group_by + filters; this module
compiles only allow-listed fragments. Anything outside the allowlist is rejected.
"""
from __future__ import annotations

from typing import Any

from .attribution import coverage

METRIC_SQL = {
    "gmv": "COALESCE(SUM(CASE WHEN type='交易收入' AND is_transfer=0 THEN income ELSE 0 END),0)",
    "net": "COALESCE(SUM(CASE WHEN is_transfer=0 THEN net ELSE 0 END),0)",
    "refund": "COALESCE(SUM(CASE WHEN type='退款' AND is_transfer=0 THEN ABS(expense) ELSE 0 END),0)",
    "orders": "COALESCE(SUM(CASE WHEN type='交易收入' AND is_transfer=0 THEN 1 ELSE 0 END),0)",
    "days": "COUNT(DISTINCT CASE WHEN is_transfer=0 THEN date END)",
}
GROUP_SQL = {
    "store": ("store_id, store_name", "store_id, store_name", "store"),
    "type": ("type", "type", "type"),
    "date": ("date", "date", "date"),
    "period": ("period", "period", "period"),
    "none": ("", "", ""),
}
ORDER_METRIC = {"gmv", "net", "refund", "orders", "days"}


def compile_query(period: str, metric: str, group_by: str = "store",
                  store: str | None = None, limit: int = 10) -> tuple[str, list]:
    if metric not in METRIC_SQL:
        raise ValueError("metric not allowed")
    if group_by not in GROUP_SQL:
        raise ValueError("group_by not allowed")
    if not period or len(period) != 10 or period[4] != "-" or period[7:9] != "-P":
        # cheap shape check; strict regex is in plan.validate_plan
        raise ValueError("period format invalid")
    limit = max(1, min(int(limit or 10), 50))
    metric_sql = METRIC_SQL[metric]
    select_cols, group_cols, label = GROUP_SQL[group_by]

    params: list = [period]
    where = "period=?"
    if store:
        where += " AND store_id=(SELECT id FROM stores WHERE name=?)"
        params.append(store)
    if group_by == "none":
        sql = f"SELECT {metric_sql} AS value FROM v_flow_fact WHERE {where}"
        return sql, params
    sql = (
        f"SELECT {select_cols}, {metric_sql} AS value "
        f"FROM v_flow_fact WHERE {where} "
        f"GROUP BY {group_cols} ORDER BY value DESC LIMIT ?"
    )
    params.append(limit)
    return sql, params


def run_query(conn, period: str, metric: str, group_by: str = "store",
              store: str | None = None, limit: int = 10) -> dict[str, Any]:
    sql, params = compile_query(period, metric, group_by, store, limit)
    cur = conn.execute(sql, params)
    rows = cur.fetchall()
    if rows and isinstance(rows[0], dict):
        items = [dict(r) for r in rows]
    else:
        cols = [d[0] for d in cur.description]
        items = [dict(zip(cols, r)) for r in rows]
    for item in items:
        if group_by == "type" and "biz_type" in item:
            item["type"] = item.pop("biz_type")
        if group_by == "date" and "biz_date" in item:
            item["date"] = item.pop("biz_date")
        if "value" in item:
            item["value"] = round(float(item["value"] or 0) + 1e-9, 2)
    return {
        "period": period,
        "metric": metric,
        "group_by": group_by,
        "store": store,
        "items": items,
        "row_count": len(items),
    }


def tool_query(conn, period: str, metric: str, group_by: str = "store",
               store: str | None = None, limit: int = 10) -> dict[str, Any]:
    data = run_query(conn, period, metric, group_by, store, limit)
    cov = coverage(conn, period)
    return {"data": data, "coverage": cov,
            "caveats": [] if not cov.get("partial") else ["覆盖不全，结论只代表已上传店铺"]}
