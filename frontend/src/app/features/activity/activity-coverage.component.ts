import { NgTemplateOutlet, PercentPipe } from '@angular/common';
import { Component, TemplateRef, computed, effect, inject, input, linkedSignal, model, signal, untracked } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { analyticsDateInZone, formatAnalyticsDuration } from '../analytics-time';
import { ActivityApi, ActivityFilters, ActivityCoverage, loadActivityAppIcons } from './activity.api';
import { ActivityTargetIcon, ActivityTargetDisplay, activityAppIconTarget, activityTargetDisplay } from './activity-target-icon.component';
import { activityDay, intervalDevice, intervalKey } from './activity-day';

const activityTypes: Record<string, {label:string; icon:string}> = {
  FOCUS: {label:'Focus',icon:'center_focus_strong'},
  HABIT: {label:'Habit',icon:'repeat'},
  APP: {label:'App',icon:'apps'},
  DOMAIN: {label:'Website',icon:'language'},
  FEATURE: {label:'App feature',icon:'play_circle'},
  MANUAL: {label:'Manual',icon:'edit_calendar'},
  UNKNOWN: {label:'No records',icon:'hourglass_empty'},
  REMAINING: {label:'Upcoming',icon:'schedule'},
  OVERLAP: {label:'Simultaneous activity',icon:'devices'},
};

