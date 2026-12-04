import { Component, computed, effect, inject, signal } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { MatIconModule } from '@angular/material/icon';
import { MatTabsModule } from '@angular/material/tabs';
import { HabitCounterComponent } from './habit-counter.component';
import { TodayHistoryComponent } from './today-history.component';
import { WorkspaceService } from '../../workspace.service';
import { FocusPage } from '../focus/focus.page';
import { Api, Event, Task } from '../../api';
import { TaskStore } from '../../task-store.service';
import { InvalidationService } from '../../invalidation.service';
import { DestroyRef } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

@Component({
  standalone: true,
  imports: [RouterLink, MatIconModule, MatTabsModule, FocusPage, HabitCounterComponent, TodayHistoryComponent],
  template: `<main class="today-page">
    <header class="welcome dayora-hero" data-hero="morning">
      <div class="welcome-copy">
        <h1>{{greeting()}}</h1>
      </div>
      <div class="day-summary glass-surface" aria-label="Today's overview">
        <div><strong>{{activeTasks().length}}</strong><span>Tasks</span></div>
        <i aria-hidden="true"></i>
        <div><strong>{{events().length}}</strong><span>Schedule</span></div>
      </div>
    </header>
    <mat-tab-group [selectedIndex]="counterTab()" (selectedIndexChange)="counterTab.set($event)" [preserveContent]="true" animationDuration="160ms">
      <mat-tab label="Focus"><app-focus (counterChanged)="followCounter($event)" /></mat-tab>
      <mat-tab label="Habit"><ng-template matTabContent><app-habit-counter /></ng-template></mat-tab>
    </mat-tab-group>
    <app-today-history [tasks]="tasks()" />
    @if (loading()) { <p class="state glass-surface" role="status"><mat-icon>hourglass_top</mat-icon> Loading…</p> }
    @if (error()) { <p class="state error glass-surface" role="alert">{{error()}} <button (click)="load()">Try again</button></p> }
    @if (!loading() && !error()) {
      <div class="dashboard-grid dayora-reveal">
        <section class="card glass-surface" aria-labelledby="tasks-title">
          <div class="card-head">
            <h2 id="tasks-title"><mat-icon>checklist</mat-icon> Tasks</h2>
            <a routerLink="/tasks">View all <mat-icon>arrow_forward</mat-icon></a>
          </div>
          @if(activeTasks().length){
            <ul class="task-list">
              @for(t of activeTasks().slice(0, 5); track t.id){
                <li><span class="check"></span><span>{{t.title}}</span>
                  @if (t.status === 'IN_PROGRESS' || (typeof t.status === 'object' && t.status.category === 'STARTED')) {
                    <small class="task-progress">In progress</small>
                  }
                </li>
              }
            </ul>
          }@else{
            <div class="empty"><p>No tasks for today</p></div>
          }
        </section>
        <section class="card glass-surface" aria-labelledby="events-title">
          <div class="card-head">
            <h2 id="events-title"><mat-icon>calendar_month</mat-icon> Schedule</h2>
            <a routerLink="/calendar">View all <mat-icon>arrow_forward</mat-icon></a>
          </div>
          @if(scheduleError()){<p role="alert">{{scheduleError()}} <button type="button" (click)="load()">Try again</button></p>}
          @else if(events().length){
            <ul class="event-list">
              @for(e of events().slice(0, 5); track e.id){
                <li><time>{{eventTime(e)}}</time><span>{{e.title}}</span></li>
              }
            </ul>
          }@else{
            <div class="empty"><p>No events today</p></div>
          }
        </section>
      </div>
    }
  </main>`,
  styles: [`
    :host { display: block; }
    .today-page { max-width: 1080px; margin: auto; padding: 32px 20px 56px; color: var(--dayora-text); }
    .welcome { display: flex; justify-content: space-between; align-items: end; gap: 24px; margin: 0 0 24px; }
    .welcome-copy { min-width: 0; }
    .welcome h1 { margin: 0; font-size: clamp(2rem, 4vw, 3rem); letter-spacing: -.055em; line-height: 1.05; font-weight: 750; }
    .welcome-copy p { margin: 9px 0 0; color: var(--dayora-muted); font-size: .9rem; }
    .day-summary { display: flex; align-items: center; gap: 18px; padding: 13px 18px; border: 1px solid var(--dayora-glass-border); border-radius: 16px; color: var(--dayora-muted); white-space: nowrap; }
    .day-summary div { display: grid; gap: 1px; }
    .day-summary strong { color: var(--dayora-text); font-size: 1.25rem; line-height: 1; }
    .day-summary span { font-size: .7rem; font-weight: 700; text-transform: uppercase; letter-spacing: .05em; }
    .day-summary i { width: 1px; height: 30px; background: var(--dayora-glass-border); }

    .dashboard-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
    .card { padding: 20px; border: 1px solid var(--dayora-glass-border); border-radius: 18px; box-shadow: 0 12px 30px rgba(64,57,95,.08); min-height: 190px; }
    .card-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 18px; }
    .card-head h2 { margin: 0; font-size: 1rem; letter-spacing: -.015em; display: inline-flex; align-items: center; gap: 8px; }
    .card-head h2 mat-icon { font-size: 19px; width: 19px; height: 19px; color: var(--dayora-primary); }
    .card-head a { display: inline-flex; align-items: center; gap: 3px; color: var(--dayora-link); font-size: .75rem; font-weight: 750; text-decoration: none; }
    .card-head a:hover { text-decoration: underline; }
    .card-head a mat-icon { font-size: 15px; width: 15px; height: 15px; }

    .task-list, .event-list { display: grid; gap: 8px; margin: 0; padding: 0; list-style: none; }
    .task-list li, .event-list li { display: flex; align-items: center; gap: 10px; min-width: 0; padding: 9px 10px; border-radius: 10px; background: color-mix(in srgb, var(--dayora-primary) 4%, transparent); font-size: .84rem; }
    .task-list li span:last-child, .event-list li span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .check { width: 14px; height: 14px; flex-shrink: 0; border: 1.5px solid var(--dayora-primary); border-radius: 50%; }
    .task-progress { margin-inline-start: auto; color: var(--dayora-muted); white-space: nowrap; }
    .event-list time { min-width: 60px; color: var(--dayora-primary); font-size: .78rem; font-weight: 700; }
    .empty { padding: 32px 0; text-align: center; color: var(--dayora-muted); font-size: .85rem; }
    .empty p { margin: 0; }

    .state { display: flex; align-items: center; gap: 10px; margin: 20px 0; padding: 16px; border-radius: 16px; color: var(--dayora-muted); }
    .state mat-icon { color: var(--dayora-primary); }
    .error { color: #9b3d4b; }
    .state button { margin-left: auto; padding: 6px 12px; border: 0; border-radius: 8px; }

    @media (max-width: 720px) {
      .today-page { padding: 24px 16px 44px; }
      .welcome { flex-direction: column; align-items: stretch; gap: 16px; }
      .day-summary { justify-content: space-around; }
      .hero { flex-direction: column; align-items: flex-start; }
      .primary-cta { align-self: stretch; justify-content: center; }
      .dashboard-grid { grid-template-columns: 1fr; }
    }
  `]
})
export class TodayPage {
  private readonly openedFromHabitLink = inject(ActivatedRoute).snapshot.queryParamMap.get('tab') === 'habits';
  readonly counterTab=signal(this.openedFromHabitLink?1:0);
  private firstCounter = true;
  readonly tasks=computed<Task[]>(()=>this.workspace.selectedId()?this.store.tasks().filter(task=>this.workspace.matches(task)):[]);
  readonly events=signal<Event[]>([]); readonly scheduleError=signal(''); readonly loading=signal(true); readonly error=signal(''); private request=0;
  constructor(private api:Api, public workspace:WorkspaceService, private store:TaskStore, invalidation:InvalidationService, private destroy:DestroyRef){
    invalidation.invalidated.pipe(takeUntilDestroyed(destroy)).subscribe(()=>this.load());
    effect(onCleanup=>{const id=workspace.selectedId(),request=++this.request;onCleanup(()=>this.request++);this.load(id,request);});
  }
  greeting(){const h=new Date().getHours();return h<12?'Good morning':h<18?'Good afternoon':'Good evening'}
  followCounter(counter: 'focus'|'habit'|null) {
    const keepHabitLink = this.firstCounter && this.openedFromHabitLink && counter === 'focus';
    this.firstCounter = false;
    if (counter && !keepHabitLink) this.counterTab.set(counter === 'habit' ? 1 : 0);
  }
  workspaceName(){return this.workspace.workspaces().find(w=>w.id===this.workspace.selectedId())?.name||'No workspace selected'}
  activeTasks(){return this.tasks().filter(t=>!t.completedAt &&
    (typeof t.status==='object' ? ['UNSTARTED','STARTED'].includes(t.status.category) : !t.status||['TODO','IN_PROGRESS'].includes(t.status)))}
  private current(id:string,request:number){return this.request===request&&this.workspace.selectedId()===id}
  load(id=this.workspace.selectedId(),request=++this.request){
    this.loading.set(true);this.error.set('');this.scheduleError.set('');this.events.set([]);if(!id){this.loading.set(false);return;}
    const start=new Date();start.setHours(0,0,0,0);const end=new Date(start);end.setDate(end.getDate()+1);
    void this.store.load().then(()=>{if(this.current(id,request)&&this.store.status().startsWith('Tasks could'))this.error.set(this.store.status());});
    this.api.events(start.toISOString(),end.toISOString(),id).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next:events=>{if(this.current(id,request)){this.events.set(events.filter(e=>this.workspace.matches(e)).sort((a,b)=>Date.parse(a.startsAt)-Date.parse(b.startsAt)));this.loading.set(false);}},
      error:()=>{if(this.current(id,request)){this.scheduleError.set('Schedule could not be loaded.');this.loading.set(false);}}
    });
  }
  eventTime(e:Event){return new Intl.DateTimeFormat('en-US',{hour:'numeric',minute:'2-digit'}).format(new Date(e.startsAt))}
}
