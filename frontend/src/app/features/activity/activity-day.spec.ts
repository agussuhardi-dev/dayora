import { activityDay } from './activity-day';

it('preserves separate visits while accounting for simultaneous and unrecorded time once', () => {
  const at = (hour: string) => '2026-12-05T' + hour + ':00Z';
  const span = (kind:string,key:string,from:string,to:string,device='Mac') =>
    ({kind,key,label:key,from:at(from),to:at(to),device});
  const data = activityDay({
    startsAt:at('00:00'), endsAt:'2026-12-06T00:00:00Z', elapsedUntil:at('20:00'),
    dayMillis:86400000,screenMillis:0,manualMillis:0,timerMillis:0,unknownMillis:0,remainingMillis:0,gaps:[],
    details:[
      span('DOMAIN','YouTube','09:00','10:00'),span('DOMAIN','YouTube','09:20','09:30','Phone'),
      span('APP','Editor','09:45','10:15','Phone'),span('DOMAIN','YouTube','18:00','18:30'),
    ],
  })!;
  const minutes = new Map(data.groups.map(group=>[group.key,group.millis/60000]));
  expect(data.rows.filter(row=>row.key==='YouTube')).toHaveLength(3);
  expect(minutes.get('DOMAIN:YouTube')).toBe(75);
  expect(minutes.get('APP:Editor')).toBe(15);
  expect(minutes.get('OVERLAP:OVERLAP')).toBe(15);
  expect(minutes.get('UNKNOWN:UNKNOWN')).toBe(1095);
  expect(minutes.get('REMAINING:REMAINING')).toBe(240);
  expect(data.groups.reduce((sum,group)=>sum+group.millis,0)).toBe(86400000);
});
