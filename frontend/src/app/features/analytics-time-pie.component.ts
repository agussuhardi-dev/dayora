import { DatePipe, PercentPipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, effect, inject, input, linkedSignal, signal } from '@angular/core';
import { catchError, forkJoin, of } from 'rxjs';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { AnalyticsSummary, Api } from '../api';
import { ActivityApi, ActivityFilters, ActivityReport } from './activity/activity.api';
import { ActivityHiddenApps } from './activity/activity-hidden-apps';
import { ActivityTargetIcon, activityAppIconTarget, activityTargetDisplay, ActivityTargetDisplay } from './activity/activity-target-icon.component';
import { analyticsDateInZone, AnalyticsPeriod, analyticsPeriodRange, analyticsTimeByCategory, analyticsTimeCategories,
  formatAnalyticsDuration, shiftAnalyticsPeriod } from './analytics-time';

interface PieReport {
  workspaceId: string;
  timezone: string;
  end: string;
  filters?: ActivityFilters;
}
type PieSource = 'overview' | 'targets' | 'context';
interface PieSlice { id: string; label: string; seconds: number; color: string; title?: string; display?: ActivityTargetDisplay }
const targetColors = ['#7559cb', '#268779', '#ad5988', '#af6c36', '#4079ad', '#78758a'];

