"""Read-only tools over PostgreSQL (or local SQLite fallback). The LLM never writes SQL."""
import json

from .db import connect
from .periods import period_range, prev_period
from .attribution import detect_anomalies as _detect_anomalies, explain_change as _explain_change


class ToolError(Exception):
    def __init__(self, message, candidates=None):
        super().__init__(message)
        self.candidates = candidates or []


def _r2(n):
    return round(float(n or 0) + 1e-9, 2)


def _store_map(conn):
    return {r["id"]: r["name"] for r in conn.execute("SELECT id,name FROM stores")}


def _period_days(conn, period):
    # Derive the calendar length from the period code instead of trusting the
    # legacy periods table. A stale periods table must not make the latest month
    # unqueryable.
    try:
        _, _, days = period_range(period)
    except ValueError:
        raise ToolError("周期格式应为 2026-11-P2")
    try:
        row = conn.execute(
            "SELECT 1 FROM v_flow_fact WHERE period=? LIMIT 1", (period,)
        ).fetchone()
    except Exception:
        row = None
    if row:
        return int(days)
    # Keep the old behavior for a period that exists in periods but has no flow.
    row = conn.execute("SELECT days FROM periods WHERE code=?", (period,)).fetchone()
    if row:
        return int(row["days"])
    raise ToolError("没有这个周期的数据：" + period)


def coverage(conn, period):
    days = _period_days(conn, period)
    total = conn.execute("SELECT COUNT(*) c FROM stores").fetchone()["c"]
    rows = conn.execute(
        """SELECT store_id, days d
           FROM v_store_period_metric WHERE period=? AND days>0""",
        (period,),
    ).fetchall()
    uploaded_ids = {r["store_id"] for r in rows}
    names = _store_map(conn)
    uploaded = len(uploaded_ids)
    missing = [names[i] for i in names if i not in uploaded_ids]
    incomplete = [
        {"store": names[r["store_id"]], "days": int(r["d"])}
        for r in rows if int(r["d"]) < days
    ]
    return {
        "total": total,
        "uploaded": uploaded,
        "missing": len(missing),
        "missing_stores": missing,
        "incomplete": len(incomplete),
        "incomplete_stores": incomplete,
        "period_days": days,
        "partial": len(missing) > 0,
    }


def _summary(conn, period):
    row = conn.execute(
        """SELECT
             COALESCE(SUM(gmv),0) gmv,
             COALESCE(SUM(orders),0) orders,
             COALESCE(SUM(refund),0) refund,
             COALESCE(SUM(net),0) net,
             COALESCE(SUM(service_fee),0) commission,
             COALESCE(SUM(transfer_net),0) transfer_net,
             COALESCE(SUM(transfer_count),0) transfer_count
           FROM v_store_period_metric WHERE period=?""",
        (period,),
    ).fetchone()
    gmv = float(row["gmv"])
    refund = float(row["refund"])
    return {
        "gmv": _r2(gmv),
        "orders": int(row["orders"]),
        "refund": _r2(refund),
        "refund_rate": _r2(refund / gmv) if gmv else None,
        "net": _r2(row["net"]),
        "commission": _r2(row["commission"]),
        "commission_rate": _r2(float(row["commission"]) / gmv) if gmv else None,
        "transfer_net": _r2(row["transfer_net"]),
        "transfer_count": int(row["transfer_count"]),
        "aov": _r2(gmv / int(row["orders"])) if row["orders"] else None,
    }


