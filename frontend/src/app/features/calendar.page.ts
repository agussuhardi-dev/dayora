import { Component, computed, DestroyRef, effect, signal, untracked } from '@angular/core';
import { firstValueFrom, forkJoin } from 'rxjs';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Api, Event as CalendarEvent, Project } from '../api';
import { InvalidationService } from '../invalidation.service';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatTooltipModule } from '@angular/material/tooltip';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { TaskStore } from '../task-store.service';
import { WorkspaceService } from '../workspace.service';

export interface PlannerEvent {
  id: string;
  workspaceId: string;
  title: string;
  date: string; // YYYY-MM-DD
  startTime: string; // HH:mm
  endTime: string; // HH:mm
  color: string;
  taskId?: string;
  source: CalendarEvent;
}

type LocalPlannerEvent = Omit<PlannerEvent,'source'>;

const PRESET_COLORS = [
  '#6366f1', // Indigo
  '#06b6d4', // Cyan
  '#10b981', // Emerald
  '#f59e0b', // Amber
  '#ec4899', // Pink
  '#8b5cf6', // Violet
];

@Component({
  imports: [CommonModule, FormsModule, MatButtonModule, MatIconModule, MatFormFieldModule, MatInputModule, MatSelectModule, MatTooltipModule],
  styleUrl: './planning.css',
  styles: [`
    .cal-page{max-width:1400px}
    .cal-shell{display:flex;flex-direction:column;gap:18px}
    .cal-topbar{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:12px;padding:12px 18px;border-radius:18px}
    .cal-nav-group{display:flex;align-items:center;gap:10px}
    .cal-title{margin:0;font-size:1.35rem;font-weight:750;letter-spacing:-.02em;color:var(--dayora-text);min-width:190px}
    .nav-arrow{display:inline-flex;align-items:center;justify-content:center;width:36px;min-height:36px;height:36px;padding:0;border-radius:10px;border:1px solid var(--dayora-glass-border);background:var(--dayora-surface);color:var(--dayora-text);cursor:pointer;transition:all 160ms}
    .nav-arrow:hover{background:var(--dayora-hover)}
    .nav-arrow mat-icon{font-size:20px;width:20px;height:20px;line-height:20px}

    .cal-actions{display:flex;align-items:center;gap:10px}
    .view-switcher{display:inline-flex;padding:3px;border-radius:12px;background:var(--dayora-glass-strong);border:1px solid var(--dayora-glass-border);gap:2px}
    .view-btn{min-height:32px;padding:0 14px;border:0;border-radius:9px;background:transparent;color:var(--dayora-muted);font-size:.82rem;font-weight:600;cursor:pointer;transition:all 160ms}
    .view-btn.active{background:var(--dayora-surface);color:var(--dayora-primary-dark);font-weight:700;box-shadow:0 2px 6px rgba(0,0,0,0.07)}
    .btn-create{display:inline-flex;align-items:center;justify-content:center;width:36px;min-height:36px;height:36px;padding:0;border-radius:10px;border:0;background:linear-gradient(135deg,var(--dayora-primary),var(--dayora-primary-dark));color:#fff;cursor:pointer;box-shadow:0 4px 12px color-mix(in srgb,var(--dayora-primary) 30%,transparent);transition:all 160ms}
    .btn-create:hover{transform:translateY(-1px);box-shadow:0 6px 16px color-mix(in srgb,var(--dayora-primary) 40%,transparent)}
    .btn-create mat-icon{font-size:18px;width:18px;height:18px;line-height:18px}

    /* Layout Split */
    .cal-layout{display:grid;grid-template-columns:250px minmax(0,1fr);gap:18px;align-items:start}
    .cal-layout.sidebar-hidden{grid-template-columns:minmax(0,1fr)}
    @media(max-width:980px){.cal-layout{grid-template-columns:1fr}}

    /* Sidebar Tray */
    .cal-sidebar{padding:18px;border-radius:20px;display:flex;flex-direction:column;gap:18px}
    .side-section-title{margin:0 0 10px;font-size:.78rem;font-weight:800;letter-spacing:.08em;color:var(--dayora-primary);text-transform:uppercase}
    .task-tray-list{list-style:none;margin:0;padding:0;display:flex;flex-direction:column;gap:8px;max-height:340px;overflow-y:auto}
    .task-tray-item{display:flex;align-items:center;justify-content:space-between;gap:8px;padding:9px 12px;border-radius:10px;background:var(--dayora-surface);border:1px solid var(--dayora-glass-border);font-size:.82rem;font-weight:600;color:var(--dayora-text);cursor:pointer;transition:all 160ms}
    .task-tray-item:hover{border-color:var(--dayora-primary);background:color-mix(in srgb,var(--dayora-primary) 6%,var(--dayora-surface));transform:translateX(2px)}
    .tray-schedule-icon{font-size:16px;width:16px;height:16px;color:var(--dayora-muted);opacity:0;transition:opacity 160ms}
    .task-tray-item:hover .tray-schedule-icon{opacity:1;color:var(--dayora-primary)}
    .tray-empty{font-size:.8rem;color:var(--dayora-muted);text-align:center;padding:18px 8px;margin:0}

    /* Month View */
    .month-container{border-radius:20px;padding:16px;overflow:hidden}
    .month-header-row{display:grid;grid-template-columns:repeat(7,minmax(0,1fr));gap:6px;margin-bottom:8px;text-align:center}
    .weekday-label{font-size:.75rem;font-weight:750;letter-spacing:.04em;color:var(--dayora-muted);padding:4px 0}
    .month-grid{display:grid;grid-template-columns:repeat(7,minmax(0,1fr));gap:6px}
    .month-cell{min-width:0;min-height:104px;padding:8px;border-radius:12px;background:var(--dayora-surface);border:1px solid var(--dayora-glass-border);display:flex;flex-direction:column;gap:4px;cursor:pointer;overflow:hidden;transition:border-color 160ms,background 160ms}
    .month-cell:hover{border-color:color-mix(in srgb,var(--dayora-primary) 40%,var(--dayora-glass-border));background:color-mix(in srgb,var(--dayora-primary) 3%,var(--dayora-surface))}
    .month-cell.outside{opacity:.75;background:color-mix(in srgb,var(--dayora-surface) 55%,transparent)}
    .month-cell.is-today{border-color:var(--dayora-primary);background:color-mix(in srgb,var(--dayora-primary) 6%,var(--dayora-surface))}
    .cell-top{display:flex;align-items:center;justify-content:space-between;margin-bottom:2px}
    .cell-num{display:inline-flex;align-items:center;justify-content:center;font-size:.82rem;font-weight:700;color:var(--dayora-text);width:24px;height:24px;border-radius:50%}
    .month-cell.is-today .cell-num{background:var(--dayora-primary);color:#fff}
    .cell-events{display:flex;flex-direction:column;gap:3px;overflow:hidden;flex:1;min-width:0}
    .month-event-chip{display:flex;align-items:center;gap:5px;min-width:0;max-width:100%;padding:2px 6px;border-radius:6px;font-size:.72rem;font-weight:600;color:#fff;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;cursor:pointer;transition:transform 140ms,filter 140ms}
    .month-event-chip:hover{filter:brightness(1.1);transform:scale(1.02)}
    .chip-time{font-size:.68rem;opacity:.9;font-weight:500;flex-shrink:0}
    .chip-title{min-width:0;flex:1;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}

    /* Week View */
    .week-container{border-radius:20px;padding:16px;overflow-x:auto}
    .week-header-row{display:grid;grid-template-columns:56px repeat(7,minmax(120px,1fr));gap:6px;border-bottom:1px solid var(--dayora-glass-border);padding-bottom:10px;margin-bottom:8px}
    .week-col-head{text-align:center;padding:4px 0}
    .week-day-name{font-size:.72rem;font-weight:700;color:var(--dayora-muted);text-transform:uppercase}
    .week-day-num{display:inline-flex;align-items:center;justify-content:center;width:28px;height:28px;border-radius:50%;font-size:.92rem;font-weight:750;margin-top:2px;color:var(--dayora-text)}
    .week-col-head.today .week-day-num{background:var(--dayora-primary);color:#fff}
    .week-grid-body{position:relative;display:grid;grid-template-columns:56px repeat(7,minmax(120px,1fr));gap:6px;min-height:580px}
    .time-gutter{display:flex;flex-direction:column;justify-content:space-between;padding-top:2px}
    .gutter-slot{height:46px;font-size:.7rem;font-weight:650;color:var(--dayora-muted);text-align:right;padding-right:10px}
    .week-day-col{position:relative;border-radius:10px;background:color-mix(in srgb,var(--dayora-glass-strong) 40%,transparent);border:1px solid var(--dayora-glass-border);min-height:580px;display:flex;flex-direction:column}
    .week-day-col.today{border-color:color-mix(in srgb,var(--dayora-primary) 35%,var(--dayora-glass-border));background:color-mix(in srgb,var(--dayora-primary) 3%,var(--dayora-glass-strong))}
    .hour-guide{height:46px;border-bottom:1px dashed color-mix(in srgb,var(--dayora-glass-border) 60%,transparent);box-sizing:border-box;cursor:pointer}
    .hour-guide:hover{background:color-mix(in srgb,var(--dayora-primary) 5%,transparent)}
    .week-event-card{position:absolute;left:4px;right:4px;border-radius:8px;padding:6px 8px;color:#fff;overflow:hidden;box-shadow:0 3px 10px rgba(0,0,0,0.12);cursor:pointer;z-index:2;display:flex;flex-direction:column;gap:2px;transition:transform 140ms,filter 140ms}
    .week-event-card[draggable=true],.event-resize{cursor:grab}
    .event-resize{position:absolute;right:4px;bottom:2px;border:0;border-radius:4px;background:#ffffff33;color:inherit;padding:0 6px}
    .week-event-card:hover{filter:brightness(1.08);transform:translateY(-1px);z-index:4}
    .we-time{font-size:.68rem;opacity:.9;font-weight:600}
    .we-title{font-size:.78rem;font-weight:700;line-height:1.2;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    .agenda-panel{margin-top:16px;border-radius:20px;padding:16px 18px}
    .agenda-head{display:flex;align-items:center;justify-content:space-between;margin-bottom:12px}
    .agenda-head h3{margin:0;font-size:.95rem;font-weight:700;color:var(--dayora-text)}
    .agenda-list{list-style:none;margin:0;padding:0;display:flex;flex-direction:column;gap:8px}
    .agenda-item{display:flex;align-items:center;gap:12px;padding:10px 14px;border-radius:12px;border:1px solid var(--dayora-glass-border);background:var(--dayora-surface);cursor:pointer;transition:border-color 160ms,transform 160ms}
    .agenda-item:hover{border-color:var(--dayora-primary);transform:translateX(2px)}
    .agenda-dot{width:10px;height:10px;border-radius:50%;flex-shrink:0}
    .agenda-meta{font-size:.78rem;font-weight:600;color:var(--dayora-muted);white-space:nowrap;min-width:130px}
    .agenda-title{font-size:.88rem;font-weight:600;color:var(--dayora-text);line-height:1.35;word-break:break-word;flex:1}
    .we-task{font-size:.66rem;opacity:.85;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}

    /* Modal / Dialog */
    .modal-backdrop{position:fixed;inset:0;background:rgba(15,18,32,0.48);backdrop-filter:blur(6px);z-index:999;display:flex;align-items:center;justify-content:center;padding:16px}
    .modal-sheet{width:100%;max-width:480px;max-height:92dvh;overflow-y:auto;border-radius:24px;padding:24px;background:color-mix(in srgb,var(--dayora-solid) 96%,transparent);border:1px solid var(--dayora-glass-border);box-shadow:0 28px 64px rgba(15,18,35,0.28),inset 0 1px rgba(255,255,255,0.5);display:flex;flex-direction:column;gap:18px}
    .modal-head{display:flex;align-items:center;justify-content:space-between;gap:12px;padding-bottom:14px;border-bottom:1px solid var(--dayora-glass-border)}
    .modal-title-wrap{display:flex;align-items:center;gap:10px}
    .modal-badge{width:34px;height:34px;border-radius:10px;display:grid;place-items:center;color:#fff;flex-shrink:0;box-shadow:0 4px 12px rgba(0,0,0,0.14)}
    .modal-badge mat-icon{font-size:18px;width:18px;height:18px;line-height:18px}
    .modal-head h3{margin:0;font-size:1.15rem;font-weight:750;letter-spacing:-.02em;color:var(--dayora-text)}
    .modal-sub{margin:2px 0 0;font-size:.76rem;color:var(--dayora-muted)}
    .modal-close{border:1px solid var(--dayora-glass-border);background:var(--dayora-surface);color:var(--dayora-muted);cursor:pointer;border-radius:10px;width:34px;min-height:34px;height:34px;padding:0;display:grid;place-items:center;transition:all 150ms}
    .modal-close:hover{background:var(--dayora-hover);color:var(--dayora-text)}
    .modal-close mat-icon{font-size:18px;width:18px;height:18px;line-height:18px}
    .modal-form{display:flex;flex-direction:column;gap:14px}
    .modal-form .full{width:100%}
    .modal-section{display:grid;grid-template-columns:1fr 1fr;gap:10px;padding:12px;border-radius:14px;background:color-mix(in srgb,var(--dayora-glass-strong) 55%,transparent);border:1px solid var(--dayora-glass-border)}
    .modal-section mat-form-field,.modal-section input{cursor:pointer}
    .modal-grid-2{display:grid;grid-template-columns:1fr 1fr;gap:10px}
    .modal-label{font-size:.74rem;font-weight:750;letter-spacing:.04em;text-transform:uppercase;color:var(--dayora-muted);display:block;margin-bottom:8px}
    .modal-error{margin:0;padding:10px 12px;border-radius:10px;font-size:.82rem;font-weight:600;color:var(--dayora-danger,#b42318);background:color-mix(in srgb,var(--dayora-danger,#b42318) 10%,transparent);border:1px solid color-mix(in srgb,var(--dayora-danger,#b42318) 25%,transparent)}
    .color-picker-row{display:flex;align-items:center;gap:10px;flex-wrap:wrap}
    .color-chip{width:28px;min-height:28px;height:28px;padding:0;border-radius:50%;border:2px solid rgba(255,255,255,0.7);cursor:pointer;transition:transform 140ms,box-shadow 140ms}
    .color-chip:hover{transform:scale(1.12)}
    .color-chip.selected{border-color:#fff;transform:scale(1.12);box-shadow:0 0 0 2.5px var(--dayora-primary)}
    .custom-color-btn{position:relative;display:grid;place-items:center;width:28px;height:28px;border-radius:50%;border:1px solid var(--dayora-glass-border);background:var(--dayora-surface);color:var(--dayora-muted);cursor:pointer;overflow:hidden;transition:transform 140ms,box-shadow 140ms}
    .custom-color-btn:hover{transform:scale(1.12);color:var(--dayora-text)}
    .custom-color-btn.selected{border-color:#fff;transform:scale(1.12);box-shadow:0 0 0 2.5px var(--dayora-primary)}
    .custom-color-btn input[type="color"]{position:absolute;inset:0;opacity:0;cursor:pointer;width:100%;height:100%;padding:0;border:0}
    .custom-color-btn mat-icon{font-size:16px;width:16px;height:16px;line-height:16px}
    .modal-actions{display:flex;align-items:center;justify-content:space-between;gap:10px;padding-top:12px;border-top:1px solid var(--dayora-glass-border)}
    .btn-delete{border:0;background:color-mix(in srgb,var(--dayora-danger,#b42318) 12%,transparent);color:var(--dayora-danger,#b42318);border-radius:10px;min-height:38px;height:38px;padding:0 14px;font-weight:650;font-size:.82rem;cursor:pointer}
    .btn-delete:hover{background:color-mix(in srgb,var(--dayora-danger,#b42318) 20%,transparent)}
    .modal-actions-right{display:flex;gap:8px;margin-left:auto}
    .btn-cancel{min-height:38px;height:38px;padding:0 16px;border-radius:10px;border:1px solid var(--dayora-glass-border);background:var(--dayora-surface);color:var(--dayora-text);font-size:.84rem;font-weight:600;cursor:pointer}
    .btn-cancel:hover{background:var(--dayora-hover)}
    .btn-save{min-height:38px;height:38px;padding:0 18px;border-radius:10px;border:0;background:linear-gradient(135deg,var(--dayora-primary),var(--dayora-primary-dark));color:#fff;font-size:.84rem;font-weight:650;cursor:pointer;box-shadow:0 4px 12px color-mix(in srgb,var(--dayora-primary) 28%,transparent)}
    .btn-save:disabled{opacity:.5;cursor:not-allowed;box-shadow:none}
    @media(max-width:520px){.modal-section,.modal-grid-2{grid-template-columns:1fr}}

    @media(max-width:700px){
      .cal-topbar{flex-direction:column;align-items:stretch}
      .cal-actions{justify-content:space-between}
      .month-cell{min-height:74px;padding:4px}
      .month-event-chip .chip-time{display:none}
    }
  `],
  template: `
  <main class="planning-page cal-page">
    @if(loading()){<p role="status">Loading calendar…</p>}
    @if(error()){<p role="alert">{{error()}} <button type="button" (click)="load()">Reload calendar</button></p>}
    @if(localDrafts().length){
      <details><summary>Events saved locally before the update</summary>
        @for(draft of localDrafts();track draft.id){
          <p><button type="button" (click)="openLocalDraft(draft)" [disabled]="saving() || !api.online()">Review {{draft.title}} · {{draft.date}}</button></p>
        }
      </details>
    }
    <header class="heading dayora-hero" data-hero="desk">
      <div>
        <p class="eyebrow">PLANNER · {{workspaceName()}}</p>
        <h1>Shape your <em>schedule.</em></h1>
        <p class="subtitle">Timeboxing, calendar scheduling, and calm commitments.</p>
      </div>
    </header>

    <div class="cal-shell">
      <!-- Topbar Navigator -->
      <section class="cal-topbar glass-surface dayora-reveal">
        <div class="cal-nav-group">
          @if(viewMode()==='week'){
            <button type="button" class="nav-arrow" (click)="shiftMonth(-1)" title="Previous month" aria-label="Previous month"><mat-icon>keyboard_double_arrow_left</mat-icon></button>
          }
          <button type="button" class="nav-arrow" (click)="prev()" [title]="viewMode()==='month' ? 'Previous month' : 'Previous week'" [attr.aria-label]="viewMode()==='month' ? 'Previous month' : 'Previous week'"><mat-icon>chevron_left</mat-icon></button>
          <button type="button" class="nav-arrow" (click)="goToday()" title="Today" aria-label="Today"><mat-icon>today</mat-icon></button>
          <button type="button" class="nav-arrow" (click)="next()" [title]="viewMode()==='month' ? 'Next month' : 'Next week'" [attr.aria-label]="viewMode()==='month' ? 'Next month' : 'Next week'"><mat-icon>chevron_right</mat-icon></button>
          @if(viewMode()==='week'){
            <button type="button" class="nav-arrow" (click)="shiftMonth(1)" title="Next month" aria-label="Next month"><mat-icon>keyboard_double_arrow_right</mat-icon></button>
          }
          <h2 class="cal-title">{{periodTitle()}}</h2>
        </div>

        <div class="cal-actions">
          <button type="button" class="nav-arrow" (click)="sidebarOpen.set(!sidebarOpen())" [attr.aria-pressed]="sidebarOpen()" [title]="sidebarOpen() ? 'Hide Backlog' : 'Show Backlog'" [attr.aria-label]="sidebarOpen() ? 'Hide Backlog' : 'Show Backlog'">
            <mat-icon>view_sidebar</mat-icon>
          </button>
          <div class="view-switcher" role="group" aria-label="Calendar view switcher">
            <button type="button" class="view-btn" [class.active]="viewMode()==='month'" (click)="viewMode.set('month')">Month</button>
            <button type="button" class="view-btn" [class.active]="viewMode()==='week'" (click)="viewMode.set('week')">Week</button>
          </div>
          <button type="button" class="btn-create" (click)="openCreateModal()" title="New Event" aria-label="New Event">
            <mat-icon>add</mat-icon>
          </button>
        </div>
      </section>

      <!-- Calendar Layout Split -->
      <div class="cal-layout" [class.sidebar-hidden]="!sidebarOpen()">
        <!-- Sidebar Tray: Unscheduled Tasks -->
        @if(sidebarOpen()){
        <aside class="cal-sidebar glass-surface">
          <div>
            <h3 class="side-section-title">Planner Backlog</h3>
            <p class="muted" style="font-size:0.78rem;margin:0 0 12px">Click any task to schedule it directly into your calendar.</p>
            <ul class="task-tray-list">
              @for(t of unscheduledTasks();track t.id){
                <li class="task-tray-item" (click)="scheduleTask(t)">
                  <span>{{t.title}}</span>
                  <mat-icon class="tray-schedule-icon">event_available</mat-icon>
                </li>
              } @empty {
                <li class="tray-empty">All workspace tasks are scheduled or completed!</li>
              }
            </ul>
          </div>
        </aside>
        }

        <!-- Main View (Month or Week) -->
        <section class="cal-main">
          @if(viewMode()==='month'){
            <div class="month-container glass-surface">
              <div class="month-header-row">
                @for(day of ['Mon','Tue','Wed','Thu','Fri','Sat','Sun'];track day){
                  <div class="weekday-label">{{day}}</div>
                }
              </div>

              <div class="month-grid">
                @for(cell of monthCells();track cell.dateStr){
                  <div class="month-cell" [class.outside]="!cell.inCurrentMonth" [class.is-today]="cell.isToday" (click)="openCreateModal(cell.dateStr)">
                    <div class="cell-top">
                      <span class="cell-num">{{cell.dayNum}}</span>
                      @if(!cell.inCurrentMonth && cell.dayNum === 1){<span class="muted" style="font-size:.7rem;font-weight:700">{{cell.monthLabel}}</span>}
                    </div>
                    <div class="cell-events">
                      @for(ev of cell.events;track ev.id){
                        <div class="month-event-chip" role="button" tabindex="0" (keydown.enter)="openEditModal(ev)" [style.background]="ev.color" [matTooltip]="ev.title + (ev.startTime ? ' · ' + ev.startTime + (ev.endTime ? '–' + ev.endTime : '') : '')" (click)="$event.stopPropagation(); openEditModal(ev)">
                          <span class="chip-time">{{ev.startTime}}</span>
                          <span class="chip-title">{{ev.title}} @if(ev.source.kind==='TIME_BLOCK'){<span aria-label="Time block">· Block</span>}</span>
                        </div>
                      }
                    </div>
                  </div>
                }
              </div>
            </div>
          } @else {
            <div class="week-container glass-surface">
              <div class="week-header-row">
                <div></div>
                @for(d of weekDays();track d.dateStr){
                  <div class="week-col-head" [class.today]="d.isToday">
                    <div class="week-day-name">{{d.dayName}}</div>
                    <div class="week-day-num">{{d.dayNum}}</div>
                  </div>
                }
              </div>

              <div class="week-grid-body">
                <div class="time-gutter">
                  @for(h of hours;track h){
                    <div class="gutter-slot">{{h}}:00</div>
                  }
                </div>

                @for(d of weekDays();track d.dateStr){
                  <div class="week-day-col" [class.today]="d.isToday">
                    @for(h of hours;track h){
                      <div class="hour-guide" (dragover)="allowDrop($event)" (drop)="dropEvent($event,d.dateStr,h)" (click)="openCreateModal(d.dateStr, hourTime(h))" [attr.title]="'Schedule at ' + h + ':00'"></div>
                    }

                    @for(ev of eventsOnDate(d.dateStr);track ev.id){
                      <div class="week-event-card" role="button" tabindex="0" (keydown.enter)="openEditModal(ev)" [matTooltip]="ev.title + (ev.startTime ? ' · ' + ev.startTime + (ev.endTime ? '–' + ev.endTime : '') : '')"
                        [draggable]="!saving() && api.online()" (dragstart)="startDrag($event,ev,false)" (dragend)="endDrag()" [style.background]="ev.color" [style.top.px]="eventTop(ev.startTime)" [style.height.px]="eventHeight(ev.startTime, ev.endTime)" (click)="$event.stopPropagation(); openEditModal(ev)">
                        <span class="we-time">{{ev.startTime}} – {{ev.endTime}}</span>
                        <span class="we-title">{{ev.title}}</span>
                        <button class="event-resize" type="button" title="Drag to change end time" aria-label="Change end time"
                          [draggable]="!saving() && api.online()" (dragstart)="startDrag($event,ev,true)" (dragend)="endDrag()"
                          (keydown.enter)="$event.stopPropagation()" (click)="$event.stopPropagation(); openEditModal(ev)">↕</button>
                        @if(ev.taskId && taskName(ev.taskId)){
                          <span class="we-task">📌 {{taskName(ev.taskId)}}</span>
                        }
                      </div>
                    }
                  </div>
                }
              </div>
            </div>
          }
          <div class="agenda-panel glass-surface" aria-label="Schedule list">
            <div class="agenda-head">
              <h3>Schedule list</h3>
              <span class="muted">{{agendaEvents().length}} {{agendaEvents().length === 1 ? 'item' : 'items'}}</span>
            </div>
            @if(agendaEvents().length){
              <ul class="agenda-list">
                @for(item of agendaEvents();track item.ev.id + '-' + item.dateStr){
                  <li class="agenda-item" role="button" tabindex="0" (click)="openEditModal(item.ev)" (keydown.enter)="openEditModal(item.ev)">
                    <span class="agenda-dot" [style.background]="item.ev.color" aria-hidden="true"></span>
                    <span class="agenda-meta">{{item.dateStr}} · {{item.ev.startTime}}{{item.ev.endTime ? '–' + item.ev.endTime : ''}}</span>
                    <span class="agenda-title">{{item.ev.title}}</span>
                  </li>
                }
              </ul>
            } @else {
              <p class="muted" style="margin:0;font-size:.85rem">No scheduled items in this {{viewMode()}}.</p>
            }
          </div>
        </section>
      </div>
    </div>

    <!-- Event Create / Edit Modal -->
    @if(modalOpen()){
      <div class="modal-backdrop" (click)="closeModal()">
        <div class="modal-sheet" (click)="$event.stopPropagation()">
          <div class="modal-head">
            <div class="modal-title-wrap">
              <span class="modal-badge" [style.background]="modalColor"><mat-icon>{{modalKind==='TIME_BLOCK' ? 'schedule' : 'event'}}</mat-icon></span>
              <div>
                <h3>{{editingId() ? 'Edit Event' : 'New Event'}}</h3>
                <p class="modal-sub">{{modalKind==='TIME_BLOCK' ? 'Focused time block' : 'Calendar commitment'}}</p>
              </div>
            </div>
            <button type="button" class="modal-close" (click)="closeModal()" title="Close" aria-label="Close modal">
              <mat-icon>close</mat-icon>
            </button>
          </div>

          <form class="modal-form" (ngSubmit)="saveModal()">
            <mat-form-field appearance="outline" class="full" subscriptSizing="dynamic">
              <mat-label>Event title</mat-label>
              <input matInput [(ngModel)]="modalTitle" name="title" required maxlength="240" placeholder="Meeting, Deep Work, Review…">
            </mat-form-field>

            <div class="modal-section">
              <mat-form-field appearance="outline" subscriptSizing="dynamic" (click)="openPicker(startDateInput)">
                <mat-label>Start date</mat-label>
                <input #startDateInput matInput type="date" [(ngModel)]="modalDate" name="startDate" required>
              </mat-form-field>
              <mat-form-field appearance="outline" subscriptSizing="dynamic" (click)="openPicker(endDateInput)">
                <mat-label>End date</mat-label>
                <input #endDateInput matInput type="date" [(ngModel)]="modalEndDate" name="endDate" required>
              </mat-form-field>
              <mat-form-field appearance="outline" subscriptSizing="dynamic" (click)="openPicker(startTimeInput)">
                <mat-label>Start time</mat-label>
                <input #startTimeInput matInput type="time" [(ngModel)]="modalStart" name="start" required>
              </mat-form-field>
              <mat-form-field appearance="outline" subscriptSizing="dynamic" (click)="openPicker(endTimeInput)">
                <mat-label>End time</mat-label>
                <input #endTimeInput matInput type="time" [(ngModel)]="modalEnd" name="end" required>
              </mat-form-field>
            </div>

            <mat-form-field appearance="outline" class="full" subscriptSizing="dynamic">
              <mat-label>Link to task (optional)</mat-label>
              <mat-select [(ngModel)]="modalTaskId" (ngModelChange)="onTaskSelect($event)" name="taskId">
                <mat-option value="">None</mat-option>
                @if(modalTaskId && !availableTask(modalTaskId)){<mat-option [value]="modalTaskId">Linked task</mat-option>}
                @for(t of availableTasks();track t.id){
                  <mat-option [value]="t.id">{{t.title}}</mat-option>
                }
              </mat-select>
            </mat-form-field>

            <div class="modal-grid-2">
              <mat-form-field appearance="outline" subscriptSizing="dynamic">
                <mat-label>Type</mat-label>
                <mat-select [(ngModel)]="modalKind" name="kind">
                  <mat-option value="EVENT">Event</mat-option>
                  <mat-option value="TIME_BLOCK">Time block</mat-option>
                </mat-select>
              </mat-form-field>
              <mat-form-field appearance="outline" subscriptSizing="dynamic">
                <mat-label>Project (optional)</mat-label>
                <mat-select [(ngModel)]="modalProjectId" name="project">
                  <mat-option value="">None</mat-option>
                  @if(modalProjectId && !knownProject(modalProjectId)){<mat-option [value]="modalProjectId">Linked project</mat-option>}
                  @for(project of projects();track project.id){<mat-option [value]="project.id">{{project.name}}</mat-option>}
                </mat-select>
              </mat-form-field>
            </div>

            @if(modalError()){<p class="modal-error" role="alert">{{modalError()}}</p>}

            <div>
              <span class="modal-label">Theme color</span>
              <div class="color-picker-row">
                @for(c of presetColors;track c){
                  <button type="button" class="color-chip" [style.background]="c" [class.selected]="modalColor.toLowerCase()===c.toLowerCase()" (click)="modalColor=c" [attr.aria-label]="'Color ' + c"></button>
                }
                <label class="custom-color-btn" [class.selected]="isCustomColor()" [style.background]="isCustomColor() ? modalColor : null" [style.color]="isCustomColor() ? '#fff' : null" title="Custom color">
                  <input type="color" [(ngModel)]="modalColor" name="customColor" aria-label="Custom color">
                  <mat-icon>palette</mat-icon>
                </label>
              </div>
            </div>

            <div class="modal-actions">
              @if(editingId()){
                <button type="button" class="btn-delete" (click)="deleteEvent(editingId()!)" [disabled]="saving()">Delete</button>
              }
              <div class="modal-actions-right">
                <button type="button" class="btn-cancel" (click)="closeModal()">Cancel</button>
                <button type="submit" class="btn-save" [disabled]="!modalTitle.trim() || saving() || !api.online()">Save Event</button>
              </div>
            </div>
          </form>
        </div>
      </div>
    }
  </main>
  `
})
export class CalendarPage {
  viewMode = signal<'month' | 'week'>('month');
  sidebarOpen = signal(false);
  cursorDate = signal<Date>(new Date());
  events = signal<PlannerEvent[]>([]);

