-- PostgreSQL semantic-layer contract checks (no Python/psycopg2 required).
-- Run with:
--   psql -h 127.0.0.1 -p 5433 -U ledger -d ledger -t -A -f db/contract_pg.sql

SELECT 'metric_defs=' || COUNT(*) FROM metric_defs;

SELECT 'month_view_rows=' || COUNT(*) FROM v_store_month_metric;

SELECT 'month_view_months=' || COUNT(DISTINCT month) FROM v_store_month_metric;

SELECT 'latest_flow_period=' || COALESCE((SELECT MAX(period) FROM v_flow_fact), '');
SELECT 'latest_summary_month=' || COALESCE((SELECT MAX(biz_month) FROM month_store_summary), '');

-- The latest month must be present and equal in both the semantic month view
-- and the legacy Java month_store_summary. A missing latest month must fail.
WITH v AS (
  SELECT month AS ym, store_id, gmv, orders, refund, net
  FROM v_store_month_metric
  WHERE month = (SELECT MAX(month) FROM v_store_month_metric)
), s AS (
  SELECT biz_month AS ym, store_id, gmv, orders, refund, net
  FROM month_store_summary
  WHERE biz_month = (SELECT MAX(biz_month) FROM month_store_summary)
), d AS (
  SELECT
    v.store_id, v.ym,
    COALESCE(v.gmv, 0) AS vg, COALESCE(s.gmv, 0) AS sg,
    COALESCE(v.orders, 0) AS vo, COALESCE(s.orders, 0) AS so,
    COALESCE(v.refund, 0) AS vr, COALESCE(s.refund, 0) AS sr,
    COALESCE(v.net, 0) AS vn, COALESCE(s.net, 0) AS sn
  FROM v FULL JOIN s ON s.store_id = v.store_id AND s.ym = v.ym
)
SELECT 'latest_month_mismatch=' || COUNT(*) FROM d
WHERE ABS(vg - sg) > 0.02
   OR vo <> so
   OR ABS(vr - sr) > 0.02
   OR ABS(vn - sn) > 0.02;


SELECT 'mismatch=' || COUNT(*)
FROM (
  SELECT m.biz_month
  FROM month_store_summary m
  JOIN (SELECT month, SUM(gmv) gmv FROM v_store_month_metric GROUP BY month) v
    ON v.month = m.biz_month
  GROUP BY m.biz_month, v.gmv
  HAVING ABS(SUM(m.gmv) - v.gmv) > 0.02
) t;

SELECT 'period_vs_month_mismatch=' || COUNT(*)
FROM (
  SELECT m.month
  FROM v_store_month_metric m
  JOIN (SELECT substr(period, 1, 7) AS ym, SUM(gmv) gmv
        FROM v_store_period_metric GROUP BY substr(period, 1, 7)) p
    ON p.ym = m.month
  GROUP BY m.month, p.gmv
  HAVING ABS(SUM(m.gmv) - p.gmv) > 0.02
) t;
