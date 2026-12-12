# Query plans

`EXPLAIN (ANALYZE, BUFFERS, COSTS OFF)` of the hot queries, taken on the bundle installed per
INSTALL.md (version 1.1.0) after the upgrade rehearsals: **522,250 reports, 3,039 assets**,
PostgreSQL 16 with the bundle's settings, data in memory. Geometry literals are shortened to
`<envelope>`; otherwise the output is as printed. The statements are the application's
(`AssetPositionRepository.findInBoxes`, `ReportRepository.findTrack`, the zone lookup of ingest,
`AssetPositionRepository.findChangedBetween`) with literal values in place of parameters.

| Query | Plan | Execution |
|---|---|---|
| Viewport, ~1,000 of 3,039 assets | Seq Scan + sort: the box holds half the table, so the planner skips the GiST index (correct) | 3.8 ms |
| Viewport across 180° (two envelopes) | BitmapOr of two GiST index scans | 0.5 ms |
| Track of one asset, 30 min, `?sourceType=` | `report_asset_observed_idx` range scan; source type is a filter on those rows (decision 11) | 0.1 ms |
| Zones covering a position | GiST index on `zone.geom` | 0.04 ms |
| Live change feed poll | `asset_position_changed_xid_idx` range | 0.02 ms |

End to end through the load balancer the viewport p95 is about 38 ms for 1,000 assets
(README, Evidence): the database is about a tenth of it; the rest is HTTP, JSON for 1,000
objects and the load balancer.

**Observation.** `asset_position` used 981 pages for 3,039 rows. Each position update changes
indexed columns (`geom`, `version`, `changed_xid`), so it cannot be a HOT update and leaves a dead
row version and index entries behind until autovacuum runs. At the replay rates measured,
autovacuum keeps up; at sustained 1,500 updates/s it is the table to watch
(`pg_stat_user_tables.n_dead_tup`), and a per-table autovacuum setting is the first lever.

## viewport, one envelope (about 1,000 assets)

```
QUERY PLAN                                                                                                                                  
------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------
 Limit (actual time=3.585..3.689 rows=1001 loops=1)
   Buffers: shared hit=984
   ->  Sort (actual time=3.584..3.627 rows=1001 loops=1)
         Sort Key: asset_id COLLATE "C"
         Sort Method: quicksort  Memory: 418kB
         Buffers: shared hit=984
         ->  Seq Scan on asset_position (actual time=0.013..2.708 rows=1435 loops=1)
               Filter: ((report_id IS NOT NULL) AND (geom && <envelope>::geometry))
               Rows Removed by Filter: 1604
               Buffers: shared hit=981
 Planning:
   Buffers: shared hit=103
 Planning Time: 8.924 ms
 Execution Time: 3.838 ms
(14 rows)
```

## viewport across the 180 meridian (two envelopes)

```
QUERY PLAN                                                                                                                                                                                                                                     
------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------
 Limit (actual time=0.393..0.400 rows=60 loops=1)
   Buffers: shared hit=117
   ->  Sort (actual time=0.393..0.396 rows=60 loops=1)
         Sort Key: asset_id COLLATE "C"
         Sort Method: quicksort  Memory: 40kB
         Buffers: shared hit=117
         ->  Bitmap Heap Scan on asset_position (actual time=0.277..0.363 rows=60 loops=1)
               Recheck Cond: ((geom && <envelope>::geometry) OR (geom && <envelope>::geometry))
               Filter: (report_id IS NOT NULL)
               Heap Blocks: exact=54
               Buffers: shared hit=117
               ->  BitmapOr (actual time=0.267..0.267 rows=0 loops=1)
                     Buffers: shared hit=63
                     ->  Bitmap Index Scan on asset_position_geom_gist (actual time=0.249..0.249 rows=324 loops=1)
                           Index Cond: (geom && <envelope>::geometry)
                           Buffers: shared hit=58
                     ->  Bitmap Index Scan on asset_position_geom_gist (actual time=0.017..0.017 rows=10 loops=1)
                           Index Cond: (geom && <envelope>::geometry)
                           Buffers: shared hit=5
 Planning Time: 0.158 ms
 Execution Time: 0.504 ms
(21 rows)
```