  projects = signal<Project[]>([]);
  localDrafts = signal<LocalPlannerEvent[]>([]);
  private localDraftId: string | null = null;
  loading = signal(false);
  saving = signal(false);
  error = signal('');
  modalError = signal('');
  private records = signal<CalendarEvent[]>([]);
  private editing: CalendarEvent | null = null;
  private request = 0;
  private dragging: {event:CalendarEvent; resize:boolean} | null = null;

  // Modal State
  modalOpen = signal(false);
  editingId = signal<string | null>(null);
  modalTitle = '';
  modalDate = '';
  modalEndDate = '';
  modalKind: NonNullable<CalendarEvent['kind']> = 'EVENT';
  modalProjectId = '';
  modalStart = '09:00';
  modalEnd = '10:00';
  modalColor = PRESET_COLORS[0];
  modalTaskId = '';

  presetColors = PRESET_COLORS;
  hours = Array.from({ length: 24 }, (_, i) => i);

  constructor(public workspace: WorkspaceService, public store: TaskStore, public api: Api,
              invalidation: InvalidationService, destroy: DestroyRef) {
    void this.store.load();
    effect(() => {
      const id = this.workspace.selectedId();
      untracked(() => {
        this.closeModal();
        this.localDrafts.set(this.readLocalDrafts(id));
        this.projects.set([]);
      });
    });
    effect(() => {
      this.workspace.selectedId();
      this.api.online();
      untracked(() => void this.loadProjects());
    });
    effect(() => {
      this.workspace.selectedId();
      this.viewMode();
      this.cursorDate();
      this.api.online();
      untracked(() => void this.load());
    });
    invalidation.invalidated.pipe(takeUntilDestroyed(destroy)).subscribe(() => {
      void this.load(); void this.loadProjects();
    });
  }

