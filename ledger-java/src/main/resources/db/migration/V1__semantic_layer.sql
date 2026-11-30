-- Semantic layer for PostgreSQL (production path).
-- Apply once after backup:
--   psql -h 127.0.0.1 -p 5433 -U ledger -d ledger -f db/semantic_layer.sql
--
-- Design:
--   flows (raw facts) -> v_flow_fact -> v_store_period_metric / v_store_month_metric
--   metric_defs is the single place where metric formulas are documented.
--   Views are read-only; no data is changed.

CREATE OR REPLACE VIEW v_flow_fact AS
SELECT
  id,
  store_id,
  store_name,
  biz_date,
  biz_month,
  biz_period,
  biz_date   AS date,
  biz_month  AS month,
  biz_period AS period,
  biz_period AS period_full,
  biz_type,
  biz_type   AS type,
  biz_desc,
  order_no,
  income,
  expense,
  net,
  is_transfer,
  flow_hash,
  batch_id,
  uploaded_by,
  source_file
FROM flows;

CREATE OR REPLACE VIEW v_store_period_metric AS
SELECT
  t.store_id,
  t.store_name,
  t.period,
  t.period        AS period_full,
  t.days,
  t.gmv,
  t.orders,
  t.refund,
  t.net,
  t.income,
  t.expense,
  t.service_fee,
  t.other_expense,
  t.transfer_net,
  CASE WHEN t.gmv > 0 THEN t.refund / t.gmv ELSE 0 END AS refund_rate,
  CASE WHEN t.gmv > 0 THEN t.net / t.gmv ELSE 0 END    AS net_rate,
  CASE WHEN t.orders > 0 THEN t.gmv / t.orders ELSE 0 END AS aov,
  t.transfer_count
FROM (
  SELECT
    store_id,
    store_name,
    biz_period AS period,
    COUNT(DISTINCT CASE WHEN is_transfer = FALSE THEN biz_date END) AS days,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE AND biz_type = '交易收入' THEN income ELSE 0 END), 0) AS gmv,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE AND biz_type = '交易收入' THEN 1 ELSE 0 END), 0) AS orders,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE AND biz_type = '退款' THEN ABS(expense) ELSE 0 END), 0) AS refund,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE THEN net ELSE 0 END), 0) AS net,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE THEN income ELSE 0 END), 0) AS income,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE THEN ABS(expense) ELSE 0 END), 0) AS expense,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE AND biz_type = '技术服务费' THEN ABS(expense) ELSE 0 END), 0) AS service_fee,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE AND biz_type NOT IN ('退款', '技术服务费') THEN ABS(expense) ELSE 0 END), 0) AS other_expense,
    COALESCE(SUM(CASE WHEN is_transfer = TRUE THEN net ELSE 0 END), 0) AS transfer_net,
    COALESCE(SUM(CASE WHEN is_transfer = TRUE THEN 1 ELSE 0 END), 0) AS transfer_count
  FROM flows
  GROUP BY store_id, store_name, biz_period
) t;

CREATE OR REPLACE VIEW v_store_month_metric AS
SELECT
  t.store_id,
  t.store_name,
  t.month,
  t.month         AS month_full,
  t.days,
  t.gmv,
  t.orders,
  t.refund,
  t.net,
  t.income,
  t.expense,
  t.service_fee,
  t.other_expense,
  t.transfer_net,
  CASE WHEN t.gmv > 0 THEN t.refund / t.gmv ELSE 0 END AS refund_rate,
  CASE WHEN t.gmv > 0 THEN t.net / t.gmv ELSE 0 END    AS net_rate,
  CASE WHEN t.orders > 0 THEN t.gmv / t.orders ELSE 0 END AS aov,
  t.transfer_count
FROM (
  SELECT
    store_id,
    store_name,
    biz_month AS month,
    COUNT(DISTINCT CASE WHEN is_transfer = FALSE THEN biz_date END) AS days,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE AND biz_type = '交易收入' THEN income ELSE 0 END), 0) AS gmv,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE AND biz_type = '交易收入' THEN 1 ELSE 0 END), 0) AS orders,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE AND biz_type = '退款' THEN ABS(expense) ELSE 0 END), 0) AS refund,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE THEN net ELSE 0 END), 0) AS net,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE THEN income ELSE 0 END), 0) AS income,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE THEN ABS(expense) ELSE 0 END), 0) AS expense,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE AND biz_type = '技术服务费' THEN ABS(expense) ELSE 0 END), 0) AS service_fee,
    COALESCE(SUM(CASE WHEN is_transfer = FALSE AND biz_type NOT IN ('退款', '技术服务费') THEN ABS(expense) ELSE 0 END), 0) AS other_expense,
    COALESCE(SUM(CASE WHEN is_transfer = TRUE THEN net ELSE 0 END), 0) AS transfer_net,
    COALESCE(SUM(CASE WHEN is_transfer = TRUE THEN 1 ELSE 0 END), 0) AS transfer_count
  FROM flows
  GROUP BY store_id, store_name, biz_month
) t;

