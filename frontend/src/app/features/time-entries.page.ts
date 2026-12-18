import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { InvalidationService } from '../invalidation.service';
import { Component, effect, inject, signal, untracked } from '@angular/core';
import { MatDialog } from '@angular/material/dialog';
import { confirmWithDialog } from './confirm-dialog.component';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { Api, TimeEntry } from '../api';
import { TaskStore } from '../task-store.service';
import { WorkspaceService } from '../workspace.service';

@Component({
  imports:[DatePipe,FormsModule,RouterLink],
  styleUrl:'./planning.css',
  styles:[`form,.actions{display:flex;flex-wrap:wrap;align-items:end;gap:12px}label{display:grid;gap:5px}
    section.panel{margin-bottom:16px}.rows{overflow:auto}table{width:100%;text-align:left;border-collapse:collapse}
    th,td{padding:10px;border-bottom:1px solid var(--dayora-glass-border)}input,select,button{font:inherit}`],
  template:`
    <main class="planning-page">
      <header class="heading dayora-hero" data-hero="hourglass"><h1>Time entries</h1><a routerLink="/analytics">Analytics</a></header>
      @if(error()){<p role="alert">{{error()}}</p>}
      <section class="panel glass-surface" aria-label="History range">
        <form (ngSubmit)="load()">
          <label>From <input type="date" name="from" [(ngModel)]="from" required></label>
          <label>To <input type="date" name="to" [(ngModel)]="to" required></label>
          <button [disabled]="busy() || !workspace.selectedId()">Show entries</button>
        </form>
      </section>
      <section class="panel glass-surface">
        <h2>{{editing ? 'Edit manual entry' : 'Log time manually'}}</h2>
        <form (ngSubmit)="save()">
          <label>Start <input type="datetime-local" step="1" name="startedAt" [(ngModel)]="start" required></label>
          <label>End <input type="datetime-local" step="1" name="endedAt" [(ngModel)]="end" required></label>
          <label>Task (optional) <select name="task" [(ngModel)]="taskId">
            <option value="">None</option>
            @if(taskId && !knownTask(taskId)){<option [value]="taskId">Linked task</option>}
            @for(task of tasks();track task.id){<option [value]="task.id">{{task.title}}</option>}
          </select></label>
          <button [disabled]="busy() || !api.online() || !workspace.selectedId()">Save entry</button>
          @if(editing){<button type="button" (click)="resetEditor()" [disabled]="busy()">Cancel</button>}
        </form>
      </section>
      <section class="panel glass-surface rows dayora-reveal">
        @if(loading()){<p role="status">Loading time entries…</p>}
        @else if(!entries().length){<p>No time entries in this range.</p>}
        @else{
          <table><thead><tr><th scope="col">Source</th><th scope="col">Start</th><th scope="col">End</th><th scope="col">Duration</th><th scope="col">Actions</th></tr></thead>
            <tbody>@for(entry of entries();track entry.id){
              <tr>
                <td>{{entry.source === 'FOCUS' ? 'Focus' : 'Manual'}}</td>
                <td>{{entry.startedAt | date:'medium'}}</td><td>{{entry.endedAt | date:'medium'}}</td>
                <td>{{duration(entry.durationSeconds)}}</td>
                <td>@if(entry.source==='MANUAL'){
                  <div class="actions">
                    <button type="button" (click)="edit(entry)" [disabled]="busy()">Edit</button>
                    <button type="button" (click)="remove(entry)" [disabled]="busy() || !api.online()">Delete</button>
                  </div>
                }</td>
              </tr>
            }</tbody></table>
        }
      </section>
    </main>
  `
})
export class TimeEntriesPage {
  private readonly dialog = inject(MatDialog);
  from = this.date(new Date(Date.now() - 6 * 86400000));
  to = this.date(new Date());
  entries = signal<TimeEntry[]>([]);
  loading = signal(false);
  busy = signal(false);
  error = signal('');
  editing: TimeEntry | null = null;
  start = '';
  end = '';
  taskId = '';
  private request = 0;