  knownProject(id: string) { return this.projects().some(project => project.id === id); }

  private readLocalDrafts(workspaceId: string): LocalPlannerEvent[] {
    if (!workspaceId) return [];
    try {
      const drafts: unknown = JSON.parse(localStorage.getItem('dayora_planner_events_' + workspaceId) || '[]');
      if (Array.isArray(drafts)) return drafts.filter((draft): draft is LocalPlannerEvent =>
        draft?.workspaceId === workspaceId && typeof draft.id === 'string' && draft.id.startsWith('ev_') &&
        typeof draft.title === 'string' && typeof draft.date === 'string' &&
        typeof draft.startTime === 'string' && typeof draft.endTime === 'string');
    } catch {}
    return [];
  }

  openLocalDraft(draft: LocalPlannerEvent) {
    if (this.saving() || draft.workspaceId !== this.workspace.selectedId()) return;
    this.openCreateModal(draft.date,draft.startTime);
    this.localDraftId = draft.id;
    this.modalTitle = draft.title;
    this.modalEndDate = draft.date;
    this.modalEnd = draft.endTime;
    this.modalColor = draft.color || this.modalColor;
    this.modalTaskId = draft.taskId || '';
    if (draft.taskId) this.modalKind = 'TIME_BLOCK';
  }