CREATE TABLE IF NOT EXISTS metric_defs (
  metric_key   VARCHAR(40) PRIMARY KEY,
  display_name VARCHAR(80)  NOT NULL,
  formula      TEXT         NOT NULL,
  dimensions   VARCHAR(200) NOT NULL DEFAULT 'period,store',
  unit         VARCHAR(20)  NOT NULL,
  owner        VARCHAR(60)  NOT NULL DEFAULT 'finance',
  version      VARCHAR(20)  NOT NULL DEFAULT 'v1',
  description  TEXT
);

INSERT INTO metric_defs(metric_key, display_name, formula, dimensions, unit, owner, version, description) VALUES
('gmv', '成交额', 'SUM(income) WHERE biz_type=''交易收入'' AND is_transfer=FALSE', 'period,store', 'CNY', 'finance', 'v1', '只统计经营流水，不含资金划转'),
('orders', '支付订单数', 'COUNT(*) WHERE biz_type=''交易收入'' AND is_transfer=FALSE', 'period,store', 'count', 'finance', 'v1', '一行交易收入代表一笔订单流水'),
('refund', '退款金额', 'SUM(ABS(expense)) WHERE biz_type=''退款'' AND is_transfer=FALSE', 'period,store', 'CNY', 'finance', 'v1', '退款按发生时间归期'),
('refund_rate', '退款率', 'refund / gmv', 'period,store', 'ratio', 'finance', 'v1', 'GMV 为 0 时返回 0'),
('net', '经营净额', 'SUM(net) WHERE is_transfer=FALSE', 'period,store', 'CNY', 'finance', 'v1', '剔除提现/转账/保证金/充值'),
('transfer_net', '资金划转净额', 'SUM(net) WHERE is_transfer=TRUE', 'period,store', 'CNY', 'finance', 'v1', '不是经营支出，单独展示'),
('service_fee', '技术服务费', 'SUM(ABS(expense)) WHERE biz_type=''技术服务费'' AND is_transfer=FALSE', 'period,store', 'CNY', 'finance', 'v1', '平台佣金'),
('other_expense', '其他扣费', 'SUM(ABS(expense)) WHERE is_transfer=FALSE AND biz_type NOT IN (''退款'',''技术服务费'')', 'period,store', 'CNY', 'finance', 'v1', '除退款/佣金外的经营扣费'),
('days', '有数据天数', 'COUNT(DISTINCT biz_date) WHERE is_transfer=FALSE', 'period,store', 'day', 'operations', 'v1', '用于覆盖率/缺数判断'),
('net_rate', '净额率', 'net / gmv', 'period,store', 'ratio', 'finance', 'v1', '经营净额占 GMV 比例'),
('aov', '客单价', 'gmv / orders', 'period,store', 'CNY', 'finance', 'v1', '订单为 0 时返回 0')
ON CONFLICT (metric_key) DO UPDATE SET
  display_name = EXCLUDED.display_name,
  formula = EXCLUDED.formula,
  dimensions = EXCLUDED.dimensions,
  unit = EXCLUDED.unit,
  owner = EXCLUDED.owner,
  version = EXCLUDED.version,
  description = EXCLUDED.description;

-- Contract queries (run manually or in CI):
-- 1) period view vs raw facts
-- 2) month view vs month_store_summary (existing Java pre-aggregation)

-- The L2 agent uses a dedicated read-only role; grant only the semantic objects.
DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ledger_ai') THEN
    EXECUTE 'GRANT SELECT ON v_flow_fact, v_store_period_metric, v_store_month_metric, metric_defs TO ledger_ai';
  END IF;
END $$;

-- Help the view filter by period; the existing index is on the generated period_full,
-- while the view groups by biz_period.
CREATE INDEX IF NOT EXISTS idx_flows_biz_period ON flows (biz_period);
CREATE INDEX IF NOT EXISTS idx_flows_store_biz_period ON flows (store_id, biz_period);
