import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { InvalidationService } from '../invalidation.service';
import { Component, effect, signal, untracked } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatMenuModule } from '@angular/material/menu';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatSelectModule } from '@angular/material/select';
import { firstValueFrom, Observable } from 'rxjs';
import { Api, Habit, HabitLog } from '../api';
import { WorkspaceService } from '../workspace.service';
import { HabitPreferences } from './habit-preferences.component';

@Component({
  imports:[FormsModule,HabitPreferences,MatButtonModule,MatCheckboxModule,MatFormFieldModule,MatIconModule,MatInputModule,MatMenuModule,MatProgressBarModule,MatSelectModule],
  template:`<section class="workspace-feature">
    <header class="feature-heading">
      <div><p class="feature-context">{{workspaceName()}}</p><h1>Habits</h1></div>
      <div class="dayora-form-row check-in-date">
        <button mat-button type="button" (click)="changeDate(today())" [disabled]="date===today()||busy()">Today</button>
        <mat-form-field appearance="outline" subscriptSizing="dynamic">
          <mat-label>Check-in date</mat-label>
          <input matInput type="date" [ngModel]="date" (ngModelChange)="changeDate($event)" [disabled]="busy()">
        </mat-form-field>
        <button mat-icon-button type="button" aria-label="Refresh habits" (click)="load()"
          [disabled]="busy()||loading()||!api.online()"><mat-icon>refresh</mat-icon></button>
      </div>
    </header>
    @if(!workspace.selectedId()){<p role="status">Select a workspace to manage habits.</p>}
    @if(!api.online()){<p role="status">Offline. Connect to change habits.</p>}
    @if(loading()||message()){<p role="status">{{loading()?'Loading habits…':message()}}</p>}
    @if(error()){<p role="alert">{{error()}}</p>}
    @if(ready()){
      @let progress = scheduledProgress();
      <section class="feature-panel habit-progress" aria-labelledby="habit-progress-title">
        <div class="progress-heading">
          <div><h2 id="habit-progress-title">{{date===today() ? 'Today’s habits' : 'Scheduled habits'}}</h2><p>{{formattedDate()}}</p></div>
          @if(progress.total){<strong>{{progress.done}} of {{progress.total}} done</strong>}
          @else {<span>No habits scheduled for this date</span>}
        </div>
        @if(progress.total){<mat-progress-bar mode="determinate" [value]="100*progress.done/progress.total" aria-label="Scheduled habits completed" />}
      </section>
    }
    <details #editor class="feature-panel habit-editor">
      <summary>{{editing?'Edit habit':'Add a habit'}}</summary>
      <form class="dayora-form-row" (ngSubmit)="save()">
        <mat-form-field appearance="outline" subscriptSizing="dynamic">
          <mat-label>Habit name</mat-label><input matInput name="name" [(ngModel)]="name" placeholder="e.g. Read for 10 minutes" required maxlength="200" [disabled]="!canChange()">
        </mat-form-field>
        <mat-form-field appearance="outline" subscriptSizing="dynamic">
          <mat-label>Schedule</mat-label>
          <mat-select name="frequency" [(ngModel)]="frequency" [disabled]="!canChange()">
            <mat-option value="DAILY">Daily</mat-option><mat-option value="WEEKLY">Selected weekdays</mat-option>
          </mat-select>
        </mat-form-field>
        <label class="habit-color">Color <input type="color" name="color" [(ngModel)]="color" [disabled]="!canChange()"></label>
        @if(frequency==='WEEKLY'){
          <fieldset class="weekdays"><legend>Weekdays</legend>
            @for(day of days;track day){<mat-checkbox [checked]="weekdays.includes($index+1)"
              [disabled]="!canChange()" [aria-label]="day" (change)="selectDay($index+1,$event.checked)">{{day.slice(0,3)}}</mat-checkbox>}
          </fieldset>
        }
        <button mat-flat-button [disabled]="!canChange()||!name.trim()"><mat-icon>{{editing?'save':'add'}}</mat-icon>{{editing?'Save changes':'Add habit'}}</button>
        @if(editing){<button mat-button type="button" (click)="resetEditor()" [disabled]="busy()">Cancel edit</button>}
      </form>
    </details>

    @if(hasArchived()){
      <mat-checkbox class="archive-filter" [checked]="showArchived()" (change)="showArchived.set($event.checked)">Show archived habits</mat-checkbox>
    }

    <div class="habit-grid">
      @for(h of visibleHabits();track h.id){
        <article class="feature-panel habit-card" [style.--habit-color]="h.color || 'var(--dayora-primary)'" [attr.aria-labelledby]="'habit-'+h.id">
          <div class="habit-heading">
            <span class="habit-icon"><mat-icon>{{completed(h) ? 'check_circle' : 'repeat'}}</mat-icon></span>
            <div class="habit-name"><h2 [id]="'habit-'+h.id">{{h.name}}</h2><p>{{schedule(h)}}</p></div>
            <button mat-icon-button type="button" [matMenuTriggerFor]="actions" [attr.aria-label]="'Manage '+h.name"><mat-icon>more_vert</mat-icon></button>
            <mat-menu #actions="matMenu">
              <button mat-menu-item (click)="openEditor(h,editor)" [disabled]="!canChange()"><mat-icon>edit</mat-icon>Edit habit</button>
              <button mat-menu-item (click)="archive(h)" [disabled]="!canChange()||h.archived"><mat-icon>archive</mat-icon>Archive habit</button>
              <button mat-menu-item (click)="remove(h)" [disabled]="!canChange()"><mat-icon>delete_outline</mat-icon>Delete habit</button>
            </mat-menu>
          </div>
          <div class="habit-status">
            <span>{{h.archived?'Archived':completed(h)?'Checked in':scheduled(h)?'Scheduled':'Off schedule'}}</span>
            @if(details()[h.id];as detail){<span class="streak"><mat-icon>local_fire_department</mat-icon>{{detail.streak}} in a row</span>}
          </div>
          <div class="habit-actions">
            <button [matButton]="completed(h) ? 'outlined' : 'filled'" type="button" (click)="toggle(h)"
              [disabled]="!canChange()||!details()[h.id]||h.archived">
              <mat-icon>{{completed(h)?'undo':'check'}}</mat-icon>{{completed(h)?'Undo check-in':'Check in'}}
            </button>
            <button mat-button type="button" (click)="preferences.set(preferences()===h.id ? null : h.id)"
              [attr.aria-expanded]="preferences()===h.id">Goal and reminder</button>
          </div>
          @if(details()[h.id];as detail){
            <details><summary>Check-in history · {{detail.logs.length}}</summary>
              <ul>@for(log of detail.logs;track log.date){<li><time [attr.datetime]="log.date">{{log.date}}</time></li>}
                @empty {<li>No check-ins from {{fromDate()}} to {{date}}.</li>}
              </ul>
            </details>
          }
          @if(preferences()===h.id){<app-habit-preferences [habit]="h" [week]="date" [checkIns]="details()[h.id]?.logs?.length ?? 0"/>}
        </article>
      } @empty {
        @if(!loading()&&workspace.selectedId()){
          <div class="feature-panel feature-empty"><mat-icon>repeat</mat-icon><p>{{hasArchived()?'No active habits in this workspace.':'Add a habit to start tracking your check-ins.'}}</p></div>
        }
      }
    </div>
  </section>`,
  styles:[`
    .habit-progress{margin:16px 0;background:linear-gradient(130deg,color-mix(in srgb,var(--dayora-primary) 14%,var(--dayora-solid)),var(--dayora-solid))}
    .progress-heading{display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:12px}
    .progress-heading h2,.progress-heading p{margin:0}.progress-heading p{color:var(--dayora-muted);margin-top:4px}
    .habit-progress mat-progress-bar{margin-top:14px;border-radius:8px}
    .habit-editor>summary{font-weight:650;color:var(--dayora-text)}.habit-editor[open]>summary{margin-bottom:14px}
    .archive-filter{display:block;margin-top:10px}
    .check-in-date,.habit-editor form{margin:0}.habit-color{display:grid;gap:4px;color:var(--dayora-muted);font-size:.8rem}
    .habit-color input{width:48px;height:36px;padding:2px;border:1px solid var(--feature-border);border-radius:8px;background:var(--dayora-solid)}
    .weekdays{min-width:0;flex:0 0 100%;border:1px solid var(--feature-border);border-radius:12px;margin:0;padding:2px 8px}
    .weekdays legend{padding-inline:4px;color:var(--dayora-muted)}
    .habit-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:14px;margin-top:18px;align-items:start}
    .habit-grid>.feature-empty{grid-column:1/-1}.habit-card{border-inline-start:3px solid var(--habit-color)}
    .habit-heading{display:flex;gap:10px;align-items:center;flex-wrap:wrap}.habit-heading h2,.habit-heading p{margin:0;overflow-wrap:anywhere}
    .habit-heading p{color:var(--dayora-muted);font-size:.85rem;margin-top:3px}
    .habit-name{flex:1;min-width:0}.habit-status{display:flex;flex-wrap:wrap;align-items:center;gap:8px;margin-top:12px;color:var(--dayora-muted);font-size:.85rem}
    .habit-icon,.streak{display:inline-flex;align-items:center;gap:4px;border-radius:12px;background:color-mix(in srgb,var(--habit-color) 14%,var(--dayora-solid))}
    .habit-icon{width:42px;height:42px;justify-content:center;color:var(--dayora-primary-dark)}
    .streak{margin-inline-start:auto;padding:6px 9px;font-size:.8rem}
    .streak mat-icon{width:18px;height:18px;font-size:18px;color:var(--dayora-primary-dark)}
    .habit-actions{display:flex;flex-wrap:wrap;align-items:center;gap:5px;margin:12px 0 8px}
    .habit-card details{border-top:1px solid var(--feature-border);padding-top:10px}summary{cursor:pointer;color:var(--dayora-muted)}
    ul{margin-bottom:0;padding-inline-start:18px}
    @media(max-width:820px){.habit-grid{grid-template-columns:1fr}}
    @media(max-width:600px){
      .check-in-date{width:100%;flex-wrap:wrap}
      .check-in-date mat-form-field{flex-basis:auto}
    }
  `]
})
export class HabitsPage {
  preferences=signal<string|null>(null);
  showArchived=signal(false);
  habits=signal<Habit[]>([]); details=signal<Record<string,{streak:number;logs:HabitLog[]}>>({});
  loading=signal(false); busy=signal(false); ready=signal(false); error=signal(''); message=signal('');
  name=''; color='#7561d8'; frequency:Habit['frequency']='DAILY'; weekdays:number[]=[]; editing:Habit|null=null;
  readonly days=['Monday','Tuesday','Wednesday','Thursday','Friday','Saturday','Sunday'];
  date=this.localDate(new Date()); private generation=0;
  constructor(public api:Api,public workspace:WorkspaceService, invalidation:InvalidationService){
    invalidation.invalidated.pipe(takeUntilDestroyed()).subscribe(()=>{if(!this.busy())void this.load();});
    effect(()=>{this.workspace.selectedId();untracked(()=>{this.resetEditor();this.preferences.set(null);void this.load();});});}
  private localDate(d:Date){return `${d.getFullYear()}-${String(d.getMonth()+1).padStart(2,'0')}-${String(d.getDate()).padStart(2,'0')}`;}
  today(){return this.localDate(new Date());}
  formattedDate(){return new Intl.DateTimeFormat(undefined,{dateStyle:'full'}).format(new Date(`${this.date}T12:00:00`));}
  scheduled(habit:Habit){
    const weekday=new Date(`${this.date}T12:00:00`).getDay()||7;
    return habit.frequency==='DAILY'||(habit.weekdays?.split(',').includes(String(weekday))??false);
  }
  scheduledProgress(){
    const scheduled=this.habits().filter(habit=>!habit.archived&&this.scheduled(habit));
    return {total:scheduled.length,done:scheduled.filter(habit=>this.completed(habit)).length};
  }
  hasArchived(){return this.habits().some(habit=>habit.archived);}
  visibleHabits(){
    const order=(habit:Habit)=>habit.archived?2:this.scheduled(habit)?0:1;
    return this.habits().filter(habit=>!habit.archived||this.showArchived()).sort((a,b)=>order(a)-order(b));
  }
  private validDate(value:string){return /^\d{4}-\d{2}-\d{2}$/.test(value)&&!Number.isNaN(Date.parse(value))&&new Date(value).toISOString().slice(0,10)===value;}
  fromDate(){const d=new Date(`${this.date}T12:00:00`);d.setDate(d.getDate()-30);return this.localDate(d);}
  workspaceName(){return this.workspace.workspaces().find(w=>w.id===this.workspace.selectedId())?.name||'No workspace';}
  private current(id:string,generation:number){return id===this.workspace.selectedId()&&generation===this.generation;}
  canChange(){return !!this.workspace.selectedId()&&this.api.online()&&this.ready()&&!this.busy()&&!this.loading();}
  private owns(h:Habit){return h.workspaceId===this.workspace.selectedId()&&this.habits().some(v=>v.id===h.id);}
  changeDate(value:string){if(this.busy()||!this.validDate(value))return;this.date=value;void this.load();}
  async load(){
    const id=this.workspace.selectedId(),generation=++this.generation,date=this.date,from=this.fromDate();
    if(this.habits().some(h=>h.workspaceId!==id))this.habits.set([]);this.details.set({});this.ready.set(false);this.loading.set(false);this.busy.set(false);this.error.set('');
    if(!id||!this.api.online()||!this.validDate(date))return;
    this.loading.set(true);
    try{
      const habits=await firstValueFrom(this.api.habits(id));if(!this.current(id,generation))return;
      this.habits.set(habits.filter(h=>h.workspaceId===id));
      await Promise.all(this.habits().map(async h=>{const [streak,logs]=await Promise.all([firstValueFrom(this.api.habitStreak(id,h.id,date)),firstValueFrom(this.api.habitLogs(id,h.id,from,date))]);if(this.current(id,generation))this.details.update(v=>({...v,[h.id]:{streak:streak.current,logs}}));}));
      if(this.current(id,generation))this.ready.set(true);
    }catch{if(this.current(id,generation))this.error.set('Could not load habits or logs. Refresh to retry.');}
    finally{if(this.current(id,generation))this.loading.set(false);}
  }
  resetEditor(){this.editing=null;this.name='';this.color='#7561d8';this.frequency='DAILY';this.weekdays=[];}
  edit(h:Habit){if(!this.canChange()||!this.owns(h))return;this.editing=h;this.name=h.name;this.color=h.color||'#7561d8';this.frequency=h.frequency;this.weekdays=h.weekdays?.split(',').map(Number)||[];}
  openEditor(h:Habit,editor:HTMLDetailsElement){
    this.edit(h);
    if(this.editing?.id!==h.id)return;
    editor.open=true;
    editor.scrollIntoView({block:'nearest'});
    requestAnimationFrame(()=>editor.querySelector<HTMLInputElement>('input[name=name]')?.focus());
  }
  selectDay(day:number,checked:boolean){this.weekdays=checked?[...new Set([...this.weekdays,day])].sort():this.weekdays.filter(v=>v!==day);}
  schedule(h:Habit){return h.frequency==='DAILY'?'Daily':(h.weekdays||'').split(',').map(d=>this.days[Number(d)-1]).join(', ');}
  completed(h:Habit){return this.details()[h.id]?.logs.some(log=>log.date===this.date)||false;}
  async save(){
    const name=this.name.trim(),h=this.editing;
    if(!this.canChange()||(h&&!this.owns(h)))return;
    if(!name||name.length>200||!/^#[0-9a-f]{6}$/i.test(this.color)||!['DAILY','WEEKLY'].includes(this.frequency)||(this.frequency==='WEEKLY'&&(!this.weekdays.length||this.weekdays.some(d=>!Number.isInteger(d)||d<1||d>7)))){this.error.set('Enter a name, valid color, and at least one weekday for a weekly habit.');return;}
    const value={name,color:this.color,frequency:this.frequency,weekdays:this.frequency==='DAILY'?null:[...new Set(this.weekdays)].sort().join(',')};
    await this.mutate(id=>h?this.api.updateHabit(id,{...h,...value}):this.api.createHabit(id,{...value,archived:false}),true);
  }
  async toggle(h:Habit){if(!this.owns(h)||h.archived||!this.details()[h.id]||!this.validDate(this.date))return;await this.mutate(id=>this.completed(h)?this.api.uncompleteHabit(id,h.id,this.date):this.api.completeHabit(id,h.id,this.date));}
  async archive(h:Habit){if(!this.owns(h)||h.archived)return;await this.mutate(id=>this.api.archiveHabit(id,h));}
  async remove(h:Habit){if(!this.canChange()||!this.owns(h)||!confirm(`Delete habit “${h.name}” and its history? This cannot be undone.`))return;await this.mutate(id=>this.api.deleteHabit(id,h),this.editing?.id===h.id);}
  private async mutate(action:(id:string)=>Observable<unknown>,reset=false){
    if(!this.canChange())return;const id=this.workspace.selectedId(),generation=this.generation;
    this.busy.set(true);this.error.set('');this.message.set('');
    try{await firstValueFrom(action(id));if(!this.current(id,generation))return;if(reset)this.resetEditor();this.message.set('Habit saved.');await this.load();}
    catch(e){if(this.current(id,generation)){this.error.set((e as {status?:number}).status===409?'Habit changed elsewhere. Refresh before saving again. Your edits are retained.':'Habit change failed. Your edits are retained. Refresh before retrying.');this.ready.set(false);}}
    finally{if(this.current(id,generation))this.busy.set(false);}
  }
}
