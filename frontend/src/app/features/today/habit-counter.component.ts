import { Component, DestroyRef, effect, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { firstValueFrom, forkJoin, fromEvent, Observable } from 'rxjs';
import { Api, Habit, HabitTimer, HabitTimerStatus } from '../../api';
import { InvalidationService } from '../../invalidation.service';
import { WorkspaceService } from '../../workspace.service';

@Component({
  selector:'app-habit-counter',
  imports:[RouterLink, MatButtonModule, MatIconModule],
  template:`
    <section class="glass-surface counter" aria-label="Habit counter">
      <header><div><h2>Habit</h2><p>{{current()?.name || 'Choose a habit to start timing.'}}</p></div>
        <a mat-button routerLink="/habits">Manage habits</a></header>
      <div class="timer" role="timer" aria-label="Habit elapsed time">{{elapsed()}}</div>
      @if(!current()){
        <div class="habits" role="group" aria-label="Choose a habit">
          @for(habit of habits();track habit.id){
            <button mat-stroked-button type="button" [attr.aria-pressed]="selection()===habit.id" (click)="selection.set(habit.id)">
              @if(selection()===habit.id){<mat-icon>check</mat-icon>}@if(habit.emoji){<span aria-hidden="true">{{habit.emoji}} </span>}{{habit.name}}
            </button>
          } @empty {
            @if(!loading()){<p>Add a habit to use the counter.</p>}
          }
        </div>
        <button mat-flat-button type="button" [disabled]="loading()||busy()||!selection()||!api.online()" (click)="start()">
          <mat-icon>play_arrow</mat-icon>Play
        </button>
      } @else {
        <button mat-flat-button type="button" [disabled]="busy()||!api.online()" (click)="finish()"><mat-icon>stop</mat-icon>Finish</button>
        <p>{{now()-parseStart(current()!)>180000 ? 'This session will count when you finish.' : 'Sessions longer than 3 minutes count automatically.'}}</p>
      }
      @if(!current() && latest(); as entry){
        <div class="finished">
          <span><strong>{{entry.name}}</strong> · {{formatDuration(seconds(entry))}}</span>
          <span role="status">{{entry.counted ? 'Recorded automatically' : 'Too short to record'}}</span>
        </div>
      }
      @if(error()){<p role="alert">{{error()}} <button mat-button type="button" (click)="refresh()">Retry</button></p>}
    </section>
  `,
  styles:[`
    .counter{margin-block:12px 20px;padding:clamp(16px,4vw,30px);border-radius:20px;border:1px solid var(--dayora-glass-border)}
    header,.finished{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:8px}
    h2,p{margin:0} p{color:var(--dayora-muted);margin-block:6px}
    .timer{font-size:clamp(2.25rem,10vw,4.5rem);line-height:1.15;font-variant-numeric:tabular-nums;font-weight:750;margin-block:14px}
    .habits{display:flex;flex-wrap:wrap;gap:8px;margin-bottom:16px}
    .habits [aria-pressed="true"]{background:var(--dayora-hover);color:var(--dayora-primary-dark)}
    .finished{border-top:1px solid var(--dayora-glass-border);margin-top:16px;padding-top:12px}
  `]
})
export class HabitCounterComponent {
  readonly api=inject(Api);
  private readonly workspace=inject(WorkspaceService);
  private readonly destroy=inject(DestroyRef);
  private readonly invalidation=inject(InvalidationService);
  readonly habits=signal<Habit[]>([]);
  readonly selection=signal(inject(ActivatedRoute).snapshot.queryParamMap.get('habit')??'');
  readonly current=signal<HabitTimer|null>(null);
  readonly latest=signal<HabitTimer|null>(null);
  readonly now=signal(Date.now());
  readonly loading=signal(true);
  readonly busy=signal(false);
  readonly error=signal('');
  private request=0;
  private clockOffset=0;

  constructor(){
    effect(()=>{
      const owner=this.workspace.accountId();
      if(!owner){
        this.request++;
        this.habits.set([]);
        this.selection.set('');
        this.current.set(null);
        this.latest.set(null);
        this.loading.set(false);
      }else{
        void this.refresh();
      }
    });
    this.invalidation.invalidated.pipe(takeUntilDestroyed(this.destroy)).subscribe(()=>{
      if(!this.busy())void this.refresh();
    });
    fromEvent(document,'visibilitychange').pipe(takeUntilDestroyed(this.destroy)).subscribe(()=>{
      if(!document.hidden&&!this.busy())void this.refresh();
    });
    effect(onCleanup=>{
      if(!this.current())return;
      const timer=setInterval(()=>this.now.set(Date.now()+this.clockOffset),1000);
      onCleanup(()=>clearInterval(timer));
    });
  }

  async refresh(){
    const owner=this.workspace.accountId();
    if(!owner||!this.api.online()){this.loading.set(false);return;}
    const request=++this.request;
    try{
      const {habits,status}=await firstValueFrom(forkJoin({habits:this.api.habits(),status:this.api.habitCounter()}).pipe(takeUntilDestroyed(this.destroy)));
      if(request!==this.request||owner!==this.workspace.accountId())return;
      const active=habits.filter(habit=>!habit.archived);
      this.habits.set(active);
      if(!active.some(habit=>habit.id===this.selection()))this.selection.set('');
      this.apply(status);
      this.error.set('');
    }catch{
      if(request===this.request)this.error.set('Could not load the habit counter.');
    }finally{
      if(request===this.request)this.loading.set(false);
    }
  }

  parseStart(entry:HabitTimer){return Date.parse(entry.startedAt);}
  elapsed(){const entry=this.current();return this.formatDuration(entry?this.seconds(entry):0);}
  seconds(entry:HabitTimer){return Math.max(0,Math.floor(((entry.endedAt?Date.parse(entry.endedAt):this.now())-this.parseStart(entry))/1000));}
  formatDuration(total:number){
    return [Math.floor(total/3600),Math.floor(total/60)%60,total%60].map(value=>String(value).padStart(2,'0')).join(':');
  }

  start(){if(this.selection())void this.mutate(this.api.startHabitTimer(this.selection()));}
  finish(){const active=this.current();if(active)void this.mutate(this.api.finishHabitTimer(active.id));}

  private apply(status:HabitTimerStatus){
    this.clockOffset=status.epochMillis-Date.now();
    this.now.set(status.epochMillis);
    this.current.set(status.current);
    this.latest.set(status.latest);
  }

  private async mutate(action:Observable<HabitTimer>){
    const owner=this.workspace.accountId();
    if(!owner||this.busy()||!this.api.online())return;
    this.busy.set(true);
    this.error.set('');
    this.request++;
    try{
      const entry=await firstValueFrom(action.pipe(takeUntilDestroyed(this.destroy)));
      if(owner!==this.workspace.accountId())return;
      this.current.set(entry.endedAt?null:entry);
      this.latest.set(entry.endedAt?entry:null);
      this.invalidation.invalidate();
      await this.refresh();
    }catch{
      await this.refresh();
      this.error.set('The timer action could not be confirmed. Check the current state and try again.');
    }finally{
      this.busy.set(false);
    }
  }
}
