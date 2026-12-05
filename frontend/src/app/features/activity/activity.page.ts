import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, DestroyRef, computed, effect, inject, linkedSignal, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { MatChipsModule } from '@angular/material/chips';
import { MatNativeDateModule } from '@angular/material/core';
import { MatDatepickerModule } from '@angular/material/datepicker';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatSelectModule } from '@angular/material/select';
import { MatTabsModule } from '@angular/material/tabs';
import { catchError, exhaustMap, firstValueFrom, forkJoin, of, timer } from 'rxjs';
import { InvalidationService } from '../../invalidation.service';
import { LocalStore } from '../../local-store';
import { ActivityTargetIcon, activityAppIconTarget, activityTargetDisplay } from './activity-target-icon.component';
import { ActivityCoverageComponent } from './activity-coverage.component';
import { ActivityApi, ActivityCategory, ActivityDevice, ActivityExclusion, AgentCredential, DesktopAgent, DesktopPlatform, ActivityItem, ActivityReport, TargetType } from './activity.api';

const knownAppLabels = new Map([
  ['macos.bundle.id.com.apple.finder', 'Finder'],
  ['macos.bundle.id.dev.agussuhardi.dayora.agent', 'Dayora Agent'],
]);

@Component({
  imports:[DatePipe,DecimalPipe,FormsModule,MatButtonModule,MatCardModule,MatCheckboxModule,MatChipsModule,MatNativeDateModule,
    MatDatepickerModule,MatFormFieldModule,MatIconModule,MatInputModule,MatProgressBarModule,MatSelectModule,
    MatTabsModule,ActivityTargetIcon,ActivityCoverageComponent],
  templateUrl:'./activity.page.html',
  styleUrl:'./activity.page.scss'
})
export class ActivityPage {
  private readonly api=inject(ActivityApi);
  private readonly destroy=inject(DestroyRef);
  private readonly timezone=Intl.DateTimeFormat().resolvedOptions().timeZone;
  private readonly owner=inject(LocalStore).owner;
  private readonly hiddenAppsKey=computed(()=>{
    const owner=this.owner();
    return owner ? `dayora-activity-hidden-apps:${owner}` : null;
  });
  private generation=0;
  private currentQuery?:{from:string;to:string;deviceId?:string;category?:ActivityCategory;respectPrivacy:boolean};
  readonly categories:ActivityCategory[]=['WORK','STUDY','COMMUNICATION','SOCIAL','ENTERTAINMENT','OTHER'];
  from:Date|null=null;
  to:Date|null=null;
  category:ActivityCategory|''='';
  device='';
  readonly devices=signal<ActivityDevice[]>([]);
  readonly appliedFilters=signal<{deviceId?:string;category?:ActivityCategory}>({});
  readonly report=signal<ActivityReport|null>(null);
  private readonly timelineItems=signal<ActivityItem[]>([]);
  readonly next=signal<string|null>(null);
  private readonly appIcons = signal(new Map<string, string>());
  readonly loading=signal(false);
  readonly loadingMore=signal(false);
  readonly reportError=signal('');
  readonly timelineError=signal('');
  private timelineExpanded=false;
  readonly devicesError=signal('');
  readonly filtersOpen=signal(false);
  readonly showIdle=signal(false);
  readonly hiddenApps=linkedSignal(()=>{
    const key=this.hiddenAppsKey();
    if(key){
      try{
        const saved:unknown=JSON.parse(localStorage.getItem(key) ?? 'null');
        if(Array.isArray(saved) && saved.every(id=>typeof id==='string')) return saved as string[];
      }catch{ /* Use the defaults when the preference cannot be read. */ }
    }
    return [];
  });
  private readonly hiddenAppIds=computed(()=>new Set(this.hiddenApps()));
  readonly hiddenAppOptions=computed(()=>{
    const labels=new Map(knownAppLabels);
    for(const id of this.hiddenApps()) if(!labels.has(id)) labels.set(id,activityTargetDisplay('APP',id).label);
    for(const target of this.report()?.targets ?? []) {
      if(target.type==='APP') labels.set(target.key,target.label ?? labels.get(target.key) ?? activityTargetDisplay('APP',target.key).label);
    }
    for(const item of this.timelineItems()) {
      const id=item.targetType==='APP' ? item.target : item.application;
      if(id) labels.set(id,item.appName ?? labels.get(id) ?? activityTargetDisplay('APP',id).label);
    }
    return [...labels].map(([id,label])=>({id,label}))
      .sort((a,b)=>a.label.localeCompare(b.label) || a.id.localeCompare(b.id));
  });
  private readonly visibleTargets=computed(()=>(this.report()?.targets ?? [])
    .filter(target=>target.type!=='APP' || !this.hiddenAppIds().has(target.key)));
  readonly timeline=computed(()=>this.timelineItems()
    .filter(item=>(item.targetType!=='APP' || !this.hiddenAppIds().has(item.target))
      && (!item.application || !this.hiddenAppIds().has(item.application))
      && (this.showIdle() || item.kind!=='STATE' || item.target!=='idle')));
  readonly hasHiddenActivity=computed(()=>this.visibleTargets().length < (this.report()?.targets.length ?? 0));
  readonly maxDay=computed(()=>Math.max(1,...(this.report()?.days??[]).map(day=>day.time.totalMillis)));
  readonly targetLimit=linkedSignal({
    source:()=>{const report=this.report();return report ? report.from+'|'+report.to : '';},
    computation:()=>8
  });
  readonly rankedTargets=computed(()=>this.visibleTargets()
    .filter(target=>target.time.totalMillis>0)
    .sort((a,b)=>b.time.totalMillis-a.time.totalMillis||a.key.localeCompare(b.key)));
  readonly topTargets=computed(()=>this.rankedTargets().slice(0,this.targetLimit()));
  readonly totalTargetMillis=computed(()=>this.visibleTargets().reduce((sum,item)=>sum+item.time.totalMillis,0));
  readonly usageSources=computed(()=>{
    const report=this.report();
    if(!report)return [];
    const {deviceId}=this.appliedFilters();
    const durations=new Map(report.devices.map(bucket=>[bucket.key,bucket.time.totalMillis]));
    return this.devices().filter(device=>!deviceId || device.id===deviceId).map(device=>({
      ...device,
      milliseconds:durations.get(device.id) ?? 0,
    }));
  });
  readonly agentsTabOpen = signal(false);
  readonly overviewOpen = signal(true);
  readonly desktopDevices = signal<DesktopAgent[]>([]);
  readonly agentStatusUnavailable = signal(false);
  private readonly agentsRevision = signal(0);
  readonly agentCredential = signal<AgentCredential | null>(null);
  readonly agentBusy = signal(false);
  readonly agentMessage = signal('');
  agentName = '';
  agentPlatform: DesktopPlatform = 'MACOS';
  readonly exclusions=signal<ActivityExclusion[]>([]);
  readonly privacyBusy=signal(false);
  readonly privacyError=signal('');
  readonly exclusionTypes:TargetType[]=['APP','DOMAIN','FEATURE'];
  exclusion:ActivityExclusion={targetType:'APP',target:''};

