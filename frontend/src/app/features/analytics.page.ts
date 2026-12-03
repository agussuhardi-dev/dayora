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

@Component({
  selector:'app-analytics',imports:[RouterLink, FormsModule, MatButtonModule, MatNativeDateModule, MatDatepickerModule, MatFormFieldModule, MatInputModule, MatIconModule, MatPaginatorModule],
  template:`<section class="workspace-feature">
    <header class="feature-heading">
      <div><p class="feature-context">{{workspaceName()}}</p><h1>Analytics</h1></div>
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
      <dl class="metrics">
        <div class="feature-panel"><dt><mat-icon>timer</mat-icon>Focus time</dt><dd>{{duration(data.focusSeconds)}}</dd><small>{{data.completedSessions}} completed sessions</small></div>
        <div class="feature-panel"><dt><mat-icon>schedule</mat-icon>Manual time</dt><dd>{{duration(data.manualSeconds)}}</dd></div>
        <div class="feature-panel"><dt><mat-icon>task_alt</mat-icon>Tasks done</dt><dd>{{data.completedTasks}}</dd></div>
        <div class="feature-panel"><dt><mat-icon>check_circle</mat-icon>Habit check-ins · account</dt><dd>{{data.completedHabits}}</dd></div>
        <div class="feature-panel"><dt><mat-icon>timelapse</mat-icon>Habit time · account</dt><dd>{{duration(data.habitSeconds ?? 0)}}</dd></div>
      </dl>
      <section class="feature-panel activity" aria-labelledby="activity-chart-title">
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
    .metrics{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:12px;margin:18px 0}
    .metrics dt,.legend,.legend span{display:flex;align-items:center;gap:7px;color:var(--dayora-muted)}
    .metrics mat-icon{color:var(--dayora-primary);font-size:19px;width:19px;height:19px}
    .metrics dd{margin:9px 0 0;font-weight:750;font-size:clamp(1.3rem,3vw,1.9rem)}
    .metrics small,.chart-dates{color:var(--dayora-muted)}.activity{margin-bottom:16px}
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
  private request=0;
  constructor(public api:Api,public workspace:WorkspaceService, invalidation:InvalidationService){
    invalidation.invalidated.pipe(takeUntilDestroyed()).subscribe(()=>{this.refresh();});
     effect(()=>{const id=workspace.selectedId(); untracked(()=>{++this.request;this.summary.set(null);this.daily.set([]);this.error.set('');this.loading.set(false);if(id)void this.load(id);});}); }
  workspaceName(){return this.workspace.workspaces().find(w=>w.id===this.workspace.selectedId())?.name||'No workspace selected';}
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
  duration(totalSeconds:number){
    const hours=Math.floor(totalSeconds/3600);
    const minutes=Math.floor(totalSeconds/60)%60;
    const seconds=totalSeconds%60;
    const parts:string[]=[];
    if(hours)parts.push(`${hours}h`);
    if(minutes)parts.push(`${minutes}m`);
    if(seconds||!parts.length)parts.push(`${seconds}s`);
    return parts.join(' ');
  }
  private dateParam(date:Date|null){
    if(!date||!Number.isFinite(date.getTime()))return '';
    return [String(date.getFullYear()).padStart(4,'0'),String(date.getMonth()+1).padStart(2,'0'),
      String(date.getDate()).padStart(2,'0')].join('-');
  }
}
