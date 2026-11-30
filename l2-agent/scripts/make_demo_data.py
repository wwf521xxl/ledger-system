"""Generate a deterministic 12-store demo project for the L2 agent."""
import json
import random
from datetime import date, timedelta
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "data" / "demo_project.json"

STORES = [
    ("杭州鲜果旗舰店", 1.30),
    ("上海优选专卖店", 1.15),
    ("杭州初品专卖店", 0.85),
    ("广州品质生活馆", 1.05),
    ("深圳好物精选", 1.20),
    ("成都安逸购", 0.95),
    ("武汉江城优选", 1.00),
    ("南京金陵小铺", 0.90),
    ("苏州江南优选", 1.10),
    ("宁波港城好物", 0.80),
    ("厦门鹭岛精选", 0.75),
    ("长沙星城优品", 0.70),
]


def main():
    random.seed(42)
    stores = [{"id": i + 1, "name": n} for i, (n, _) in enumerate(STORES)]
    flows = []
    fid = 1
    start = date(2026, 11, 1)

    for idx, (name, factor) in enumerate(STORES, 1):
        if name == "长沙星城优品":
            continue  # 故意缺一家，测试覆盖
        for day in range(20):
            d = start + timedelta(days=day)
            ds = d.isoformat()
            if idx == 3 and day in (4, 5):
                continue
            if idx == 7 and day == 11:
                continue
            if idx == 10 and day >= 17:
                continue

            daily_gmv = 0.0
            refund_every = 4 if idx == 3 else (6 if idx == 2 else (7 if idx == 7 else 9))
            for k in range(12):
                amount = round(random.uniform(50, 500) * factor, 2)
                daily_gmv += amount
                order = f"{ds.replace('-', '')}{idx:03d}{k:03d}"
                ts = f"{ds}T{10 + k % 10:02d}:00:00"
                flows.append({
                    "id": fid, "storeId": idx, "ts": ts, "date": ds, "month": "2026-11",
                    "hm": f"{10 + k % 10:02d}:00", "order": order, "type": "交易收入",
                    "desc": "商品成交", "remark": "", "income": amount, "expense": 0,
                    "net": amount, "hash": f"h{fid}",
                })
                fid += 1
                if k % refund_every == 0:
                    refund = round(amount * 0.35, 2)
                    flows.append({
                        "id": fid, "storeId": idx, "ts": ts, "date": ds, "month": "2026-11",
                        "hm": f"{10 + k % 10:02d}:00", "order": order, "type": "退款",
                        "desc": "退款", "remark": "", "income": 0, "expense": -refund,
                        "net": -refund, "hash": f"h{fid}",
                    })
                    fid += 1

            fee = round(daily_gmv * 0.006, 2)
            flows.append({
                "id": fid, "storeId": idx, "ts": f"{ds}T23:00:00", "date": ds, "month": "2026-11",
                "hm": "23:00", "order": "", "type": "技术服务费", "desc": "技术服务费",
                "remark": "", "income": 0, "expense": -fee, "net": -fee, "hash": f"h{fid}",
            })
            fid += 1
            if idx % 4 == 0:
                flows.append({
                    "id": fid, "storeId": idx, "ts": f"{ds}T23:30:00", "date": ds, "month": "2026-11",
                    "hm": "23:30", "order": "", "type": "提现", "desc": "提现",
                    "remark": "", "income": 0, "expense": -1000, "net": -1000, "hash": f"h{fid}",
                })
                fid += 1

    data = {"version": 1, "stores": stores, "flows": flows, "log": [], "savedAt": "2026-11-21T09:00:00"}
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
    print(f"stores={len(stores)} flows={len(flows)} -> {OUT}")


if __name__ == "__main__":
    main()
