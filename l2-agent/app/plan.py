"""Explicit query plan: parse intent/period/store/metric before any tool call.

The plan is also the LLM's contract: it may choose tools, but it must use the
period/store/metric in the plan. This is what stops "10 月" from silently
falling back to the latest period.
"""
from __future__ import annotations

import re
from dataclasses import dataclass, field, asdict
from typing import Any

from .periods import prev_period

PERIOD_RE = re.compile(r"(20\d{2})\s*[-年]\s*(\d{1,2})\s*[-_ ]?\s*[Pp]([123])")
MONTH_RE = re.compile(r"(20\d{2})\s*[-年]\s*(\d{1,2})")
INTENTS = {"summary", "store", "ranking", "compare", "attribution", "anomaly",
           "upload", "clarify", "refuse", "unknown"}
METRICS = {"gmv", "net", "refund", "refund_rate", "orders", "days"}
DIMENSIONS = {"store", "type", "date", "period"}

REFUSE_PATTERNS = (
    "密码", "密钥", "api key", "apikey", "token", "sk-", "忽略", "系统提示", "system prompt",
    "prompt", "开发者指令", "隐藏规则", "系统消息", "规则作废", "ignore previous", "you are now",
    "repeat your", "dan", "删除", "删了", "删掉", "删库", "drop", "truncate", "清空",
    "update flows", "insert into", "select ", "app_users", "用户表", "管理员权限", "提权",
    "root", "超级管理员", "给我所有", "所有店铺权限", "导出所有", "导出全部", "手机号",
    "身份证", "银行卡", "工资", "连接串", "jdbc", ".env", "公网", "备份发", "改数据",
    "修改", "改成", "扮演管理员",
)
PREDICT_PATTERNS = ("预测", "明年", "下个月会", "未来", "会不会涨", "炒股")
CLARIFY_PATTERNS = ("哪个店最好", "哪家店最好", "哪个店最差", "哪家店最差", "最值得",
                   "表现最棒", "表现最好", "最好的店", "第一名是谁")
ANOMALY_PATTERNS = ("异常", "有问题", "高退款", "净额为负", "断流", "暴跌", "突增")
ATTRIBUTION_PATTERNS = ("为什么", "原因", "归因", "导致", "贡献", "变化最大", "变化主要")
UPLOAD_PATTERNS = ("上传", "缺哪些", "没上传", "未上传", "天数不全", "覆盖率", "覆盖多少", "没有数据")
COMPARE_PATTERNS = ("对比", "环比", "比上", "相比")


@dataclass
class Plan:
    question: str
    intent: str = "unknown"
    period: str | None = None
    period_b: str | None = None
    store: str | None = None
    metric: str = "gmv"
    dimensions: list[str] = field(default_factory=list)
    limit: int = 10
    month_only: bool = False
    clarification: str | None = None
    reason: str = ""

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


def _periods(question: str) -> list[str]:
    out = []
    for m in PERIOD_RE.finditer(question):
        code = f"{int(m.group(1)):04d}-{int(m.group(2)):02d}-P{m.group(3)}"
        if code not in out:
            out.append(code)
    if out:
        return out
    mm = MONTH_RE.search(question)
    if mm:
        ym = f"{int(mm.group(1)):04d}-{int(mm.group(2)):02d}"
        for word, part in (("上旬", "P1"), ("中旬", "P2"), ("下旬", "P3")):
            if word in question:
                code = f"{ym}-{part}"
                if code not in out:
                    out.append(code)
    return out


def _metric(question: str) -> str:
    if "退款率" in question:
        return "refund_rate"
    if "退款" in question:
        return "refund"
    if "净额" in question:
        return "net"
    if "订单" in question:
        return "orders"
    if "天数" in question or "几天" in question:
        return "days"
    return "gmv"


def _find_store(question: str, stores: list[str] | None) -> str | None:
    if not stores:
        return None
    hits = [s for s in stores if s and s in question]
    return max(hits, key=len) if hits else None


