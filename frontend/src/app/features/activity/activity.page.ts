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
import { MatSlideToggleModule } from '@angular/material/slide-toggle';
import { MatTabsModule } from '@angular/material/tabs';
import { catchError, firstValueFrom, forkJoin, Observable, of } from 'rxjs';
import { InvalidationService } from '../../invalidation.service';
import { ActivityTargetIcon, activityTargetDisplay } from './activity-target-icon.component';
import { ActivityApi, ActivityCategory, ActivityDevice, ActivityItem, ActivityReport, ActivityRule, ActivityTarget,
  RuleInput, RuleMode, TargetType } from './activity.api';

@Component({
  imports:[DatePipe,DecimalPipe,FormsModule,MatButtonModule,MatCardModule,MatChipsModule,MatNativeDateModule,
    MatDatepickerModule,MatFormFieldModule,MatIconModule,MatInputModule,MatProgressBarModule,MatSelectModule,
    MatSlideToggleModule,MatTabsModule,ActivityTargetIcon],
  templateUrl:'./activity.page.html',
  styleUrl:'./activity.page.scss'
})
export class ActivityPage {
  private readonly api=inject(ActivityApi);
  private readonly destroy=inject(DestroyRef);
  private readonly timezone=Intl.DateTimeFormat().resolvedOptions().timeZone;
  private generation=0;
  private currentQuery?:{from:string;to:string;deviceId?:string;category?:ActivityCategory};
  private deleteRange?:{from:string;to:string;deviceId?:string};
  readonly categories:ActivityCategory[]=['WORK','STUDY','COMMUNICATION','SOCIAL','ENTERTAINMENT','OTHER'];
  readonly targets:TargetType[]=['APP','DOMAIN','FEATURE'];
  readonly weekdays=['Mon','Tue','Wed','Thu','Fri','Sat','Sun'];
  readonly modes:{id:RuleMode; label:string}[]=[
    {id:'BLOCK_NOW',label:'Block now'},{id:'SCHEDULE',label:'On a schedule'},
    {id:'DAILY_LIMIT',label:'Daily limit'},{id:'SESSION_LIMIT',label:'Per-session limit'},{id:'FOCUS',label:'During Focus'}
  ];
  from:Date|null=null;
  to:Date|null=null;
  category:ActivityCategory|''='';
  device='';
  readonly devices=signal<ActivityDevice[]>([]);
  readonly report=signal<ActivityReport|null>(null);
  readonly timeline=signal<ActivityItem[]>([]);
  readonly next=signal<string|null>(null);
  readonly rules=signal<ActivityRule[]>([]);
  readonly exclusions=signal<ActivityTarget[]>([]);
  private readonly appIcons = signal(new Map<string, string>());
  readonly loading=signal(false);
  readonly busy=signal(false);
  readonly loadingMore=signal(false);
  readonly reportError=signal('');
  readonly settingsError=signal('');
  readonly message=signal('');
  readonly confirmPurge=signal(false);
  readonly filtersOpen=signal(false);
  readonly confirmRuleDelete=signal<string|null>(null);
  readonly maxDay=computed(()=>Math.max(1,...(this.report()?.days??[]).map(day=>day.time.totalMillis)));
  readonly topTargets=computed(()=>[...(this.report()?.targets??[])]
    .filter(target=>target.time.totalMillis>0)
    .sort((a,b)=>b.time.totalMillis-a.time.totalMillis||a.key.localeCompare(b.key)).slice(0,8));
  readonly totalTargetMillis=computed(()=>this.report()?.targets.reduce((sum,item)=>sum+item.time.totalMillis,0)??0);
  readonly androidDevices=computed(()=>this.devices().filter(device=>device.platform==='ANDROID'));
  readonly dailyLimits=computed(()=>this.rules().filter(rule=>rule.mode==='DAILY_LIMIT'&&rule.targetType==='APP'&&rule.enabled));
  readonly appOptions=computed(()=>[...new Set([
    ...(this.report()?.targets??[]).filter(item=>item.type==='APP').map(item=>item.key),
    ...this.dailyLimits().map(item=>item.target),
  ])].sort());
  limitDevice='';
  limitApp='';
  limitMinutes:number|null=null;

