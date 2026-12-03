import { Component, effect, input, signal, untracked } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { firstValueFrom, Observable } from 'rxjs';
import { Api, Habit, HabitGoal, HabitReminder } from '../api';

@Component({
  selector: 'app-habit-preferences',
  imports: [FormsModule, MatButtonModule, MatFormFieldModule, MatIconModule, MatInputModule, MatProgressBarModule],
  styles: [`
    section{margin-top:16px;padding:12px;border:1px solid var(--feature-border);border-radius:14px}
    h3{display:flex;align-items:center;gap:8px;margin:0 0 8px;font-size:1rem}
    h3 mat-icon{color:var(--dayora-primary);font-size:20px;width:20px;height:20px}
    p{margin-block:8px;color:var(--dayora-muted)}
    .reminder{border-top:1px solid var(--feature-border);padding-top:12px;margin-top:12px}
  `],
  template: `
    <section aria-label="Habit goal and reminder">
      <h3><mat-icon>flag</mat-icon>Weekly goal</h3>
      @if (goal(); as progress) {
        @if (progress.targetCount !== null) {
          <p>{{progress.completedCount}} / {{progress.targetCount}} check-ins for the week of {{progress.weekStart}}.
            @if (progress.reached) { Goal reached. }</p>
          <mat-progress-bar mode="determinate" [value]="goalPercentage(progress)" aria-label="Weekly habit goal progress" />
        } @else {
          <p>No target for the week of {{progress.weekStart}}.</p>
        }
      }
      <form class="dayora-form-row" (ngSubmit)="saveGoal()">
        <mat-form-field appearance="outline" subscriptSizing="dynamic">
          <mat-label>Check-ins per week</mat-label><input matInput type="number" name="target" min="1" max="7" required [(ngModel)]="target">
        </mat-form-field>
        <mat-form-field appearance="outline" subscriptSizing="dynamic">
          <mat-label>Effective Monday</mat-label><input matInput type="date" name="effectiveWeek" [(ngModel)]="effectiveWeek">
        </mat-form-field>
        <button mat-flat-button [disabled]="busy() || !api.online() || !validTarget()">Save goal</button>
        <button mat-button type="button" [disabled]="busy() || !api.online()" (click)="clearGoal()">Disable goal</button>
      </form>
      <div class="reminder">
        <h3><mat-icon>notifications</mat-icon>Reminder</h3>
        @if (reminder(); as schedule) {
          <p>{{schedule.localTime.slice(0,5)}} · {{schedule.timezone}}</p>
        }
        <form class="dayora-form-row" (ngSubmit)="saveReminder()">
          <mat-form-field appearance="outline" subscriptSizing="dynamic">
            <mat-label>Account local time</mat-label><input matInput type="time" required name="reminderTime" [(ngModel)]="reminderTime">
          </mat-form-field>
          <button mat-flat-button [disabled]="busy() || !api.online() || !reminderTime">Save reminder</button>
          <button mat-button type="button" [disabled]="busy() || !api.online() || !reminder()" (click)="clearReminder()">Remove reminder</button>
        </form>
      </div>
      @if (message()) { <p role="status">{{message()}}</p> }
      @if (error()) { <p role="alert">{{error()}}</p> }
    </section>
  `
})
export class HabitPreferences {
  habit = input.required<Habit>();
  week = input.required<string>();
  checkIns = input.required<number>();
  goal = signal<HabitGoal | null>(null);
  reminder = signal<HabitReminder | null>(null);
  busy = signal(false);
  message = signal('');
  error = signal('');
  target: number | null = null;
  effectiveWeek = '';
  reminderTime = '';
  private goalRequest = 0;

  constructor(public api: Api) {
    effect(() => {
      this.habit(); this.week(); this.checkIns();
      untracked(() => void this.loadGoal());
    });
    effect(() => {
      const {workspaceId, id} = this.habit();
      if (this.api.online()) untracked(() => void this.loadReminder(workspaceId, id));
    });
  }

  goalPercentage(goal:HabitGoal) { return Math.min(100,100*goal.completedCount/(goal.targetCount || 1)); }

  validTarget() { return this.target !== null && Number.isInteger(this.target) && this.target >= 1 && this.target <= 7; }

  async saveGoal() {
    if (!this.validTarget()) return;
    const {workspaceId, id} = this.habit();
    await this.mutate(this.api.setHabitGoal(workspaceId,id,this.target!,this.effectiveWeek || undefined),
      'Goal saved.', () => this.loadGoal());
  }

  async clearGoal() {
    const {workspaceId, id} = this.habit();
    await this.mutate(this.api.clearHabitGoal(workspaceId,id,this.effectiveWeek || undefined),
      'Goal disabled.', () => this.loadGoal());
  }

  async saveReminder() {
    if (!this.reminderTime) return;
    const {workspaceId, id} = this.habit();
    await this.mutate(this.api.setHabitReminder(workspaceId,id,this.reminderTime),
      'Reminder saved.', () => this.loadReminder(workspaceId,id));
  }

  async clearReminder() {
    const {workspaceId, id} = this.habit();
    await this.mutate(this.api.clearHabitReminder(workspaceId,id),
      'Reminder removed.', () => this.loadReminder(workspaceId,id));
  }

  private async loadGoal() {
    const request = ++this.goalRequest;
    const {workspaceId,id} = this.habit();
    try {
      const goal = await firstValueFrom(this.api.habitGoal(workspaceId,id,this.week()));
      if (request === this.goalRequest) this.goal.set(goal);
    } catch {
      if (request === this.goalRequest) this.error.set('Could not load weekly goal.');
    }
  }

  private async loadReminder(workspaceId: string, id: string) {
    try {
      const reminder = await firstValueFrom(this.api.habitReminder(workspaceId,id));
      if (id === this.habit().id) {
        this.reminder.set(reminder);
        this.reminderTime = reminder.localTime.slice(0,5);
      }
    } catch (error) {
      if (id !== this.habit().id) return;
      if ((error as {status?:number}).status === 404) { this.reminder.set(null); this.reminderTime = ''; }
      else this.error.set('Could not load reminder.');
    }
  }

  private async mutate(request: Observable<unknown>, message: string, refresh: () => Promise<void>) {
    if (this.busy() || !this.api.online()) return;
    this.busy.set(true);
    this.error.set('');
    this.message.set('');
    try {
      await firstValueFrom(request);
      this.message.set(message);
      await refresh();
    } catch (error) {
      this.error.set((error as {status?:number}).status === 400
        ? 'Check the target, effective Monday, or reminder time.'
        : 'Could not save the habit preference.');
    } finally {
      this.busy.set(false);
    }
  }
}