  private markDraftSaved(workspaceId: string, draftId: string) {
    const remaining = this.readLocalDrafts(workspaceId).filter(draft => draft.id !== draftId);
    try { localStorage.setItem('dayora_planner_events_' + workspaceId,JSON.stringify(remaining)); }
    catch { /* The server event is already saved. */ }
    if (workspaceId === this.workspace.selectedId()) this.localDrafts.set(remaining);
  }

  private async loadProjects() {
    const id = this.workspace.selectedId();
    if (!id || !this.api.online()) return;
    try {
      const projects = await firstValueFrom(this.api.projects(id));
      if (id === this.workspace.selectedId()) this.projects.set(projects);
    } catch { /* Calendar can still be edited without changing its existing project. */ }
  }

  async load() {
    const request = ++this.request;
    const id = this.workspace.selectedId();
    this.error.set('');
    this.records.set([]);
    this.events.set([]);
    this.loading.set(false);
    if (!id) return;
    if (!this.api.online()) { this.error.set('Calendar is unavailable offline.'); return; }
    this.loading.set(true);
    const dates = this.viewMode() === 'week' ? this.weekDays() : this.monthCells();
    const start = new Date(dates[0].dateStr + 'T00:00');
    const end = new Date(dates[dates.length - 1].dateStr + 'T00:00');
    end.setDate(end.getDate() + 1);
    const requests = [];
    const maximumSpan = 7 * 86400000;
    for (let cursor = start.getTime(); cursor < end.getTime(); cursor += maximumSpan) {
      requests.push(this.api.events(new Date(cursor).toISOString(),
        new Date(Math.min(cursor + maximumSpan, end.getTime())).toISOString(), id));
    }
    try {
      const all = (await firstValueFrom(forkJoin(requests))).flat();
      if (request !== this.request || id !== this.workspace.selectedId()) return;
      this.records.set([...new Map(all.map(event => [event.id, event])).values()]);
      this.events.set(dates.flatMap(day => this.segments(day.dateStr)));
    } catch {
      if (request === this.request) this.error.set('Could not load calendar.');
    } finally {
      if (request === this.request) this.loading.set(false);
    }
  }