  share(milliseconds:number){return this.totalTargetMillis() ? milliseconds/this.totalTargetMillis()*100 : 0;}
  targetDisplay(type: string, key: string, application?: string | null){
    const target = this.appIconTarget(type, key);
    return activityTargetDisplay(type, key, application, target ? this.appIcons().get(target) : undefined);
  }

  private appIconTarget(type: string, target: string) {
    if (type === 'APP' || type === 'FEATURE') return target.toLowerCase().split('/', 1)[0];
    return undefined;
  }

  loadDailyLimit(){
    const rule=this.dailyLimits().filter(item=>item.deviceId===this.limitDevice&&item.target===this.limitApp.trim().toLowerCase());
    const seconds=Math.min(...rule.map(item=>item.limitSeconds??Infinity));
    this.limitMinutes=Number.isFinite(seconds)?Math.ceil(seconds/60):null;
  }

  saveDailyLimit(minutes=this.limitMinutes){
    const app=this.limitApp.trim().toLowerCase();
    if(!this.androidDevices().some(device=>device.id===this.limitDevice)||!app)return;
    if(minutes!==null&&(!Number.isInteger(minutes)||minutes<1||minutes>1440)){
      this.settingsError.set('Enter 1–1,440 minutes or leave the field empty.');return;
    }
    const timezone=this.dailyLimits().find(rule=>rule.deviceId===this.limitDevice&&rule.target===app)?.limitTimezone??this.timezone;
    void this.change(this.api.setDailyLimit(this.limitDevice,app,minutes,timezone),
      minutes===null?'Device limit removed.':'Daily limit saved.',()=>{this.limitMinutes=minutes;});
  }

  draft=this.blankRule();
  editing?:ActivityRule;
  exclusion:ActivityTarget={targetType:'APP',target:''};