@Component({
  selector: 'app-activity-coverage',
  imports: [MatButtonModule, MatIconModule, MatProgressBarModule, NgTemplateOutlet, PercentPipe, ActivityTargetIcon],
  template: `
    <section class="feature-panel" aria-labelledby="activity-coverage-heading">
      <header>
        <h2 id="activity-coverage-heading">How the day was spent</h2>
        <label>Day <input type="date" [value]="day()" [max]="today()" (change)="selectDay($event)"></label>
      </header>
      <p class="scope">{{ scopeLabel() }} · {{timezone()}}</p>
      @if (scoped()) {<p class="scope">Device and category filters apply to screen activity. Focus, Habit, and manual time are account-wide.</p>}
      @if (daySummary(); as summary) {
        <dl class="day-summary" aria-label="Whole-day activity summary">
          @for (part of summary.parts; track part.kind) {
            <div [attr.data-kind]="part.kind">
              <dt>{{part.label}}</dt>
              <dd><strong>{{duration(part.millis)}}</strong>
                <span>{{part.millis / summary.dayMillis | percent:'1.0-2'}}</span>
              </dd>
            </div>
          }
        </dl>
      }
      @if (rangeRows() || (detailed() && detail())) {
        <section class="day-card">
          <div class="timeline-heading">
            <h3><mat-icon aria-hidden="true">view_timeline</mat-icon>Activity timeline</h3>
            <ng-container [ngTemplateOutlet]="timelineFilters()" />
            @if (rangeRows()) {
              <div class="timeline-modes" role="group" aria-label="Timeline period">
                <button mat-stroked-button type="button" [attr.aria-pressed]="!showRange()"
                  (click)="showRange.set(false)">Selected day</button>
                <button mat-stroked-button type="button" [attr.aria-pressed]="showRange()"
                  (click)="showRange.set(true)">Date range</button>
              </div>
            }
          </div>
          @if (!showRange() && detail(); as dayDetail) {
            <div class="coverage-bar" aria-hidden="true">
              @for (segment of dayDetail.segments; track segment.from) {
                <span [style.background]="colors().get(segment.key)"
                  [style.opacity]="!selected() || segment.key===selected() || segment.active.includes(selected()) ? 1 : .25"
                  [style.width.%]="100 * (segment.to-segment.from) / (dayDetail.end-dayDetail.start)"></span>
              }
            </div>
            @if (!timelineFilters() && dayDetail.deviceUsage.length > 1) {
              <div class="device-usage" aria-label="Daily screen time by device">
                @for (device of dayDetail.deviceUsage; track device.id) {
                  <button mat-stroked-button type="button" [attr.aria-pressed]="selectedDevice() === device.id"
                    (click)="selectDevice(device.id)">{{device.label}} · {{duration(device.millis)}}</button>
                }
              </div>
            }
            @if(selected() || selectedDevice()){
              <button mat-button type="button" (click)="showAllIntervals()">Show all intervals</button>
            }
          }
          @if (showRange() && rangeLabel()) {<p class="scope">{{rangeLabel()}}</p>}
          @if (showRange() || detail()) {
            <div class="timeline-table">
              <table>
                <thead><tr><th scope="col">Time</th><th scope="col">Activity</th><th scope="col">Device</th>
                  <th scope="col">Duration</th>@if (!showRange()) {<th scope="col">Share of day</th>}
                </tr></thead>
                <tbody>
                @if (showRange()) {
                  <ng-container [ngTemplateOutlet]="rangeRows()" />
                } @else if (detail(); as dayDetail) {
                  @for(row of visibleRows().slice(0, gapLimit()); track $index){
                    @let type = activityTypes[row.kind];
                    <tr [attr.data-kind]="row.kind"><td>{{time(row.from)}} – {{time(row.to)}}</td>
                      @let display = intervalDisplay(row.kind, row.key, row.application, row.mode);
                      <td><div class="interval-activity">
                        <app-activity-target-icon [image]="display.image" [alternateImage]="display.alternateImage"
                          [initials]="display.initials" [fallback]="display.icon" />
                        <div class="activity-label"><span>{{row.pageTitle || intervalLabel(row.kind, row.key, row.label)}}</span>
                        @if(row.kind==='APP'){<small class="activity-domain">{{row.key}}</small>}
                        @if(row.pageTitle){<small class="activity-domain">{{row.label}}</small>}
                        @if(type){
                          <span class="kind-label">
                            {{row.mode==='POMODORO' ? 'Pomodoro' : row.mode==='NORMAL' ? 'Count Up' : type.label}}
                          </span>
                        }
                      </div></div></td><td>{{row.device || '–'}}</td>
                      <td>{{duration(row.millis)}}</td><td>{{row.millis / (dayDetail.end-dayDetail.start) | percent:'1.0-2'}}</td></tr>
                  }
                }
                </tbody>
              </table>
            </div>
            @if (!showRange() && !visibleRows().length) {<p>No visible timeline entries for this day.</p>}
            @if (showRange()) {
              <ng-container [ngTemplateOutlet]="rangeFooter()" />
            } @else {
              @if(gapLimit()<visibleRows().length){
                <button mat-button type="button" (click)="gapLimit.update(nextGapLimit)">Show more intervals</button>
              }
            }
          }
        </section>
      }
      @if (loading()) {
        <mat-progress-bar mode="indeterminate" aria-label="Loading daily activity" />
      } @else if (detailed() && detail(); as dayDetail) {
        <section class="day-card">
          <h3><mat-icon aria-hidden="true">donut_large</mat-icon>Time by activity</h3>
          <div class="totals-layout">
            <div class="donut" [style.background]="donut()" aria-hidden="true"></div>
            <ul class="group-list">
              @for(group of dayDetail.groups; track group.key){
                <li><button mat-button type="button" [attr.aria-pressed]="selected()===group.key"
                  (click)="select(selected()===group.key ? '' : group.key)">
                  @let display = groupDisplay(group.key);
                  <i [style.background]="group.color" aria-hidden="true"></i>
                  <app-activity-target-icon [image]="display.image" [alternateImage]="display.alternateImage"
                    [initials]="display.initials" [fallback]="display.icon" />
                  {{group.label}} · {{duration(group.millis)}} · {{group.millis / (dayDetail.end-dayDetail.start) | percent:'1.0-2'}}
                  @if(group.recordedMillis && group.recordedMillis > group.millis){
                    <small>({{duration(group.recordedMillis)}} including overlap)</small>
                  }
                </button></li>
              }
            </ul>
          </div>
          <p class="scope">Overlapping apps or devices share one Simultaneous activity slice. The timeline lists each device separately.</p>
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
    .day-summary { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(100%,160px),1fr)); gap:8px; margin-block:12px; }
    .day-summary div { min-width:0; border:1px solid var(--feature-border); border-radius:10px; padding:10px; }
    .day-summary dd { display:flex; justify-content:space-between; align-items:baseline; flex-wrap:wrap; gap:4px 12px; margin-top:4px; }
    .day-summary dd span { color:var(--dayora-muted); font-weight:400; }
    .coverage-values { display:flex; flex-wrap:wrap; gap:12px 24px; }
    .coverage-values div { display:grid; flex:1 1 145px; gap:5px; padding:10px 12px; border-radius:10px; }
    dt { display:flex; align-items:center; gap:6px; }
    dd { margin:0; font-weight:700; font-variant-numeric:tabular-nums; }
    details summary { cursor:pointer; }
    details ul { max-height:15rem; overflow:auto; padding-inline-start:1.3rem; }
    .device-usage { display:flex; flex-wrap:wrap; gap:8px; margin-block:12px; }
    .device-usage button[aria-pressed="true"] { background:var(--dayora-hover); }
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
    .interval-activity { display:flex; align-items:center; gap:8px; }
    .activity-label { display:flex; align-items:center; flex-wrap:wrap; gap:5px 10px; min-width:11rem; }
    .activity-label > span:first-child { font-weight:600; overflow-wrap:anywhere; }
    .activity-domain { color:var(--dayora-muted); overflow-wrap:anywhere; }
    .kind-label { display:inline-flex; align-items:center; gap:4px; padding:2px 6px; border:1px solid color-mix(in srgb,var(--kind-accent) 28%,transparent);
      border-radius:6px; color:var(--kind-accent); white-space:nowrap; font-size:.75rem; }
    tr[data-kind="UNKNOWN"] {
      --kind-accent:light-dark(#8a4500,#ffd28a);
      background:light-dark(#fff0cd,#382818);
      color:light-dark(#3d240e,#ffedce);
    }
    tr[data-kind="UNKNOWN"] td { border-bottom-color:var(--kind-accent); }
    tr[data-kind="UNKNOWN"] td:first-child { border-inline-start-width:6px; }
    tr[data-kind="UNKNOWN"] .activity-label > span:first-child { font-weight:750; }
    tr[data-kind="UNKNOWN"] .kind-label {
      padding:3px 8px;
      background:var(--kind-accent);
      border-color:var(--kind-accent);
      color:light-dark(#fff,#301900);
      font-weight:700;
    }
    dt mat-icon { width:16px; height:16px; font-size:16px; color:var(--kind-accent); }
    .day-card { margin-block:12px; padding:12px; border:1px solid var(--feature-border); border-radius:12px; }
    .day-card h3 { display:flex; align-items:center; gap:8px; margin-top:0; }
    .timeline-heading,.timeline-modes { display:flex; flex-wrap:wrap; align-items:center; gap:8px; }
    .timeline-heading { justify-content:space-between; margin-bottom:12px; }
    .timeline-heading h3 { margin:0; }
    .timeline-modes button[aria-pressed="true"] { background:var(--dayora-hover); }
    .day-card h3 mat-icon { color:var(--dayora-primary); }
    .totals-layout { display:flex; flex-wrap:wrap; align-items:center; gap:20px; }
    .donut { width:150px; aspect-ratio:1; border-radius:50%; mask:radial-gradient(transparent 51%,black 52%); }
    .group-list { margin:0; padding:0; list-style:none; max-height:20rem; overflow:auto; }
    .group-list app-activity-target-icon { vertical-align:middle; margin-inline-end:4px; }
    .group-list i { display:inline-block; width:9px; height:9px; border-radius:50%; margin-inline-end:4px; }
  `,
})
export class ActivityCoverageComponent {
  readonly activityTypes = activityTypes;
  private readonly api = inject(ActivityApi);
  readonly date = input.required<string>();
  readonly timezone = input.required<string>();
  readonly detailed = input(false);
  readonly refreshKey = input(0);
  readonly rangeRows = input<TemplateRef<unknown> | null>(null);
  readonly rangeFooter = input<TemplateRef<unknown> | null>(null);
  readonly timelineFilters = input<TemplateRef<unknown> | null>(null);
  readonly showRange = model(false);
  readonly rangeLabel = input('');
  readonly hiddenApps = input<readonly string[]>([]);
  readonly filters = input<ActivityFilters>({});
  readonly scopeLabel = input('All devices');
  readonly scoped = computed(() => !!(this.filters().deviceId || this.filters().deviceGroupId || this.filters().category));
  private readonly unknownLabel = computed(() => this.scoped() ? 'Past time without matching records' : 'Past time without records');
  readonly day = linkedSignal(() => this.date());
  readonly today = computed(() => analyticsDateInZone(this.timezone()));
  private readonly revision = signal(0);
  private readonly result = signal<ActivityCoverage | null>(null);
  readonly loading = signal(true);
  readonly gapLimit = linkedSignal({source: this.day, computation: () => 20});
  readonly nextGapLimit = (limit: number) => limit + 20;
  private readonly selectionScope = computed(() => ({ day:this.day(), ...this.filters() }));
  readonly selected = linkedSignal({source:this.selectionScope,computation:()=>''});
  readonly selectedDevice = linkedSignal({source:this.selectionScope,computation:()=>''});
  readonly detail = computed(() => {
    const data = this.result();
    return data?.details ? activityDay({
      ...data,
      details: data.details.map(row => row.kind === 'UNKNOWN' ? {...row, label: this.unknownLabel()} : row),
    }) : null;
  });
  readonly colors = computed(() => new Map(this.detail()?.groups.map(group=>[group.key,group.color])));
  readonly visibleRows = computed(() => {
    const detail = this.detail();
    if (!detail) return [];
    const selected = this.selected();
    const device = this.selectedDevice();
    const hidden = new Set(this.hiddenApps());
    const overlaps = selected==='OVERLAP:OVERLAP' ? detail.segments.filter(segment=>segment.key===selected) : [];
    let cursor = 0;
    const chronological = detail.rows.flatMap(row=>{
      if ((device && intervalDevice(row) !== device) ||
          (row.kind === 'APP' && hidden.has(row.key)) || (row.application && hidden.has(row.application))) return [];
      const from=Date.parse(row.from), to=Date.parse(row.to);
      while(cursor<overlaps.length && overlaps[cursor].to<=from) cursor++;
      return !selected || intervalKey(row)===selected || (cursor<overlaps.length && overlaps[cursor].from<to)
        ? [{...row,millis:to-from}] : [];
    }).sort((a,b)=>Date.parse(a.from)-Date.parse(b.from)
      || Date.parse(a.to)-Date.parse(b.to)
      || (a.deviceId ?? '').localeCompare(b.deviceId ?? '')
      || a.key.localeCompare(b.key));
    const merged = chronological.reduce<typeof chronological>((result,row)=>{
      const previous=result.at(-1);
      if (previous && previous.to===row.from && intervalKey(previous)===intervalKey(row)
        && intervalDevice(previous)===intervalDevice(row) && previous.application===row.application
        && previous.mode===row.mode && previous.pageTitle===row.pageTitle) {
        result[result.length-1]={...previous,to:row.to,millis:previous.millis+row.millis};
      } else result.push(row);
      return result;
    },[]);
    return merged.reverse();
  });
  private readonly appIcons = signal(new Map<string, string>());
  private readonly iconKeys = computed(() => {
    const keys = new Set<string>();
    for (const group of this.detail()?.groups ?? []) {
      const separator = group.key.indexOf(':');
      const key = activityAppIconTarget(group.key.slice(0, separator), group.key.slice(separator + 1));
      if (key) keys.add(key);
    }
    return [...keys].sort().join(',');
  });

