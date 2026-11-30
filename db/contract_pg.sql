-- PostgreSQL semantic-layer contract checks (no Python/psycopg2 required).
-- Run with:
--   psql -h 127.0.0.1 -p 5433 -U ledger -d ledger -t -A -f db/contract_pg.sql

SELECT 'metric_defs=' || COUNT(*) FROM metric_defs;

SELECT 'month_view_rows=' || COUNT(*) FROM v_store_month_metric;

SELECT 'month_view_months=' || COUNT(DISTINCT month) FROM v_store_month_metric;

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