  private segments(date: string): PlannerEvent[] {
    const start = new Date(date + 'T00:00');
    const end = new Date(start); end.setDate(end.getDate() + 1);
    return this.records().flatMap(source => {
      const from = new Date(source.startsAt), to = new Date(source.endsAt);
      if (from >= end || to <= start) return [];
      return [{id:source.id, workspaceId:source.workspaceId ?? '', title:source.title, date,
        startTime:from <= start ? '00:00' : this.formatTime(from),
        endTime:to >= end ? '24:00' : this.formatTime(to),
        taskId:source.taskId ?? undefined, color:source.color ?? PRESET_COLORS[0], source}];
    }).sort((a,b) => a.startTime.localeCompare(b.startTime));
  }

  workspaceName() {
    return this.workspace.workspaces().find(w => w.id === this.workspace.selectedId())?.name || 'Workspace';
  }

  availableTasks() {
    return this.store.tasks().filter(t => this.workspace.matches(t) && !t.completedAt);
  }

  availableTask(id: string) { return this.availableTasks().some(task => task.id === id); }

  unscheduledTasks() {
    const scheduledIds = new Set(this.events().map(e => e.taskId).filter(Boolean));
    return this.availableTasks().filter(t => !scheduledIds.has(t.id));
  }

  taskName(id: string) {
    return this.store.tasks().find(t => t.id === id)?.title || '';
  }