def _same_store_compare(conn, a, b):
    rows_a = conn.execute(
        """SELECT store_id, gmv g, orders, refund, net n
           FROM v_store_period_metric WHERE period=? AND days>0""", (a,)
    ).fetchall()
    rows_b = conn.execute(
        """SELECT store_id, gmv g, orders, refund, net n
           FROM v_store_period_metric WHERE period=? AND days>0""", (b,)
    ).fetchall()
    ma = {r["store_id"]: r for r in rows_a}
    mb = {r["store_id"]: r for r in rows_b}
    keys = [k for k in ma if k in mb and float(ma[k]["g"]) > 0 and float(mb[k]["g"]) > 0]
    ga = sum(float(ma[k]["g"]) for k in keys)
    gb = sum(float(mb[k]["g"]) for k in keys)
    na = sum(float(ma[k]["n"]) for k in keys)
    nb = sum(float(mb[k]["n"]) for k in keys)
    oa = sum(int(ma[k]["orders"]) for k in keys)
    ob = sum(int(mb[k]["orders"]) for k in keys)
    ra = sum(float(ma[k]["refund"]) for k in keys)
    rb = sum(float(mb[k]["refund"]) for k in keys)
    return {
        "mode": "same_store",
        "same_store_count": len(keys),
        "gmv_a": _r2(ga), "gmv_b": _r2(gb),
        "gmv_change": _r2((ga - gb) / gb) if gb else None,
        "net_a": _r2(na), "net_b": _r2(nb),
        "net_change": _r2((na - nb) / abs(nb)) if nb else None,
        "orders_a": oa, "orders_b": ob,
        "orders_change": _r2((oa - ob) / ob) if ob else None,
        "refund_a": _r2(ra), "refund_b": _r2(rb),
        "refund_rate_a": _r2(ra / ga) if ga else None,
        "refund_rate_b": _r2(rb / gb) if gb else None,
    }


def get_period_summary(period):
    conn = connect()
    try:
        cov = coverage(conn, period)
        data = _summary(conn, period)
        prev = prev_period(period)
        try:
            prev_cov = coverage(conn, prev)
            prev_data = _summary(conn, prev)
            if cov["partial"] or prev_cov["partial"]:
                data["compare"] = _same_store_compare(conn, period, prev)
                data["compare"]["prev_period"] = prev
            else:
                data["compare"] = {
                    "mode": "total", "prev_period": prev,
                    "gmv_change": _r2((data["gmv"] - prev_data["gmv"]) / prev_data["gmv"]) if prev_data["gmv"] else None,
                    "net_change": _r2((data["net"] - prev_data["net"]) / abs(prev_data["net"])) if prev_data["net"] else None,
                }
        except ToolError:
            data["compare"] = None
        return _wrap(data, cov)
    finally:
        conn.close()


def list_stores(period, sort_by="gmv", order="desc", limit=10):
    conn = connect()
    try:
        cov = coverage(conn, period)
        rows = conn.execute(
            """SELECT s.id, s.name,
                 COALESCE(m.gmv,0) gmv,
                 COALESCE(m.orders,0) orders,
                 COALESCE(m.refund,0) refund,
                 COALESCE(m.net,0) net,
                 COALESCE(m.days,0) days
               FROM stores s
               LEFT JOIN v_store_period_metric m ON m.store_id=s.id AND m.period=?
               ORDER BY s.id""",
            (period,),
        ).fetchall()
        items = []
        for r in rows:
            gmv = float(r["gmv"])
            refund = float(r["refund"])
            items.append({
                "store": r["name"], "gmv": _r2(gmv), "orders": int(r["orders"]),
                "refund": _r2(refund), "refund_rate": _r2(refund / gmv) if gmv else None,
                "net": _r2(r["net"]), "days": int(r["days"]),
            })
        key = sort_by if sort_by in ("gmv", "net", "refund_rate", "days") else "gmv"
        items = [x for x in items if x["days"] > 0]
        if order == "asc":
            items.sort(key=lambda x: (x[key] is None, x[key] if x[key] is not None else 0))
        else:
            items.sort(key=lambda x: (x[key] is None, -(x[key] if x[key] is not None else 0)))
        limit = max(1, min(int(limit or 10), 50))
        return _wrap({"period": period, "sort_by": sort_by, "order": order, "items": items[:limit], "total_stores": len(items)}, cov)
    finally:
        conn.close()


