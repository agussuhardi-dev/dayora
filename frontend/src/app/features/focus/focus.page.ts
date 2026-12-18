import { Component, DestroyRef, OnDestroy, effect, inject, output, signal, untracked } from '@angular/core';
import { RouterLink } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Subscription } from 'rxjs';
import { TaskStore } from '../../task-store.service';
import { FormsModule } from '@angular/forms';
import { finalize, timeout } from 'rxjs';
import { Api, Focus, Habit, Task } from '../../api';
import { InvalidationService } from '../../invalidation.service';
import { SettingsService } from '../../settings.service';
import { WorkspaceService } from '../../workspace.service';
import { A11yModule } from '@angular/cdk/a11y';
import { MatIconModule } from '@angular/material/icon';
import { MatAutocompleteModule } from '@angular/material/autocomplete';
import { MatInputModule } from '@angular/material/input';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatButtonModule } from '@angular/material/button';
import { MatDialog, MatDialogRef } from '@angular/material/dialog';
import { MatTooltipModule } from '@angular/material/tooltip';
import { FocusPipService } from './focus-pip.service';
import { PushService } from '../../push.service';
import { SessionConfirmation, SessionConfirmationDialog } from '../today/session-confirmation.dialog';

const sessionActions = {
  pause: { title: 'Pause focus?', description: 'Your timer will hold its current time until you resume.', confirm: 'Pause', cancel: 'Keep working', icon: 'pause' },
  complete: { title: 'Finish session?', description: 'End this session and save it to your history.', confirm: 'Finish', cancel: 'Keep working', icon: 'check' },
  cancel: { title: 'Cancel session?', description: 'The session will appear as cancelled in history.', confirm: 'Cancel session', cancel: 'Keep working', icon: 'close' },
} satisfies Record<string, SessionConfirmation>;