  async loadPrivacy() {
    await this.updatePrivacy(async()=>{
      this.exclusions.set(await firstValueFrom(this.api.exclusions().pipe(takeUntilDestroyed(this.destroy))));
    });
  }

  async addExclusion() {
    const entry={...this.exclusion,target:this.exclusion.target.trim()};
    if(!entry.target)return;
    await this.updatePrivacy(async()=>{
      const saved=await firstValueFrom(this.api.addExclusion(entry).pipe(takeUntilDestroyed(this.destroy)));
      this.exclusions.update(items=>[...items.filter(item=>item.targetType!==saved.targetType || item.target!==saved.target),saved]);
      this.exclusion.target='';
      void this.load();
    });
  }

  async removeExclusion(entry:ActivityExclusion) {
    await this.updatePrivacy(async()=>{
      await firstValueFrom(this.api.removeExclusion(entry).pipe(takeUntilDestroyed(this.destroy)));
      this.exclusions.update(items=>items.filter(item=>item.targetType!==entry.targetType || item.target!==entry.target));
      void this.load();
    });
  }

  private async updatePrivacy(action:()=>Promise<void>) {
    if(this.privacyBusy())return;
    this.privacyBusy.set(true);
    this.privacyError.set('');
    try{await action();}
    catch{this.privacyError.set('Could not update Activity privacy. Check the identifier and try again.');}
    finally{this.privacyBusy.set(false);}
  }

  setHiddenApps(ids: string[]) {
    const key=this.hiddenAppsKey();
    this.hiddenApps.set(ids);
    if(key){
      try{localStorage.setItem(key,JSON.stringify(ids));}catch{ /* Keep the preference for this visit. */ }
    }
  }

