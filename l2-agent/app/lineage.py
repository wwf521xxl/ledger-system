"""Lightweight lineage: batch -> file -> flow -> metric -> dashboard.

This is not a full data-lineage platform; it answers the one question that
matters in an audit: "this dashboard number came from which upload/files?"
"""
from __future__ import annotations

from typing import Any


def _rows(conn, sql: str, params=()):
    cur = conn.execute(sql, params)
    rows = cur.fetchall()
    if not rows:
        return []
    if isinstance(rows[0], dict):
        return [dict(r) for r in rows]
    cols = [d[0] for d in cur.description]
    return [dict(zip(cols, r)) for r in rows]


def _one(conn, sql: str, params=()):
    cur = conn.execute(sql, params)
    row = cur.fetchone()
    if row is None:
        return {}
    if isinstance(row, dict):
        return dict(row)
    cols = [d[0] for d in cur.description]
    return dict(zip(cols, row))


def lineage(conn, store_id: int, month: str) -> dict[str, Any]:
    store = _one(conn, "SELECT id, name FROM stores WHERE id=?", (store_id,))
    batches = _rows(
        conn,
        "SELECT id, status, rows, created_at, reviewed_at, reviewed_by "
        "FROM upload_batches WHERE store_id=? AND biz_month=? ORDER BY created_at",
        (store_id, month),
    )
    files = _rows(
        conn,
        "SELECT f.id, f.batch_id, f.filename, f.size, f.sha256 "
        "FROM upload_files f JOIN upload_batches b ON b.id=f.batch_id "
        "WHERE b.store_id=? AND b.biz_month=? ORDER BY f.id",
        (store_id, month),
    )
    flow_count = _one(
        conn,
        "SELECT COUNT(*) AS rows, COUNT(DISTINCT date) AS days FROM v_flow_fact "
        "WHERE store_id=? AND month=?",
        (store_id, month),
    )
    metric = _one(
        conn,
        "SELECT gmv, orders, refund, net, days, refund_rate FROM v_store_month_metric "
        "WHERE store_id=? AND month=?",
        (store_id, month),
    )

    nodes = [{"id": f"store:{store_id}", "type": "store", "label": store.get("name", str(store_id))}]
    edges = []
    for b in batches:
        bid = f"batch:{b['id']}"
        nodes.append({"id": bid, "type": "batch", "label": f"批次 #{b['id']}", "status": b["status"]})
        edges.append({"from": f"store:{store_id}", "to": bid, "type": "uploaded"})
        for f in files:
            if f["batch_id"] != b["id"]:
                continue
            fid = f"file:{f['id']}"
            nodes.append({"id": fid, "type": "file", "label": f["filename"], "size": f["size"]})
            edges.append({"from": bid, "to": fid, "type": "contains"})
            edges.append({"from": fid, "to": f"metric:{month}", "type": "parsed_into"})
    metric_id = f"metric:{month}"
    nodes.append({"id": metric_id, "type": "metric", "label": f"{month} 月汇总", **metric})
    edges.append({"from": f"store:{store_id}", "to": metric_id, "type": "aggregates"})
    nodes.append({"id": "dashboard:boss", "type": "dashboard", "label": "老板看板"})
    edges.append({"from": metric_id, "to": "dashboard:boss", "type": "renders"})

    return {
        "store": store,
        "month": month,
        "flow_count": flow_count,
        "metric": metric,
        "batches": batches,
        "files": files,
        "nodes": nodes,
        "edges": edges,
        "complete": bool(batches) and bool(files),
        "note": "历史迁移数据没有对应批次时，只展示流向 metric 的部分",
    }
