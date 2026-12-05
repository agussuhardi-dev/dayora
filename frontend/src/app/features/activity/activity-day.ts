import { ActivityCoverage, ActivityDayInterval } from './activity.api';

export function intervalKey(row: ActivityDayInterval) {
  return row.kind + ':' + row.key;
}

export function intervalDevice(row: ActivityDayInterval) {
  return row.deviceId || row.device;
}

export function activityDay(data: ActivityCoverage) {
  const start = Date.parse(data.startsAt ?? '');
  const end = Date.parse(data.endsAt ?? '');
  const elapsed = Date.parse(data.elapsedUntil ?? '');
  if (!Number.isFinite(start) || end <= start || !Number.isFinite(end)) return null;
  const rows = [...(data.details ?? [])];
  if (elapsed < end) rows.push({
    kind: 'REMAINING', key: 'REMAINING', label: 'Time still ahead', device: null,
    from: new Date(elapsed).toISOString(), to: new Date(end).toISOString(),
  });
  const labels = new Map<string, string>();
  const devices = new Map<string, { label:string; millis:number }>();
  const changes = new Map<number, {key:string; device:string|null; delta:number}[]>([[start, []], [end, []]]);
  for (const row of rows) {
    const from = Math.max(start, Date.parse(row.from));
    const to = Math.min(end, Date.parse(row.to));
    if (!(to > from)) continue;
    const key = intervalKey(row);
    labels.set(key, row.label);
    const device = intervalDevice(row);
    if (device && !devices.has(device)) devices.set(device, {label:row.device ?? device, millis:0});
    for (const [time, delta] of [[from, 1], [to, -1]]) {
      const entries = changes.get(time) ?? [];
      entries.push({key, device, delta});
      changes.set(time, entries);
    }
  }
  const unknown = 'UNKNOWN:UNKNOWN', overlap = 'OVERLAP:OVERLAP';
  if (!labels.has(unknown)) labels.set(unknown, 'Past time without records');
  labels.set(overlap, 'Simultaneous activity');
  const active = new Map<string, number>();
  const totals = new Map<string, number>();
  const recordedTotals = new Map<string, number>();
  const activeDevices = new Map<string, number>();
  const segments: {from:number; to:number; key:string; active:string[]}[] = [];
  let previous = start;
  for (const time of [...changes.keys()].sort((a,b)=>a-b)) {
    if (time > previous) {
      const keys = [...active.keys()];
      const key = keys.length > 1 || activeDevices.size > 1 ? overlap : keys[0] ?? unknown;
      totals.set(key, (totals.get(key) ?? 0) + time - previous);
      for (const activeKey of keys) {
        recordedTotals.set(activeKey, (recordedTotals.get(activeKey) ?? 0) + time - previous);
      }
      for (const device of activeDevices.keys()) devices.get(device)!.millis += time - previous;
      segments.push({from:previous, to:time, key, active:keys});
    }
    for (const {key,device,delta} of changes.get(time)!) {
      const count = (active.get(key) ?? 0) + delta;
      if (count) active.set(key,count);
      else active.delete(key);
      if (device) {
        const deviceCount = (activeDevices.get(device) ?? 0) + delta;
        if (deviceCount) activeDevices.set(device, deviceCount);
        else activeDevices.delete(device);
      }
    }
    previous = time;
  }
  const colors = ['#7559cb','#268779','#a26228','#a35179','#4079ad','#587648'];
  const typeColors: Record<string,string> = {
    FOCUS:'#6545ad', HABIT:'#137858', MANUAL:'#875a13',
    UNKNOWN:'#806e5f', REMAINING:'#bcbcc9', OVERLAP:'#526075',
  };
  for (const key of recordedTotals.keys()) if (!totals.has(key)) totals.set(key, 0);
  const ranked = [...totals].sort((a,b)=>b[1]-a[1] || a[0].localeCompare(b[0]));
  const groups = ranked.map(([key,millis],index)=>({
    key,millis,label:labels.get(key) ?? key, recordedMillis:recordedTotals.get(key),
    color:typeColors[key.split(':',1)[0]] ?? colors[index%colors.length],
  }));
  const deviceUsage = [...devices].map(([id, device]) => ({id, ...device}))
    .sort((a,b) => b.millis-a.millis || a.label.localeCompare(b.label));
  return {start,end,rows,groups,segments,deviceUsage};
}
