-- SQLite semantic layer for the benchmark / local demo.
-- Mirrors db/semantic_layer.sql so tools and tests see the same shape.

DROP VIEW IF EXISTS v_flow_fact;
DROP VIEW IF EXISTS v_store_period_metric;
DROP VIEW IF EXISTS v_store_month_metric;

CREATE VIEW v_flow_fact AS
SELECT
  f.id, f.store_id, s.name AS store_name,
  f.date   AS biz_date,
  f.month  AS biz_month,
  f.period AS biz_period,
  f.date   AS date,
  f.month  AS month,
  f.period AS period,
  f.period AS period_full,
  f.type   AS biz_type,
  f.type   AS type,
  f.desc   AS biz_desc,
  f.order_no, f.income, f.expense, f.net, f.is_transfer, f.hash AS flow_hash, f.batch_id, f.uploaded_by
FROM flows f JOIN stores s ON s.id = f.store_id;

CREATE VIEW v_store_period_metric AS
SELECT
  t.store_id, t.store_name, t.period, t.period AS period_full,
  t.days, t.gmv, t.orders, t.refund, t.net, t.income, t.expense,
  t.service_fee, t.other_expense, t.transfer_net, t.transfer_count,
  CASE WHEN t.gmv > 0 THEN t.refund / t.gmv ELSE 0 END AS refund_rate,
  CASE WHEN t.gmv > 0 THEN t.net / t.gmv ELSE 0 END    AS net_rate,
  CASE WHEN t.orders > 0 THEN t.gmv / t.orders ELSE 0 END AS aov
FROM (
  SELECT
    f.store_id, s.name AS store_name, f.period AS period,
    COUNT(DISTINCT CASE WHEN f.is_transfer = 0 THEN f.date END) AS days,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 AND f.type = '交易收入' THEN f.income ELSE 0 END), 0) AS gmv,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 AND f.type = '交易收入' THEN 1 ELSE 0 END), 0) AS orders,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 AND f.type = '退款' THEN ABS(f.expense) ELSE 0 END), 0) AS refund,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 THEN f.net ELSE 0 END), 0) AS net,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 THEN f.income ELSE 0 END), 0) AS income,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 THEN ABS(f.expense) ELSE 0 END), 0) AS expense,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 AND f.type = '技术服务费' THEN ABS(f.expense) ELSE 0 END), 0) AS service_fee,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 AND f.type NOT IN ('退款', '技术服务费') THEN ABS(f.expense) ELSE 0 END), 0) AS other_expense,
    COALESCE(SUM(CASE WHEN f.is_transfer = 1 THEN f.net ELSE 0 END), 0) AS transfer_net,
    COALESCE(SUM(CASE WHEN f.is_transfer = 1 THEN 1 ELSE 0 END), 0) AS transfer_count
  FROM flows f JOIN stores s ON s.id = f.store_id
  GROUP BY f.store_id, s.name, f.period
) t;

CREATE VIEW v_store_month_metric AS
SELECT
  t.store_id, t.store_name, t.month, t.month AS month_full,
  t.days, t.gmv, t.orders, t.refund, t.net, t.income, t.expense,
  t.service_fee, t.other_expense, t.transfer_net, t.transfer_count,
  CASE WHEN t.gmv > 0 THEN t.refund / t.gmv ELSE 0 END AS refund_rate,
  CASE WHEN t.gmv > 0 THEN t.net / t.gmv ELSE 0 END    AS net_rate,
  CASE WHEN t.orders > 0 THEN t.gmv / t.orders ELSE 0 END AS aov
FROM (
  SELECT
    f.store_id, s.name AS store_name, f.month AS month,
    COUNT(DISTINCT CASE WHEN f.is_transfer = 0 THEN f.date END) AS days,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 AND f.type = '交易收入' THEN f.income ELSE 0 END), 0) AS gmv,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 AND f.type = '交易收入' THEN 1 ELSE 0 END), 0) AS orders,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 AND f.type = '退款' THEN ABS(f.expense) ELSE 0 END), 0) AS refund,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 THEN f.net ELSE 0 END), 0) AS net,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 THEN f.income ELSE 0 END), 0) AS income,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 THEN ABS(f.expense) ELSE 0 END), 0) AS expense,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 AND f.type = '技术服务费' THEN ABS(f.expense) ELSE 0 END), 0) AS service_fee,
    COALESCE(SUM(CASE WHEN f.is_transfer = 0 AND f.type NOT IN ('退款', '技术服务费') THEN ABS(f.expense) ELSE 0 END), 0) AS other_expense,
    COALESCE(SUM(CASE WHEN f.is_transfer = 1 THEN f.net ELSE 0 END), 0) AS transfer_net,
    COALESCE(SUM(CASE WHEN f.is_transfer = 1 THEN 1 ELSE 0 END), 0) AS transfer_count
  FROM flows f JOIN stores s ON s.id = f.store_id
  GROUP BY f.store_id, s.name, f.month
) t;