  constructor(public api: Api, public workspace: WorkspaceService, private store: TaskStore, invalidation:InvalidationService) {
    invalidation.invalidated.pipe(takeUntilDestroyed()).subscribe(()=>{if(!this.busy())void this.load();});
    
    void store.load();
    effect(() => {
      workspace.selectedId();
      untracked(() => { this.resetEditor(); void this.load(); });
    });
  }

  tasks() { return this.store.tasks().filter(task => this.workspace.matches(task)); }
  knownTask(id: string) { return this.tasks().some(task => task.id === id); }

  async load() {
    const request = ++this.request, workspaceId = this.workspace.selectedId();
    this.entries.set([]);
    this.loading.set(false);
    if (!workspaceId) return;
    const from = new Date(this.from + 'T00:00'), to = new Date(this.to + 'T00:00');
    to.setDate(to.getDate() + 1);
    if (!Number.isFinite(from.getTime()) || !Number.isFinite(to.getTime()) || to <= from || to.getTime() - from.getTime() > 366 * 86400000) {
      this.error.set('Choose a valid date range of at most 366 days.');
      return;
    }
    this.error.set('');
    this.loading.set(true);
    try {
      const results = await firstValueFrom(this.api.timeEntries(from.toISOString(),to.toISOString(),workspaceId));
      if (request === this.request && workspaceId === this.workspace.selectedId()) this.entries.set(results);
    } catch {
      if (request === this.request) this.error.set('Could not load time entries.');
    } finally {
      if (request === this.request) this.loading.set(false);
    }
  }

  edit(entry: TimeEntry) {
    if (entry.source !== 'MANUAL' || entry.workspaceId !== this.workspace.selectedId()) return;
    this.editing = entry;
    this.start = this.localTime(entry.startedAt);
    this.end = this.localTime(entry.endedAt);
    this.taskId = entry.taskId ?? '';
    this.error.set('');
  }

  resetEditor() { this.editing = null; this.start = ''; this.end = ''; this.taskId = ''; }

  async save() {
    const workspaceId = this.workspace.selectedId(), entry = this.editing;
    if (!workspaceId || this.busy() || !this.api.online() || (entry && entry.workspaceId !== workspaceId)) return;
    const start = new Date(this.start), end = new Date(this.end);
    if (!Number.isFinite(start.getTime()) || !Number.isFinite(end.getTime()) || end.getTime() - start.getTime() < 1000) {
      this.error.set('End must be at least one second after start.');
      return;
    }
    const input = {workspaceId, taskId:this.taskId || null, startedAt:start.toISOString(), endedAt:end.toISOString()};
    await this.mutate(workspaceId, () => firstValueFrom(entry ? this.api.updateTimeEntry(entry,input) : this.api.createTimeEntry(input)));
  }

  async remove(entry: TimeEntry) {
    const workspaceId = this.workspace.selectedId();
    if (this.busy() || !this.api.online() || entry.source !== 'MANUAL' || entry.workspaceId !== workspaceId ||
        !(await confirmWithDialog(this.dialog, { title: 'Delete time entry', message: 'Delete this manual time entry?', confirmLabel: 'Delete', danger: true }))) return;
    await this.mutate(workspaceId, () => firstValueFrom(this.api.deleteTimeEntry(entry)),this.editing?.id === entry.id);
  }

  private async mutate(workspaceId: string, action: () => Promise<unknown>, reset = true) {
    this.busy.set(true);
    this.error.set('');
    try {
      await action();
      if (workspaceId === this.workspace.selectedId()) { if (reset) this.resetEditor(); await this.load(); }
    } catch (error) {
      if (workspaceId === this.workspace.selectedId()) this.error.set((error as {status?:number}).status === 409
        ? 'This entry changed elsewhere. Reload before editing it again.' : 'Could not save the time entry.');
    } finally {
      this.busy.set(false);
    }
  }

  duration(seconds: number) {
    const minutes = Math.floor(seconds / 60);
    return minutes ? `${minutes}m ${seconds % 60}s` : `${seconds}s`;
  }

  private date(date: Date) { return this.localTime(date.toISOString()).slice(0,10); }
  private localTime(value: string) {
    const time = new Date(value);
    return new Date(time.getTime() - time.getTimezoneOffset() * 60000).toISOString().slice(0,19);
  }
}