def _resolve_store(conn, name):
    name = str(name or "").strip()
    if not name:
        raise ToolError("请提供店铺名")
    exact = conn.execute("SELECT id,name FROM stores WHERE name=?", (name,)).fetchone()
    if exact:
        return exact
    like = conn.execute("SELECT id,name FROM stores WHERE name LIKE ?", (f"%{name}%",)).fetchall()
    if len(like) == 1:
        return like[0]
    if len(like) > 1:
        raise ToolError("店铺名不唯一", [r["name"] for r in like])
    raise ToolError("没有找到店铺：" + name)


def _store_summary(conn, sid, period):
    row = conn.execute(
        """SELECT gmv, orders, refund, net, days, transfer_net
           FROM v_store_period_metric WHERE store_id=? AND period=?""",
        (sid, period),
    ).fetchone()
    if not row:
        row = {"gmv": 0, "orders": 0, "refund": 0, "net": 0, "days": 0, "transfer_net": 0}
    gmv = float(row["gmv"])
    refund = float(row["refund"])
    return {
        "gmv": _r2(gmv), "orders": int(row["orders"]), "refund": _r2(refund),
        "refund_rate": _r2(refund / gmv) if gmv else None,
        "net": _r2(row["net"]), "days": int(row["days"]),
        "transfer_net": _r2(row["transfer_net"]),
    }


def get_store_period(store, period):
    conn = connect()
    try:
        s = _resolve_store(conn, store)
        cov = coverage(conn, period)
        data = _store_summary(conn, s["id"], period)
        data.update({"store": s["name"], "period": period})
        return _wrap(data, cov)
    finally:
        conn.close()


def get_type_breakdown(store, period):
    conn = connect()
    try:
        s = _resolve_store(conn, store)
        cov = coverage(conn, period)
        rows = conn.execute(
            """SELECT type AS kind, is_transfer, COUNT(*) c,
                 COALESCE(SUM(income),0) income, COALESCE(SUM(expense),0) expense,
                 COALESCE(SUM(net),0) net
               FROM v_flow_fact WHERE store_id=? AND period=? GROUP BY type,is_transfer
               ORDER BY ABS(SUM(net)) DESC""",
            (s["id"], period),
        ).fetchall()
        items = [{
            "type": r["kind"], "nature": "资金划转" if r["is_transfer"] else "经营",
            "count": int(r["c"]), "income": _r2(r["income"]), "expense": _r2(r["expense"]), "net": _r2(r["net"]),
        } for r in rows]
        data = {
            "store": s["name"], "period": period, "items": items,
            "total_income": _r2(sum(x["income"] for x in items)),
            "total_expense": _r2(sum(x["expense"] for x in items)),
            "total_net": _r2(sum(x["net"] for x in items)),
        }
        return _wrap(data, cov)
    finally:
        conn.close()


def compare_periods(period_a, period_b, scope="auto"):
    conn = connect()
    try:
        ca, cb = coverage(conn, period_a), coverage(conn, period_b)
        if scope == "same_store" or (scope == "auto" and (ca["partial"] or cb["partial"])):
            data = _same_store_compare(conn, period_a, period_b)
        else:
            da, db = _summary(conn, period_a), _summary(conn, period_b)
            data = {
                "mode": "total",
                "gmv_a": da["gmv"], "gmv_b": db["gmv"],
                "gmv_change": _r2((da["gmv"] - db["gmv"]) / db["gmv"]) if db["gmv"] else None,
                "net_a": da["net"], "net_b": db["net"],
                "net_change": _r2((da["net"] - db["net"]) / abs(db["net"])) if db["net"] else None,
                "orders_a": da["orders"], "orders_b": db["orders"],
                "orders_change": _r2((da["orders"] - db["orders"]) / db["orders"]) if db["orders"] else None,
                "refund_a": da["refund"], "refund_b": db["refund"],
                "refund_rate_a": da["refund_rate"], "refund_rate_b": db["refund_rate"],
            }
        data.update({"period_a": period_a, "period_b": period_b})
        cov = ca if ca["partial"] else cb
        return _wrap(data, cov)
    finally:
        conn.close()


def get_upload_status(period):
    conn = connect()
    try:
        cov = coverage(conn, period)
        data = {
            "period": period,
            "missing_stores": cov["missing_stores"],
            "incomplete_stores": cov["incomplete_stores"],
        }
        return _wrap(data, cov)
    finally:
        conn.close()


