import { PercentPipe } from '@angular/common';
import { Component, computed, effect, inject, input, linkedSignal, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { analyticsDateInZone, formatAnalyticsDuration } from '../analytics-time';
import { ActivityApi, ActivityCoverage } from './activity.api';
import { activityDay, intervalKey } from './activity-day';

const activityTypes: Record<string, {label:string; icon:string}> = {
  FOCUS: {label:'Focus',icon:'center_focus_strong'},
  HABIT: {label:'Habit',icon:'repeat'},
  APP: {label:'App',icon:'apps'},
  DOMAIN: {label:'Website',icon:'language'},
  FEATURE: {label:'App feature',icon:'play_circle'},
  MANUAL: {label:'Manual',icon:'edit_calendar'},
  UNKNOWN: {label:'No records',icon:'hourglass_empty'},
  REMAINING: {label:'Upcoming',icon:'schedule'},
};

@Component({
  selector: 'app-activity-coverage',
  imports: [MatButtonModule, MatIconModule, MatProgressBarModule, PercentPipe],
  template: `
    <section class="feature-panel" aria-labelledby="activity-coverage-heading">
      <header>
        <h2 id="activity-coverage-heading">How the day was spent</h2>
        <label>Day <input type="date" [value]="day()" [max]="today()" (change)="selectDay($event)"></label>
      </header>
      <p class="scope">All devices · {{timezone()}}</p>
      @if (loading()) {
        <mat-progress-bar mode="indeterminate" aria-label="Loading daily activity" />
      } @else if (detailed() && detail(); as dayDetail) {
        <section class="day-card">
        <h3><mat-icon aria-hidden="true">view_timeline</mat-icon>Daily timeline</h3>
        <div class="coverage-bar" aria-hidden="true">
          @for (segment of dayDetail.segments; track segment.from) {
            <span [style.background]="colors().get(segment.key)"
              [style.opacity]="!selected() || segment.key===selected() || segment.active.includes(selected()) ? 1 : .25"
              [style.width.%]="100 * (segment.to-segment.from) / (dayDetail.end-dayDetail.start)"></span>
          }
        </div>
        @if(selected()){
          <button mat-button type="button" (click)="select('')">Show all intervals</button>
        }
        <div class="timeline-table">
          <table>
            <thead><tr><th scope="col">Time</th><th scope="col">Activity</th><th scope="col">Device</th><th scope="col">Duration</th><th scope="col">Share of day</th></tr></thead>
            <tbody>
            @for(row of visibleRows().slice(0, gapLimit()); track $index){
              @let type = activityTypes[row.kind];
              <tr [attr.data-kind]="row.kind"><td>{{time(row.from)}} – {{time(row.to)}}</td>
                <td><div class="activity-label"><span>{{row.pageTitle || row.label}}</span>
                  @if(row.pageTitle){<small class="activity-domain">{{row.label}}</small>}
                  @if(type){
                    <span class="kind-label"><mat-icon aria-hidden="true">{{type.icon}}</mat-icon>
                      {{row.mode==='POMODORO' ? 'Pomodoro' : row.mode==='NORMAL' ? 'Count Up' : type.label}}
                    </span>
                  }
                </div></td><td>{{row.device || '–'}}</td>
                <td>{{duration(row.millis)}}</td><td>{{row.millis / (dayDetail.end-dayDetail.start) | percent:'1.0-2'}}</td></tr>
            }
            </tbody>
          </table>
        </div>
        @if(gapLimit()<visibleRows().length){
          <button mat-button type="button" (click)="gapLimit.update(nextGapLimit)">Show more intervals</button>
        }
        </section>
        <section class="day-card">
          <h3><mat-icon aria-hidden="true">donut_large</mat-icon>Time by activity</h3>
          <div class="totals-layout">
            <div class="donut" [style.background]="donut()" aria-hidden="true"></div>
            <ul class="group-list">
              @for(group of dayDetail.groups; track group.key){
                <li><button mat-button type="button" [attr.aria-pressed]="selected()===group.key"
                  (click)="select(selected()===group.key ? '' : group.key)">
                  <i [style.background]="group.color" aria-hidden="true"></i>
                  {{group.label}} · {{duration(group.millis)}} · {{group.millis / (dayDetail.end-dayDetail.start) | percent:'1.0-2'}}
                  @if(group.timerMillis && group.timerMillis > group.millis){
                    <small>({{duration(group.timerMillis)}} including overlap)</small>
                  }
                </button></li>
              }
            </ul>
          </div>
          <p class="scope">Distinct activities that overlap share the Simultaneous activity slice. The timeline shows each interval.</p>
        </section>
      } @else if (coverage(); as data) {
        <div class="coverage-bar" aria-hidden="true">
          @for (part of parts(); track part.label) {
            <span [class]="part.className" [style.width.%]="100 * part.millis / data.dayMillis"></span>
          }
        </div>
        <dl class="coverage-values">
          @for (part of parts(); track part.label) {
            <div [attr.data-kind]="part.kind"><dt><mat-icon aria-hidden="true">{{part.icon}}</mat-icon>{{part.label}}</dt>
              <dd>{{duration(part.millis)}}</dd></div>
          }
        </dl>
        @if (data.gaps.length) {
          <details>
            <summary>Unaccounted intervals ({{data.gaps.length}})</summary>
            <ul>
              @for (gap of data.gaps.slice(0, gapLimit()); track gap.from) {
                <li><time [attr.datetime]="gap.from">{{clock().format(gap.fromDate)}}</time>
                  – <time [attr.datetime]="gap.to">{{clock().format(gap.toDate)}}</time></li>
              }
            </ul>
            @if (gapLimit() < data.gaps.length) {
              <button mat-button type="button" (click)="gapLimit.update(nextGapLimit)">Show more intervals</button>
            }
          </details>
        }
      } @else {
        <p role="alert">Could not load daily activity. <button mat-button type="button" (click)="refresh()">Retry</button></p>
      }
    </section>
  `,
  styles: `
    :host { display:block; margin-block:16px; }
    header { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:8px; }
    header h2 { margin:0; font-size:1.12rem; }
    header input { font:inherit; color:inherit; background:var(--dayora-hover); border:1px solid var(--feature-border); border-radius:6px; padding:4px 7px; }
    .scope { margin:5px 0 12px; color:var(--dayora-muted); }
    .coverage-bar { display:flex; height:14px; overflow:hidden; border-radius:8px; background:var(--dayora-hover); }
    .screen { background:var(--dayora-primary); }
    .timer { background:#7862b5; }
    .manual { background:#008873; }
    .unknown { background:#806e5f; }
    .remaining { background:#bcbcc9; }
    .coverage-values { display:flex; flex-wrap:wrap; gap:12px 24px; }
    .coverage-values div { display:grid; flex:1 1 145px; gap:5px; padding:10px 12px; border-radius:10px; }
    dt { display:flex; align-items:center; gap:6px; }
    dd { margin:0; font-weight:700; font-variant-numeric:tabular-nums; }
    details summary { cursor:pointer; }
    details ul { max-height:15rem; overflow:auto; padding-inline-start:1.3rem; }
    .timeline-table { overflow:auto; margin-block:12px; }
    table { width:100%; border-collapse:collapse; }
    th,td { padding:8px 10px; border-bottom:1px solid var(--feature-border); text-align:start; }
    td:first-child { white-space:nowrap; }
    td:nth-last-child(-n+2) { white-space:nowrap; font-variant-numeric:tabular-nums; }
    [data-kind] { --kind-accent:var(--dayora-primary); background:color-mix(in srgb,var(--kind-accent) 11%,transparent); }
    [data-kind="FOCUS"] { --kind-accent:light-dark(#6545ad,#bfabff); }
    [data-kind="HABIT"] { --kind-accent:light-dark(#137858,#76d7b0); }
    [data-kind="DOMAIN"] { --kind-accent:light-dark(#226ca7,#8acaff); }
    [data-kind="MANUAL"] { --kind-accent:light-dark(#875a13,#efc283); }
    [data-kind="UNKNOWN"] { --kind-accent:light-dark(#746047,#dac5a7); }
    [data-kind="REMAINING"] { --kind-accent:var(--dayora-muted); }
    tr[data-kind] td:first-child { border-inline-start:3px solid var(--kind-accent); }
    .activity-label { display:flex; align-items:center; flex-wrap:wrap; gap:5px 10px; min-width:11rem; }
    .activity-label > span:first-child { font-weight:600; overflow-wrap:anywhere; }
    .activity-domain { color:var(--dayora-muted); overflow-wrap:anywhere; }
    .kind-label { display:inline-flex; align-items:center; gap:4px; padding:2px 6px; border:1px solid color-mix(in srgb,var(--kind-accent) 28%,transparent);
      border-radius:6px; color:var(--kind-accent); white-space:nowrap; font-size:.75rem; }
    .kind-label mat-icon, dt mat-icon { width:16px; height:16px; font-size:16px; color:var(--kind-accent); }
    .day-card { margin-block:12px; padding:12px; border:1px solid var(--feature-border); border-radius:12px; }
    .day-card h3 { display:flex; align-items:center; gap:8px; margin-top:0; }
    .day-card h3 mat-icon { color:var(--dayora-primary); }
    .totals-layout { display:flex; flex-wrap:wrap; align-items:center; gap:20px; }
    .donut { width:150px; aspect-ratio:1; border-radius:50%; mask:radial-gradient(transparent 51%,black 52%); }
    .group-list { margin:0; padding:0; list-style:none; max-height:20rem; overflow:auto; }
    .group-list i { display:inline-block; width:9px; height:9px; border-radius:50%; margin-inline-end:4px; }
  `,
})
export class ActivityCoverageComponent {
  readonly activityTypes = activityTypes;
  private readonly api = inject(ActivityApi);
  readonly date = input.required<string>();
  readonly timezone = input.required<string>();
  readonly detailed = input(false);
  readonly day = linkedSignal(() => this.date());
  readonly today = computed(() => analyticsDateInZone(this.timezone()));
  private readonly revision = signal(0);
  private readonly result = signal<ActivityCoverage | null>(null);
  readonly loading = signal(true);
  readonly gapLimit = linkedSignal({source: this.day, computation: () => 20});
  readonly nextGapLimit = (limit: number) => limit + 20;
  readonly selected = linkedSignal({source:this.day,computation:()=>''});
  readonly detail = computed(() => {
    const data = this.result();
    return data?.details ? activityDay(data) : null;
  });
  readonly colors = computed(() => new Map(this.detail()?.groups.map(group=>[group.key,group.color])));
  readonly visibleRows = computed(() => {
    const detail = this.detail();
    if (!detail) return [];
    const selected = this.selected();
    const overlaps = selected==='OVERLAP:OVERLAP' ? detail.segments.filter(segment=>segment.key===selected) : [];
    let cursor = 0;
    return detail.rows.flatMap(row=>{
      const from=Date.parse(row.from), to=Date.parse(row.to);
      while(cursor<overlaps.length && overlaps[cursor].to<=from) cursor++;
      return !selected || intervalKey(row)===selected || (cursor<overlaps.length && overlaps[cursor].from<to)
        ? [{...row,millis:to-from}] : [];
    });
  });
  readonly donut = computed(() => {
    const detail=this.detail();
    if(!detail)return '';
    const plotted=detail.groups.filter(group=>group.millis>0);
    const top=plotted.slice(0,8);
    const other=plotted.slice(8).reduce((sum,group)=>sum+group.millis,0);
    let offset=0;
    const stops=top.map(group=>{
      const from=offset;
      offset+=group.millis/(detail.end-detail.start)*100;
      return `${group.color} ${from}% ${offset}%`;
    });
    if(other)stops.push(`#92909d ${offset}% 100%`);
    return `conic-gradient(${stops.join(',')})`;
  });
  readonly clock = computed(() => new Intl.DateTimeFormat(undefined,
    {hour: '2-digit', minute: '2-digit', second: '2-digit', timeZone: this.timezone()}));
  readonly coverage = computed(() => {
    const data = this.result();
    return data && {...data, gaps: data.gaps.map(gap => ({...gap, fromDate: new Date(gap.from), toDate: new Date(gap.to)}))};
  });
  readonly parts = computed(() => {
    const data = this.result();
    if (!data) return [];
    return [
      {label: 'Screen activity', className: 'screen', kind:'APP', icon:'devices', millis: data.screenMillis},
      {label: 'Focus or habit outside screen time', className: 'timer', kind:'FOCUS', icon:'timer', millis: data.timerMillis},
      {label: 'Manual time', className: 'manual', kind:'MANUAL', icon:'edit_calendar', millis: data.manualMillis},
      {label: 'Past time without records', className: 'unknown', kind:'UNKNOWN', icon:'hourglass_empty', millis: data.unknownMillis},
      {label: 'Time still ahead', className: 'remaining', kind:'REMAINING', icon:'schedule', millis: data.remainingMillis},
    ].filter(part => part.millis > 0 || part.className === 'unknown');
  });

  constructor() {
    effect(onCleanup => {
      this.revision();
      this.loading.set(true);
      this.result.set(null);
      const request = (this.detailed()
        ? this.api.coverage(this.day(), this.timezone(), true)
        : this.api.coverage(this.day(), this.timezone())).subscribe({
        next: data => { this.result.set(data); this.loading.set(false); },
        error: () => this.loading.set(false),
      });
      onCleanup(() => request.unsubscribe());
    });
  }

  selectDay(event: Event) {
    const field = event.target as HTMLInputElement;
    if (field.value && field.validity.valid) this.day.set(field.value);
    else field.value = this.day();
  }

  duration(millis: number) {
    return formatAnalyticsDuration(millis / 1000);
  }

  time(value:string) { return this.clock().format(new Date(value)); }

  select(key:string) {
    this.selected.set(key);
    this.gapLimit.set(20);
  }

  refresh() {
    this.revision.update(revision => revision + 1);
  }
}