  intervalDisplay(kind: string, target: string, application?: string | null, mode?: string | null): ActivityTargetDisplay {
    if (kind === 'FOCUS' && mode) return {label:'Focus', icon:mode === 'POMODORO' ? 'timer' : 'av_timer'};
    if (kind !== 'APP' && kind !== 'DOMAIN' && kind !== 'FEATURE' && kind !== 'ACTIVITY') {
      return {label:activityTypes[kind]?.label ?? target, icon:activityTypes[kind]?.icon ?? 'schedule'};
    }
    const key = activityAppIconTarget(kind, target);
    return activityTargetDisplay(kind, target, application, key ? this.appIcons().get(key) : undefined);
  }

  intervalLabel(kind: string, target: string, label: string): string {
    if (kind !== 'APP') return label;
    if (label === target || label.toLowerCase() === 'dayora.') {
      return activityTargetDisplay('APP', target).label;
    }
    return label;
  }

  groupDisplay(key: string) {
    const separator = key.indexOf(':');
    return this.intervalDisplay(key.slice(0, separator), key.slice(separator + 1));
  }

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
  readonly daySummary = computed(() => {
    const data = this.result();
    if (!data || data.dayMillis <= 0) return null;
    return {
      dayMillis: data.dayMillis,
      parts: [
        {kind:'APP', label:'Recorded time', millis:data.screenMillis + data.timerMillis + data.manualMillis},
        {kind:'UNKNOWN', label:this.unknownLabel(), millis:data.unknownMillis},
        {kind:'REMAINING', label:'Time still ahead', millis:data.remainingMillis},
      ],
    };
  });
  readonly parts = computed(() => {
    const data = this.result();
    if (!data) return [];
    return [
      {label: 'Screen activity', className: 'screen', kind:'APP', icon:'devices', millis: data.screenMillis},
      {label: 'Focus or habit outside screen time', className: 'timer', kind:'FOCUS', icon:'timer', millis: data.timerMillis},
      {label: 'Manual time', className: 'manual', kind:'MANUAL', icon:'edit_calendar', millis: data.manualMillis},
      {label: this.unknownLabel(), className: 'unknown', kind:'UNKNOWN', icon:'hourglass_empty', millis: data.unknownMillis},
      {label: 'Time still ahead', className: 'remaining', kind:'REMAINING', icon:'schedule', millis: data.remainingMillis},
    ].filter(part => part.millis > 0 || part.className === 'unknown');
  });