  async connectAgent() {
    const name = this.agentName.trim();
    if (!name || this.agentBusy() || this.agentCredential()) return;
    this.agentBusy.set(true);
    this.agentMessage.set('');
    try {
      this.agentCredential.set(await firstValueFrom(this.api.createAgent(name, this.agentPlatform)));
      this.agentName = '';
      this.agentsRevision.update(value => value + 1);
      void this.loadDevices();
    } catch {
      this.agentMessage.set('Could not connect the desktop agent.');
    } finally {
      this.agentBusy.set(false);
    }
  }

  async copyAgentCode(credential: AgentCredential, field: HTMLInputElement) {
    try {
      await navigator.clipboard.writeText(credential.deviceId + '.' + credential.token);
      this.agentMessage.set('Code copied. Open Dayora Agent and choose Paste code.');
    } catch {
      field.focus();
      field.select();
      this.agentMessage.set('Code selected. Use your keyboard shortcut to copy it.');
    }
  }

  async disconnectAgent(deviceId: string) {
    if (this.agentBusy()) return;
    this.agentBusy.set(true);
    this.agentMessage.set('');
    try {
      await firstValueFrom(this.api.revokeAgent(deviceId));
      if (this.agentCredential()?.deviceId === deviceId) this.agentCredential.set(null);
      this.desktopDevices.update(agents => agents.filter(agent => agent.id !== deviceId));
      this.agentsRevision.update(value => value + 1);
      void this.loadDevices();
      this.agentMessage.set('Desktop agent disconnected.');
    } catch {
      this.agentMessage.set('Could not disconnect the desktop agent.');
    } finally {
      this.agentBusy.set(false);
    }
  }

  share(milliseconds:number){return this.totalTargetMillis() ? milliseconds/this.totalTargetMillis()*100 : 0;}
  showMoreTargets(){this.targetLimit.update(limit=>limit+24);}
  targetDisplay(type: string, key: string, application?: string | null, label?:string){
    const target = activityAppIconTarget(type, key);
    const display=activityTargetDisplay(type, key, application, target ? this.appIcons().get(target) : undefined);
    return label ? {...display,label,initials:label.slice(0,2).toUpperCase()} : display;
  }

  constructor(){
    effect(onCleanup => {
      this.agentsRevision();
      if (!this.agentsTabOpen()) return;
      const request = timer(0, 15_000).pipe(
        exhaustMap(() => this.api.desktopAgents().pipe(catchError(() => of(null)))),
      ).subscribe(agents => {
        this.agentStatusUnavailable.set(agents === null);
        if (agents) this.desktopDevices.set(agents);
      });
      onCleanup(() => request.unsubscribe());
    });
    effect(onCleanup => {
      const targets = new Set<string>();
      const add = (type: string, key: string) => {
        const target = activityAppIconTarget(type, key);
        if (target) targets.add(target);
      };
      for (const row of this.topTargets()) add(row.type, row.key);
      for (const row of this.timeline()) add(row.targetType, row.target);
      const keys = [...targets];
      if (!keys.length) {
        this.appIcons.set(new Map());
        return;
      }
      const batches = [];
      for (let index = 0; index < keys.length; index += 20) {
        batches.push(this.api.appIcons(keys.slice(index, index + 20)).pipe(catchError(() => of([]))));
      }
      const request = forkJoin(batches).subscribe(results =>
        this.appIcons.set(new Map(results.flat().map(icon => [icon.target, icon.png]))));
      onCleanup(() => request.unsubscribe());
    });
    this.setRange(7);
    void this.loadDevices();
    inject(InvalidationService).invalidated.pipe(takeUntilDestroyed(this.destroy)).subscribe(()=>{
      void this.loadDevices();
    });
    timer(30_000,30_000).pipe(
      exhaustMap(()=>this.refreshSummary()),
      takeUntilDestroyed(this.destroy)
    ).subscribe();
  }

  private async refreshSummary(){
    const query=this.currentQuery, report=this.report(), generation=this.generation;
    if(!query || !report || this.loading() || !this.overviewOpen() || document.hidden)return;
    const {deviceId,category}=query;
    try{
      const result=await firstValueFrom(forkJoin({
        report:this.api.report({
          from:report.from,to:report.to,...(deviceId?{deviceId}:{}),...(category?{category}:{})
        },report.timezone,true).pipe(catchError(()=>of(null))),
        timeline:this.timelineExpanded || this.loadingMore()
          ? of(null) : this.api.timeline(query).pipe(catchError(()=>of(null))),
      }).pipe(takeUntilDestroyed(this.destroy)));
      if(generation!==this.generation)return;
      if(result.report)this.report.set(result.report);
      if(result.timeline && !this.timelineExpanded && !this.loadingMore()){
        this.timelineItems.set(result.timeline.items);this.next.set(result.timeline.nextCursor);
        this.timelineError.set('');
      }
    }catch{ /* Keep the last report and retry on the next interval. */ }
  }

