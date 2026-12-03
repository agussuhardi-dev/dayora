import { Injectable, inject, signal } from '@angular/core';
import { HttpClient, HttpContext, HttpContextToken, HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { ActivatedRouteSnapshot, Router, RouterStateSnapshot, UrlTree } from '@angular/router';
import { Observable, TimeoutError, catchError, map, of, retry, throwError, tap, switchMap, timeout, timer } from 'rxjs';
import { LocalStore } from './local-store';

const CHECKING_SESSION = new HttpContextToken(() => false);

export interface Workspace { id:string; name:string }
export interface Label { id:string; workspaceId:string; name:string; color:string }
export type TaskStatusCategory = 'UNSTARTED'|'STARTED'|'COMPLETED'|'CANCELED';
export interface TaskStatus { id:string; workspaceId:string; name:string; category:TaskStatusCategory; color:string; position:number; isDefault:boolean; archived:boolean }
export interface Project { id:string; workspaceId:string; name:string; color?:string; archived:boolean; revision:number; totalTasks:number; completedTasks:number }
export interface Task { id:string; workspaceId?:string; projectId?:string; statusId?:string; status?:'TODO'|'IN_PROGRESS'|'DONE'|'CANCELED'|TaskStatus; title:string; notes?:string; priority?:string; dueDate?:string; completedAt?:string; revision:number }
export interface Event { id:string; workspaceId?:string; taskId?:string|null; projectId?:string|null; kind?:'EVENT'|'TIME_BLOCK'; title:string; startsAt:string; endsAt:string; timezone:string; category?:string; color?:string; revision:number }
export interface Focus { id:string; workspaceId?:string; state:string; durationSeconds:number; activeDurationSeconds:number; runningSince:string|null; taskId?:string|null; habitId?:string|null; mode?:'NORMAL'|'POMODORO'; phase?:'FOCUS'|'SHORT_BREAK'|'LONG_BREAK'; completedFocusCount?:number; focusDurationMinutes?:number; shortBreakDurationMinutes?:number; longBreakDurationMinutes?:number; cyclesBeforeLongBreak?:number }
export interface FocusHabitCheckIn { sessionId:string; habitId:string; name:string; date:string; checkedIn:boolean }
export interface Note { id:string; workspaceId?:string; title:string; body:string; bodyFormat?:NoteFormat; revision:number }
export type NoteFormat = 'PLAIN_TEXT' | 'MARKDOWN';
export interface AnalyticsSummary { focusSeconds:number; completedSessions:number; completedTasks:number; completedHabits:number; manualSeconds:number }
export interface AnalyticsDay extends AnalyticsSummary { date:string }
export interface TimeEntryInput { workspaceId?:string; taskId?:string|null; startedAt:string; endedAt:string }
export interface TimeEntry extends TimeEntryInput {
  id:string; revision:number; source:'FOCUS'|'MANUAL'; durationSeconds:number; focusSessionId?:string|null;
}
export interface HabitGoal { weekStart:string; weekEndExclusive:string; effectiveWeek:string|null; targetCount:number|null; completedCount:number; reached:boolean }
export interface HabitReminder { localTime:string; timezone:string }
export interface Habit { id:string; workspaceId:string; name:string; color:string|null; frequency:'DAILY'|'WEEKLY'; weekdays:string|null; archived:boolean; revision:number; createdAt:string; updatedAt:string }
export interface HabitLog { habitId:string; date:string; createdAt:string }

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
  analyticsSummary(from:string,to:string,timezone:string,workspaceId:string){ return this.http.get<AnalyticsSummary>('/api/analytics/summary',{params:{from,to,timezone,workspaceId}}); }
  analyticsDaily(from:string,to:string,timezone:string,workspaceId:string){ return this.http.get<AnalyticsDay[]>('/api/analytics/daily',{params:{from,to,timezone,workspaceId}}); }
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
  focusHabitCheckIn(workspaceId:string){
    return this.http.get<{checkIn:FocusHabitCheckIn|null}>('/api/focus/habit-check-in',{params:{workspaceId}});
  }
  checkInFocusHabit(sessionId:string){
    return this.http.post<FocusHabitCheckIn>(`/api/focus/${encodeURIComponent(sessionId)}/habit-check-in`,{});
  }
  focusAction(id:string,action:'pause'|'resume'|'complete'|'cancel'){ return this.http.post<Focus>(`/api/focus/${id}/${action}`,{}); }
  nextFocus(id:string){ return this.http.post<Focus>(`/api/focus/${id}/next`,{}); }
  focus(id:string){ return this.http.get<Focus>(`/api/focus/${id}`); }
  currentFocus(){ return this.http.get<Focus|null>('/api/focus/current'); }
  focusStatus(){ return this.http.get<{current:Focus|null;latest:Focus|null;epochMillis:number}>('/api/focus/status'); }
  focusHistory(workspaceId?:string){ return this.http.get<Focus[]>(`/api/focus/history${workspaceId?'?workspaceId='+encodeURIComponent(workspaceId):''}`); }
  habits(workspaceId:string){return this.http.get<Habit[]>(`/api/workspaces/${encodeURIComponent(workspaceId)}/habits`);}
  createHabit(workspaceId:string,v:Partial<Habit>){return this.http.post<Habit>(`/api/workspaces/${encodeURIComponent(workspaceId)}/habits`,v);}
  updateHabit(workspaceId:string,h:Habit){return this.http.put<Habit>(`/api/workspaces/${encodeURIComponent(workspaceId)}/habits/${encodeURIComponent(h.id)}?baseRevision=${h.revision}`,h);}
  archiveHabit(workspaceId:string,h:Habit){return this.updateHabit(workspaceId,{...h,archived:true});}
  deleteHabit(workspaceId:string,h:Habit){return this.http.delete<void>(`/api/workspaces/${encodeURIComponent(workspaceId)}/habits/${encodeURIComponent(h.id)}?baseRevision=${h.revision}`);}
  completeHabit(workspaceId:string,id:string,date:string){return this.http.post<HabitLog>(`/api/workspaces/${encodeURIComponent(workspaceId)}/habits/${encodeURIComponent(id)}/logs/${date}`,{});}
  uncompleteHabit(workspaceId:string,id:string,date:string){return this.http.delete<void>(`/api/workspaces/${encodeURIComponent(workspaceId)}/habits/${encodeURIComponent(id)}/logs/${date}`);}
  habitLogs(workspaceId:string,id:string,from:string,to:string){return this.http.get<HabitLog[]>(`/api/workspaces/${encodeURIComponent(workspaceId)}/habits/${encodeURIComponent(id)}/logs?from=${from}&to=${to}`);}
  habitStreak(workspaceId:string,id:string,date?:string){return this.http.get<{current:number}>(`/api/workspaces/${encodeURIComponent(workspaceId)}/habits/${encodeURIComponent(id)}/streak${date?'?date='+date:''}`);}
  private habitUrl(workspaceId:string,id:string){return `/api/workspaces/${encodeURIComponent(workspaceId)}/habits/${encodeURIComponent(id)}`;}
  habitGoal(workspaceId:string,id:string,week?:string){return this.http.get<HabitGoal>(this.habitUrl(workspaceId,id)+'/goal',{params:week?{week}:{}});}
  setHabitGoal(workspaceId:string,id:string,targetCount:number,effectiveWeek?:string){return this.http.put<HabitGoal>(this.habitUrl(workspaceId,id)+'/goal',{targetCount,effectiveWeek});}
  clearHabitGoal(workspaceId:string,id:string,effectiveWeek?:string){return this.http.delete<void>(this.habitUrl(workspaceId,id)+'/goal',{params:effectiveWeek?{effectiveWeek}:{}});}
  habitReminder(workspaceId:string,id:string){return this.http.get<HabitReminder>(this.habitUrl(workspaceId,id)+'/reminder');}
  setHabitReminder(workspaceId:string,id:string,localTime:string){return this.http.put<HabitReminder>(this.habitUrl(workspaceId,id)+'/reminder',{localTime});}
  clearHabitReminder(workspaceId:string,id:string){return this.http.delete<void>(this.habitUrl(workspaceId,id)+'/reminder');}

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
    if(e.status===401 && req.url.startsWith('/api/') && !req.url.endsWith('/csrf') && !req.url.endsWith('/login')){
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