  constructor() {
    effect(onCleanup => {
      const keys = this.iconKeys();
      const request = loadActivityAppIcons(this.api, keys ? keys.split(',') : [])
        .subscribe(icons => this.appIcons.set(icons));
      onCleanup(() => request.unsubscribe());
    });
    let lastScope = '';
    effect(onCleanup => {
      this.revision();
      this.refreshKey();
      const day = this.day(), timezone = this.timezone(), detailed = this.detailed(), filters = this.filters();
      const scope = JSON.stringify([day, timezone, detailed, filters]);
      if (lastScope !== scope || !untracked(this.result)) {
        this.loading.set(true);
        this.result.set(null);
      }
      lastScope = scope;
      const request = this.api.coverage(day, timezone, detailed, filters).subscribe({
        next: data => { this.result.set(data); this.loading.set(false); },
        error: () => this.loading.set(false),
      });
      onCleanup(() => request.unsubscribe());
    });
  }

  selectDay(event: Event) {
    const field = event.target as HTMLInputElement;
    if (field.value && field.validity.valid) {
      this.showRange.set(false);
      this.day.set(field.value);
    } else {
      field.value = this.day();
    }
  }

  duration(millis: number) {
    return formatAnalyticsDuration(millis / 1000);
  }

  time(value:string) { return this.clock().format(new Date(value)); }

  selectDevice(id: string) {
    this.selected.set('');
    this.selectedDevice.update(current => current === id ? '' : id);
    this.gapLimit.set(20);
  }

  showAllIntervals() {
    this.selected.set('');
    this.selectedDevice.set('');
    this.gapLimit.set(20);
  }

  select(key:string) {
    this.showRange.set(false);
    this.selectedDevice.set('');
    this.selected.set(key);
    this.gapLimit.set(20);
  }

  refresh() {
    this.revision.update(revision => revision + 1);
  }
}