  setRange(days:number){
    this.to=new Date();
    this.from=new Date(this.to.getFullYear(),this.to.getMonth(),this.to.getDate()-days+1);
    void this.load();
  }

  clearScope(){
    this.device='';
    this.category='';
    const report=this.report();
    if(report){
      this.from=new Date(report.from+'T00:00:00');
      this.to=new Date(report.to+'T00:00:00');
    }
    void this.load();
  }

  async load(){
    const from=this.from,to=this.to;
    if(!from||!to||!Number.isFinite(from.getTime())||!Number.isFinite(to.getTime())||this.dateKey(from)>this.dateKey(to)
        ||Date.UTC(to.getFullYear(),to.getMonth(),to.getDate())-Date.UTC(from.getFullYear(),from.getMonth(),from.getDate())>=92*86400000){
      this.reportError.set('Choose a valid range of up to 92 days.');return;
    }
    const query={...(this.device?{deviceId:this.device}:{}),...(this.category?{category:this.category}:{})};
    const start=new Date(from.getFullYear(),from.getMonth(),from.getDate());
    const end=new Date(to.getFullYear(),to.getMonth(),to.getDate()+1);
    const timelineQuery={...query,from:start.toISOString(),to:end.toISOString(),respectPrivacy:true};
    const generation=++this.generation;
    this.loading.set(true);this.loadingMore.set(false);this.reportError.set('');this.timelineError.set('');
    this.timelineExpanded=false;
    try{
      const result=await firstValueFrom(forkJoin({
        report:this.api.report({...query,from:this.dateKey(from),to:this.dateKey(to)},this.timezone,true),
        timeline:this.api.timeline(timelineQuery).pipe(catchError(()=>of(null)))
      }).pipe(takeUntilDestroyed(this.destroy)));
      if(generation!==this.generation)return;
      this.currentQuery=timelineQuery;
      this.appliedFilters.set(query);
      this.report.set(result.report);this.timelineItems.set(result.timeline?.items ?? []);this.next.set(result.timeline?.nextCursor ?? null);
      if(!result.timeline)this.timelineError.set('Could not load the device timeline. Refresh Activity to retry.');
    }catch{
      if(generation===this.generation){
        this.currentQuery=undefined;this.report.set(null);this.timelineItems.set([]);this.next.set(null);
        this.reportError.set('Could not load Activity. Check your connection and try again.');
      }
    }finally{if(generation===this.generation)this.loading.set(false);}
  }

  async loadMore(){
    const after=this.next(),query=this.currentQuery,generation=this.generation;
    if(!after||!query||this.loadingMore()||this.loading())return;
    this.loadingMore.set(true);this.reportError.set('');
    try{
      const result=await firstValueFrom(this.api.timeline(query,after).pipe(takeUntilDestroyed(this.destroy)));
      if(generation===this.generation){
        this.timelineExpanded=true;
        this.timelineItems.update(items=>[...items,...result.items]);this.next.set(result.nextCursor);
      }
    }catch{if(generation===this.generation)this.reportError.set('Could not load the next page. Try again.');}
    finally{if(generation===this.generation)this.loadingMore.set(false);}
  }

  async loadDevices(){
    this.devicesError.set('');
    try{
      this.devices.set(await firstValueFrom(this.api.devices().pipe(takeUntilDestroyed(this.destroy))));
    }catch{this.devicesError.set('Could not load Activity devices.');}
  }

  deviceName(id:string){return this.devices().find(device=>device.id===id)?.name??'Device';}
  format(milliseconds:number){
    const seconds=Math.floor(Math.max(0,milliseconds)/1000);
    const h=Math.floor(seconds/3600), m=Math.floor(seconds/60)%60, s=seconds%60;
    return [h&&`${h}h`,m&&`${m}m`,(s||(!h&&!m))&&`${s}s`].filter(Boolean).join(' ');
  }

  private dateKey(d:Date){return `${d.getFullYear()}-${String(d.getMonth()+1).padStart(2,'0')}-${String(d.getDate()).padStart(2,'0')}`;}
}
