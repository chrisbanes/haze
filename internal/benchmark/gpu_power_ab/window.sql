-- One row per metric for the measureBlock window: kind,key,value
with w as (select ts, ts + dur as te, dur from slice where name = 'measureBlock' limit 1),
app as (select upid, pid from process where name = 'dev.chrisbanes.haze.sample.android'),
rails as (
  select t.name, max(c.value) - min(c.value) as e, max(c.ts) - min(c.ts) as span
  from counter_track t join counter c on c.track_id = t.id, w
  where t.name like 'power.rails.%' and c.ts between w.ts and w.te group by t.name),
gw as (
  select s.dur from slice s join thread_track tt on s.track_id = tt.id join thread using(utid) join app using(upid), w
  where thread.name = 'GPU completion' and s.name = 'waitForever' and s.ts >= w.ts and s.ts < w.te),
gf_intervals as (
  select c.ts, c.value, lead(c.ts) over (order by c.ts) as next_ts
  from counter c
  where c.track_id = (select min(id) from counter_track where name = 'gpufreq')),
gf as (
  select value, min(coalesce(next_ts, w.te), w.te) - max(gf_intervals.ts, w.ts) as d
  from gf_intervals, w
  where gf_intervals.ts < w.te and (next_ts is null or next_ts > w.ts)),
gu as (
  select c.value from counter_track t join counter c on c.track_id = t.id, w
  where t.name = 'gpu_util Frequency' and c.ts between w.ts and w.te),
sk as (
  select t.name, max(c.value) v from counter_track t join counter c on c.track_id = t.id, w
  where t.name like 'Skia%GPU Bytes' and c.ts between w.ts and w.te group by t.name)
select 'rail_uW' as kind, replace(name, 'power.rails.', '') as key, round(e / (span / 1e9), 2) as value
  from rails where span > 0
union all select 'gpu', 'waitForever_n', count(*) from gw
union all select 'gpu', 'waitForever_sum_ms', round(coalesce(sum(dur), 0) / 1e6, 3) from gw
union all select 'gpu', 'freq_avg_khz', round(sum(value * d) / sum(d), 0) from gf where d > 0
union all select 'gpu', 'util_avg', round(avg(value), 2) from gu
union all select 'skia', name, v from sk
union all select 'window', 'dur_ms', round(dur / 1e6, 1) from w;