  // Navigation
  goToday() {
    this.cursorDate.set(new Date());
  }

  shiftMonth(delta: number) {
    const d = new Date(this.cursorDate());
    d.setDate(1); d.setMonth(d.getMonth() + delta);
    this.cursorDate.set(d);
  }

  prev() {
    const d = new Date(this.cursorDate());
    if (this.viewMode() === 'month') {
      d.setDate(1); d.setMonth(d.getMonth() - 1);
    } else {
      d.setDate(d.getDate() - 7);
    }
    this.cursorDate.set(d);
  }

  next() {
    const d = new Date(this.cursorDate());
    if (this.viewMode() === 'month') {
      d.setDate(1); d.setMonth(d.getMonth() + 1);
    } else {
      d.setDate(d.getDate() + 7);
    }
    this.cursorDate.set(d);
  }

  periodTitle() {
    const d = this.cursorDate();
    if (this.viewMode() === 'month') {
      return d.toLocaleDateString('en-US', { month: 'long', year: 'numeric' });
    }
    const days = this.weekDays();
    if (days.length === 0) return '';
    const first = days[0].date;
    const last = days[6].date;
    if (first.getMonth() === last.getMonth()) {
      return `${first.toLocaleDateString('en-US', { month: 'short' })} ${first.getDate()} – ${last.getDate()}, ${first.getFullYear()}`;
    }
    return `${first.toLocaleDateString('en-US', { month: 'short', day: 'numeric' })} – ${last.toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: 'numeric' })}`;
  }