@Component({ selector:'app-focus', imports:[FormsModule,A11yModule,MatIconModule,MatAutocompleteModule,MatInputModule,MatFormFieldModule,MatButtonModule,MatTooltipModule,RouterLink], template:`
<div class="focus-page"><header class="focus-heading"><h2 id="focus-title">Focus</h2><div class="focus-header-actions"><a class="history-link" routerLink="/focus/history" aria-label="Session history"><mat-icon aria-hidden="true">history</mat-icon>History</a><span class="connection" [class.offline]="!api.online()"><i aria-hidden="true"></i>{{api.online()?'Online':'Offline'}}</span></div></header>
<section class="focus-stage glass-surface" aria-labelledby="focus-title"><div class="stage-copy">
@if(active()){<div class="stage-actions"><button class="stage-btn" type="button" (click)="openMiniPlayer()" aria-label="Floating mini-player" matTooltip="Floating mini-player" matTooltipPosition="above"><mat-icon aria-hidden="true">picture_in_picture_alt</mat-icon></button></div>}<div class="mode-picker" role="group" aria-label="Focus mode"><button (click)="choose('NORMAL')" [disabled]="active()" [attr.aria-pressed]="mode()==='NORMAL'"><mat-icon aria-hidden="true">trending_up</mat-icon> Count Up</button><button (click)="choose('POMODORO')" [disabled]="active()" [attr.aria-pressed]="mode()==='POMODORO'"><mat-icon aria-hidden="true">schedule</mat-icon> Pomodoro</button></div>
@if (countUpOpen && !active()) { <div class="settings-backdrop" (click)="closeCountUp()"><div class="settings-modal" role="dialog" aria-modal="true" aria-labelledby="count-up-title" cdkTrapFocus [cdkTrapFocusAutoCapture]="true" (keydown.escape)="closeCountUp(); $event.stopPropagation()" (click)="$event.stopPropagation()"><div class="settings-head"><div><p class="eyebrow">COUNT UP</p><h3 id="count-up-title">Focus until what time?</h3></div><button type="button" class="settings-close" aria-label="Close" (click)="closeCountUp()">×</button></div><div class="duration-card"><label for="count-up-target">Local finish time</label><input id="count-up-target" type="time" [(ngModel)]="countUpTarget"><p>{{countUpSummary()}}</p><small>Pausing extends the finish time.</small></div><p role="alert">{{countUpError()}}</p><div class="timer-actions"><button type="button" class="secondary" (click)="closeCountUp()">Cancel</button><button type="button" class="primary" (click)="confirmCountUp()" [disabled]="!countUpDuration()">Start count up</button></div></div></div> }
@if (mode()==='POMODORO' && settingsOpen && !active()) { <div class="settings-backdrop" (click)="settingsOpen=false"><div class="settings-modal" role="dialog" aria-modal="true" aria-labelledby="settings-title" cdkTrapFocus [cdkTrapFocusAutoCapture]="true" (keydown.escape)="settingsOpen=false; $event.stopPropagation()" (click)="$event.stopPropagation()"><div class="settings-head"><div><p class="eyebrow">POMODORO RHYTHM</p><h3 id="settings-title">Customize your timing</h3></div><button type="button" class="settings-close" aria-label="Close settings" (click)="settingsOpen=false">×</button></div><div class="durations" role="group" aria-label="Pomodoro durations">
@for (setting of durationSettings; track setting.key) { <div class="duration-card"><span [id]="setting.key+'-label'">{{setting.label}}</span><div class="stepper"><button type="button" [attr.aria-label]="'Decrease '+setting.label" (click)="adjustDuration(setting.key,-1)" [disabled]="active()||busy()||loading()||this[setting.key]<=1">−</button><div><input type="text" inputmode="numeric" [attr.aria-labelledby]="setting.key+'-label'" [attr.aria-describedby]="setting.key+'-unit'" [ngModel]="this[setting.key]" (ngModelChange)="setDuration(setting.key,$event)" [disabled]="active()||busy()||loading()"><small [id]="setting.key+'-unit'"> min</small></div><button type="button" [attr.aria-label]="'Increase '+setting.label" (click)="adjustDuration(setting.key,1)" [disabled]="active()||busy()||loading()||this[setting.key]>=1440">+</button></div></div> }
</div>@if (!validDurations()) { <p role="alert">Use whole minutes from 1 to 1440.</p> }
<p role="status">{{notice()}}</p><div class="timer-actions"><button type="button" class="secondary" (click)="settingsOpen=false">Cancel</button><button type="button" class="primary" (click)="confirmPomodoro()" [disabled]="unavailable()||!validDurations()">Start Pomodoro</button></div></div></div> }
@if (!active()) {
  <div class="task-picker">
    <label for="focus-task">Activity</label>
    <input id="focus-task" type="text" matInput [value]="taskQuery" [matAutocomplete]="taskOptions"
      (input)="searchTasks($any($event.target).value)" placeholder="Search tasks" autocomplete="off">
    <mat-icon aria-hidden="true">search</mat-icon>
    <mat-autocomplete class="focus-task-panel" #taskOptions="matAutocomplete" [displayWith]="taskDisplay" (optionSelected)="selectTask($event.option.value)">
      <mat-option value="">No activity</mat-option>
      <mat-optgroup label="Tasks">
        <mat-option value="__create__">Create task</mat-option>
        @for(t of filteredTasks();track t.id){
          <mat-option [value]="t.id" [disabled]="!canFocus(t)">
            <span class="task-option"><span>{{t.title}}</span><small [attr.data-status]="taskStatus(t)">{{statusLabel(t)}}</small></span>
          </mat-option>
        }
      </mat-optgroup>
    </mat-autocomplete>
  </div>
}
@if(habitError()){<p role="alert">{{habitError()}}</p>}

@if(habitCounterRunning()){<p role="status">Finish the Habit to resume Focus.</p>}
<p role="status">{{tasksError()}}</p>@if(taskCreateOpen){<div class="settings-backdrop" (click)="closeTaskCreate()"><form class="settings-modal task-create-modal" role="dialog" aria-modal="true" aria-labelledby="create-task-title" aria-describedby="create-task-description" cdkTrapFocus [cdkTrapFocusAutoCapture]="true" (keydown.escape)="closeTaskCreate();$event.stopPropagation()" (click)="$event.stopPropagation()" (ngSubmit)="createTask()"><div class="settings-head"><div><p class="eyebrow">YOUR NEXT FOCUS</p><h3 id="create-task-title">One clear thing.</h3></div><button mat-icon-button type="button" aria-label="Close create task" [disabled]="taskCreating" (click)="closeTaskCreate()"><mat-icon>close</mat-icon></button></div><p id="create-task-description">Create a task, select it, and start when you’re ready.</p><mat-form-field appearance="outline"><mat-label>Task title</mat-label><input matInput cdkFocusInitial name="newTaskTitle" [(ngModel)]="newTaskTitle" required maxlength="240" [disabled]="taskCreating" placeholder="What deserves your attention?"><mat-hint align="end">{{newTaskTitle.length}} / 240</mat-hint></mat-form-field>@if(duplicateTask()){<p class="task-duplicate-warning" role="status"><mat-icon aria-hidden="true">info</mat-icon>An active task with this title already exists. You can still create another.</p>}@if(taskCreateError){<p role="alert">{{taskCreateError}}</p>}<div class="timer-actions"><button mat-button type="button" [disabled]="taskCreating" (click)="closeTaskCreate()">Cancel</button><button mat-flat-button type="submit" [disabled]="taskCreating || !newTaskTitle.trim() || newTaskTitle.length>240"><mat-icon aria-hidden="true">add</mat-icon>{{taskCreating ? 'Creating…' : 'Create and select'}}</button></div></form></div>}
@if (active() && session()?.mode==='NORMAL') { <p>Estimated finish {{estimatedFinish()}} · Pausing extends the finish time.</p> }
@if (session()?.mode==='POMODORO' && (active() || canContinuePomodoro())) { <p>Cycle {{session()?.completedFocusCount ?? 0}} · {{session()?.phase}}</p> }</div>
<div class="timer-wrap"><div class="timer-ring" role="timer" [attr.aria-label]="progressAriaLabel()" [style.--progress]="progress()" [class.break-ring]="isBreak()"><div class="timer-core"><span class="timer-state">{{session()?.state ?? 'READY'}}</span><strong>{{display()}}</strong><span class="timer-caption">{{activityName()}}</span></div></div></div>
<div class="timer-actions" aria-label="Focus controls">@if(!active() && !canContinuePomodoro()){<button class="primary start-icon" (click)="start()" [attr.aria-label]="mode()==='POMODORO'?'Start focus':'Start count up'" [matTooltip]="mode()==='POMODORO'?'Start focus':'Start count up'" matTooltipPosition="above" [disabled]="busy()||loading()||!recovered()||!api.online()||habitCounterRunning()"><mat-icon aria-hidden="true">play_arrow</mat-icon></button>} @if(session()?.state==='RUNNING'){<button class="primary timer-ctrl-btn" (click)="requestAction('pause')" aria-label="Pause focus" matTooltip="Pause focus" matTooltipPosition="above" [disabled]="busy()||!api.online()"><mat-icon aria-hidden="true">pause</mat-icon></button>} @if(session()?.state==='PAUSED'){<button class="primary timer-ctrl-btn" (click)="action('resume')" aria-label="Resume focus" matTooltip="Resume focus" matTooltipPosition="above" [disabled]="busy()||!api.online()||habitCounterRunning()"><mat-icon aria-hidden="true">play_arrow</mat-icon></button>} @if(active() && session()?.mode==='POMODORO'){<button class="secondary timer-ctrl-btn next-step-button" type="button" (click)="next()" aria-label="Next Pomodoro step" matTooltip="Next step" matTooltipPosition="above" [disabled]="unavailable()"><mat-icon aria-hidden="true">skip_next</mat-icon></button>} @if(active()){<button class="secondary timer-ctrl-btn" (click)="requestAction('complete')" aria-label="Finish session" matTooltip="Finish session" matTooltipPosition="above" [disabled]="busy()||!api.online()"><mat-icon aria-hidden="true">check</mat-icon></button><button class="secondary timer-ctrl-btn" type="button" (click)="requestAction('cancel')" aria-label="Cancel session" matTooltip="Cancel session" [disabled]="unavailable()"><mat-icon aria-hidden="true">close</mat-icon></button>} @if(canContinuePomodoro()){<button class="primary start-icon" (click)="next()" [attr.aria-label]="nextLabel()" [matTooltip]="nextLabel()" matTooltipPosition="above" [disabled]="busy()||!recovered()||!api.online()"><mat-icon aria-hidden="true">play_arrow</mat-icon></button>}</div><p class="notice" role="status">{{notice()}}</p></section>
</div>`, styles:[`
:host{display:block}.start-icon{width:76px;height:76px;padding:0;border-radius:50%;display:inline-grid;place-items:center}.start-icon mat-icon{font-size:42px;width:42px;height:42px}.focus-page{max-width:1040px;margin:auto;padding:34px 8px 54px}.focus-heading{display:flex;justify-content:space-between;gap:24px;align-items:start;margin:0 4px 24px}.eyebrow{margin:0 0 9px;color:var(--dayora-primary);font-size:.72rem;font-weight:800;letter-spacing:.12em}.focus-heading h1{margin:0;font-size:clamp(2rem,4.5vw,3.35rem);letter-spacing:-.055em;line-height:1.03}.focus-heading em{color:var(--dayora-primary);font-style:normal;font-weight:500}.subtitle{margin:11px 0 0;color:var(--dayora-muted);font-size:1rem}.connection{display:inline-flex;align-items:center;gap:8px;padding:9px 12px;border:1px solid var(--dayora-glass-border);border-radius:999px;background:var(--dayora-glass-strong);font-size:.82rem;color:#396f59}.connection i{width:7px;height:7px;border-radius:50%;background:#57b582;box-shadow:0 0 0 3px #57b58225}.connection.offline{color:#a35c5c}.connection.offline i{background:#d87d7d}.focus-stage{position:relative;isolation:isolate;overflow:hidden;display:grid;grid-template-columns:1fr minmax(245px,310px);gap:24px;align-items:center;padding:42px;border-radius:32px}.stage-copy h2{max-width:470px;margin:0 0 12px;font-size:clamp(1.6rem,3.3vw,2.45rem);letter-spacing:-.045em;line-height:1.08}.stage-copy>p:not(.eyebrow){max-width:450px;color:var(--dayora-muted);line-height:1.6}.mode-picker{display:flex;flex-wrap:wrap;gap:8px;margin:27px 0 20px}.settings-trigger{position:absolute;top:12px;right:12px;display:grid;place-items:center;width:44px;height:44px;margin:0;padding:9px;border:1px solid var(--dayora-glass-border);border-radius:12px;background:#ffffffa8;color:var(--dayora-primary);font:inherit;font-weight:750;cursor:pointer}.settings-backdrop{position:fixed;inset:0;z-index:10;display:grid;place-items:center;padding:16px;background:#27213c80;backdrop-filter:blur(7px)}.settings-modal{width:min(580px,100%);max-height:calc(100dvh - 32px);overflow:auto;padding:26px;border:1px solid #ffffffa8;border-radius:24px;background:#f5f2ff;box-shadow:0 28px 80px #20183455}.settings-head{display:flex;justify-content:space-between;align-items:start;gap:20px;margin-bottom:18px}.settings-head h3{margin:0;font-size:1.45rem}.settings-close{width:36px;height:36px;border:0;border-radius:50%;background:#ffffffb8;color:var(--dayora-primary);font-size:1.5rem;cursor:pointer}.durations{display:flex;flex-wrap:wrap;gap:10px;margin:0}.duration-card{display:grid;gap:7px;min-width:156px;padding:12px;border:1px solid var(--dayora-glass-border);border-radius:15px;background:#ffffff55;box-shadow:0 6px 18px #7760d110}.duration-card>span{color:var(--dayora-muted);font-size:.72rem;font-weight:800;letter-spacing:.04em}.duration-card small{color:var(--dayora-muted);font-size:.72rem}.stepper{display:grid;grid-template-columns:30px 1fr 30px;align-items:center;gap:7px}.stepper>div{display:flex;justify-content:center;align-items:baseline;gap:3px}.duration-card input{width:48px;padding:2px 0;border:0;border-bottom:2px solid var(--dayora-primary);outline:0;background:transparent;color:var(--dayora-text);font:700 1.2rem inherit;text-align:center}.duration-card input:focus{box-shadow:0 3px 0 var(--dayora-primary)}.stepper button{width:30px;height:30px;padding:0;border:1px solid var(--dayora-glass-border);border-radius:50%;background:#ffffffa8;color:var(--dayora-primary);font-size:1.15rem;font-weight:800;line-height:1;cursor:pointer;transition:transform .15s,background .15s}.stepper button:hover:not(:disabled){transform:scale(1.08);background:#fff}.stepper button:disabled{opacity:.45;cursor:not-allowed}.mode-picker button{padding:10px 13px;border:1px solid var(--dayora-glass-border);border-radius:14px;background:#ffffff70;color:var(--dayora-text);cursor:pointer;text-align:left}.mode-picker button[aria-pressed=true]{color:var(--dayora-primary);background:#fff;box-shadow:0 5px 18px #7760d125}.mode-picker small{color:var(--dayora-muted)}label{display:grid;gap:8px;color:var(--dayora-muted);font-size:.85rem}.task-picker{position:relative;max-width:360px;display:grid;gap:8px}.task-picker input{box-sizing:border-box;width:100%;padding:12px 40px 12px 14px;border:1px solid var(--dayora-glass-border);border-radius:14px;background:#ffffff85;color:var(--dayora-text);font:inherit;backdrop-filter:blur(18px);box-shadow:0 3px 12px #3324500c}.task-picker input:focus-visible{outline:2px solid var(--dayora-primary);outline-offset:2px}.task-picker>mat-icon{position:absolute;right:12px;bottom:11px;color:var(--dayora-muted);pointer-events:none}::ng-deep .focus-task-panel.mat-mdc-autocomplete-panel{border:1px solid var(--dayora-glass-border);border-radius:16px;background:#f8f6ffdb;backdrop-filter:blur(24px);box-shadow:0 12px 32px #33245025;padding:6px}::ng-deep .focus-task-panel .mat-mdc-option{border-radius:10px;color:var(--dayora-text)}::ng-deep .focus-task-panel .mdc-list-item__primary-text{display:flex;align-items:center;justify-content:space-between;gap:12px;width:100%}::ng-deep .focus-task-panel .mat-pseudo-checkbox{display:none}.timer-wrap{display:grid;place-items:center}.timer-ring{display:grid;place-items:center;width:min(290px,75vw);aspect-ratio:1;border:7px solid #ffffff90;border-radius:50%;box-shadow:0 0 0 12px #ffffff30,0 24px 50px #6752a12b,inset 0 2px 12px #fff;background:conic-gradient(from -35deg,#baa8ff 0,#765bda calc(var(--progress,1)*1turn),#ffffff55 0);padding:7px}.timer-core{display:flex;flex-direction:column;align-items:center;justify-content:center;width:100%;height:100%;border:1px solid #ffffffc0;border-radius:50%;background:linear-gradient(145deg,#ffffffc9,#ebe7fa9e);box-shadow:inset 0 2px 15px #fff;text-align:center}.timer-state{color:var(--dayora-primary);font-size:.68rem;font-weight:800;letter-spacing:.16em}.timer-core strong{margin:9px 0 5px;font-size:clamp(3rem,7vw,4.25rem);letter-spacing:-.07em;font-variant-numeric:tabular-nums;font-weight:550;line-height:1}.timer-caption{color:var(--dayora-muted);font-size:.8rem}.timer-actions{grid-column:1/-1;display:flex;justify-content:center;flex-wrap:wrap;gap:9px}.timer-actions button,.refresh{min-height:42px;padding:0 18px;border:1px solid transparent;border-radius:14px;font:inherit;font-weight:750;cursor:pointer}.primary{background:linear-gradient(135deg,#9a84f9,#6952ca);color:white;box-shadow:0 8px 20px #6952ca35}.secondary,.refresh{background:#ffffffa8;color:var(--dayora-primary);border-color:var(--dayora-glass-border)!important}button:disabled{opacity:.55;cursor:not-allowed}.notice{grid-column:1/-1;margin:0;text-align:center;color:var(--dayora-muted);font-size:.85rem}.refresh{grid-column:1/-1;justify-self:center}.history{margin-top:22px;padding:28px 32px;border-radius:28px}.history-head{display:flex;justify-content:space-between;align-items:center;gap:12px}.history-head h2{margin:0;font-size:1.4rem}.history-head>span{color:var(--dayora-muted);font-size:.85rem}.history ul{list-style:none;margin:20px 0 0;padding:0}.history li{display:flex;align-items:center;gap:12px;padding:14px 0;border-top:1px solid #ffffff80}.history li>span:nth-child(2){display:grid;gap:4px}.history li small,.history time,.empty{color:var(--dayora-muted);font-size:.85rem}.history time{margin-left:auto}.history-dot{width:9px;height:9px;border-radius:50%;background:#c6bfda}.history-dot.complete{background:#72b993}@media(max-width:700px){.focus-heading{flex-wrap:wrap}.focus-stage{grid-template-columns:1fr;padding:28px 22px}.timer-wrap{grid-row:1}.history{padding:24px}}

.task-create-modal{max-width:460px;box-shadow:var(--dayora-glass-shadow)}.task-create-modal>p{color:var(--dayora-muted);line-height:1.6}.task-create-modal mat-form-field{width:100%;margin-top:22px;--mat-form-field-outlined-container-shape:14px}.task-create-modal input[matInput]{padding:0;border:0;background:transparent;color:var(--dayora-text);box-sizing:border-box}.task-create-status{display:inline-flex;align-items:center;gap:7px;padding:7px 12px;border-radius:999px;color:var(--dayora-primary);background:var(--dayora-hover);font-size:.8rem;font-weight:700}.task-create-status mat-icon{font-size:18px;width:18px;height:18px}.task-create-modal .timer-actions{justify-content:flex-end;margin-top:22px}
/* Focus-specific surfaces keep the shared shell and timer behavior unchanged. */
.focus-page{padding-top:28px;padding-bottom:48px}.focus-heading{align-items:center;margin-bottom:22px}.focus-heading h1{font-size:clamp(2rem,4vw,2.8rem);letter-spacing:-.055em}.heading-dot{color:var(--dayora-primary)}.connection{padding:11px 15px;flex-shrink:0;color:var(--dayora-text)}.focus-stage{padding:34px 40px;gap:22px;grid-template-columns:minmax(0,1fr) minmax(280px,350px);background:linear-gradient(125deg,var(--dayora-glass-strong),var(--dayora-glass));border-radius:30px}.stage-glow{display:none}.stage-copy h2,.stage-copy h3{margin:0;font-size:clamp(1.2rem,2.2vw,1.55rem);line-height:1.2;letter-spacing:-.025em}.stage-copy>p:empty,.notice:empty{display:none}.mode-picker{display:inline-flex;flex-wrap:nowrap;padding:5px;gap:4px;border:1px solid var(--dayora-glass-border);border-radius:17px;background:var(--dayora-glass)}.mode-picker button{display:flex;align-items:center;justify-content:center;gap:7px;border:0;background:transparent;font-size:.8rem;font-weight:700;min-height:44px;padding:10px 12px}.mode-picker mat-icon{font-size:18px;width:18px;height:18px}.mode-picker button[aria-pressed=true]{background:var(--dayora-glass-strong)!important;color:var(--dayora-primary)!important;box-shadow:0 4px 14px #30205015}.task-picker{max-width:none}.task-picker label{font-size:.75rem;font-weight:700}.task-picker input{background:var(--dayora-glass);min-height:48px}.task-empty{margin:8px 0 0;color:var(--dayora-muted);font-size:.78rem;line-height:1.45}.task-empty a{color:var(--dayora-primary);font-weight:750}::ng-deep .focus-task-panel .task-option{display:grid;gap:2px}::ng-deep .focus-task-panel .task-option small{font-size:.7rem;color:var(--dayora-muted)}::ng-deep .focus-task-panel .task-option [data-status=IN_PROGRESS]{color:var(--dayora-primary);font-weight:750}.stage-actions{position:absolute;top:18px;right:18px;display:flex;align-items:center;gap:8px;z-index:2}.stage-btn{display:grid;place-items:center;width:40px;height:40px;padding:0;border:1px solid var(--dayora-glass-border);border-radius:50%;background:var(--dayora-glass);color:var(--dayora-primary);cursor:pointer;transition:transform .15s,background .15s}.stage-btn:hover{background:var(--dayora-glass-strong);transform:scale(1.05)}.stage-btn mat-icon{font-size:20px;width:20px;height:20px}.timer-wrap{gap:18px;min-width:0}.timer-ring{width:min(310px,65vw);border-color:var(--dayora-glass-border);background:conic-gradient(from -35deg,var(--dayora-primary) calc(var(--progress,1)*1turn),var(--dayora-glass) 0);box-shadow:0 0 0 12px var(--dayora-glass),0 24px 50px #6752a12b;padding:6px}.timer-core{background:var(--dayora-bg);border-color:var(--dayora-glass-border);box-shadow:inset 0 2px 20px var(--dayora-glass)}.timer-core strong{font-size:clamp(2.4rem,5vw,3.4rem);letter-spacing:-.05em}.timer-caption{max-width:80%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.timer-actions{gap:12px}.focus-stage>.timer-actions{padding-top:16px;border-top:1px solid var(--dayora-glass-border)}.timer-actions button{min-height:48px;transition:transform .18s,box-shadow .18s}.timer-actions button:hover:not(:disabled){transform:translateY(-2px)}.timer-actions .start-icon{width:72px;height:72px;border-radius:50%;padding:0}.timer-actions .timer-ctrl-btn{width:56px;height:56px;min-height:56px;border-radius:50%;padding:0;display:inline-grid;place-items:center}.timer-ctrl-btn mat-icon{font-size:26px;width:26px;height:26px}.primary{background:linear-gradient(135deg,var(--dayora-primary),var(--dayora-primary-dark))}.secondary{background:var(--dayora-glass);color:var(--dayora-primary)}.history{margin-top:28px;padding:28px 32px;background:linear-gradient(145deg,var(--dayora-glass-strong),var(--dayora-glass))}.history-head h2{letter-spacing:-.04em;font-size:1.6rem}.history-head>span{padding:7px 11px;border:1px solid var(--dayora-glass-border);border-radius:99px;background:var(--dayora-glass);font-size:.72rem;white-space:nowrap}.history li{border-color:var(--dayora-glass-border);padding:18px 0}.history li strong{font-size:.8rem;letter-spacing:.04em}.history-dot{flex-shrink:0;box-shadow:0 0 0 5px var(--dayora-glass)}.history time{font-weight:700;color:var(--dayora-text)}.history .empty{padding:28px 0;line-height:1.6}.settings-modal{background:var(--dayora-bg);color:var(--dayora-text);border-color:var(--dayora-glass-border)}.settings-close,.stepper button,.duration-card{background:var(--dayora-glass)}.duration-card input[type=time]{width:100%;min-height:44px}.settings-backdrop{z-index:20}::ng-deep .focus-task-panel.mat-mdc-autocomplete-panel{background:var(--dayora-bg)}
@media(max-width:850px){.focus-stage{padding:40px 26px;grid-template-columns:minmax(0,1fr) minmax(230px,280px)}.timer-ring{width:min(250px,65vw)}.timer-core strong{font-size:2.65rem}}
@media(max-width:700px){.focus-page{padding-top:28px}.focus-stage{grid-template-columns:minmax(0,1fr);padding:24px 20px;gap:18px}.stage-copy{min-width:0}.stage-copy h2{padding-right:36px;font-size:1.4rem;line-height:1.2}.stage-copy>p:not(.eyebrow){margin:8px 0;font-size:.85rem}.mode-picker{margin:18px 0 14px}.timer-wrap{grid-row:auto;padding:8px 0}.subtitle{margin-top:7px;font-size:.9rem}.timer-ring{width:min(290px,65vw)}.timer-core strong{font-size:clamp(2rem,8vw,3rem)}.history{padding:24px 20px}.history-head{align-items:start}.history-head h2{font-size:1.35rem}.mode-picker{display:flex}.mode-picker button{flex:1;padding:10px 8px}.settings-trigger,.stage-actions{top:12px;right:12px}.history li{gap:10px}.history time{white-space:nowrap}}
.history-link{color:var(--dayora-primary);font-size:.75rem;font-weight:750;text-decoration:none}.history-link mat-icon{width:16px;height:16px;font-size:16px}
.focus-page{padding:0 0 24px}.focus-heading{background:transparent}.focus-heading{margin:0 0 12px}.focus-heading h2{margin:0;font-size:1rem}.focus-header-actions{display:flex;align-items:center;gap:12px}.focus-header-actions .history-link{display:inline-flex;align-items:center;gap:4px;min-height:36px;margin:0;padding:0 10px;border-radius:9px;white-space:nowrap}.focus-header-actions .history-link:hover{background:var(--dayora-hover)}.connection{padding:5px 10px;font-size:.75rem}.focus-stage{padding:28px;border-radius:24px;background:var(--dayora-surface);color:var(--dayora-text);box-shadow:0 14px 34px color-mix(in srgb,var(--dayora-primary) 10%,transparent);border:1px solid var(--dayora-glass-border)}.focus-stage .stage-copy>p,.focus-stage label,.focus-stage .task-empty,.focus-stage .notice{color:var(--dayora-muted)}.focus-stage .mode-picker{border-color:var(--dayora-glass-border);background:var(--dayora-glass)}.focus-stage .mode-picker button{color:var(--dayora-text)}.focus-stage .mode-picker button[aria-pressed=true]{background:color-mix(in srgb,var(--dayora-primary) 16%,var(--dayora-surface))!important;color:var(--dayora-primary)!important;box-shadow:none}.focus-stage .task-picker input{border-color:var(--dayora-glass-border);background:var(--dayora-glass);color:var(--dayora-text)}.focus-stage .task-picker input::placeholder{color:var(--dayora-muted)}.focus-stage .timer-wrap{min-height:280px;padding:20px;border:1px solid var(--dayora-glass-border);background:linear-gradient(145deg,var(--dayora-glass-strong),color-mix(in srgb,var(--dayora-primary) 8%,var(--dayora-glass)));border-radius:20px}.focus-stage .timer-ring{width:min(220px,62vw);border:5px solid var(--dayora-surface);background:conic-gradient(var(--dayora-primary) calc(var(--progress,0)*1turn),color-mix(in srgb,var(--dayora-primary) 18%,var(--dayora-glass)) 0);padding:6px}.focus-stage .timer-core{background:var(--dayora-surface);color:var(--dayora-text);border:0;box-shadow:0 8px 20px color-mix(in srgb,var(--dayora-primary) 14%,transparent)}.focus-stage .timer-state{color:var(--dayora-primary)}.focus-stage .timer-caption{color:var(--dayora-muted)}.focus-stage .secondary{background:var(--dayora-surface);color:var(--dayora-primary);border-color:var(--dayora-glass-border)!important}.mode-picker{margin:12px 0 18px}.timer-core strong{margin:7px 0 4px;font-size:clamp(2.25rem,4.5vw,3.25rem);font-weight:700}.timer-caption{max-width:75%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:.75rem}.timer-actions{margin-top:0}.timer-actions .primary{background:linear-gradient(135deg,var(--dayora-primary),var(--dayora-primary-dark));color:#fff;box-shadow:0 8px 18px color-mix(in srgb,var(--dayora-primary) 28%,transparent)}.timer-actions .start-icon{width:52px;height:52px;padding:0}.start-icon mat-icon{width:28px;height:28px;font-size:28px}button:focus-visible,a:focus-visible{outline:2px solid var(--dayora-primary);outline-offset:3px}@media(max-width:700px){.focus-header-actions{gap:4px}.focus-header-actions .history-link{padding:0 6px}.focus-stage{padding:18px}.timer-wrap{min-height:240px;padding:16px}.timer-ring{width:min(205px,64vw)}}
@media(prefers-reduced-motion:reduce){.history li.history-item{transition:none}.timer-actions button{transition:none}.timer-actions button:hover:not(:disabled){transform:none}}
.next-step-button{display:inline-grid;place-items:center;width:56px;height:56px;min-height:56px;margin:0;padding:0;border:1px solid var(--dayora-glass-border);border-radius:50%;background:linear-gradient(135deg,var(--dayora-primary),var(--dayora-primary-dark));color:#fff;box-shadow:0 10px 22px color-mix(in srgb,var(--dayora-primary) 28%,transparent);font:inherit;font-size:0;font-weight:800;cursor:pointer;transition:transform .18s,box-shadow .18s,filter .18s}.next-step-button mat-icon{width:26px;height:26px;font-size:26px}.next-step-button:hover:not(:disabled){transform:translateY(-2px);box-shadow:0 14px 28px color-mix(in srgb,var(--dayora-primary) 36%,transparent);filter:saturate(1.1)}.next-step-button:disabled{cursor:not-allowed;opacity:.55}@media(max-width:700px){.next-step-button{width:56px;margin-top:0}}
` ]})
export class FocusPage implements OnDestroy {
 readonly pip=inject(FocusPipService);
 readonly counterChanged=output<'focus'|'habit'|null>();
 private counterView: 'focus'|'habit'|null|undefined;
 private readonly invalidation=inject(InvalidationService);
 private syncCounterView(focus:Focus|null, habitRunning:boolean){
   const next=habitRunning?'habit':focus?.state==='RUNNING'?'focus':null;
   if(next===this.counterView)return;
   this.counterView=next;
   this.counterChanged.emit(next);
 }
 private resetFocusEditor(){
   this.cancelAction();
   this.settingsOpen=false;
   this.closeCountUp();
   this.taskCreateOpen=false;
   this.taskId='';this.habitId='';this.taskQuery='';
 }
 private readonly push=inject(PushService);
 private readonly dialog=inject(MatDialog);
 settingsOpen=false;
 habits=signal<Habit[]>([]);
 habitId='';
 habitCounterRunning=signal(false);
 habitError=signal('');
 private habitListRequest?:Subscription;
 soundEnabled=true; tickingEnabled=true;
 private audioContext?:AudioContext; private tickTimer?:ReturnType<typeof setInterval>; private alarm?:HTMLAudioElement;
 private actionDialog?:MatDialogRef<SessionConfirmationDialog,boolean>;
 openMiniPlayer(){
   void this.pip.open(
     ()=>({
       title:this.activityName()||'Focus session',
       timer:this.display(),
       mode:this.session()?.mode==='POMODORO'?(this.isBreak()?(this.session()?.phase==='LONG_BREAK'?'Long break':'Short break'):'Focus'):'Count Up',
       progress:this.progressPercent(),
       isRunning:this.session()?.state==='RUNNING'
     }),
     act=>{
       if(act==='pause')this.requestAction('pause');
       else if(act==='resume')this.action('resume');
       else if(act==='complete')this.requestAction('complete');
     }
   );
 }
 mode=signal<'NORMAL'|'POMODORO'>('NORMAL'); countUpOpen=false; countUpTarget=''; taskId=''; taskQuery=''; taskCreateOpen=false; taskCreating=false; newTaskTitle=''; taskCreateError=''; tasks=signal<Task[]>([]); tasksError=signal(''); session=signal<Focus|null>(null); history=signal<Focus[]>([]); notice=signal('Loading current session…'); busy=signal(false); loading=signal(false); recovered=signal(false); now=signal(Date.now());
 focusMinutes=25; shortBreakMinutes=5; longBreakMinutes=15; cyclesBeforeLongBreak=4;
 readonly durationSettings=[{key:'focusMinutes',label:'Focus'},{key:'shortBreakMinutes',label:'Short break'},{key:'longBreakMinutes',label:'Long break'}] as const;
 private audio(){return typeof AudioContext!=='undefined'?(this.audioContext??=new AudioContext()):undefined;}
 private stopTicks(){if(this.tickTimer)clearInterval(this.tickTimer);this.tickTimer=undefined}
 private startTicks(){this.stopTicks();if(!this.soundEnabled||!this.tickingEnabled)return;this.tickTimer=setInterval(()=>{const c=this.audio();if(!c)return;void c.resume();const o=c.createOscillator(),g=c.createGain();o.frequency.value=880;g.gain.value=.025;o.connect(g).connect(c.destination);o.start();o.stop(c.currentTime+.035)},1000)}
 private onSessionSound(previous:Focus|null,next:Focus|null){
   if(previous?.id===next?.id&&previous?.state===next?.state&&previous?.phase===next?.phase)return;
   this.stopTicks();
   if(!this.soundEnabled||!next)return;
   if(next.state==='RUNNING'){
     const isBreak=next.phase==='SHORT_BREAK'||next.phase==='LONG_BREAK';
     const resumed=previous?.id===next.id&&previous.state==='PAUSED'&&previous.phase===next.phase;
     this.cue(resumed?'resume':isBreak?'break':'start');
     if(isBreak)this.startTicks();
   }else if(next.state==='PAUSED')this.cue('pause');
   else if(next.state==='COMPLETED')this.cue('stop');
 }
 private cue(kind:'start'|'break'|'resume'|'pause'|'stop'){if(!this.soundEnabled)return;if(kind==='stop'){this.alarm??=typeof Audio!=='undefined'?new Audio('/sounds/alarm-clock-short.mp3'):undefined;if(!this.alarm)return;this.alarm.currentTime=0;this.alarm.volume=.8;void this.alarm.play().then(()=>setTimeout(()=>this.alarm?.pause(),3000)).catch(()=>{});return}const c=this.audio();if(!c)return;void c.resume();const notes:Record<string,number[]>={start:[660,880],break:[440,554],resume:[784],pause:[392]};notes[kind].forEach((hz,i)=>{const o=c.createOscillator(),g=c.createGain();o.frequency.value=hz;o.type='sine';g.gain.setValueAtTime(.0001,c.currentTime+i*.16);g.gain.exponentialRampToValueAtTime(.14,c.currentTime+i*.16+.02);g.gain.exponentialRampToValueAtTime(.0001,c.currentTime+i*.16+.22);o.connect(g).connect(c.destination);o.start(c.currentTime+i*.16);o.stop(c.currentTime+i*.16+.24)})}
 adjustDuration(key:'focusMinutes'|'shortBreakMinutes'|'longBreakMinutes',delta:number){if(!this.active()&&!this.busy()&&!this.loading())this[key]=Math.min(1440,Math.max(1,(Number.isInteger(this[key])?this[key]:1)+delta))}
 setDuration(key:'focusMinutes'|'shortBreakMinutes'|'longBreakMinutes',value:unknown){this[key]=/^\d+$/.test(String(value))?Number(value):NaN}
 validDurations(){return [this.focusMinutes,this.shortBreakMinutes,this.longBreakMinutes].every(n=>Number.isInteger(n)&&n>=1&&n<=1440)}
 private deadlineAttempt=0;
 private timer:ReturnType<typeof setTimeout>|undefined;
 private tick(){
   const session=this.session();
   if(document.visibilityState!=='visible'||session?.state!=='RUNNING'||!session.runningSince)return;
   const now=Date.now()+this.clockOffset;
   const start=Date.parse(session.runningSince);
   if(!Number.isFinite(start))return;
   this.now.set(now);
   this.checkDeadline();
   this.timer=setTimeout(()=>this.tick(),1000-((now-start)%1000+1000)%1000);
 }
 private restartClock(){clearTimeout(this.timer);this.timer=undefined;this.tick();}
 private updatePolling(){
   clearInterval(this.pollTimer);
   this.pollTimer=undefined;
   const needsFallback=!this.push.focusReady()||!this.recovered();
   if(this.api.online()&&this.workspace.accountId()&&needsFallback&&document.visibilityState==='visible'){
     this.pollTimer=setInterval(()=>this.recover(false),10_000);
   }
 }
 private readonly onVisibility=()=>{
   this.restartClock();
   this.updatePolling();
   if(document.visibilityState==='visible')this.scheduleRecovery();
 };
 private readonly destroyRef=inject(DestroyRef);
 private destroyed=false;
 private opened=false;
 private taskRequest?:Subscription;
 private taskGeneration=0;
 private loadedGeneration=-1;
 private tasksPending=false;
 private previousOnline=true;
 private recoveryPending=false;
 private uncertainMutation=false;
 private recoveryGeneration=0;
 private recoveryRequest?:Subscription;
 private pollTimer?:ReturnType<typeof setInterval>;
 private clockOffset=0;
 private historyRequest?:Subscription;
 private account?:string;
 private sessionTaskTitle='';
 private validAccount(owner:string|undefined){return !this.destroyed&&!!owner&&owner===this.workspace.accountId();}
 loadHistory(){
   this.historyRequest?.unsubscribe();this.history.set([]);
   const workspaceId=this.workspace.selectedId(),owner=this.workspace.accountId();
   if(!owner||!this.api.online())return;
   this.historyRequest=this.api.focusHistory(workspaceId||undefined).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({next:h=>{if(this.validAccount(owner)&&workspaceId===this.workspace.selectedId())this.history.set(h)},error:()=>{if(this.validAccount(owner)&&workspaceId===this.workspace.selectedId())this.notice.set('History could not be loaded; refresh to retry.')}});
 }
 private scheduleRecovery(){
   this.recoveryGeneration++;
   if(this.busy()||this.loading()||this.recoveryRequest?.closed===false){this.recoveryPending=true;return;}
   this.recover();
 }
 private finishAction(){this.busy.set(false);if(this.destroyed)return;if(this.uncertainMutation){this.uncertainMutation=false;this.recoveryPending=false;this.recover();}else if(this.recoveryPending){this.recoveryPending=false;this.recover();}}
 constructor(public api:Api, private store:TaskStore, invalidation:InvalidationService, public settings:SettingsService, public workspace:WorkspaceService){
     effect(()=>{this.session();untracked(()=>this.restartClock());});
     this.account=this.workspace.accountId();
     effect(()=>{this.workspace.selectedId();untracked(()=>{if(!this.opened)return;this.taskId='';this.habitId='';this.taskQuery='';this.habits.set([]);this.taskGeneration++;this.loadTasks();this.loadHabits();this.loadHistory();});});
     effect(()=>{const s=settings.settings();if(s&&!this.active()&&!this.settingsOpen){this.soundEnabled=s.sound.enabled;this.tickingEnabled=s.sound.breakTicking;this.focusMinutes=s.pomodoro.focusMinutes;this.shortBreakMinutes=s.pomodoro.shortBreakMinutes;this.longBreakMinutes=s.pomodoro.longBreakMinutes;this.cyclesBeforeLongBreak=s.pomodoro.cyclesBeforeLongBreak??4;this.mode.set(s.pomodoro.mode as 'NORMAL'|'POMODORO')}});
    invalidation.invalidated.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(()=>{this.taskGeneration++;this.loadTasks();this.loadHabits();this.scheduleRecovery();});
   this.previousOnline=api.online();
   document.addEventListener('visibilitychange',this.onVisibility);
   this.opened=true; this.loadPreference(); this.loadTasks(); this.recover();
   effect(()=>this.updatePolling());
   effect(()=>{
     const online=this.api.online();
     const account=this.workspace.accountId();
     untracked(()=>{
       this.taskGeneration++;
       if(this.account!==account){this.account=account;this.session.set(null);this.sessionTaskTitle='';this.tasks.set([]);this.history.set([]);this.habits.set([]);this.habitCounterRunning.set(false);this.habitId='';this.taskId='';this.taskQuery='';this.recovered.set(false);this.recoveryRequest?.unsubscribe();this.recoveryRequest=undefined;this.busy.set(false);this.stopTicks();this.loadHistory();if(this.opened)this.recover();}
       const reconnected=online&&!this.previousOnline; this.previousOnline=online;
       if(!online){
         this.taskRequest?.unsubscribe(); this.taskRequest=undefined;
         this.tasks.set(this.store.tasks());
         this.tasksError.set('Offline: cached tasks only. Start unavailable until reconnected.');
         this.recovered.set(false);
       }else if(this.opened){this.loadTasks();this.loadHabits();if(reconnected)this.recover();}
     });
   });
 }