  constructor(){
    effect(onCleanup => {
      const targets = new Set<string>();
      const add = (type: string, key: string) => {
        const target = this.appIconTarget(type, key);
        if (target) targets.add(target);
      };
      for (const row of this.topTargets()) add(row.type, row.key);
      for (const row of this.timeline()) add(row.targetType, row.target);
      for (const rule of this.rules()) add(rule.targetType, rule.target);
      for (const target of this.exclusions()) add(target.targetType, target.target);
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
    void this.loadSettings();
    inject(InvalidationService).invalidated.pipe(takeUntilDestroyed(this.destroy)).subscribe(()=>{
      if(!this.busy())void this.loadSettings();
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
    this.loading.set(true);this.loadingMore.set(false);this.reportError.set('');this.confirmPurge.set(false);
    try{
      const result=await firstValueFrom(forkJoin({
        report:this.api.report({...query,from:this.dateKey(from),to:this.dateKey(to)},this.timezone),
        timeline:this.api.timeline(timelineQuery)
      }).pipe(takeUntilDestroyed(this.destroy)));
      if(generation!==this.generation)return;
      this.currentQuery=timelineQuery;
      this.deleteRange={from:timelineQuery.from,to:timelineQuery.to,...(query.deviceId?{deviceId:query.deviceId}:{})};
      this.report.set(result.report);this.timeline.set(result.timeline.items);this.next.set(result.timeline.nextCursor);
    }catch{
      if(generation===this.generation){
        this.currentQuery=undefined;this.deleteRange=undefined;this.report.set(null);this.timeline.set([]);this.next.set(null);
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

  async loadSettings(){
    try{
      const result=await firstValueFrom(forkJoin({
        devices:this.api.devices(),rules:this.api.rules(),exclusions:this.api.exclusions()
      }).pipe(takeUntilDestroyed(this.destroy)));
      this.devices.set(result.devices);this.rules.set(result.rules);this.exclusions.set(result.exclusions);
    }catch{this.settingsError.set('Could not load device and rule settings.');}
  }

  blankRule(){
    return {targetType:'APP' as TargetType,target:'',mode:'FOCUS' as RuleMode,deviceId:'',enabled:true,
      startsAt:'22:00',endsAt:'07:00',weekdays:[1,2,3,4,5],minutes:30,until:''};
  }

  edit(rule:ActivityRule){
    this.editing=rule;
    this.draft={...this.blankRule(),targetType:rule.targetType,target:rule.target,mode:rule.mode,deviceId:rule.deviceId??'',
      enabled:rule.enabled,startsAt:rule.schedule?.startsAt?.slice(0,5)??'22:00',endsAt:rule.schedule?.endsAt?.slice(0,5)??'07:00',
      weekdays:rule.schedule?[...rule.schedule.weekdays]:[1,2,3,4,5],minutes:(rule.limitSeconds??1800)/60,
      until:rule.until?this.localInstant(rule.until):''};
    this.confirmRuleDelete.set(null);
  }

  save(){
    const draft=this.draft;
    if(!draft.target.trim())return;
    const value:RuleInput={targetType:draft.targetType,target:draft.target.trim(),mode:draft.mode,
      deviceId:draft.deviceId||null,enabled:draft.enabled};
    if(draft.mode==='SCHEDULE'){
      if(!draft.weekdays.length||!draft.startsAt||!draft.endsAt||draft.startsAt===draft.endsAt){
        this.settingsError.set('Choose days and different start and end times.');return;
      }
      value.schedule={timezone:this.editing?.schedule?.timezone??this.timezone,startsAt:draft.startsAt,endsAt:draft.endsAt,weekdays:draft.weekdays};
    }
    if(draft.mode==='DAILY_LIMIT'||draft.mode==='SESSION_LIMIT'){
      if(!Number.isInteger(draft.minutes)||draft.minutes<1||draft.minutes>1440){
        this.settingsError.set('Enter a limit between 1 and 1,440 minutes.');return;
      }
      value.limitSeconds=draft.minutes*60;
      if(draft.mode==='DAILY_LIMIT')value.limitTimezone=this.editing?.limitTimezone??this.timezone;
    }
    if(draft.mode==='BLOCK_NOW'&&draft.until){
      const until=new Date(draft.until);
      if(!Number.isFinite(until.getTime()))return;
      value.until=until.toISOString();
    }
    void this.change(this.api.saveRule(value,this.editing),'Rule saved.',()=>this.cancelEdit());
  }

  cancelEdit(){this.editing=undefined;this.draft=this.blankRule();}
  deleteRule(rule:ActivityRule){void this.change(this.api.deleteRule(rule),'Rule removed.',()=>this.confirmRuleDelete.set(null));}
  addExclusion(){
    if(this.exclusion.target.trim())void this.change(this.api.addExclusion(this.exclusion),'Exclusion saved.',()=>this.exclusion={targetType:'APP',target:''});
  }
  removeExclusion(target:ActivityTarget){void this.change(this.api.removeExclusion(target),'Exclusion removed.');}
  purge(){
    if(this.deleteRange&&this.confirmPurge())void this.change(this.api.purge(this.deleteRange),'Synced activity deleted.',()=>{
      this.confirmPurge.set(false);void this.load();
    });
  }

  private async change(action:Observable<unknown>,label:string,after:()=>void=()=>{}){
    if(this.busy())return;
    this.busy.set(true);this.settingsError.set('');this.message.set('');
    try{
      await firstValueFrom(action.pipe(takeUntilDestroyed(this.destroy)));
      after();this.message.set(label);await this.loadSettings();
    }catch(error){
      this.settingsError.set((error as {status?:number}).status===409
        ? 'This setting changed on another device. Reload the list and try again.'
        : 'Could not save your change. Check the details and try again.');
    }finally{this.busy.set(false);}
  }

  isAndroidDevice(id:string){return this.androidDevices().some(item=>item.id===id);}
  deviceName(id:string){return this.devices().find(device=>device.id===id)?.name??'Device';}
  modeName(mode:RuleMode){return this.modes.find(item=>item.id===mode)?.label??mode;}
  format(milliseconds:number){
    const seconds=Math.floor(Math.max(0,milliseconds)/1000);
    const h=Math.floor(seconds/3600), m=Math.floor(seconds/60)%60, s=seconds%60;
    return [h&&`${h}h`,m&&`${m}m`,(s||(!h&&!m))&&`${s}s`].filter(Boolean).join(' ');
  }

  canPurge(){return !!this.deleteRange;}
  historyDevice(){return this.deleteRange?.deviceId ? this.deviceName(this.deleteRange.deviceId) : 'all devices';}
  private dateKey(d:Date){return `${d.getFullYear()}-${String(d.getMonth()+1).padStart(2,'0')}-${String(d.getDate()).padStart(2,'0')}`;}
  private localInstant(iso:string){
    const d=new Date(iso);
    return `${this.dateKey(d)}T${String(d.getHours()).padStart(2,'0')}:${String(d.getMinutes()).padStart(2,'0')}`;
  }
}