  // Month View Calculations
  agendaEvents = computed(() => {
    const items: { dateStr: string; ev: PlannerEvent }[] = [];
    if (this.viewMode() === 'month') {
      for (const cell of this.monthCells()) {
        if (!cell.inCurrentMonth) continue;
        for (const ev of cell.events) items.push({ dateStr: cell.dateStr, ev });
      }
    } else {
      for (const day of this.weekDays()) {
        for (const ev of this.eventsOnDate(day.dateStr)) items.push({ dateStr: day.dateStr, ev });
      }
    }
    return items;
  });

  monthCells = computed(() => {
    const cursor = this.cursorDate();
    const year = cursor.getFullYear();
    const month = cursor.getMonth();
    const firstDayOfMonth = new Date(year, month, 1);
    const lastDayOfMonth = new Date(year, month + 1, 0);

    // Monday as 0, Sunday as 6
    let startDay = firstDayOfMonth.getDay() - 1;
    if (startDay < 0) startDay = 6;

    const cells: { dateStr: string; dayNum: number; monthLabel: string; inCurrentMonth: boolean; isToday: boolean; events: PlannerEvent[] }[] = [];
    const todayStr = this.formatDate(new Date());

    // Previous month filler days
    const prevMonthLastDate = new Date(year, month, 0).getDate();
    for (let i = startDay - 1; i >= 0; i--) {
      const d = new Date(year, month - 1, prevMonthLastDate - i);
      const dateStr = this.formatDate(d);
      cells.push({
        dateStr,
        dayNum: d.getDate(),
        monthLabel: d.toLocaleDateString('en-US', { month: 'short' }),
        inCurrentMonth: false,
        isToday: dateStr === todayStr,
        events: this.eventsOnDate(dateStr)
      });
    }

    // Current month days
    for (let d = 1; d <= lastDayOfMonth.getDate(); d++) {
      const date = new Date(year, month, d);
      const dateStr = this.formatDate(date);
      cells.push({
        dateStr,
        dayNum: d,
        monthLabel: date.toLocaleDateString('en-US', { month: 'short' }),
        inCurrentMonth: true,
        isToday: dateStr === todayStr,
        events: this.eventsOnDate(dateStr)
      });
    }

    // Next month filler days: always complete 6 weeks (42 cells) so end-of-month shows upcoming weeks
    for (let d = 1; cells.length < 42; d++) {
      const date = new Date(year, month + 1, d);
      const dateStr = this.formatDate(date);
      cells.push({
        dateStr,
        dayNum: d,
        monthLabel: date.toLocaleDateString('en-US', { month: 'short' }),
        inCurrentMonth: false,
        isToday: dateStr === todayStr,
        events: this.eventsOnDate(dateStr)
      });
    }

    return cells;
  });

  // Week View Calculations
  weekDays = computed(() => {
    const cursor = new Date(this.cursorDate());
    let day = cursor.getDay() - 1;
    if (day < 0) day = 6;
    const monday = new Date(cursor);
    monday.setDate(cursor.getDate() - day);

    const todayStr = this.formatDate(new Date());
    const days: { date: Date; dateStr: string; dayName: string; dayNum: number; isToday: boolean }[] = [];

    for (let i = 0; i < 7; i++) {
      const d = new Date(monday);
      d.setDate(monday.getDate() + i);
      const dateStr = this.formatDate(d);
      days.push({
        date: d,
        dateStr,
        dayName: d.toLocaleDateString('en-US', { weekday: 'short' }),
        dayNum: d.getDate(),
        isToday: dateStr === todayStr
      });
    }
    return days;
  });

  eventsOnDate(dateStr: string) {
    return this.events().filter(e => e.date === dateStr);
  }

  // Week view uses 46 pixels per hour.
  eventTop(startTime: string): number {
    const [h, m] = startTime.split(':').map(Number);
    const startOffsetHours = h + (m / 60);
    return Math.max(0, startOffsetHours * 46);
  }

  eventHeight(startTime: string, endTime: string): number {
    const [sh, sm] = startTime.split(':').map(Number);
    const [eh, em] = endTime.split(':').map(Number);
    const durationHours = Math.max(0.5, (eh + em / 60) - (sh + sm / 60));
    return Math.max(26, durationHours * 46);
  }

  hourTime(hour: number) { return String(hour).padStart(2,'0') + ':00'; }

  startDrag(input: DragEvent, event: PlannerEvent, resize: boolean) {
    input.stopPropagation();
    if (this.saving() || !this.api.online() || !input.dataTransfer) { input.preventDefault(); return; }
    this.dragging = {event:event.source,resize};
    input.dataTransfer.effectAllowed = 'move';
    input.dataTransfer.setData('text/plain',event.id);
  }

  allowDrop(input: DragEvent) {
    if (this.dragging) input.preventDefault();
  }

  endDrag() { this.dragging = null; }

  async dropEvent(input: DragEvent, day: string, hour: number) {
    if (!this.dragging) return;
    input.preventDefault();
    const {event,resize} = this.dragging;
    this.endDrag();
    const workspaceId = this.workspace.selectedId();
    if (this.saving() || workspaceId !== event.workspaceId || !this.api.online()) return;
    const slot = new Date(day + 'T' + this.hourTime(hour));
    const from = new Date(event.startsAt), to = new Date(event.endsAt);
    const start = resize ? from : slot;
    const end = resize ? slot : new Date(slot.getTime() + to.getTime() - from.getTime());
    if (end <= start) {
      this.error.set('End must be after start.');
      return;
    }
    this.saving.set(true);
    this.error.set('');
    try {
      await firstValueFrom(this.api.updateEvent({...event,startsAt:start.toISOString(),endsAt:end.toISOString()}));
      if (workspaceId === this.workspace.selectedId()) await this.load();
    } catch (error) {
      if (workspaceId === this.workspace.selectedId()) this.error.set((error as {status?:number}).status === 409
        ? 'This event changed elsewhere. Reload the calendar before editing again.'
        : 'Could not update the event.');
    } finally {
      this.saving.set(false);
    }
  }