## track of one asset, 30 minutes, with ?sourceType=

```
QUERY PLAN                                                                                                                                                               
----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------
 Limit (actual time=0.081..0.082 rows=0 loops=1)
   Buffers: shared hit=23
   InitPlan 2 (returns $1)
     ->  Result (actual time=0.031..0.032 rows=1 loops=1)
           Buffers: shared hit=5
           InitPlan 1 (returns $0)
             ->  Limit (actual time=0.029..0.030 rows=1 loops=1)
                   Buffers: shared hit=5
                   ->  Index Only Scan Backward using report_asset_observed_idx on report report_1 (actual time=0.029..0.029 rows=1 loops=1)
                         Index Cond: ((asset_id = 'AST-00417'::text) AND (observed_at IS NOT NULL))
                         Heap Fetches: 1
                         Buffers: shared hit=5
   ->  Sort (actual time=0.080..0.081 rows=0 loops=1)
         Sort Key: report.observed_at, report.report_id
         Sort Method: quicksort  Memory: 25kB
         Buffers: shared hit=23
         ->  Bitmap Heap Scan on report (actual time=0.068..0.068 rows=0 loops=1)
               Recheck Cond: (((asset_id)::text = 'AST-00417'::text) AND (observed_at >= $1))
               Filter: ((COALESCE(source_type, (CASE WHEN starts_with((source)::text, 'SAT'::text) THEN 'SATELLITE'::text WHEN starts_with((source)::text, 'GND'::text) THEN 'GROUND'::text WHEN starts_with((source)::text, 'MOB'::text) THEN 'MOBILE'::text ELSE 'UNKNOWN'::text END)::character varying))::text = 'SATELLITE'::text)
               Rows Removed by Filter: 12
               Heap Blocks: exact=12
               Buffers: shared hit=20
               ->  Bitmap Index Scan on report_asset_observed_idx (actual time=0.038..0.038 rows=12 loops=1)
                     Index Cond: (((asset_id)::text = 'AST-00417'::text) AND (observed_at >= $1))
                     Buffers: shared hit=8
 Planning:
   Buffers: shared hit=54
 Planning Time: 0.421 ms
 Execution Time: 0.105 ms
(29 rows)
```

## zones covering a position (entry detection)

```
QUERY PLAN                                         
-------------------------------------------------------------------------------------------
 Index Scan using zone_geom_gist on zone (actual time=0.008..0.008 rows=0 loops=1)
   Index Cond: (geom ~ <envelope>::geometry)
   Filter: st_covers(geom, <envelope>::geometry)
   Buffers: shared hit=1
 Planning:
   Buffers: shared hit=104
 Planning Time: 0.248 ms
 Execution Time: 0.039 ms
(8 rows)
```

## live change feed (one poll)

```
QUERY PLAN                                                                                       
----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------
 Sort (actual time=0.010..0.011 rows=0 loops=1)
   Sort Key: version
   Sort Method: quicksort  Memory: 25kB
   Buffers: shared hit=5
   ->  Index Scan using asset_position_changed_xid_idx on asset_position (actual time=0.004..0.004 rows=0 loops=1)
         Index Cond: ((changed_xid >= (((((pg_snapshot_xmin(pg_current_snapshot()))::text)::bigint - 50000))::text)::xid8) AND (changed_xid < pg_snapshot_xmin(pg_current_snapshot())))
         Filter: (report_id IS NOT NULL)
         Buffers: shared hit=2
 Planning:
   Buffers: shared hit=40
 Planning Time: 0.119 ms
 Execution Time: 0.022 ms
(12 rows)
```