@Component({
  selector: 'app-analytics-time-pie',
  imports: [DatePipe, PercentPipe, MatButtonModule, MatButtonToggleModule, MatIconModule, MatProgressBarModule, ActivityTargetIcon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="feature-panel dayora-reveal" aria-labelledby="time-breakdown-title">
      <div class="pie-heading">
        <h2 id="time-breakdown-title">Time breakdown</h2>
        <mat-button-toggle-group [value]="period()" (change)="period.set($event.value)" aria-label="Chart period">
          <mat-button-toggle value="day">Day</mat-button-toggle>
          <mat-button-toggle value="week">Week</mat-button-toggle>
          <mat-button-toggle value="month">Month</mat-button-toggle>
        </mat-button-toggle-group>
      </div>
      <mat-button-toggle-group class="pie-source" [value]="source()" (change)="changeSource($event.value)" aria-label="Chart data">
        <mat-button-toggle value="overview">Overview</mat-button-toggle>
        <mat-button-toggle value="targets">Apps &amp; sites</mat-button-toggle>
        <mat-button-toggle value="context">Timer context</mat-button-toggle>
      </mat-button-toggle-group>
      @let dates = range();
      <div class="pie-period">
        <button mat-icon-button type="button" aria-label="Previous chart period" (click)="navigate(-1)">
          <mat-icon>chevron_left</mat-icon>
        </button>
        <span aria-live="polite">
          {{ (dates.from + 'T00:00:00Z') | date:'mediumDate':'UTC' }}
          @if (dates.from !== dates.to) { – {{ (dates.to + 'T00:00:00Z') | date:'mediumDate':'UTC' }} }
        </span>
        <button mat-icon-button type="button" aria-label="Next chart period" (click)="navigate(1)" [disabled]="dates.next > today()">
          <mat-icon>chevron_right</mat-icon>
        </button>
      </div>
      @if (loading()) {
        <mat-progress-bar mode="indeterminate" aria-label="Loading time breakdown" />
      } @else if (error()) {
        <div role="alert">Could not load time breakdown.
          <button mat-button type="button" (click)="retry()">Retry</button>
        </div>
      } @else if (source() === 'overview') {
        @if (total() > 0 || completedTasks() || completedHabits()) {
          <dl class="overview-durations">
            @for (slice of slices(); track slice.id) {
              <div class="overview-row">
                <dt>{{ slice.label }}</dt>
                <dd>
                  <span>{{ duration(slice.seconds) }}</span>
                  <span class="overview-track" aria-hidden="true">
                    <span [style.width.%]="maxDuration() ? slice.seconds / maxDuration() * 100 : 0"
                      [style.background]="slice.color"></span>
                  </span>
                </dd>
              </div>
            }
          </dl>
          <p class="pie-empty">Completed tasks {{ completedTasks() }} · Habit check-ins {{ completedHabits() }}</p>
          <p class="pie-empty">App and site usage can overlap with Focus, breaks, and other activities.</p>
        } @else {
          <p class="pie-empty">No activity recorded in this period.</p>
        }
      } @else if (total() > 0) {
        <div class="pie-content">
          <div class="pie-visual">
            <div class="pie" [style.background]="gradient()" aria-hidden="true"></div>
            <strong>{{ duration(total()) }} recorded</strong>
          </div>
          <div class="pie-legend" role="group" aria-label="Tracked time by category">
            @for (slice of slices().slice(0, targetLimit()); track slice.id) {
              <button class="pie-key" mat-button type="button" (click)="highlight(slice.id)" [disabled]="!slice.seconds"
                [attr.aria-pressed]="selected() === slice.id">
                <span class="pie-key-content">
                  <span class="pie-key-name">
                    <i [style.background]="slice.color" aria-hidden="true"></i>
                    @if (slice.display; as display) {
                      <app-activity-target-icon [image]="display.image" [alternateImage]="display.alternateImage"
                        [initials]="display.initials" [fallback]="display.icon" />
                    }
                    <span>{{ slice.label }} @if (slice.title) {<small class="pie-title">{{ slice.title }}</small>}</span>
                  </span>
                  <strong>{{ duration(slice.seconds) }}</strong>
                  <span class="pie-percent">{{ slice.seconds / total() | percent:'1.0-1' }}</span>
                </span>
              </button>
            }
            @if (slices().length > targetLimit()) {
              <button mat-button type="button" (click)="targetLimit.update(nextLimit)">Show more apps and sites</button>
            }
          </div>
        </div>
      } @else {
        <p class="pie-empty">No synced app or site usage in this period.</p>
      }
      @if (source() === 'targets' && total() > 0) {
        <p class="pie-empty">App, site, and feature totals can overlap.</p>
      }
    </section>
  `,
  styleUrl: './analytics-time-pie.component.scss',
})
export class AnalyticsTimePie {
  readonly report = input.required<PieReport>();
  private readonly api = inject(Api);
  private readonly activityApi = inject(ActivityApi);
  private readonly summary = signal<AnalyticsSummary | null>(null);
  private readonly activity = signal<ActivityReport | null>(null);
  private readonly hiddenApps = inject(ActivityHiddenApps);
  readonly targetLimit = linkedSignal({source: () => this.range(), computation: () => 8});
  readonly nextLimit = (limit: number) => limit + 8;
  readonly rankedTargets = computed(() => {
    const hidden = this.hiddenApps.ids();
    return (this.activity()?.targets ?? [])
      .filter(item => item.time.totalMillis > 0 && (item.type !== 'APP' || !hidden.has(item.key)))
      .sort((a, b) => b.time.totalMillis - a.time.totalMillis || a.key.localeCompare(b.key));
  });
  private readonly icons = signal(new Map<string, string>());
  private readonly anchor = signal<{ reportKey: string; date: string } | null>(null);
  private readonly retryCount = signal(0);
  readonly loading = signal(true);
  readonly error = signal(false);
  readonly period = signal<AnalyticsPeriod>('day');
  readonly source = signal<PieSource>('overview');
  readonly selected = signal<string | null>(null);
  readonly duration = formatAnalyticsDuration;
  readonly today = computed(() => analyticsDateInZone(this.report().timezone));
  readonly range = computed(() => {
    const anchor = this.anchor();
    return analyticsPeriodRange(anchor?.reportKey === this.reportKey() ? anchor.date : this.report().end, this.period(), this.today());
  });
  readonly slices = computed<PieSlice[]>(() => {
    const activity = this.activity();
    if (this.source() === 'targets') {
      return this.rankedTargets().map((item, index) => {
          const key = activityAppIconTarget(item.type, item.key);
          const display = activityTargetDisplay(item.type, item.key, undefined, key ? this.icons().get(key) : undefined);
          return { id: item.type + ':' + item.key, label: item.label ?? display.label,
            title: item.pageTitle, display, seconds: item.time.totalMillis / 1000, color: targetColors[index % targetColors.length] };
        });
    }
    if (this.source() === 'context') {
      return [
        { id: 'focus', label: 'During Focus', seconds: (activity?.total.focusMillis ?? 0) / 1000, color: 'var(--pie-focus)' },
        { id: 'habit', label: 'During Habit', seconds: (activity?.total.habitMillis ?? 0) / 1000, color: 'var(--pie-habit)' },
        { id: 'outside', label: 'Outside timers', seconds: (activity?.total.outsideTimerMillis ?? 0) / 1000, color: 'var(--pie-manual)' },
      ];
    }
    const seconds = analyticsTimeByCategory(this.summary(), activity?.total.totalMillis);
    return analyticsTimeCategories.map(({ id, label, account }) => ({
      id, label: account ? label + ' · Account' : label, seconds: seconds[id], color: `var(--pie-${id})`,
    }));
  });
  readonly completedTasks = computed(() => this.summary()?.completedTasks ?? 0);
  readonly completedHabits = computed(() => this.summary()?.completedHabits ?? 0);
  readonly maxDuration = computed(() => Math.max(0, ...this.slices().map(slice => slice.seconds)));
  readonly total = computed(() => this.slices().reduce((sum, slice) => sum + slice.seconds, 0));
  readonly gradient = computed(() => {
    let elapsed = 0;
    const stops = this.slices().filter(slice => slice.seconds > 0).map(slice => {
      const start = elapsed;
      elapsed += slice.seconds;
      const base = slice.color;
      const color = !this.selected() || this.selected() === slice.id
        ? base : `color-mix(in srgb, ${base} 32%, var(--dayora-solid))`;
      return `${color} ${100 * start / this.total()}% ${100 * elapsed / this.total()}%`;
    });
    return `conic-gradient(${stops.join(', ')})`;
  });

  constructor() {
    effect(onCleanup => {
      const { workspaceId, timezone, filters } = this.report();
      const { from, to } = this.range();
      const overview = this.source() === 'overview';
      this.retryCount();
      this.loading.set(true);
      this.error.set(false);
      this.summary.set(null);
      this.activity.set(null);
      this.selected.set(null);
      const data = forkJoin({
        activity: this.activityApi.report({ from, to, ...filters }, timezone, true),
        summary: overview ? this.api.analyticsSummary(from, to, timezone, workspaceId, ...(filters?.deviceId || filters?.category ? [filters] : [])) : of(null),
      });
      const request = data.subscribe({
        next: result => {
          this.summary.set(result.summary);
          this.activity.set(result.activity);
          this.loading.set(false);
        },
        error: () => {
          this.error.set(true);
          this.loading.set(false);
        },
      });
      onCleanup(() => request.unsubscribe());
    });
    effect(onCleanup => {
      const targets = this.source() === 'targets' ? this.rankedTargets().slice(0, this.targetLimit()) : [];
      const keys = [...new Set(targets.map(item => activityAppIconTarget(item.type, item.key))
        .filter((key): key is string => !!key))];
      this.icons.set(new Map());
      if (!keys.length) return;
      const batches = [];
      for (let i = 0; i < keys.length; i += 20) {
        batches.push(this.activityApi.appIcons(keys.slice(i, i + 20)).pipe(catchError(() => of([]))));
      }
      const request = forkJoin(batches).subscribe(items =>
        this.icons.set(new Map(items.flat().map(icon => [icon.target, icon.png]))));
      onCleanup(() => request.unsubscribe());
    });
  }

  changeSource(source: PieSource) {
    this.selected.set(null);
    this.source.set(source);
  }

  navigate(step: number) {
    const date = shiftAnalyticsPeriod(this.range().from, this.period(), step);
    if (date <= this.today()) this.anchor.set({ reportKey: this.reportKey(), date });
  }

  highlight(id: string) {
    this.selected.update(selected => selected === id ? null : id);
  }

  retry() {
    this.retryCount.update(count => count + 1);
  }

  private reportKey() {
    const { workspaceId, timezone, end } = this.report();
    return `${workspaceId}:${timezone}:${end}`;
  }
}
