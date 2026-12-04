import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { InvalidationService } from '../invalidation.service';
import { Component, computed, effect, signal, untracked } from '@angular/core';
import { firstValueFrom, forkJoin } from 'rxjs';
import { RouterLink } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatNativeDateModule } from '@angular/material/core';
import { MatDatepickerModule } from '@angular/material/datepicker';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatIconModule } from '@angular/material/icon';
import { MatPaginatorModule, PageEvent } from '@angular/material/paginator';
import { Api, AnalyticsDay, AnalyticsSummary } from '../api';
import { WorkspaceService } from '../workspace.service';
import { AnalyticsTimePie } from './analytics-time-pie.component';
import { formatAnalyticsDuration } from './analytics-time';

@Component({
  selector:'app-analytics',imports:[RouterLink, FormsModule, MatButtonModule, MatNativeDateModule, MatDatepickerModule, MatFormFieldModule, MatInputModule, MatIconModule, MatPaginatorModule, AnalyticsTimePie],
  template:`<section class="workspace-feature">
    <header class="feature-heading dayora-hero" data-hero="desk">
      <div><h1>Analytics</h1></div>
      <a mat-stroked-button routerLink="/time-entries"><mat-icon>schedule</mat-icon>Time entries</a>
    </header>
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
      <button mat-flat-button type="submit" [disabled]="loading() || !workspace.selectedId()">Show report</button>
    </form>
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
      <app-analytics-time-pie [report]="report" />
    }
    @if(summary(); as data){
      <section class="feature-panel activity dayora-reveal" aria-labelledby="activity-chart-title">
        <h2 id="activity-chart-title">Focus and manual time</h2>
        @if (data.focusSeconds || data.manualSeconds) {
          <div class="legend"><span><i class="focus"></i> Focus</span><span><i class="manual"></i> Manual</span></div>
          <div class="chart" aria-hidden="true">
            @for(bucket of chart();track bucket.start){
              <div class="column" [title]="bucket.start + (bucket.start===bucket.end ? '' : ' – ' + bucket.end) + ': ' + duration(bucket.focus+bucket.manual)">
                <div class="manual" [style.height.%]="100*bucket.manual/chartMax()"></div>
                <div class="focus" [style.height.%]="100*bucket.focus/chartMax()"></div>
              </div>
            }
          </div>
          <div class="chart-dates"><span>{{daily()[0]?.date}}</span><span>{{daily().at(-1)?.date}}</span></div>
        } @else { <div class="feature-empty"><mat-icon>bar_chart</mat-icon><p>No focus or manual time in this period.</p></div> }
      </section>
      <div class="report feature-panel" tabindex="0" aria-label="Daily activity table"><table><caption>Daily activity</caption>
        <thead><tr><th scope="col">Date</th><th scope="col">Focus time</th><th scope="col">Manual time</th><th scope="col">Sessions</th><th scope="col">Tasks</th><th scope="col">Habit check-ins</th><th scope="col">Habit time</th></tr></thead>
        <tbody>@for(day of visibleDays();track day.date){
          <tr><th scope="row">{{day.date}}</th><td>{{duration(day.focusSeconds)}}</td><td>{{duration(day.manualSeconds)}}</td>
            <td>{{day.completedSessions}}</td><td>{{day.completedTasks}}</td><td>{{day.completedHabits}}</td><td>{{duration(day.habitSeconds ?? 0)}}</td></tr>
        }</tbody>
      </table></div>
      <mat-paginator aria-label="Daily activity pagination" [length]="daily().length"
        [pageIndex]="pageIndex()" [pageSize]="pageSize()" [pageSizeOptions]="[10, 25, 50]"
        (page)="changePage($event)"></mat-paginator>
    }
  </section>`,
  styles:[`
    .metrics{display:grid;grid-template-columns:repeat(5,minmax(0,1fr));gap:12px;margin:18px 0}
    .metrics .metric-card{min-width:0;display:flex;flex-direction:column;gap:16px;padding:16px;
      --metric-accent:var(--dayora-primary-dark);
      background:linear-gradient(150deg,color-mix(in srgb,var(--metric-accent) 10%,var(--dayora-solid)),var(--dayora-solid))}
    .metric-card[data-tone="manual"]{--metric-accent:light-dark(#28736c,#80d8cd)}
    .metric-card[data-tone="tasks"]{--metric-accent:light-dark(#426ba1,#a6cafa)}
    .metric-card[data-tone="habits"]{--metric-accent:light-dark(#97541f,#ffc693)}
    .metric-card[data-tone="habit-time"]{--metric-accent:light-dark(#98527d,#f4b7db)}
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
    @media(max-width:1180px){
      .metrics{grid-template-columns:repeat(6,minmax(0,1fr))}
      .metric-card{grid-column:span 2}
      .metric-card:nth-last-child(-n+2){grid-column:span 3}
    }
    @media(max-width:680px){
      .metrics{grid-template-columns:repeat(2,minmax(0,1fr))}
      .metric-card,.metric-card:nth-last-child(-n+2){grid-column:span 1}
      .metric-card:last-child{grid-column:1/-1}
    }
    .legend{gap:16px}.legend i{width:10px;height:10px;border-radius:3px}
    .focus{background:var(--dayora-primary)}.manual{background:color-mix(in srgb,#239b91 80%,var(--dayora-primary))}
    .chart{display:flex;gap:clamp(3px,1.3vw,12px);align-items:end;height:146px;margin-top:14px;border-bottom:1px solid var(--feature-border);
      background:repeating-linear-gradient(to top,transparent 0 35px,var(--feature-border) 35px 36px)}
    .column{flex:1;display:flex;flex-direction:column;justify-content:end;height:100%;overflow:hidden;border-radius:6px 6px 0 0}
    .chart-dates{display:flex;justify-content:space-between;margin-top:6px;font-size:.8rem}
    .report{overflow:auto}table{width:100%;text-align:left;border-collapse:collapse;white-space:nowrap}
    caption{text-align:left;font-weight:700;font-size:1.1rem;margin:0 0 10px}
    td,th{padding:10px;border-bottom:1px solid var(--feature-border)}
    thead th{color:var(--dayora-muted);font-size:.8rem}
  `]
})
export class AnalyticsPage {
  private readonly today = new Date();
  from:Date|null=new Date(this.today.getFullYear(),this.today.getMonth(),this.today.getDate()-29);
  to:Date|null=this.today;
  timezone=Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
  daily=signal<AnalyticsDay[]>([]);
  newestFirst=computed(()=>[...this.daily()].sort((a,b)=>b.date.localeCompare(a.date)));
  pageIndex=signal(0);
  pageSize=signal(10);
  visibleDays=computed(()=>{
    const start=this.pageIndex()*this.pageSize();
    return this.newestFirst().slice(start,start+this.pageSize());
  });
  chart=computed(()=>{
    const days=this.daily(), size=Math.max(1,Math.ceil(days.length/24));
    const buckets:{start:string;end:string;focus:number;manual:number}[]=[];
    for(let index=0;index<days.length;index+=size){
      const period=days.slice(index,index+size);
      buckets.push({start:period[0].date,end:period[period.length-1].date,
        focus:period.reduce((total,day)=>total+day.focusSeconds,0),
        manual:period.reduce((total,day)=>total+day.manualSeconds,0)});
    }
    return buckets;
  });
  chartMax=computed(()=>Math.max(1,...this.chart().map(bucket=>bucket.focus+bucket.manual)));
  summary=signal<AnalyticsSummary|null>(null); loading=signal(false); error=signal('');
  readonly appliedReport = signal<{ workspaceId: string; timezone: string; end: string } | null>(null);
  private request=0;
  constructor(public api:Api,public workspace:WorkspaceService, invalidation:InvalidationService){
    invalidation.invalidated.pipe(takeUntilDestroyed()).subscribe(()=>{this.refresh();});
     effect(()=>{const id=workspace.selectedId(); untracked(()=>{++this.request;this.summary.set(null);this.daily.set([]);this.error.set('');this.loading.set(false);this.appliedReport.set(null);if(id)void this.load(id);});}); }
  refresh(){const id=this.workspace.selectedId();if(id)void this.load(id);}
  changePage(event:PageEvent){
    this.pageIndex.set(event.pageIndex);
    this.pageSize.set(event.pageSize);
  }
  async load(id:string){
    const request=++this.request;
    this.pageIndex.set(0);
    this.summary.set(null);this.daily.set([]);this.error.set('');
    const from=this.dateParam(this.from), to=this.dateParam(this.to);
    if(!from||!to||to<from||(Date.parse(to)-Date.parse(from))/86400000>365){this.loading.set(false);this.error.set('Choose a date range of 1–366 days.');return;}
    const timezone=this.timezone.trim();
    try { new Intl.DateTimeFormat('en',{timeZone:timezone}); }
    catch { this.loading.set(false); this.error.set('Enter a valid timezone.'); return; }
    this.appliedReport.set({ workspaceId: id, timezone, end: to });
    this.loading.set(true);
    try{
      const report=await firstValueFrom(forkJoin({
        summary:this.api.analyticsSummary(from,to,timezone,id),
        daily:this.api.analyticsDaily(from,to,timezone,id)
      }));
      if(request===this.request&&id===this.workspace.selectedId()){this.summary.set(report.summary);this.daily.set(report.daily);}
    }
    catch{if(request===this.request)this.error.set('Could not load analytics. Try again.');}
    finally{if(request===this.request)this.loading.set(false);}
  }
  metricCards(data:AnalyticsSummary){
    return [
      { label:'Focus time',icon:'timer',tone:'focus',value:data.focusSeconds,duration:true,detail:`${data.completedSessions} completed sessions` },
      { label:'Manual time',icon:'schedule',tone:'manual',value:data.manualSeconds,duration:true },
      { label:'Tasks done',icon:'task_alt',tone:'tasks',value:data.completedTasks },
      { label:'Habit check-ins',icon:'check_circle',tone:'habits',value:data.completedHabits,account:true },
      { label:'Habit time',icon:'timelapse',tone:'habit-time',value:data.habitSeconds??0,duration:true,account:true },
    ];
  }

  readonly duration = formatAnalyticsDuration;
  private dateParam(date:Date|null){
    if(!date||!Number.isFinite(date.getTime()))return '';
    return [String(date.getFullYear()).padStart(4,'0'),String(date.getMonth()+1).padStart(2,'0'),
      String(date.getDate()).padStart(2,'0')].join('-');
  }
}