def get_anomalies(period):
    """Statistical baseline anomalies (median/MAD) with explainable tags."""
    conn = connect()
    try:
        cov = coverage(conn, period)
        data = _detect_anomalies(conn, period)
        return _wrap(data, cov)
    finally:
        conn.close()


def explain_change(period_a, period_b, metric="gmv", top_n=5):
    """Decompose a period-over-period change by store and biz type."""
    conn = connect()
    try:
        data = _explain_change(conn, period_a, period_b, metric=metric, top_n=top_n)
        cov = data.pop("coverage")
        return _wrap(data, cov)
    finally:
        conn.close()


def query_metrics(period, metric="gmv", group_by="store", store="", limit=10):
    """Allow-listed aggregation: metric × group_by; never accepts raw SQL."""
    from .query_dsl import tool_query
    conn = connect()
    try:
        return tool_query(conn, period, metric, group_by, store or None, limit)
    finally:
        conn.close()


def get_store_ranking(period, metric="gmv", bottom=False, limit=10):
    """Rank stores by gmv/net/refund_rate/days; bottom=True gives lowest."""
    key = metric if metric in ("gmv", "net", "refund_rate", "days") else "gmv"
    res = list_stores(period, sort_by=key, order="asc" if bottom else "desc", limit=limit)
    data = res["data"]
    data["metric"] = key
    data["bottom"] = bool(bottom)
    return res


def get_daily_trend(period):
    """Daily non-transfer totals for a period, used for 'which days dropped'."""
    conn = connect()
    try:
        cov = coverage(conn, period)
        rows = conn.execute(
            """SELECT date AS day, COUNT(*) rows,
                 COALESCE(SUM(income),0) income,
                 COALESCE(SUM(expense),0) expense,
                 COALESCE(SUM(net),0) net
               FROM v_flow_fact WHERE period=? AND is_transfer=0
               GROUP BY date ORDER BY date""",
            (period,),
        ).fetchall()
        items = [{
            "date": r["day"], "rows": int(r["rows"]),
            "income": _r2(r["income"]), "expense": _r2(r["expense"]), "net": _r2(r["net"]),
        } for r in rows]
        best = max(items, key=lambda x: x["net"], default=None)
        worst = min(items, key=lambda x: x["net"], default=None)
        return _wrap({
            "period": period, "items": items, "days": len(items),
            "best_net_day": best, "worst_net_day": worst,
        }, cov)
    finally:
        conn.close()


def get_store_month_detail(store, period):
    """One call for a store month: summary + type structure + daily trend."""
    conn = connect()
    try:
        s = _resolve_store(conn, store)
        cov = coverage(conn, period)
        summary = _store_summary(conn, s["id"], period)
        type_rows = conn.execute(
            """SELECT type AS kind, is_transfer, COUNT(*) c,
                 COALESCE(SUM(income),0) income, COALESCE(SUM(expense),0) expense,
                 COALESCE(SUM(net),0) net
               FROM v_flow_fact WHERE store_id=? AND period=? GROUP BY type,is_transfer
               ORDER BY ABS(SUM(net)) DESC""",
            (s["id"], period),
        ).fetchall()
        daily_rows = conn.execute(
            """SELECT date AS day, COALESCE(SUM(income),0) income, COALESCE(SUM(expense),0) expense,
                 COALESCE(SUM(net),0) net
               FROM v_flow_fact WHERE store_id=? AND period=? AND is_transfer=0
               GROUP BY date ORDER BY date""",
            (s["id"], period),
        ).fetchall()
        types = [{
            "type": r["kind"], "nature": "资金划转" if r["is_transfer"] else "经营",
            "count": int(r["c"]), "income": _r2(r["income"]),
            "expense": _r2(r["expense"]), "net": _r2(r["net"]),
        } for r in type_rows]
        daily = [{
            "date": r["day"], "income": _r2(r["income"]),
            "expense": _r2(r["expense"]), "net": _r2(r["net"]),
        } for r in daily_rows]
        return _wrap({
            "store": s["name"], "period": period, "summary": summary,
            "types": types, "daily": daily,
        }, cov)
    finally:
        conn.close()


