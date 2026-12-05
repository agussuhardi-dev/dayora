import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { InvalidationService } from '../invalidation.service';
import { Component, computed, effect, inject, signal, untracked } from '@angular/core';
import { firstValueFrom, forkJoin } from 'rxjs';
import { RouterLink } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatNativeDateModule } from '@angular/material/core';
import { MatDatepickerModule } from '@angular/material/datepicker';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatSelectModule } from '@angular/material/select';
import { MatInputModule } from '@angular/material/input';
import { MatIconModule } from '@angular/material/icon';
import { MatPaginatorModule, PageEvent } from '@angular/material/paginator';
import { Api, AnalyticsDay, AnalyticsSummary } from '../api';
import { WorkspaceService } from '../workspace.service';
import { AnalyticsTimePie } from './analytics-time-pie.component';
import { activityCategories, ActivityApi, ActivityCategory, ActivityDevice, ActivityFilters } from './activity/activity.api';
import { ActivityCoverageComponent } from './activity/activity-coverage.component';
import { analyticsTimeByCategory, analyticsTimeCategories, formatAnalyticsDuration } from './analytics-time';

interface MetricCard {
  label: string;
  icon: string;
  tone: string;
  value: number;
  duration?: boolean;
  detail?: string;
  account?: boolean;
}