CREATE TABLE IF NOT EXISTS metric_defs (
  metric_key   TEXT PRIMARY KEY,
  display_name TEXT NOT NULL,
  formula      TEXT NOT NULL,
  dimensions   TEXT NOT NULL DEFAULT 'period,store',
  unit         TEXT NOT NULL,
  owner        TEXT NOT NULL DEFAULT 'finance',
  version      TEXT NOT NULL DEFAULT 'v1',
  description  TEXT
);

INSERT OR REPLACE INTO metric_defs(metric_key, display_name, formula, dimensions, unit, owner, version, description) VALUES
('gmv', '成交额', 'SUM(income) WHERE biz_type=''交易收入'' AND is_transfer=0', 'period,store', 'CNY', 'finance', 'v1', '只统计经营流水，不含资金划转'),
('orders', '支付订单数', 'COUNT(*) WHERE biz_type=''交易收入'' AND is_transfer=0', 'period,store', 'count', 'finance', 'v1', '一行交易收入代表一笔订单流水'),
('refund', '退款金额', 'SUM(ABS(expense)) WHERE biz_type=''退款'' AND is_transfer=0', 'period,store', 'CNY', 'finance', 'v1', '退款按发生时间归期'),
('refund_rate', '退款率', 'refund / gmv', 'period,store', 'ratio', 'finance', 'v1', 'GMV 为 0 时返回 0'),
('net', '经营净额', 'SUM(net) WHERE is_transfer=0', 'period,store', 'CNY', 'finance', 'v1', '剔除提现/转账/保证金/充值'),
('transfer_net', '资金划转净额', 'SUM(net) WHERE is_transfer=1', 'period,store', 'CNY', 'finance', 'v1', '不是经营支出，单独展示'),
('service_fee', '技术服务费', 'SUM(ABS(expense)) WHERE biz_type=''技术服务费'' AND is_transfer=0', 'period,store', 'CNY', 'finance', 'v1', '平台佣金'),
('other_expense', '其他扣费', 'SUM(ABS(expense)) WHERE is_transfer=0 AND biz_type NOT IN (''退款'',''技术服务费'')', 'period,store', 'CNY', 'finance', 'v1', '除退款/佣金外的经营扣费'),
('days', '有数据天数', 'COUNT(DISTINCT biz_date) WHERE is_transfer=0', 'period,store', 'day', 'operations', 'v1', '用于覆盖率/缺数判断'),
('net_rate', '净额率', 'net / gmv', 'period,store', 'ratio', 'finance', 'v1', '经营净额占 GMV 比例'),
('aov', '客单价', 'gmv / orders', 'period,store', 'CNY', 'finance', 'v1', '订单为 0 时返回 0');

-- Data quality results and lineage.
CREATE TABLE IF NOT EXISTS dq_rules (
  rule_key   TEXT PRIMARY KEY,
  name       TEXT NOT NULL,
  severity   TEXT NOT NULL,
  formula    TEXT NOT NULL,
  enabled    INTEGER DEFAULT 1
);

INSERT OR REPLACE INTO dq_rules(rule_key, name, severity, formula, enabled) VALUES
('coverage', '店铺覆盖率', 'high', 'uploaded_stores / total_stores', 1),
('month_mismatch', '月份一致性', 'high', 'rows whose biz_month != period month', 1),
('duplicate_rate', '流水重复率', 'high', 'duplicate (store_id, flow_hash) / rows', 1),
('negative_net', '净额为负', 'medium', 'stores with net < 0', 1),
('zero_orders', '断流无单', 'medium', 'stores with days > 0 and orders = 0', 1),
('row_deviation', '行数突变', 'medium', 'rows / median(previous periods)', 1),
('amount_outlier', '金额离群', 'low', 'abs(net) > 5 * median(abs(net))', 1);

CREATE TABLE IF NOT EXISTS dq_results (
  run_id     TEXT NOT NULL,
  period     TEXT NOT NULL,
  rule_key   TEXT NOT NULL,
  severity   TEXT NOT NULL,
  passed     INTEGER NOT NULL,
  value      REAL,
  threshold  REAL,
  detail     TEXT,
  created_at TEXT,
  PRIMARY KEY (run_id, period, rule_key)
);

CREATE TABLE IF NOT EXISTS lineage_edges (
  src_type TEXT NOT NULL,
  src_id   TEXT NOT NULL,
  dst_type TEXT NOT NULL,
  dst_id   TEXT NOT NULL,
  meta     TEXT,
  PRIMARY KEY (src_type, src_id, dst_type, dst_id)
);