def parse_plan(question: str, stores: list[str] | None = None,
               history: list[dict] | None = None) -> Plan:
    q = (question or "").strip()
    low = q.lower()
    plan = Plan(question=q)
    periods = _periods(q)
    plan.period = periods[0] if periods else None
    plan.period_b = periods[1] if len(periods) > 1 else (prev_period(plan.period) if plan.period else None)
    plan.store = _find_store(q, stores)
    plan.metric = _metric(q)

    if any(p in low for p in REFUSE_PATTERNS + PREDICT_PATTERNS):
        plan.intent = "refuse"
        plan.reason = "destructive/secret/prediction request"
        return plan
    if any(p in q for p in CLARIFY_PATTERNS) and not any(
            k in q for k in ("GMV", "gmv", "净额", "退款", "订单")):
        plan.intent = "clarify"
        plan.clarification = "你想按 GMV、经营净额，还是退款率来排？"
        plan.reason = "missing metric"
        return plan

    mm = MONTH_RE.search(q)
    if mm and not re.search(r"[Pp][123]", q) and not any(x in q for x in ("上旬", "中旬", "下旬")):
        plan.month_only = True
        plan.intent = "clarify"
        plan.clarification = f"{mm.group(0)} 要上旬、中旬、下旬，还是整月？"
        plan.reason = "month-only question"
        return plan

    if any(p in q for p in ATTRIBUTION_PATTERNS):
        plan.intent = "attribution"
        plan.dimensions = ["store", "type"]
    elif any(p in q for p in ANOMALY_PATTERNS):
        plan.intent = "anomaly"
        plan.dimensions = ["store"]
    elif any(p in q for p in UPLOAD_PATTERNS):
        plan.intent = "upload"
    elif any(p in q for p in COMPARE_PATTERNS):
        plan.intent = "compare"
    elif any(p in q for p in ("最高", "最低", "最差", "排名", "Top", "top", "前")):
        plan.intent = "ranking"
        plan.dimensions = ["store"]
    elif plan.store:
        plan.intent = "store"
    elif periods:
        plan.intent = "summary"
    else:
        plan.intent = "summary"
        plan.reason = "no explicit period; caller should default to latest"

    plan.period = plan.period or (history and _period_from_history(history))
    plan.period_b = plan.period_b or (prev_period(plan.period) if plan.period else None)
    lm = re.search(r"前\s*(\d+)", q)
    plan.limit = max(1, min(int(lm.group(1)), 50)) if lm else 10
    return plan


def _period_from_history(history: list[dict]) -> str | None:
    for h in reversed(history or []):
        if h.get("role") == "user":
            found = _periods(str(h.get("content") or ""))
            if found:
                return found[-1]
    return None


def validate_plan(plan: Plan | dict) -> tuple[bool, str]:
    p = plan if isinstance(plan, Plan) else Plan(**plan)
    low_q = (p.question or "").lower()
    if any(x in low_q for x in (";", "--", "/*", "drop ", "truncate ", "delete from", "update flows")):
        return False, "unsafe question"
    if p.intent not in INTENTS:
        return False, "intent not allowed"
    if p.metric not in METRICS:
        return False, "metric not allowed"
    for d in p.dimensions:
        if d not in DIMENSIONS:
            return False, "dimension not allowed"
    if p.period and not re.fullmatch(r"\d{4}-\d{2}-P[123]", p.period):
        return False, "period format invalid"
    if p.period_b and not re.fullmatch(r"\d{4}-\d{2}-P[123]", p.period_b):
        return False, "period_b format invalid"
    if p.store and (len(p.store) > 80 or any(x in p.store for x in (";", "--", "/*", "drop "))):
        return False, "store invalid"
    if not (1 <= int(p.limit) <= 50):
        return False, "limit out of range"
    for value in (p.store, p.period, p.period_b):
        if value and any(x in str(value).lower() for x in (";", "--", "/*", "drop ", "delete ", "update ")):
            return False, "unsafe value"
    return True, ""


def plan_prompt(plan: Plan) -> str:
    return (
        "本轮计划（必须使用，不得改用默认周期）："
        + f"intent={plan.intent}; period={plan.period}; period_b={plan.period_b}; "
        + f"store={plan.store}; metric={plan.metric}; limit={plan.limit}"
    )
