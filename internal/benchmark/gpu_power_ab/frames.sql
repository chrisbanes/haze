-- One row per app frame in measureBlock, keyed by vsync id.
with w as (select ts, ts + dur as te from slice where name = 'measureBlock' limit 1),
app as (select upid, pid from process where name = 'dev.chrisbanes.haze.sample.android'),
mt as (select utid from thread join app using(upid) where thread.tid = app.pid),
rt as (select utid from thread join app using(upid) where thread.name = 'RenderThread'),
hd as (select utid from thread join app using(upid) where thread.name = 'HeapTaskDaemon'),
df as (
  select s.ts, s.dur, substr(s.name, 23) as vsync from slice s join thread_track tt on s.track_id = tt.id, w
  where tt.utid in (select utid from mt) and s.name like 'Choreographer#doFrame %' and s.depth = 0
    and s.ts >= w.ts and s.ts < w.te),
dr as (
  select s.ts, s.dur, substr(s.name, 12) as vsync from slice s join thread_track tt on s.track_id = tt.id
  where tt.utid in (select utid from rt) and s.name like 'DrawFrames %'),
f as (select df.vsync, df.ts as m0, df.ts + df.dur as m1, dr.ts as r0, dr.ts + dr.dur as r1
      from df join dr using(vsync)),
mc as (select f.vsync, sc.cpu, sum(min(sc.ts + sc.dur, f.m1) - max(sc.ts, f.m0)) as t
       from f join sched sc on sc.ts < f.m1 and sc.ts + sc.dur > f.m0
       where sc.utid in (select utid from mt) group by f.vsync, sc.cpu),
rc as (select f.vsync, sc.cpu, sum(min(sc.ts + sc.dur, f.r1) - max(sc.ts, f.r0)) as t
       from f join sched sc on sc.ts < f.r1 and sc.ts + sc.dur > f.r0
       where sc.utid in (select utid from rt) group by f.vsync, sc.cpu),
mcd as (select vsync, cpu from (select vsync, cpu, row_number() over (partition by vsync order by t desc) rn from mc) where rn = 1),
rcd as (select vsync, cpu from (select vsync, cpu, row_number() over (partition by vsync order by t desc) rn from rc) where rn = 1)
select f.vsync,
  round((f.r1 - f.m0) / 1e6, 3) as cpu_ms,
  round((f.m1 - f.m0) / 1e6, 3) as main_ms,
  round((f.r1 - f.r0) / 1e6, 3) as rt_ms,
  round(coalesce((select sum(min(ts.ts + ts.dur, f.m1) - max(ts.ts, f.m0)) from thread_state ts
     where ts.utid in (select utid from mt) and ts.state in ('R', 'R+') and ts.ts < f.m1 and ts.ts + ts.dur > f.m0), 0) / 1e6, 3) as main_runnable_ms,
  round(coalesce((select sum(min(ts.ts + ts.dur, f.r1) - max(ts.ts, f.r0)) from thread_state ts
     where ts.utid in (select utid from rt) and ts.state in ('R', 'R+') and ts.ts < f.r1 and ts.ts + ts.dur > f.r0), 0) / 1e6, 3) as rt_runnable_ms,
  round(coalesce((select sum(min(ts.ts + ts.dur, f.m1) - max(ts.ts, f.m0)) from thread_state ts
     where ts.utid in (select utid from mt) and ts.state in ('S', 'D', 'DK') and ts.ts < f.m1 and ts.ts + ts.dur > f.m0), 0) / 1e6, 3) as main_blocked_ms,
  (select cpu from mcd where mcd.vsync = f.vsync) as main_cpu,
  (select cpu from rcd where rcd.vsync = f.vsync) as rt_cpu,
  round(coalesce((select sum(min(sc.ts + sc.dur, f.r1) - max(sc.ts, f.m0)) from sched sc
     where sc.utid in (select utid from hd) and sc.ts < f.r1 and sc.ts + sc.dur > f.m0), 0) / 1e6, 3) as gc_running_ms,
  round(coalesce((select sum(s.dur) from slice s join thread_track tt on s.track_id = tt.id
     where tt.utid in (select utid from mt) and s.name = 'postAndWait' and s.ts >= f.m0 and s.ts < f.m1), 0) / 1e6, 3) as post_and_wait_ms,
  round(coalesce((select sum(s.dur) from slice s join thread_track tt on s.track_id = tt.id
     where tt.utid in (select utid from mt) and s.name like 'binder transaction' and s.ts >= f.m0 and s.ts < f.m1), 0) / 1e6, 3) as binder_ms,
  round(coalesce((select sum(s.dur) from slice s join thread_track tt on s.track_id = tt.id
     where tt.utid in (select utid from rt) and s.name in ('dequeueBuffer', 'queueBuffer')
       and coalesce((select p.name from slice p where p.id = s.parent_id), '') not in ('dequeueBuffer', 'queueBuffer')
       and s.ts >= f.r0 and s.ts < f.r1), 0) / 1e6, 3) as buffer_ms,
  (select count(*) from slice s join thread_track tt on s.track_id = tt.id
     where tt.utid in (select utid from rt union select utid from mt)
       and (s.name like '%hader%' or s.name like '%ompile%' or s.name like '%ipeline%' or s.name like 'Create%Program%')
       and s.ts >= f.m0 and s.ts < f.r1) as shader_slices,
  (select a.jank_type from actual_frame_timeline_slice a where a.name = f.vsync and a.upid = (select upid from app) limit 1) as jank_type
from f order by f.m0;