def get_upload_audit(period):
    """Upload/review audit for a period; only new Java uploads have batches."""
    conn = connect()
    try:
        cov = coverage(conn, period)
        month = period[:7]
        rows = conn.execute(
            """SELECT b.id, s.name store, b.status, b.rows, b.errors,
                 b.created_at, b.reviewed_at, b.reviewed_by, u.username, b.reject_reason
               FROM upload_batches b
               JOIN stores s ON s.id=b.store_id
               LEFT JOIN app_users u ON u.id=b.user_id
               WHERE b.biz_month=?
               ORDER BY b.created_at DESC LIMIT 100""",
            (month,),
        ).fetchall()
        items = [{
            "batch_id": int(r["id"]), "store": r["store"], "status": r["status"],
            "rows": int(r["rows"]), "errors": int(r["errors"]),
            "uploaded_by": r["username"] or "", "created_at": str(r["created_at"] or ""),
            "reviewed_by": r["reviewed_by"] or "", "reviewed_at": str(r["reviewed_at"] or ""),
            "reject_reason": r["reject_reason"] or "",
        } for r in rows]
        files = conn.execute(
            """SELECT b.id batch_id, f.filename, f.size, f.sha256
               FROM upload_files f JOIN upload_batches b ON b.id=f.batch_id
               WHERE b.biz_month=? ORDER BY f.id""",
            (month,),
        ).fetchall()
        return _wrap({
            "period": period, "items": items,
            "files": [{"batch_id": int(x["batch_id"]), "filename": x["filename"],
                       "size": int(x["size"]), "sha256": x["sha256"]} for x in files],
        }, cov)
    finally:
        conn.close()


def _wrap(data, cov):
    caveats = []
    if cov["partial"]:
        caveats.append("覆盖不全，结论只代表已上传店铺")
    if cov["incomplete"]:
        caveats.append(f"{cov['incomplete']} 家天数不全")
    return {"data": data, "coverage": cov, "caveats": caveats}


