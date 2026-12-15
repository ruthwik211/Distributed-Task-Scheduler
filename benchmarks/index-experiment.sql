\set ON_ERROR_STOP on
-- Session-local disposable data only. No application table or application index is changed.
CREATE TEMP TABLE index_measurements(row_count bigint,indexed boolean,repetition int,plan jsonb);
DO $benchmark$
DECLARE
  volume integer;
  sample integer;
  relation_name text;
  query_text text;
  measured json;
BEGIN
  FOREACH volume IN ARRAY ARRAY[10000,100000,1000000] LOOP
    relation_name := 'index_case_' || volume;
    EXECUTE format('CREATE TEMP TABLE %I (id bigint PRIMARY KEY,status varchar(16),available_at timestamptz)', relation_name);
    EXECUTE format($seed$
      INSERT INTO %I SELECT n,
      CASE WHEN n <= 100 THEN 'PENDING' ELSE 'SUCCEEDED' END,
      CASE WHEN n <= 10 THEN statement_timestamp()-interval '1 second'
           WHEN n <= 100 THEN statement_timestamp()+interval '1 day'
           ELSE statement_timestamp()-interval '1 day' END
      FROM generate_series(1,%s) n
    $seed$,relation_name,volume);
    EXECUTE format('ANALYZE %I',relation_name);
    query_text := format($query$
      EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON)
      SELECT id FROM %I WHERE status='PENDING' AND available_at<=statement_timestamp()
      ORDER BY available_at,id LIMIT 8
    $query$,relation_name);
    FOR sample IN 0..3 LOOP
      EXECUTE query_text INTO measured;
      INSERT INTO index_measurements VALUES(volume,false,sample,measured);
    END LOOP;
    EXECUTE format('CREATE INDEX ON %I (available_at,id) WHERE status=''PENDING''',relation_name);
    EXECUTE format('ANALYZE %I',relation_name);
    FOR sample IN 0..3 LOOP
      EXECUTE query_text INTO measured;
      INSERT INTO index_measurements VALUES(volume,true,sample,measured);
    END LOOP;
  END LOOP;
END
$benchmark$;
SELECT json_agg(r ORDER BY row_count,indexed,repetition)
FROM index_measurements r;
