import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';

export type TargetType = 'APP'|'DOMAIN'|'FEATURE';
export interface ActivityExclusion { targetType:TargetType; target:string }
export type ActivityCategory = 'WORK'|'STUDY'|'COMMUNICATION'|'SOCIAL'|'ENTERTAINMENT'|'OTHER';
export type DesktopPlatform = 'MACOS' | 'WINDOWS' | 'LINUX';
export interface DesktopAgent { id: string; name: string; platform: DesktopPlatform; online: boolean; lastSeenAt: string | null }
export interface AgentCredential { deviceId: string; token: string }
export interface ActivityDevice { id:string; name:string; platform:string; syncEnabled:boolean; lastRecordedAt?:string|null }
export interface ActivityTime { totalMillis:number; focusMillis:number; habitMillis:number; outsideTimerMillis:number; blockedAttempts:number }
export interface ActivityBucket { type:string; key:string; label?:string; pageTitle?:string; time:ActivityTime }
export interface ActivityReport {
  from:string; to:string; timezone:string; total:ActivityTime;
  devices:ActivityBucket[]; targets:ActivityBucket[]; categories:ActivityBucket[]; days:ActivityBucket[]; states:ActivityBucket[];
}
export interface ActivityItem {
  id:string; deviceId:string; kind:'USAGE'|'BLOCKED'|'STATE'; targetType:TargetType|'DEVICE';
  target:string; application:string|null; appName?:string; pageTitle?:string; category:ActivityCategory;
  startedAt:string; endedAt:string|null; time:ActivityTime;
}
export interface ActivityTimeline { items:ActivityItem[]; nextCursor:string|null }
export interface ActivityCoverage {
  dayMillis:number; screenMillis:number; timerMillis:number; manualMillis:number;
  unknownMillis:number; remainingMillis:number; gaps:{from:string;to:string}[];
  startsAt?:string; endsAt?:string; elapsedUntil?:string; details?:ActivityDayInterval[];
}
export interface ActivityDayInterval {kind:string;key:string;label:string;device:string|null;from:string;to:string;mode?:'NORMAL'|'POMODORO'|null;pageTitle?:string|null}
export interface ActivityAppIcon { target: string; png: string }
export interface ActivityTimerContext {
  context:'FOCUS'|'HABIT'; id:string; workspaceId:string|null; from:string; to:string;
}
type ActivityQuery = {from:string; to:string; deviceId?:string; category?:ActivityCategory; respectPrivacy?:boolean};

@Injectable({providedIn:'root'})
export class ActivityApi {
  private readonly http=inject(HttpClient);
  private readonly root='/api/activity';

  desktopAgents() {
    return this.http.get<DesktopAgent[]>(this.root + '/agents');
  }
  createAgent(name: string, platform: DesktopPlatform) {
    return this.http.post<AgentCredential>(this.root + '/agents', { name, platform });
  }
  revokeAgent(deviceId: string) {
    return this.http.delete<void>(this.root + '/agents/' + encodeURIComponent(deviceId));
  }
  devices(){return this.http.get<ActivityDevice[]>(this.root+'/devices');}
  exclusions(){return this.http.get<ActivityExclusion[]>(this.root+'/exclusions');}
  addExclusion(value:ActivityExclusion){return this.http.post<ActivityExclusion>(this.root+'/exclusions',value);}
  removeExclusion(value:ActivityExclusion){
    return this.http.delete<void>(this.root+'/exclusions',{params:{targetType:value.targetType,target:value.target}});
  }
  appIcons(targets: readonly string[]){
    return this.http.get<ActivityAppIcon[]>(this.root+'/icons',{params:{targets:targets.join(',')}});
  }
  report(query:ActivityQuery,timezone:string,respectPrivacy=false){
    return this.http.get<ActivityReport>(this.root+'/report',{params:{...query,timezone,...(respectPrivacy ? {respectPrivacy:true} : {})}});
  }
  coverage(date:string,timezone:string,detail=false){
    return this.http.get<ActivityCoverage>(this.root+'/coverage',{params:{date,timezone,...(detail ? {detail:true} : {})}});
  }
  timeline(query:ActivityQuery,after?:string){
    return this.http.get<ActivityTimeline>(this.root+'/timeline',{params:{...query,size:25,...(after?{after}:{})}});
  }
  contexts(query:Pick<ActivityQuery,'from'|'to'>){
    return this.http.get<ActivityTimerContext[]>(this.root+'/contexts',{params:query});
  }
}
