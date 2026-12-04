import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';

export type TargetType = 'APP'|'DOMAIN'|'FEATURE';
export type RuleMode = 'BLOCK_NOW'|'SCHEDULE'|'DAILY_LIMIT'|'SESSION_LIMIT'|'FOCUS';
export type ActivityCategory = 'WORK'|'STUDY'|'COMMUNICATION'|'SOCIAL'|'ENTERTAINMENT'|'OTHER';
export interface ActivityTarget { targetType:TargetType; target:string }
export interface ActivityDevice { id:string; name:string; platform:string; syncEnabled:boolean }
export interface ActivityTime { totalMillis:number; focusMillis:number; habitMillis:number; outsideTimerMillis:number; blockedAttempts:number }
export interface ActivityBucket { type:string; key:string; time:ActivityTime }
export interface ActivityReport {
  from:string; to:string; timezone:string; total:ActivityTime;
  devices:ActivityBucket[]; targets:ActivityBucket[]; categories:ActivityBucket[]; days:ActivityBucket[]; states:ActivityBucket[];
}
export interface ActivityItem {
  id:string; deviceId:string; kind:'USAGE'|'BLOCKED'|'STATE'; targetType:TargetType|'DEVICE';
  target:string; application:string|null; category:ActivityCategory;
  startedAt:string; endedAt:string|null; time:ActivityTime;
}
export interface ActivityTimeline { items:ActivityItem[]; nextCursor:string|null }
export interface ActivityAppIcon { target: string; png: string }
export interface ActivityTimerContext {
  context:'FOCUS'|'HABIT'; id:string; workspaceId:string|null; from:string; to:string;
}
export interface RuleInput extends ActivityTarget {
  deviceId:string|null; mode:RuleMode; enabled:boolean; until?:string;
  schedule?:{timezone:string; startsAt:string; endsAt:string; weekdays:number[]};
  limitSeconds?:number; limitTimezone?:string;
}
export interface ActivityRule extends RuleInput { id:string; revision:number }
type ActivityQuery = {from:string; to:string; deviceId?:string; category?:ActivityCategory};

@Injectable({providedIn:'root'})
export class ActivityApi {
  private readonly http=inject(HttpClient);
  private readonly root='/api/activity';

  devices(){return this.http.get<ActivityDevice[]>(this.root+'/devices');}
  appIcons(targets: readonly string[]){
    return this.http.get<ActivityAppIcon[]>(this.root+'/icons',{params:{targets:targets.join(',')}});
  }
  report(query:ActivityQuery,timezone:string){return this.http.get<ActivityReport>(this.root+'/report',{params:{...query,timezone}});}
  timeline(query:ActivityQuery,after?:string){
    return this.http.get<ActivityTimeline>(this.root+'/timeline',{params:{...query,size:25,...(after?{after}:{})}});
  }
  contexts(query:Pick<ActivityQuery,'from'|'to'>){
    return this.http.get<ActivityTimerContext[]>(this.root+'/contexts',{params:query});
  }
  rules(){return this.http.get<ActivityRule[]>(this.root+'/rules');}
  saveRule(value:RuleInput, previous?:ActivityRule){
    return previous
      ? this.http.put<ActivityRule>(this.root+'/rules/'+encodeURIComponent(previous.id),value,{params:{baseRevision:previous.revision}})
      : this.http.post<ActivityRule>(this.root+'/rules',value);
  }
  deleteRule(rule:ActivityRule){
    return this.http.delete<void>(this.root+'/rules/'+encodeURIComponent(rule.id),{params:{baseRevision:rule.revision}});
  }
  setDailyLimit(device:string, app:string, minutes:number|null, timezone:string){
    const path=`${this.root}/devices/${encodeURIComponent(device)}/daily-limits/${encodeURIComponent(app)}`;
    return minutes===null ? this.http.delete<void>(path)
      : this.http.put<void>(path,{limitSeconds:minutes*60,timezone});
  }
  exclusions(){return this.http.get<ActivityTarget[]>(this.root+'/exclusions');}
  addExclusion(value:ActivityTarget){return this.http.post<ActivityTarget>(this.root+'/exclusions',value);}
  removeExclusion(value:ActivityTarget){
    return this.http.delete<void>(this.root+'/exclusions',{params:{targetType:value.targetType,target:value.target}});
  }
  purge(query:{from:string; to:string; deviceId?:string}){
    return this.http.delete<{deleted:number}>(this.root+'/history',{params:query});
  }
}