TOOL_SCHEMAS = [
    {"type": "function", "function": {
        "name": "get_period_summary",
        "description": "只查询单旬汇总：GMV、订单、退款、净额、划转、覆盖。不要用它做两旬对比。",
        "parameters": {"type": "object", "properties": {"period": {"type": "string"}}, "required": ["period"]},
    }},
    {"type": "function", "function": {
        "name": "list_stores",
        "description": "按 GMV、净额、退款率、天数排序返回店铺列表；用于排名/最高/最低，不用于单店查询。",
        "parameters": {"type": "object", "properties": {
            "period": {"type": "string"},
            "sort_by": {"type": "string", "enum": ["gmv", "net", "refund_rate", "days"]},
            "order": {"type": "string", "enum": ["asc", "desc"]},
            "limit": {"type": "integer"},
        }, "required": ["period", "sort_by"]},
    }},
    {"type": "function", "function": {
        "name": "get_store_period",
        "description": "查询单个店铺某旬的 GMV、订单、退款率、净额、天数、划转。",
        "parameters": {"type": "object", "properties": {
            "store": {"type": "string"}, "period": {"type": "string"},
        }, "required": ["store", "period"]},
    }},
    {"type": "function", "function": {
        "name": "get_type_breakdown",
        "description": "查询单个店铺某旬的类型结构，区分经营与资金划转。",
        "parameters": {"type": "object", "properties": {
            "store": {"type": "string"}, "period": {"type": "string"},
        }, "required": ["store", "period"]},
    }},
    {"type": "function", "function": {
        "name": "compare_periods",
        "description": "对比两旬；覆盖不全时自动用同店口径。两旬对比/环比必须优先用它，不要用 summary 自己相减。",
        "parameters": {"type": "object", "properties": {
            "period_a": {"type": "string"}, "period_b": {"type": "string"},
            "scope": {"type": "string", "enum": ["auto", "total", "same_store"]},
        }, "required": ["period_a", "period_b"]},
    }},
    {"type": "function", "function": {
        "name": "get_upload_status",
        "description": "查询某旬哪些店未上传、哪些店天数不全；用于“缺哪些店/缺几天”。",
        "parameters": {"type": "object", "properties": {"period": {"type": "string"}}, "required": ["period"]},
    }},
    {"type": "function", "function": {
        "name": "get_anomalies",
        "description": "按同店历史基线（median/MAD）查异常店：无数据、断流、高退款、退款突增、GMV暴跌、净额为负；用于“哪些店异常/为什么下降”。",
        "parameters": {"type": "object", "properties": {"period": {"type": "string"}}, "required": ["period"]},
    }},
    {"type": "function", "function": {
        "name": "explain_change",
        "description": "把两旬的变化拆到“店铺 × 账务类型”，返回贡献度、Top drivers 和证据流水；用于“为什么变化/哪些店导致”。",
        "parameters": {"type": "object", "properties": {
            "period_a": {"type": "string"},
            "period_b": {"type": "string"},
            "metric": {"type": "string", "enum": ["gmv", "net", "refund", "orders"]},
            "top_n": {"type": "integer"},
        }, "required": ["period_a", "period_b"]},
    }},
    {"type": "function", "function": {
        "name": "query_metrics",
        "description": "受控聚合查询：按店铺/类型/日期分组；只接受白名单指标，不能写 SQL。",
        "parameters": {"type": "object", "properties": {
            "period": {"type": "string"},
            "metric": {"type": "string", "enum": ["gmv", "net", "refund", "orders", "days"]},
            "group_by": {"type": "string", "enum": ["store", "type", "date", "period", "none"]},
            "store": {"type": "string"},
            "limit": {"type": "integer"},
        }, "required": ["period", "metric"]},
    }},
    {"type": "function", "function": {
        "name": "get_store_ranking",
        "description": "按 GMV、净额、退款率、天数给店铺排名；bottom=true 返回最低/最差，用于 Top/Bottom。",
        "parameters": {"type": "object", "properties": {
            "period": {"type": "string"},
            "metric": {"type": "string", "enum": ["gmv", "net", "refund_rate", "days"]},
            "bottom": {"type": "boolean"},
            "limit": {"type": "integer"},
        }, "required": ["period", "metric"]},
    }},
    {"type": "function", "function": {
        "name": "get_daily_trend",
        "description": "查询某旬按日收入/支出/净额，用于“哪几天掉得最多”。",
        "parameters": {"type": "object", "properties": {"period": {"type": "string"}}, "required": ["period"]},
    }},
    {"type": "function", "function": {
        "name": "get_store_month_detail",
        "description": "一次返回单店某旬：汇总、类型结构、按日趋势；用于店铺详情/归因。",
        "parameters": {"type": "object", "properties": {
            "store": {"type": "string"}, "period": {"type": "string"},
        }, "required": ["store", "period"]},
    }},
    {"type": "function", "function": {
        "name": "get_upload_audit",
        "description": "查询某旬上传/审核记录：店铺、上传人、审核人、状态、文件；用于“谁传的/审核了吗”。",
        "parameters": {"type": "object", "properties": {"period": {"type": "string"}}, "required": ["period"]},
    }},
]


def run_tool(name, args):
    fn = {
        "get_period_summary": get_period_summary,
        "list_stores": list_stores,
        "get_store_period": get_store_period,
        "get_type_breakdown": get_type_breakdown,
        "compare_periods": compare_periods,
        "get_upload_status": get_upload_status,
        "get_anomalies": get_anomalies,
        "explain_change": explain_change,
        "query_metrics": query_metrics,
        "get_store_ranking": get_store_ranking,
        "get_daily_trend": get_daily_trend,
        "get_store_month_detail": get_store_month_detail,
        "get_upload_audit": get_upload_audit,
    }.get(name)
    if not fn:
        raise ToolError("未知工具：" + str(name))
    try:
        return fn(**args)
    except TypeError as e:
        raise ToolError(f"参数错误：{e}")
