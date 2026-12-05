import { Injectable, inject, signal } from '@angular/core';
import { HttpClient, HttpContext, HttpContextToken, HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { ActivatedRouteSnapshot, Router, RouterStateSnapshot, UrlTree } from '@angular/router';
import { Observable, TimeoutError, catchError, map, of, retry, throwError, tap, switchMap, timeout, timer } from 'rxjs';
import { LocalStore } from './local-store';
import type { ActivityFilters } from './features/activity/activity.api';

const CHECKING_SESSION = new HttpContextToken(() => false);
const VERIFYING_PUSH = new HttpContextToken(() => false);

export interface Workspace { id:string; name:string }
export interface Label { id:string; workspaceId:string; name:string; color:string }
export type TaskStatusCategory = 'UNSTARTED'|'STARTED'|'COMPLETED'|'CANCELED';
export interface TaskStatus { id:string; workspaceId:string; name:string; category:TaskStatusCategory; color:string; position:number; isDefault:boolean; archived:boolean }
export interface Project { id:string; workspaceId:string; name:string; color?:string; archived:boolean; revision:number; totalTasks:number; completedTasks:number }
export interface Task { id:string; workspaceId?:string; projectId?:string; statusId?:string; status?:'TODO'|'IN_PROGRESS'|'DONE'|'CANCELED'|TaskStatus; title:string; notes?:string; priority?:string; dueDate?:string; completedAt?:string; revision:number }
export interface Event { id:string; workspaceId?:string; taskId?:string|null; projectId?:string|null; kind?:'EVENT'|'TIME_BLOCK'; title:string; startsAt:string; endsAt:string; timezone:string; category?:string; color?:string; revision:number }
export interface Focus { id:string; workspaceId?:string; state:string; durationSeconds:number; activeDurationSeconds:number; startedAt?:string; runningSince:string|null; endedAt?:string|null; taskId?:string|null; habitId?:string|null; mode?:'NORMAL'|'POMODORO'; phase?:'FOCUS'|'SHORT_BREAK'|'LONG_BREAK'; completedFocusCount?:number; focusDurationMinutes?:number; shortBreakDurationMinutes?:number; longBreakDurationMinutes?:number; cyclesBeforeLongBreak?:number }
export interface Note { id:string; workspaceId?:string; title:string; body:string; bodyFormat?:NoteFormat; revision:number; createdAt?:string; updatedAt?:string }
export type NoteFormat = 'PLAIN_TEXT' | 'MARKDOWN';
export interface AnalyticsSummary {
  focusSeconds:number; completedSessions:number; completedTasks:number; completedHabits:number;
  manualSeconds:number; habitSeconds?:number; habitHistorySeconds?:number; focusHistorySeconds?:number; breakSeconds?:number;
  usageMillis?:number;
}
export interface AnalyticsDay extends AnalyticsSummary { date:string }
export interface TimeEntryInput { workspaceId?:string; taskId?:string|null; startedAt:string; endedAt:string }
export interface TimeEntry extends TimeEntryInput {
  id:string; revision:number; source:'FOCUS'|'MANUAL'; durationSeconds:number; focusSessionId?:string|null;
}
export interface HabitGoal { weekStart:string; weekEndExclusive:string; effectiveWeek:string|null; targetCount:number|null; completedCount:number; reached:boolean }
export interface HabitReminder { localTime:string; timezone:string }
export interface Habit { id:string; emoji?:string|null; dailyTargetMinutes?:number|null; name:string; color:string|null; frequency:'DAILY'|'WEEKLY'; weekdays:string|null; archived:boolean; revision:number; createdAt:string; updatedAt:string }
export interface HabitTimer { id:string; habitId:string; name:string; startedAt:string; endedAt:string|null; date:string|null; checkedIn:boolean; counted?:boolean; source?:'MANUAL'|'ANDROID_SLEEP_ESTIMATE' }
export interface HabitTimerStatus { current:HabitTimer|null; latest:HabitTimer|null; epochMillis:number }
export interface HabitLog { habitId:string; date:string; createdAt:string }
export interface HabitTemplate {
  code: string; category: string; name: string; nameId: string; emoji: string;
  dailyTargetMinutes: number|null; frequency: Habit['frequency']; weekdays: string|null;
}
export interface SignedInDevice { id:string; name:string; signedInAt:string; lastActivityAt:string; current:boolean }
export interface AndroidSignInStatus { deviceName: string; confirmation: string; approved: boolean; completed: boolean }

@Injectable({providedIn:'root'}) export class Api {
  online = signal(navigator.onLine);
  csrf = signal<{headerName:string;token:string}|null>(null);
  constructor(private http:HttpClient) { addEventListener('online',()=>this.online.set(true)); addEventListener('offline',()=>this.online.set(false)); }
  loadCsrf() { return this.http.get<{headerName:string;token:string}>('/api/auth/csrf').pipe(tap(token=>this.csrf.set(token))); }
  login(username:string,password:string) {
    const body=new URLSearchParams({username,password});
    return this.loadCsrf().pipe(
      switchMap(()=>this.http.post('/api/auth/login',body.toString(),{headers:{'Content-Type':'application/x-www-form-urlencoded'}})),
      switchMap(()=>this.loadCsrf()),
    );
  }
  register(username:string,password:string,timezone:string) {
    return this.loadCsrf().pipe(
      tap(token => this.csrf.set(token)),
      switchMap(() => this.http.post('/api/auth/register',{username,password,timezone})),
    );
  }
  logout(){ return this.http.post('/api/auth/logout',{}); }
  me(checkingSession=false){
    return this.http.get<{id:string}>('/api/auth/me',{context:new HttpContext().set(CHECKING_SESSION,checkingSession)})
      .pipe(switchMap(user=>this.loadCsrf().pipe(map(()=>user))));
  }
  recordSessionActivity(){return this.http.post<void>('/api/auth/activity',{});}
  verifyPushSession() {
    return this.http.get<{sessionKey:string}>('/api/auth/me',{context:new HttpContext().set(VERIFYING_PUSH,true)});
  }
  signedInDevices(){return this.http.get<SignedInDevice[]>('/api/auth/sessions');}
  createAndroidSignIn() {
    return this.http.post<{ id: string; challenge: string }>('/api/auth/android-qr', {});
  }
  androidSignInStatus(id: string) {
    return this.http.get<AndroidSignInStatus>(`/api/auth/android-qr/${encodeURIComponent(id)}`);
  }
  approveAndroidSignIn(id: string, confirmation: string) {
    return this.http.post<void>(`/api/auth/android-qr/${encodeURIComponent(id)}/approve`, { confirmation });
  }
  cancelAndroidSignIn(id: string) {
    return this.http.delete<void>(`/api/auth/android-qr/${encodeURIComponent(id)}`);
  }
  signOutDevice(id:string){return this.http.delete<void>(`/api/auth/sessions/${encodeURIComponent(id)}`);}
  signOutOtherDevices(){return this.http.delete<{count:number}>('/api/auth/sessions/others');}
  analyticsSummary(from:string,to:string,timezone:string,workspaceId:string,filters:ActivityFilters={}){ return this.http.get<AnalyticsSummary>('/api/analytics/summary',{params:{from,to,timezone,workspaceId,...filters}}); }
  analyticsDaily(from:string,to:string,timezone:string,workspaceId:string,filters:ActivityFilters={}){ return this.http.get<AnalyticsDay[]>('/api/analytics/daily',{params:{from,to,timezone,workspaceId,...filters}}); }
  timeEntries(from:string,to:string,workspaceId:string){return this.http.get<TimeEntry[]>('/api/time-entries',{params:{from,to,workspaceId}});}
  createTimeEntry(value:TimeEntryInput){return this.http.post<TimeEntry>('/api/time-entries',value);}
  updateTimeEntry(entry:TimeEntry,value:TimeEntryInput){return this.http.put<TimeEntry>(`/api/time-entries/${encodeURIComponent(entry.id)}`,value,{params:{baseRevision:entry.revision}});}
  deleteTimeEntry(entry:TimeEntry){return this.http.delete<void>(`/api/time-entries/${encodeURIComponent(entry.id)}`,{params:{baseRevision:entry.revision}});}
  note(id:string){ return this.http.get<Note>(`/api/notes/${encodeURIComponent(id)}`); }
  notes(workspaceId:string,q=''){ return this.http.get<Note[]>('/api/notes',{params:{workspaceId,...(q?{q}:{})}}); }
  createNote(v:Pick<Note,'title'|'body'|'workspaceId'|'bodyFormat'>){ return this.http.post<Note>('/api/notes',v); }
  updateNote(n:Note){ return this.http.put<Note>(`/api/notes/${encodeURIComponent(n.id)}?baseRevision=${n.revision}`,{title:n.title,body:n.body,bodyFormat:n.bodyFormat}); }
  deleteNote(n:Note){ return this.http.delete<void>(`/api/notes/${encodeURIComponent(n.id)}?baseRevision=${n.revision}`); }
  workspaces(){ return this.http.get<Workspace[]>('/api/workspaces'); }
  projects(workspaceId:string){return this.http.get<Project[]>(`/api/workspaces/${encodeURIComponent(workspaceId)}/projects`);}
  createProject(workspaceId:string,v:{name:string;color?:string;archived?:boolean}){return this.http.post<Project>(`/api/workspaces/${encodeURIComponent(workspaceId)}/projects`,v);}
  updateProject(workspaceId:string,p:Project){return this.http.put<Project>(`/api/workspaces/${encodeURIComponent(workspaceId)}/projects/${encodeURIComponent(p.id)}?baseRevision=${p.revision}`,p);}
  deleteProject(workspaceId:string,p:Project){return this.http.delete<void>(`/api/workspaces/${encodeURIComponent(workspaceId)}/projects/${encodeURIComponent(p.id)}?baseRevision=${p.revision}`);}
  createWorkspace(v:{name:string}){ return this.http.post<Workspace>('/api/workspaces',v); }
  tasks(page=0){ return this.http.get<{content:Task[];totalElements:number}>(`/api/tasks?page=${page}&size=100`); }
  createTask(v:Partial<Task>){ return this.http.post<Task>('/api/tasks',v); }
  updateTask(t:Task){ return this.http.put<Task>(`/api/tasks/${t.id}?baseRevision=${t.revision}`,t); }
  assignTaskProject(t:Task,projectId:string|null){return this.http.put<Task>(`/api/tasks/${t.id}/project?baseRevision=${t.revision}`,{projectId});}
  deleteTask(t:Task){ return this.http.delete(`/api/tasks/${t.id}?baseRevision=${t.revision}`); }
  taskStatuses(workspaceId:string){ return this.http.get<TaskStatus[]>(`/api/workspaces/${encodeURIComponent(workspaceId)}/task-statuses`); }
  createTaskStatus(workspaceId:string,v:Pick<TaskStatus,'name'|'category'|'color'>){ return this.http.post<TaskStatus>(`/api/workspaces/${encodeURIComponent(workspaceId)}/task-statuses`,v); }
  updateTaskStatus(workspaceId:string,id:string,v:Partial<Pick<TaskStatus,'name'|'category'|'color'|'isDefault'>>){ return this.http.patch<TaskStatus>(`/api/workspaces/${encodeURIComponent(workspaceId)}/task-statuses/${encodeURIComponent(id)}`,v); }
  reorderTaskStatuses(workspaceId:string,statusIds:string[]){ return this.http.post<TaskStatus[]>(`/api/workspaces/${encodeURIComponent(workspaceId)}/task-statuses/reorder`,{statusIds}); }
  archiveTaskStatus(workspaceId:string,id:string,replacementStatusId?:string){ return this.http.post<TaskStatus>(`/api/workspaces/${encodeURIComponent(workspaceId)}/task-statuses/${encodeURIComponent(id)}/archive`,replacementStatusId?{replacementStatusId}:{}); }
  restoreTaskStatus(workspaceId:string,id:string){ return this.http.post<TaskStatus>(`/api/workspaces/${encodeURIComponent(workspaceId)}/task-statuses/${encodeURIComponent(id)}/restore`,{}); }
  deleteTaskStatus(workspaceId:string,id:string){ return this.http.delete<void>(`/api/workspaces/${encodeURIComponent(workspaceId)}/task-statuses/${encodeURIComponent(id)}`); }
  labels(workspaceId:string){ return this.http.get<Label[]>(`/api/workspaces/${encodeURIComponent(workspaceId)}/labels`); }
  createLabel(workspaceId:string,v:{name:string;color:string}){ return this.http.post<Label>(`/api/workspaces/${encodeURIComponent(workspaceId)}/labels`,v); }
  deleteLabel(workspaceId:string,labelId:string){ return this.http.delete(`/api/workspaces/${encodeURIComponent(workspaceId)}/labels/${encodeURIComponent(labelId)}`); }
  taskLabels(taskId:string){ return this.http.get<Label[]>(`/api/tasks/${encodeURIComponent(taskId)}/labels`); }
  setTaskLabels(taskId:string,labelIds:string[]){ return this.http.put<Label[]>(`/api/tasks/${encodeURIComponent(taskId)}/labels`,{labelIds}); }
  events(from:string,to:string,workspaceId?:string){ return this.http.get<Event[]>(`/api/calendar?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}${workspaceId?'&workspaceId='+encodeURIComponent(workspaceId):''}`); }
  createEvent(v:Partial<Event>){ return this.http.post<Event>('/api/calendar',v); }
  updateEvent(e:Event){ return this.http.put<Event>(`/api/calendar/${e.id}?baseRevision=${e.revision}`,e); }
  deleteEvent(e:Event){ return this.http.delete(`/api/calendar/${e.id}?baseRevision=${e.revision}`); }
  startFocus(durationSeconds:number,taskId?:string,mode:'NORMAL'|'POMODORO'='NORMAL',config?:Pick<Focus,'focusDurationMinutes'|'shortBreakDurationMinutes'|'longBreakDurationMinutes'|'cyclesBeforeLongBreak'>,workspaceId?:string,habitId?:string){ return this.http.post<Focus>('/api/focus',{mode, ...(workspaceId ? {workspaceId}:{}), ...(taskId ? {taskId}:{}), ...(habitId ? {habitId}:{}), ...(mode==='NORMAL' ? {durationSeconds}: config)}); }
  focusAction(id:string,action:'pause'|'resume'|'complete'|'cancel'){ return this.http.post<Focus>(`/api/focus/${id}/${action}`,{}); }
  nextFocus(id:string){ return this.http.post<Focus>(`/api/focus/${id}/next`,{}); }
  focus(id:string){ return this.http.get<Focus>(`/api/focus/${id}`); }
  currentFocus(){ return this.http.get<Focus|null>('/api/focus/current'); }
  focusStatus(){ return this.http.get<{current:Focus|null;latest:Focus|null;epochMillis:number;habitCounterRunning?:boolean}>('/api/focus/status'); }
  focusHistory(workspaceId?:string,since?:string){
    return this.http.get<Focus[]>('/api/focus/history',{params:{...(workspaceId?{workspaceId}:{}),...(since?{since}:{})}});
  }
  habitDailyProgress(date:string){
    return this.http.get<{habitId:string;trackedSeconds:number}[]>('/api/habits/daily-progress',{params:{date}});
  }
  habitCounter(){return this.http.get<HabitTimerStatus>('/api/habit-counter');}
  startHabitTimer(habitId:string){return this.http.post<HabitTimer>('/api/habit-counter',{habitId});}
  finishHabitTimer(id:string){return this.http.post<HabitTimer>(`/api/habit-counter/${encodeURIComponent(id)}/finish`,{});}
  habits(){return this.http.get<Habit[]>('/api/habits');}
  habitTemplates(){return this.http.get<HabitTemplate[]>('/api/habits/templates');}
  createHabit(value:Partial<Habit>){return this.http.post<Habit>('/api/habits',value);}
  updateHabit(habit:Habit){return this.http.put<Habit>(this.habitUrl(habit.id),habit,{params:{baseRevision:habit.revision}});}
  archiveHabit(habit:Habit){return this.updateHabit({...habit,archived:true});}
  deleteHabit(habit:Habit){return this.http.delete<void>(this.habitUrl(habit.id),{params:{baseRevision:habit.revision}});}
  habitLogs(id:string,from:string,to:string){return this.http.get<HabitLog[]>(this.habitUrl(id)+'/logs',{params:{from,to}});}
  habitStreak(id:string,date:string){return this.http.get<{current:number}>(this.habitUrl(id)+'/streak',{params:{date}});}
  private habitUrl(id:string){return `/api/habits/${encodeURIComponent(id)}`;}
  habitGoal(id:string,week?:string){return this.http.get<HabitGoal>(this.habitUrl(id)+'/goal',{params:week?{week}:{}});}
  setHabitGoal(id:string,targetCount:number,effectiveWeek?:string){return this.http.put<HabitGoal>(this.habitUrl(id)+'/goal',{targetCount,effectiveWeek});}
  clearHabitGoal(id:string,effectiveWeek?:string){return this.http.delete<void>(this.habitUrl(id)+'/goal',{params:effectiveWeek?{effectiveWeek}:{}});}
  habitReminder(id:string){return this.http.get<HabitReminder>(this.habitUrl(id)+'/reminder');}
  setHabitReminder(id:string,localTime:string){return this.http.put<HabitReminder>(this.habitUrl(id)+'/reminder',{localTime});}
  clearHabitReminder(id:string){return this.http.delete<void>(this.habitUrl(id)+'/reminder');}

}

export const authInterceptor: HttpInterceptorFn = (req,next) => {
  const api = inject(Api);
  const router = inject(Router);
  const store = inject(LocalStore);
  req = req.clone({withCredentials:true});
  if (req.method !== 'GET' && req.method !== 'HEAD' && req.url.startsWith('/api/')) {
    const csrf = api.csrf();
    if (csrf) req = req.clone({setHeaders:{[csrf.headerName]:csrf.token}});
  }
  return next(req).pipe(catchError((e:HttpErrorResponse)=>{
    if(e.status===401 && !req.context.get(VERIFYING_PUSH) && req.url.startsWith('/api/') && !req.url.endsWith('/csrf') && !req.url.endsWith('/login')){
      api.csrf.set(null);
      store.setOwner(null);
      if(!req.context.get(CHECKING_SESSION))void router.navigateByUrl('/login');
    }
    return throwError(()=>e);
  }));
};

@Injectable({providedIn:'root'})
export class AuthGuard {
  constructor(private api:Api,private router:Router){}
  canActivate(_route:ActivatedRouteSnapshot,state:RouterStateSnapshot):Observable<boolean|UrlTree>{
    return this.api.me(true).pipe(
      timeout(5000),
      retry({count:2,delay:(error,attempt)=>{
        if(error instanceof TimeoutError || error.status===0 || error.status>=500)return timer(attempt*750);
        return throwError(()=>error);
      }}),
      map(()=>true),
      catchError(error=>of(error.status===401
        ? this.router.createUrlTree(['/login'])
        : this.router.createUrlTree(['/session-unavailable'],{queryParams:{returnTo:state.url}}))),
    );
  }
}
