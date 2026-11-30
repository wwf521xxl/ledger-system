-- SQLite views used by the local L2 demo.
-- Keep in sync with db/semantic_layer.sql (PostgreSQL) and bench/schema_semantic.sql.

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