  // Modal Actions
  openCreateModal(dateStr?: string, startTime?: string) {
    if (this.saving() || !this.workspace.selectedId()) return;
    const now = new Date();
    const resolvedDate = dateStr || this.formatDate(now);
    const resolvedStart = startTime || this.formatTime(now);
    this.editing = null;
    this.localDraftId = null;
    this.editingId.set(null);
    this.modalError.set('');
    this.modalKind = 'EVENT';
    this.modalProjectId = '';
    this.modalTitle = '';
    this.modalDate = resolvedDate;
    this.modalStart = resolvedStart;
    const [h, m] = resolvedStart.split(':').map(Number);
    const end = new Date(`${resolvedDate}T${resolvedStart}`);
    end.setHours(h + 1, m);
    this.modalEndDate = this.formatDate(end);
    const endH = String(end.getHours()).padStart(2, '0');
    this.modalEnd = `${endH}:${String(m).padStart(2, '0')}`;
    this.modalColor = PRESET_COLORS[Math.floor(Math.random() * PRESET_COLORS.length)];
    this.modalTaskId = '';
    this.modalOpen.set(true);
  }

  openEditModal(ev: PlannerEvent) {
    if(this.saving()) return;
    this.localDraftId = null;
    this.editing = ev.source;
    this.editingId.set(ev.id);
    this.modalError.set('');
    this.modalTitle = ev.title;
    const start = new Date(ev.source.startsAt), end = new Date(ev.source.endsAt);
    this.modalDate = this.formatDate(start);
    this.modalEndDate = this.formatDate(end);
    this.modalStart = this.formatTime(start);
    this.modalEnd = this.formatTime(end);
    this.modalColor = ev.color;
    this.modalTaskId = ev.taskId || '';
    this.modalProjectId = ev.source.projectId ?? '';
    this.modalKind = ev.source.kind ?? 'EVENT';
    this.modalOpen.set(true);
  }

  scheduleTask(task: { id: string; title: string; dueDate?: string; projectId?: string }) {
    this.openCreateModal(task.dueDate);
    this.modalTitle = task.title;
    this.modalTaskId = task.id;
    this.modalProjectId = task.projectId || '';
    this.modalKind = 'TIME_BLOCK';
  }

  onTaskSelect(taskId: string) {
    if (this.editingId() || !taskId) return;
    const task = this.availableTasks().find(t => t.id === taskId);
    if (!task) return;
    if (!this.modalTitle.trim()) this.modalTitle = task.title;
    if (task.projectId && !this.modalProjectId) this.modalProjectId = task.projectId;
    const baseDate = task.dueDate || this.formatDate(new Date());
    this.modalDate = baseDate;
    if (this.modalEnd <= this.modalStart) {
      const nextDay = new Date(`${baseDate}T00:00`);
      nextDay.setDate(nextDay.getDate() + 1);
      this.modalEndDate = this.formatDate(nextDay);
    } else {
      this.modalEndDate = baseDate;
    }
  }

  closeModal() {
    this.modalOpen.set(false);
  }

  isCustomColor() {
    const c = this.modalColor.toLowerCase();
    return !this.presetColors.some(p => p.toLowerCase() === c);
  }

  openPicker(input: HTMLInputElement) {
    input.focus();
    try { input.showPicker?.(); } catch {}
  }

  async saveModal() {
    const workspaceId = this.workspace.selectedId();
    if (!workspaceId || this.saving() || !this.api.online() || !this.modalTitle.trim()) return;
    const editing = this.editing, localDraftId = this.localDraftId;
    if (editing && editing.workspaceId !== workspaceId) return;
    const start = this.readTime(this.modalDate,this.modalStart,editing?.startsAt);
    const end = this.readTime(this.modalEndDate,this.modalEnd,editing?.endsAt);
    if (!Number.isFinite(start.getTime()) || !Number.isFinite(end.getTime()) || end <= start) {
      this.modalError.set('End must be after start.');
      return;
    }
    const value = {
      workspaceId, title:this.modalTitle.trim(), startsAt:start.toISOString(), endsAt:end.toISOString(),
      timezone:editing?.timezone ?? Intl.DateTimeFormat().resolvedOptions().timeZone ?? 'UTC',
      color:this.modalColor, taskId:this.modalTaskId || null, projectId:this.modalProjectId || null, kind:this.modalKind
    };
    await this.mutate(workspaceId, async () => {
      await firstValueFrom(editing ? this.api.updateEvent({...editing,...value}) : this.api.createEvent(value));
      if (localDraftId) this.markDraftSaved(workspaceId,localDraftId);
    });
  }

  async deleteEvent(id: string) {
    const workspaceId = this.workspace.selectedId(), editing = this.editing;
    if (this.saving() || !this.api.online() || !editing || editing.id !== id || editing.workspaceId !== workspaceId) return;
    await this.mutate(workspaceId, () => firstValueFrom(this.api.deleteEvent(editing)));
  }

  private async mutate(workspaceId: string, action: () => Promise<unknown>) {
    this.saving.set(true);
    this.modalError.set('');
    try {
      await action();
      if (workspaceId === this.workspace.selectedId()) { this.closeModal(); await this.load(); }
    } catch (error) {
      if (workspaceId === this.workspace.selectedId()) this.modalError.set((error as {status?:number}).status === 409
        ? 'This event changed elsewhere. Reload the calendar before editing again.'
        : 'Could not save changes to the calendar.');
    } finally {
      this.saving.set(false);
    }
  }

  private readTime(date: string, time: string, previous?: string) {
    const original = previous ? new Date(previous) : null;
    if (original && this.formatDate(original) === date && this.formatTime(original) === time) return original;
    return new Date(`${date}T${time}`);
  }

  private formatTime(d: Date): string {
    return `${String(d.getHours()).padStart(2,'0')}:${String(d.getMinutes()).padStart(2,'0')}`;
  }

  private formatDate(d: Date): string {
    const y = d.getFullYear();
    const m = String(d.getMonth() + 1).padStart(2, '0');
    const day = String(d.getDate()).padStart(2, '0');
    return `${y}-${m}-${day}`;
  }
}