@Component({
  selector:'app-analytics',imports:[RouterLink, FormsModule, MatButtonModule, MatNativeDateModule, MatDatepickerModule, MatFormFieldModule, MatInputModule, MatIconModule, MatSelectModule, MatPaginatorModule, AnalyticsTimePie, ActivityCoverageComponent],
  template:`<section class="workspace-feature">
    <header class="feature-heading dayora-hero" data-hero="desk">
      <div><h1>Analytics</h1></div>
      <a mat-stroked-button routerLink="/time-entries"><mat-icon>schedule</mat-icon>Time entries</a>
    </header>
    <div class="report-presets">
      <button mat-stroked-button type="button" (click)="setRange(1)">Current day</button>
      <button mat-stroked-button type="button" (click)="setRange(7)">Last 7 days</button>
      <button mat-button type="button" (click)="clearActivityFilters()" [disabled]="!device && !category">Clear activity filters</button>
      <a mat-button routerLink="/activity">Activity &amp; privacy</a>
    </div>
    <form class="dayora-form-row feature-panel" (ngSubmit)="refresh()">
      <mat-form-field appearance="outline" subscriptSizing="dynamic">
        <mat-label>From</mat-label>
        <input matInput [matDatepicker]="fromPicker" name="from" [(ngModel)]="from" required>
        <mat-datepicker-toggle matIconSuffix [for]="fromPicker" aria-label="Open start date calendar"></mat-datepicker-toggle>
        <mat-datepicker #fromPicker></mat-datepicker>
      </mat-form-field>
      <mat-form-field appearance="outline" subscriptSizing="dynamic">
        <mat-label>To</mat-label>
        <input matInput [matDatepicker]="toPicker" name="to" [(ngModel)]="to" required>
        <mat-datepicker-toggle matIconSuffix [for]="toPicker" aria-label="Open end date calendar"></mat-datepicker-toggle>
        <mat-datepicker #toPicker></mat-datepicker>
      </mat-form-field>
      <mat-form-field appearance="outline" subscriptSizing="dynamic">
        <mat-label>Timezone</mat-label>
        <input matInput name="timezone" [(ngModel)]="timezone" required>
      </mat-form-field>
      <mat-form-field appearance="outline" subscriptSizing="dynamic">
        <mat-label>Device</mat-label>
        <mat-select name="device" [(ngModel)]="device">
          <mat-option value="">All devices</mat-option>
          @for (item of devices(); track item.id) {<mat-option [value]="item.id">{{item.name}} · {{item.platform}}</mat-option>}
        </mat-select>
      </mat-form-field>
      <mat-form-field appearance="outline" subscriptSizing="dynamic">
        <mat-label>Category</mat-label>
        <mat-select name="category" [(ngModel)]="category">
          <mat-option value="">All categories</mat-option>
          @for (item of categories; track item) {<mat-option [value]="item">{{item}}</mat-option>}
        </mat-select>
      </mat-form-field>
      <button mat-flat-button type="submit" [disabled]="loading() || !workspace.selectedId()">Show report</button>
    </form>
    @if(devicesUnavailable()){<p role="status">Could not load devices.
      <button mat-button type="button" (click)="loadDevices()">Retry</button>
    </p>}
    @if(activityScope(); as scope){<p class="report-scope">Device activity · {{scope}}</p>}
    @if(error()){<p role="alert">{{error()}}</p>}
    @if(loading()){<p role="status">Loading analytics…</p>}
    @else if(summary();as data){
      <dl class="metrics dayora-reveal">
        @for(card of metricCards(data); track card.label){
          <div class="feature-panel metric-card" [attr.data-tone]="card.tone">
            <dt>
              <span class="metric-icon"><mat-icon aria-hidden="true">{{card.icon}}</mat-icon></span>
              <span><span class="metric-label">{{card.label}}</span>@if(card.account){<small>Account</small>}</span>
            </dt>
            <dd>
              <div class="metric-value">
                @if(card.duration){
                  @for(part of duration(card.value).split(' '); track part){
                    <span class="duration-part">{{part.slice(0,-1)}}<span class="duration-unit">{{part.slice(-1)}}</span></span>
                  }
                } @else { <span>{{card.value}}</span> }
              </div>
              @if(card.detail){<small>{{card.detail}}</small>}
            </dd>
          </div>
        }
      </dl>
    }
    @if(appliedReport(); as report){
      <app-activity-coverage [date]="report.end" [timezone]="report.timezone" [detailed]="true" [filters]="report.filters" [scopeLabel]="activityScope() || 'All devices'" />
      <app-analytics-time-pie [report]="report" />
    }
    @if(summary()){
      <section class="feature-panel activity dayora-reveal" aria-labelledby="activity-chart-title">
        <h2 id="activity-chart-title">Activity trends</h2>
        @if (hasActivityTime()) {
          <div class="legend">
            @for(category of timeCategories; track category.id){
              <span><i [attr.data-tone]="category.id"></i>{{category.label}}</span>
            }
          </div>
          <div class="chart" aria-hidden="true">
            @for(bucket of chart();track bucket.start){
              <div class="column" [title]="bucket.label">
                @for(series of bucket.series; track series.id){
                  <div class="chart-bar" [attr.data-tone]="series.id" [style.height.%]="100 * series.seconds / chartMax()"></div>
                }
              </div>
            }
          </div>
          <div class="chart-dates"><span>{{daily()[0]?.date}}</span><span>{{daily().at(-1)?.date}}</span></div>
        } @else { <div class="feature-empty"><mat-icon>bar_chart</mat-icon><p>No activity time in this period.</p></div> }
      </section>
      <div class="report feature-panel" tabindex="0" aria-label="Daily activity table"><table><caption>Daily activity</caption>
        <thead><tr><th scope="col">Date</th>
          @for(category of timeCategories; track category.id){
            <th scope="col">{{category.label}} @if(category.account){<small>Account</small>}</th>
          }
          <th scope="col">Completed Focus sessions</th><th scope="col">Tasks done</th><th scope="col">Habit check-ins <small>Account</small></th></tr></thead>
        <tbody>@for(day of visibleDays();track day.date){
          @let seconds = timeByCategory(day);
          <tr><th scope="row">{{day.date}}</th>
            @for(category of timeCategories; track category.id){<td>{{duration(seconds[category.id])}}</td>}
            <td>{{day.completedSessions}}</td><td>{{day.completedTasks}}</td><td>{{day.completedHabits}}</td></tr>
        }</tbody>
      </table></div>
      <mat-paginator aria-label="Daily activity pagination" [length]="daily().length"
        [pageIndex]="pageIndex()" [pageSize]="pageSize()" [pageSizeOptions]="[10, 25, 50]"
        (page)="changePage($event)"></mat-paginator>
    }
  </section>`,
  styles:[`
    .report-presets{display:flex;flex-wrap:wrap;align-items:center;gap:8px;margin-bottom:12px}
    .report-scope{color:var(--dayora-muted)}
    .metrics{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(175px,100%),1fr));gap:12px;margin:18px 0}
    .metrics .metric-card{min-width:0;display:flex;flex-direction:column;gap:16px;padding:16px;
      background:linear-gradient(150deg,color-mix(in srgb,var(--metric-accent) 10%,var(--dayora-solid)),var(--dayora-solid))}
    [data-tone="usage"]{--metric-accent:light-dark(#4079ad,#91bfea)}
    [data-tone="focus"]{--metric-accent:var(--dayora-primary)}
    [data-tone="break"]{--metric-accent:light-dark(#af6c36,#ebaf80)}
    [data-tone="habit"]{--metric-accent:light-dark(#ad5988,#eba5cf)}
    [data-tone="manual"]{--metric-accent:light-dark(#27887d,#7cd4c6)}
    .metric-card[data-tone="tasks"]{--metric-accent:light-dark(#426ba1,#a6cafa)}
    .metric-card[data-tone="habits"]{--metric-accent:light-dark(#97541f,#ffc693)}
    .metrics dt{display:flex;align-items:center;gap:9px;min-height:39px;color:var(--dayora-text)}
    .metric-icon{display:grid;place-items:center;flex:none;width:36px;height:36px;border-radius:12px;
      background:color-mix(in srgb,var(--metric-accent) 14%,transparent);color:var(--metric-accent)}
    .metric-icon mat-icon{font-size:20px;width:20px;height:20px}
    .metric-label{font-weight:650;line-height:1.2}
    .metrics dd{margin:0}
    .metric-value{display:flex;align-items:baseline;flex-wrap:wrap;gap:4px 8px;font-weight:750;
      font-size:clamp(1.3rem,2.15vw,1.85rem);line-height:1.15;font-variant-numeric:tabular-nums}
    .duration-part{white-space:nowrap}
    .duration-unit{font-size:.65em;color:var(--dayora-muted);margin-inline-start:2px}
    .metrics small{display:block;margin-top:3px;color:var(--dayora-muted)}
    .chart-dates,.legend,.legend span{color:var(--dayora-muted)}
    .legend,.legend span{display:flex;align-items:center;gap:7px}.activity{margin-bottom:16px}
    .legend{flex-wrap:wrap;gap:8px 16px}
    .legend i{width:10px;height:10px;border-radius:3px}
    .legend i,.chart-bar{background:var(--metric-accent)}
    .chart{display:flex;gap:clamp(3px,.7vw,9px);align-items:end;height:146px;margin-top:14px;border-bottom:1px solid var(--feature-border);
      background:repeating-linear-gradient(to top,transparent 0 35px,var(--feature-border) 35px 36px)}
    .column{flex:1;min-width:0;display:flex;align-items:end;gap:1px;height:100%}
    .chart-bar{flex:1;min-width:0;border-radius:3px 3px 0 0}
    .chart-dates{display:flex;justify-content:space-between;margin-top:6px;font-size:.8rem}
    .report{overflow:auto}table{width:100%;text-align:left;border-collapse:collapse;white-space:nowrap}
    caption{text-align:left;font-weight:700;font-size:1.1rem;margin:0 0 10px}
    td,th{padding:10px;border-bottom:1px solid var(--feature-border)}
    thead th{color:var(--dayora-muted);font-size:.8rem}
    thead small{display:block;font-weight:400}
  `]
})
export class AnalyticsPage {
  private readonly today = new Date();
  from:Date|null=new Date(this.today.getFullYear(),this.today.getMonth(),this.today.getDate()-29);
  to:Date|null=this.today;
  timezone=Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
  private readonly activityApi = inject(ActivityApi);
  readonly categories = activityCategories;
  readonly devices = signal<ActivityDevice[]>([]);
  readonly devicesUnavailable = signal(false);
  device = '';
  category: ActivityCategory | '' = '';
  daily=signal<AnalyticsDay[]>([]);
  newestFirst=computed(()=>[...this.daily()].sort((a,b)=>b.date.localeCompare(a.date)));
  pageIndex=signal(0);
  pageSize=signal(10);
  visibleDays=computed(()=>{
    const start=this.pageIndex()*this.pageSize();
    return this.newestFirst().slice(start,start+this.pageSize());
  });
  readonly timeCategories = analyticsTimeCategories;
  readonly timeByCategory = analyticsTimeByCategory;
  readonly chart = computed(() => {
    const days = this.daily();
    const size = Math.max(1, Math.ceil(days.length / 24));
    const buckets = [];
    for (let index = 0; index < days.length; index += size) {
      const period = days.slice(index, index + size);
      const times = period.map(day => analyticsTimeByCategory(day));
      const series = this.timeCategories.map(category => ({
        ...category,
        seconds: times.reduce((sum, values) => sum + values[category.id], 0),
      }));
      const start = period[0].date;
      const end = period[period.length - 1].date;
      const dates = start === end ? start : start + ' – ' + end;
      const label = [dates, ...series.map(item => item.label + ' ' + this.duration(item.seconds))].join(' · ');
      buckets.push({ start, series, label });
    }
    return buckets;
  });
  readonly chartMax = computed(() => Math.max(0, ...this.chart().flatMap(bucket => bucket.series.map(item => item.seconds))));
  readonly hasActivityTime = computed(() => this.chartMax() > 0);
  summary=signal<AnalyticsSummary|null>(null); loading=signal(false); error=signal('');
  readonly appliedReport = signal<{ workspaceId: string; timezone: string; end: string; filters: ActivityFilters } | null>(null);
  readonly activityScope = computed(() => {
    const filters = this.appliedReport()?.filters;
    if (!filters?.deviceId && !filters?.category) return '';
    const device = this.devices().find(item => item.id === filters.deviceId);
    return [device?.name ?? (filters.deviceId ? 'Selected device' : 'All devices'), filters.category]
      .filter(Boolean).join(' · ');
  });
  private request=0;
  constructor(public api:Api,public workspace:WorkspaceService, invalidation:InvalidationService){
    void this.loadDevices();
    invalidation.invalidated.pipe(takeUntilDestroyed()).subscribe(()=>{this.refresh();});
     effect(()=>{const id=workspace.selectedId(); untracked(()=>{++this.request;this.summary.set(null);this.daily.set([]);this.error.set('');this.loading.set(false);this.appliedReport.set(null);if(id)void this.load(id);});}); }
  refresh(){const id=this.workspace.selectedId();if(id)void this.load(id);}
  async loadDevices() {
    this.devicesUnavailable.set(false);
    try { this.devices.set(await firstValueFrom(this.activityApi.devices())); }
    catch { this.devicesUnavailable.set(true); }
  }
  setRange(days: number) {
    const to = new Date();
    this.from = new Date(to.getFullYear(), to.getMonth(), to.getDate() - days + 1);
    this.to = to;
    this.refresh();
  }
  clearActivityFilters() {
    this.device = '';
    this.category = '';
    this.refresh();
  }
  changePage(event:PageEvent){
    this.pageIndex.set(event.pageIndex);
    this.pageSize.set(event.pageSize);
  }
  async load(id:string){
    const request=++this.request;
    this.pageIndex.set(0);
    this.summary.set(null);this.daily.set([]);this.error.set('');
    const from=this.dateParam(this.from), to=this.dateParam(this.to);
    if(!from||!to||to<from||(Date.parse(to)-Date.parse(from))/86400000>365){this.appliedReport.set(null);this.loading.set(false);this.error.set('Choose a date range of 1–366 days.');return;}
    const timezone=this.timezone.trim();
    try { new Intl.DateTimeFormat('en',{timeZone:timezone}); }
    catch { this.appliedReport.set(null); this.loading.set(false); this.error.set('Enter a valid timezone.'); return; }
    const filters: ActivityFilters = {
      ...(this.device ? { deviceId: this.device } : {}),
      ...(this.category ? { category: this.category } : {}),
    };
    this.appliedReport.set({ workspaceId: id, timezone, end: to, filters });
    const filterArgs: [ActivityFilters?] = this.device || this.category ? [filters] : [];
    this.loading.set(true);
    try{
      const report=await firstValueFrom(forkJoin({
        summary:this.api.analyticsSummary(from,to,timezone,id,...filterArgs),
        daily:this.api.analyticsDaily(from,to,timezone,id,...filterArgs)
      }));
      if(request===this.request&&id===this.workspace.selectedId()){this.summary.set(report.summary);this.daily.set(report.daily);}
    }
    catch{if(request===this.request)this.error.set('Could not load analytics. Try again.');}
    finally{if(request===this.request)this.loading.set(false);}
  }
  metricCards(data: AnalyticsSummary): MetricCard[] {
    const usageMillis = data.usageMillis ?? this.daily().reduce((total, day) => total + (day.usageMillis ?? 0), 0);
    const seconds = analyticsTimeByCategory(data, usageMillis);
    return [
      ...this.timeCategories.map(category => ({
        ...category, tone: category.id, value: seconds[category.id], duration: true,
        detail: category.id === 'focus' ? `${data.completedSessions} completed sessions` : undefined,
      })),
      { label:'Tasks done',icon:'task_alt',tone:'tasks',value:data.completedTasks },
      { label:'Habit check-ins',icon:'check_circle',tone:'habits',value:data.completedHabits,account:true },
    ];
  }

  readonly duration = formatAnalyticsDuration;
  private dateParam(date:Date|null){
    if(!date||!Number.isFinite(date.getTime()))return '';
    return [String(date.getFullYear()).padStart(4,'0'),String(date.getMonth()+1).padStart(2,'0'),
      String(date.getDate()).padStart(2,'0')].join('-');
  }
}
