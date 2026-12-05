import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, DestroyRef, computed, effect, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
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
import { ActivityTargetIcon, activityAppIconTarget, activityTargetDisplay } from './activity-target-icon.component';
import { ActivityApi, ActivityCategory, ActivityDevice, AgentCredential, DesktopAgent, DesktopPlatform, ActivityItem, ActivityReport } from './activity.api';

@Component({
  imports:[DatePipe,DecimalPipe,FormsModule,MatButtonModule,MatCardModule,MatChipsModule,MatNativeDateModule,
    MatDatepickerModule,MatFormFieldModule,MatIconModule,MatInputModule,MatProgressBarModule,MatSelectModule,
    MatTabsModule,ActivityTargetIcon],
  templateUrl:'./activity.page.html',
  styleUrl:'./activity.page.scss'
})
export class ActivityPage {
  private readonly api=inject(ActivityApi);
  private readonly destroy=inject(DestroyRef);
  private readonly timezone=Intl.DateTimeFormat().resolvedOptions().timeZone;
  private generation=0;
  private currentQuery?:{from:string;to:string;deviceId?:string;category?:ActivityCategory};
  readonly categories:ActivityCategory[]=['WORK','STUDY','COMMUNICATION','SOCIAL','ENTERTAINMENT','OTHER'];
  from:Date|null=null;
  to:Date|null=null;
  category:ActivityCategory|''='';
  device='';
  readonly devices=signal<ActivityDevice[]>([]);
  readonly report=signal<ActivityReport|null>(null);
  readonly timeline=signal<ActivityItem[]>([]);
  readonly next=signal<string|null>(null);
  private readonly appIcons = signal(new Map<string, string>());
  readonly loading=signal(false);
  readonly loadingMore=signal(false);
  readonly reportError=signal('');
  readonly devicesError=signal('');
  readonly filtersOpen=signal(false);
  readonly maxDay=computed(()=>Math.max(1,...(this.report()?.days??[]).map(day=>day.time.totalMillis)));
  readonly topTargets=computed(()=>[...(this.report()?.targets??[])]
    .filter(target=>target.time.totalMillis>0)
    .sort((a,b)=>b.time.totalMillis-a.time.totalMillis||a.key.localeCompare(b.key)).slice(0,8));
  readonly totalTargetMillis=computed(()=>this.report()?.targets.reduce((sum,item)=>sum+item.time.totalMillis,0)??0);
  readonly agentsTabOpen = signal(false);
  readonly desktopDevices = signal<DesktopAgent[]>([]);
  readonly agentStatusUnavailable = signal(false);
  private readonly agentsRevision = signal(0);
  readonly agentCredential = signal<AgentCredential | null>(null);
  readonly agentBusy = signal(false);
  readonly agentMessage = signal('');
  agentName = '';
  agentPlatform: DesktopPlatform = 'MACOS';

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
  targetDisplay(type: string, key: string, application?: string | null){
    const target = activityAppIconTarget(type, key);
    return activityTargetDisplay(type, key, application, target ? this.appIcons().get(target) : undefined);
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
  }

  setRange(days:number){
    this.to=new Date();
    this.from=new Date(this.to.getFullYear(),this.to.getMonth(),this.to.getDate()-days+1);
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
    const timelineQuery={...query,from:start.toISOString(),to:end.toISOString()};
    const generation=++this.generation;
    this.loading.set(true);this.loadingMore.set(false);this.reportError.set('');
    try{
      const result=await firstValueFrom(forkJoin({
        report:this.api.report({...query,from:this.dateKey(from),to:this.dateKey(to)},this.timezone),
        timeline:this.api.timeline(timelineQuery)
      }).pipe(takeUntilDestroyed(this.destroy)));
      if(generation!==this.generation)return;
      this.currentQuery=timelineQuery;
      this.report.set(result.report);this.timeline.set(result.timeline.items);this.next.set(result.timeline.nextCursor);
    }catch{
      if(generation===this.generation){
        this.currentQuery=undefined;this.report.set(null);this.timeline.set([]);this.next.set(null);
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
      if(generation===this.generation){this.timeline.update(items=>[...items,...result.items]);this.next.set(result.nextCursor);}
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
