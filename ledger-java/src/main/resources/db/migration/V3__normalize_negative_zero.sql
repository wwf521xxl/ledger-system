-- PostgreSQL to_char(-0.0) can produce "-0.00"; the Java parser normalises
-- zero to "0.00". Canonicalise legacy hashes so both sides use the same key.
UPDATE flows
SET flow_hash = replace(flow_hash, '|-0.00|', '|0.00|')
WHERE flow_hash LIKE '%-0.00%';