 loadTasks(){
   if(!this.api.online()||!this.opened)return;

   if(this.loadedGeneration===this.taskGeneration)return;
   const generation=this.taskGeneration;
   void this.store.load().then(()=>{if(this.destroyed||generation!==this.taskGeneration)return;const tasks=this.store.tasks();this.tasks.set(tasks);this.loadedGeneration=generation;this.tasksError.set(this.store.status().startsWith('Tasks could')?this.store.status():'');});
  }
  activeTasks(){return this.tasks().filter(t=>this.workspace.matches(t)&&this.canFocus(t))}
   pickerTasks(){return this.activeTasks()}
   taskStatus(t:Task){
     if(typeof t.status==='string')return t.status;
     switch(t.status?.category){case 'STARTED':return 'IN_PROGRESS';case 'COMPLETED':return 'DONE';case 'CANCELED':return 'CANCELED';default:return t.completedAt?'DONE':'TODO';}
   }
   statusLabel(t:Task){return ({TODO:'To do',IN_PROGRESS:'In progress',CANCELED:'Canceled',DONE:'Done'} as Record<string,string>)[this.taskStatus(t)]}
   canFocus(t:Task){return !t.completedAt&&['TODO','IN_PROGRESS'].includes(this.taskStatus(t));}
  searchTasks(query:string){this.taskId='';this.habitId='';this.taskQuery=query;}
   filteredTasks(){const q=this.taskQuery.trim().toLowerCase();return this.pickerTasks().filter(t=>!q||t.title.toLowerCase().includes(q))}
  selectTask(id:string){if(id==='__create__'){this.taskCreateOpen=true;this.newTaskTitle=this.taskQuery.trim();return}if(id&&!this.activeTasks().some(t=>t.id===id))return;this.habitId='';this.taskId=id;this.taskQuery=this.taskDisplay(id)}
   duplicateTask(){const title=this.newTaskTitle.trim().toLocaleLowerCase();return !!title&&this.tasks().some(t=>['TODO','IN_PROGRESS'].includes(this.taskStatus(t))&&t.title.trim().toLocaleLowerCase()===title)}
   closeTaskCreate(){if(!this.taskCreating)this.taskCreateOpen=false;}
   async createTask(){const title=this.newTaskTitle.trim(),workspace=this.workspace.selectedId();if(!title||title.length>240||!workspace||this.taskCreating)return;this.taskCreateError='';this.taskCreating=true;try{const task=await this.store.create(title,workspace);if(this.workspace.selectedId()!==workspace)return;this.tasks.update(ts=>ts.some(t=>t.id===task.id)?ts:[task,...ts]);this.habitId='';this.taskId=task.id;this.taskQuery=task.title;this.newTaskTitle='';this.taskCreateOpen=false}catch{this.taskCreateError='Task could not be created. Try again.'}finally{this.taskCreating=false}}
  taskDisplay=(id:string)=>this.tasks().find(t=>t.id===id)?.title??''
  activityName(){
    const session=this.session();
    if(this.active()){
      if(session?.habitId)return this.habitName(session.habitId);
      if(session?.taskId)return this.taskName(session.taskId);
    }
    if(this.habitId)return this.habitName(this.habitId);
    return this.taskId ? this.taskDisplay(this.taskId) : 'No activity';
  }
  canContinuePomodoro(){
    return false;
  }
  habitName(id:string){return this.habits().find(habit=>habit.id===id)?.name ?? 'Habit';}
  private loadHabits(){
    this.habitListRequest?.unsubscribe();
    const workspace=this.workspace.selectedId(), owner=this.workspace.accountId();
    if(!workspace||!owner||!this.api.online())return;
    this.habitListRequest=this.api.habits().pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next:habits=>{
        if(!this.validAccount(owner)||workspace!==this.workspace.selectedId())return;
        this.habits.set(habits);
        this.habitError.set('');
        if(this.habitId&&!this.active()){
          const selected=habits.find(habit=>habit.id===this.habitId&&!habit.archived);
          this.habitId=selected?.id??'';
          this.taskQuery=selected?.name??'';
        }
      },
      error:()=>{if(this.validAccount(owner)&&workspace===this.workspace.selectedId())this.habitError.set('Could not load habits. Refresh to retry.');}
    });
  }
  active(){return ['RUNNING','PAUSED'].includes(this.session()?.state??'')}
 choose(m:'NORMAL'|'POMODORO'){if(!this.active()&&!this.busy()&&!this.loading()){this.mode.set(m);this.session.set(null);this.savePreference()}}
  estimatedFinish(){return new Date(this.now()+this.remaining()*1000).toLocaleTimeString([], {hour:'2-digit',minute:'2-digit'})}
  private preferenceKey(){const id=this.workspace.accountId();return id?`dayora-focus:${id}`:null}
  private loadPreference(){const key=this.preferenceKey();if(!key)return;try{const value=JSON.parse(localStorage.getItem(key)||'null');if(value?.mode==='NORMAL'||value?.mode==='POMODORO')this.mode.set(value.mode)}catch{}}
  private savePreference(){const key=this.preferenceKey();if(key)localStorage.setItem(key,JSON.stringify({mode:this.mode()}))}
  openCountUp(){const d=new Date(Date.now()+60*60*1000);this.countUpTarget=`${String(d.getHours()).padStart(2,'0')}:${String(d.getMinutes()).padStart(2,'0')}`;this.countUpOpen=true}
  closeCountUp(){this.countUpOpen=false}
  countUpDuration(){if(!/^([01]\d|2[0-3]):[0-5]\d$/.test(this.countUpTarget))return 0;const [h,m]=this.countUpTarget.split(':').map(Number),now=new Date(),target=new Date(now);target.setHours(h,m,0,0);if(target<=now)target.setDate(target.getDate()+1);const seconds=Math.ceil((target.getTime()-now.getTime())/1000);return seconds>=1&&seconds<=86400?seconds:0}
  countUpSummary(){const seconds=this.countUpDuration();if(!seconds)return 'Choose a valid time within 24 hours.';const target=new Date(Date.now()+seconds*1000),minutes=Math.ceil(seconds/60);return `${target.toLocaleDateString(undefined,{weekday:'short',month:'short',day:'numeric'})} (${target.getDate()===new Date().getDate()?'today':'tomorrow'}) · about ${Math.floor(minutes/60)}h ${minutes%60}m`}
  countUpError(){return this.countUpTarget&&!this.countUpDuration()?'Choose a valid finish time within 24 hours.':''}
  confirmCountUp(){const duration=this.countUpDuration();if(duration)this.start(duration)}
 elapsed(){const s=this.active()?this.session():null;return s?Math.min(s.durationSeconds,Math.max(0,s.activeDurationSeconds+(s.state==='RUNNING'&&s.runningSince?Math.max(0,Math.floor((this.now()-Date.parse(s.runningSince))/1000)):0))):0}
 sessionMode(){return this.session()?.mode??this.mode();}
  remaining(){return Math.max(0,((this.active()?this.session()?.durationSeconds:undefined)??(this.sessionMode()==='POMODORO'?this.focusMinutes*60:86400))-this.elapsed())}
 totalFocusMinutes(){return this.history().filter(s=>!s.phase||s.phase==='FOCUS').reduce((total,s)=>total+(s.activeDurationSeconds||0),0)/60}
  progress(){const duration=(this.active()?this.session()?.durationSeconds:undefined)??(this.sessionMode()==='POMODORO'?this.focusMinutes*60:86400);return this.sessionMode()==='NORMAL'?this.elapsed()/duration:this.remaining()/duration}
  progressPercent(){const value=this.sessionMode()==='POMODORO'?1-this.progress():this.progress();return Math.round(Math.min(1,Math.max(0,value))*100)}
  isBreak(){return this.active()&&(this.session()?.phase==='SHORT_BREAK'||this.session()?.phase==='LONG_BREAK')}
  progressAriaLabel(){return this.active()?`Session time, ${this.progressPercent()} percent complete`:'Session ready'}
 display(){const n=this.sessionMode()==='NORMAL'?this.elapsed():this.remaining();return `${this.sessionMode()==='NORMAL'?String(Math.floor(n/3600)).padStart(2,'0')+':':''}${String(Math.floor(n/60)%(this.sessionMode()==='NORMAL'?60:Infinity)).padStart(2,'0')}:${String(n%60).padStart(2,'0')}`}
 taskName(id:string){return this.session()?.taskId===id&&this.sessionTaskTitle?this.sessionTaskTitle:this.tasks().find(t=>t.id===id)?.title||`Linked task (${id})`}
 private restore(s:Focus|null,playSound=true){const previous=this.session();const terminal = s?.state==='COMPLETED'||s?.state==='CANCELLED';if((previous&&terminal&&previous.state!==s?.state)||(!s&&previous))this.resetFocusEditor();if(s?.taskId!==previous?.taskId)this.sessionTaskTitle='';if(s?.taskId)this.sessionTaskTitle=this.tasks().find(t=>t.id===s.taskId)?.title||this.sessionTaskTitle;this.session.set(s);if(playSound)this.onSessionSound(previous,s);if(s){this.mode.set(s.mode??'NORMAL');if(s.workspaceId===this.workspace.selectedId()&&(!terminal||(s.state==='COMPLETED'&&s.mode==='POMODORO'))){this.taskId=s.taskId??'';this.habitId=s.habitId??'';this.taskQuery=this.habitId?this.habitName(this.habitId):this.taskDisplay(this.taskId);}if(s.focusDurationMinutes)this.focusMinutes=s.focusDurationMinutes;if(s.shortBreakDurationMinutes)this.shortBreakMinutes=s.shortBreakDurationMinutes;if(s.longBreakDurationMinutes)this.longBreakMinutes=s.longBreakDurationMinutes;if(s.cyclesBeforeLongBreak)this.cyclesBeforeLongBreak=s.cyclesBeforeLongBreak}this.now.set(Date.now()+this.clockOffset)}
 recover(refreshDetails=true){
   if(this.busy()||this.loading()||!this.api.online() || this.recoveryRequest?.closed===false)return;
   const owner=this.workspace.accountId();if(!owner)return;
   if(refreshDetails||!this.recovered())this.loading.set(true);
   const sent=performance.now(),generation=this.recoveryGeneration;
   this.recoveryRequest=this.api.focusStatus().pipe(timeout(8000),takeUntilDestroyed(this.destroyRef),finalize(()=>{
     this.loading.set(false);
     if(this.recoveryPending&&!this.destroyed){this.recoveryPending=false;queueMicrotask(()=>this.recover());}
   })).subscribe({
     next:status=>{
       if(!this.validAccount(owner))return;
       if(generation!==this.recoveryGeneration){this.recoveryPending=true;return;}
       if(Number.isFinite(status.epochMillis))this.clockOffset=status.epochMillis-(Date.now()-(performance.now()-sent)/2);
       const habitRunning = status.habitCounterRunning ?? false;
       if (habitRunning !== this.habitCounterRunning()) this.resetFocusEditor();
       this.habitCounterRunning.set(habitRunning);
       this.syncCounterView(status.current, habitRunning);
       const previous=this.session(), next=status.current??status.latest;
       const changed=previous?.id!==next?.id||previous?.state!==next?.state||previous?.phase!==next?.phase||previous?.runningSince!==next?.runningSince||
         previous?.activeDurationSeconds!==next?.activeDurationSeconds;
       const recovered=this.recovered();
       if(changed){this.cancelAction();this.restore(next,recovered||previous!==null);}
       this.recovered.set(true);
       if(refreshDetails||changed)this.loadHistory();
       if(changed||!recovered)this.notice.set(next?.state==='COMPLETED'?'Session finished.':next?.state==='CANCELLED'?'Session cancelled.':next?.state==='PAUSED'?'Session paused.':status.current?'Current session restored.':'Ready when you are.');
     },
     error:()=>{if(this.validAccount(owner)){this.recovered.set(false);this.notice.set('Session recovery failed. Refresh before starting.');}}
   });
 }
 unavailable(){return this.busy()||this.loading()||!this.recovered()||!this.api.online()}
 confirmPomodoro(){if(this.mode()!=='POMODORO'||!this.validDurations())return;this.settings.update('pomodoro',{focusMinutes:this.focusMinutes,shortBreakMinutes:this.shortBreakMinutes,longBreakMinutes:this.longBreakMinutes,cyclesBeforeLongBreak:this.cyclesBeforeLongBreak,mode:this.mode()});this.start()}
 requestAction(action: keyof typeof sessionActions) {
   const session = this.session();
   if (!session || this.actionDialog || this.unavailable() || !this.active() || (action === 'pause' && session.state !== 'RUNNING')) return;
   const dialog = SessionConfirmationDialog.open(this.dialog, sessionActions[action]);
   this.actionDialog = dialog;
   dialog.afterClosed().pipe(takeUntilDestroyed(this.destroyRef)).subscribe(confirmed => {
     this.actionDialog = undefined;
     const current = this.session();
     if (confirmed && current?.id === session.id && current?.state === session.state && !this.unavailable()) this.action(action);
   });
 }
 private cancelAction() { this.actionDialog?.close(false); }
 start(normalDuration?:number){
   if(this.active()||this.busy()||this.loading()||!this.recovered()||!this.api.online()||(this.mode()==='POMODORO'&&!this.validDurations())||this.habitCounterRunning())return;
   if(this.mode()==='NORMAL'&&normalDuration===undefined){this.openCountUp();return;}
   if(this.mode()==='POMODORO'&&!this.settingsOpen){this.settingsOpen=true;return;}
   if(this.mode()==='NORMAL'&&(!Number.isInteger(normalDuration)||normalDuration!<1||normalDuration!>86400))return;
   this.recoveryGeneration++;
   this.busy.set(true);
   this.api.startFocus(this.mode()==='NORMAL'?normalDuration!:this.focusMinutes*60,this.taskId||undefined,this.mode(),{focusDurationMinutes:this.focusMinutes,shortBreakDurationMinutes:this.shortBreakMinutes,longBreakDurationMinutes:this.longBreakMinutes,cyclesBeforeLongBreak:this.cyclesBeforeLongBreak},this.workspace.selectedId()).pipe(finalize(()=>this.finishAction())).subscribe({
     next:s=>{this.restore(s);this.settingsOpen=false;this.closeCountUp();this.notice.set('Session started.');this.syncCounterView(s,false);this.invalidation.invalidate();},
     error:()=>{this.uncertainMutation=true;this.notice.set('Checking server state…');}
   });
 }
 action(a:'pause'|'resume'|'complete'|'cancel',autoNext=false){
   const s=this.session();
   if(!s||!this.active()||this.busy()||this.loading()||!this.api.online()||(a==='pause'&&s.state!=='RUNNING')||(a==='resume'&&s.state!=='PAUSED'))return;
   this.recoveryGeneration++;
   this.busy.set(true);
   this.api.focusAction(s.id,a).pipe(finalize(()=>this.finishAction())).subscribe({next:x=>{
     this.restore(x);this.syncCounterView(this.active()?x:null,this.habitCounterRunning());this.notice.set(a==='complete'?'Session finished.':a==='cancel'?'Session cancelled.':a==='pause'?'Session paused.':'Session resumed.');
     if(x.state==='COMPLETED'){this.pip.notifyCompletion(x);this.api.focusHistory(this.workspace.selectedId()).subscribe({next:h=>this.history.set(h),error:()=>this.notice.set('Session finished. History could not be loaded; refresh to retry.')});}
     this.invalidation.invalidate();
   },error:()=>{this.uncertainMutation=true;this.notice.set('Checking server state…');}});
 }
 nextLabel(){const s=this.session();if(!s)return 'Start focus';if(s.phase==='FOCUS'&&s.activeDurationSeconds<s.durationSeconds)return 'Start next phase';if(s.phase==='FOCUS')return (s.completedFocusCount??0)>0&&(s.completedFocusCount??0)%(s.cyclesBeforeLongBreak??4)===0?'Start long break':'Start short break';return 'Start focus';}
  next(autoNext=false){
   const s=this.session();if(!s||!['RUNNING','PAUSED','COMPLETED','CANCELLED'].includes(s.state)||s.mode!=='POMODORO'||this.busy()||this.loading()||!this.recovered()||!this.api.online())return;
   this.recoveryGeneration++;
   this.busy.set(true);
   this.api.nextFocus(s.id).pipe(finalize(()=>this.finishAction())).subscribe({next:x=>{this.restore(x);this.settingsOpen=false;this.notice.set('Next phase started.');},error:()=>{this.uncertainMutation=true;this.notice.set('Checking server state…');}});
 }
 checkDeadline(){
   const s=this.session();
   if(this.pip?.active?.()||s?.state!=='RUNNING'||this.remaining()>0||this.busy()||this.loading()||!this.recovered()||!this.api.online()||Date.now()-this.deadlineAttempt<3000)return;
   this.deadlineAttempt=Date.now();this.scheduleRecovery();
 }
 ngOnDestroy(){this.destroyed=true;this.cancelAction();document.removeEventListener('visibilitychange',this.onVisibility);clearTimeout(this.timer);clearInterval(this.pollTimer);this.stopTicks();this.taskRequest?.unsubscribe();}
}
