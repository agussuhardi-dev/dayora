import { DatePipe, DOCUMENT } from '@angular/common';
import { Component, DestroyRef, computed, effect, inject, input, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatChipsModule } from '@angular/material/chips';
import { MatIconModule } from '@angular/material/icon';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { RouterLink } from '@angular/router';
import { auditTime, catchError, finalize, forkJoin, fromEvent, Observable, of } from 'rxjs';
import { Api, Focus, HabitTimerStatus, Task, TimeEntry } from '../../api';
import { InvalidationService } from '../../invalidation.service';
import { WorkspaceService } from '../../workspace.service';
import { ActivityApi, ActivityTimeline, ActivityTimerContext } from '../activity/activity.api';
import { ActivityTargetIcon, activityAppIconTarget } from '../activity/activity-target-icon.component';
import { formatAnalyticsDuration } from '../analytics-time';
import { TodayHistoryKind, todayHistoryRows, todayRange } from './today-history';

interface HistoryData {
  scope: string;
  focus: Focus[];
  activity: ActivityTimeline;
  contexts: ActivityTimerContext[];
  habits: HabitTimerStatus | null;
  manual: TimeEntry[];
  failed: string[];
}

const FIRST_PAGE = 10;

@Component({
  selector: 'app-today-history',
  imports: [ActivityTargetIcon, DatePipe, MatButtonModule, MatChipsModule, MatIconModule, MatProgressBarModule, RouterLink],
  templateUrl: './today-history.component.html',
  styleUrl: './today-history.component.scss',
})
export class TodayHistoryComponent {
  private readonly api = inject(Api);
  private readonly activityApi = inject(ActivityApi);
  private readonly workspace = inject(WorkspaceService);
  private readonly destroy = inject(DestroyRef);
  private readonly document = inject(DOCUMENT);
  private readonly range = signal(todayRange(), { equal: (a, b) => a.from === b.from && a.to === b.to });
  private readonly revision = signal(0);
  private readonly data = signal<HistoryData | null>(null);
  private readonly visibleCount = signal(FIRST_PAGE);
  private readonly scope = computed(() => [this.workspace.accountId(), this.workspace.selectedId(), this.range().from].join('|'));
  private readonly current = computed(() => {
    const data = this.data();
    return data?.scope === this.scope() ? data : null;
  });
  private readonly icons = signal<{ scope: string; images: Map<string, string> } | null>(null);
  private generation = 0;

  readonly tasks = input.required<Task[]>();
  readonly filters = ['All', 'Focus', 'Activity', 'Habit', 'Manual time', 'Tasks'] as const;
  readonly filter = signal<TodayHistoryKind | 'All'>('All');
  readonly loading = signal(false);
  readonly paging = signal(false);
  readonly pagingError = signal('');
  readonly online = this.api.online;
  readonly failed = computed(() => this.current()?.failed ?? []);
  readonly format = formatAnalyticsDuration;
  readonly links: Record<TodayHistoryKind, string> = {
    Focus: '/focus/history', Activity: '/activity', Habit: '/habits', 'Manual time': '/time-entries', Tasks: '/tasks',
  };

  private readonly moreActivity = computed(() =>
    (this.filter() === 'All' || this.filter() === 'Activity') ? this.current()?.activity.nextCursor : null);
  private readonly filtered = computed(() => {
    const data = this.current();
    if (!data) return [];
    const range = this.range(), filter = this.filter();
    const icons = this.icons();
    const rows = todayHistoryRows(range, this.workspace.selectedId(), this.tasks(), data.focus,
      data.contexts, data.habits, data.activity.items, data.manual, icons?.scope === data.scope ? icons.images : undefined);
    const lastActivity = data.activity.items.at(-1);
    const boundary = this.moreActivity() && lastActivity
      ? Math.max(Date.parse(range.from), Date.parse(lastActivity.startedAt)) : Number.NEGATIVE_INFINITY;
    return rows.filter(row => (filter === 'All' || filter === row.kind) && row.at >= boundary);
  });
  readonly rows = computed(() => this.filtered().slice(0, this.visibleCount()));
  readonly hasMore = computed(() => this.filtered().length > this.visibleCount() || !!this.moreActivity());

  constructor() {
    inject(InvalidationService).invalidated.pipe(auditTime(250), takeUntilDestroyed()).subscribe(() => this.refresh());
    fromEvent(this.document, 'visibilitychange').pipe(takeUntilDestroyed()).subscribe(() => {
      if (!this.document.hidden) this.range.set(todayRange());
    });
    effect(onCleanup => {
      const next = Date.parse(this.range().to);
      const timer = setTimeout(() => this.range.set(todayRange()), Math.max(0, next - Date.now()) + 25);
      onCleanup(() => clearTimeout(timer));
    });
    effect(onCleanup => {
      const data = this.current();
      if (!data || !this.online()) return;
      const targets = [...new Set(data.activity.items.map(item => activityAppIconTarget(item.targetType, item.target))
        .filter((target): target is string => !!target))];
      const batches = [];
      for (let i = 0; i < targets.length; i += 20) {
        batches.push(this.activityApi.appIcons(targets.slice(i, i + 20)).pipe(catchError(() => of([]))));
      }
      if (!batches.length) return;
      const request = forkJoin(batches).subscribe(results => {
        if (this.current() === data) {
          this.icons.set({ scope: data.scope, images: new Map(results.flat().map(icon => [icon.target, icon.png])) });
        }
      });
      onCleanup(() => request.unsubscribe());
    });
    effect(onCleanup => {
      const range = this.range(), scope = this.scope(), workspace = this.workspace.selectedId();
      this.revision();
      const generation = ++this.generation;
      this.paging.set(false);
      this.pagingError.set('');
      if (!this.workspace.accountId() || !workspace || !this.online()) {
        this.loading.set(false);
        return;
      }
      const failed: string[] = [];
      function read<T>(request: Observable<T>, label: string, fallback: T) {
        return request.pipe(catchError(() => {
          failed.push(label);
          return of(fallback);
        }));
      }
      this.loading.set(true);
      const request = forkJoin({
        focus: read(this.api.focusHistory(workspace, range.from), 'Focus', []),
        activity: read(this.activityApi.timeline(range), 'Activity', { items: [], nextCursor: null }),
        contexts: read(this.activityApi.contexts(range), 'Timer activity', []),
        habits: read<HabitTimerStatus | null>(this.api.habitCounter(), 'Habit details', null),
        manual: read(this.api.timeEntries(range.from, range.to, workspace), 'Manual time', []),
      }).subscribe(data => {
        if (generation !== this.generation || scope !== this.scope()) return;
        this.data.set({ ...data, scope, failed });
        this.loading.set(false);
      });
      onCleanup(() => request.unsubscribe());
    });
  }

  refresh() {
    this.range.set(todayRange());
    this.revision.update(value => value + 1);
  }

  select(kind: TodayHistoryKind | 'All') {
    this.filter.set(kind);
    this.visibleCount.set(FIRST_PAGE);
  }

  showMore() {
    if (this.paging() || this.loading()) return;
    const shown = this.visibleCount();
    const data = this.current();
    const cursor = this.moreActivity();
    if (this.filtered().length > shown || !data || !cursor) {
      this.visibleCount.set(shown + FIRST_PAGE);
      return;
    }
    const generation = this.generation;
    this.paging.set(true);
    this.pagingError.set('');
    this.activityApi.timeline(this.range(), cursor).pipe(takeUntilDestroyed(this.destroy), finalize(() => {
      if (generation === this.generation) this.paging.set(false);
    })).subscribe({
      next: page => {
        if (generation !== this.generation || this.current() !== data) return;
        const entries = new Map(data.activity.items.map(item => [item.deviceId + ':' + item.id, item]));
        for (const item of page.items) entries.set(item.deviceId + ':' + item.id, item);
        this.data.set({ ...data, activity: { items: [...entries.values()], nextCursor: page.nextCursor } });
        this.visibleCount.set(Math.max(this.visibleCount(), shown + FIRST_PAGE));
      },
      error: () => {
        if (generation === this.generation) this.pagingError.set('Could not load earlier app activity. Try again.');
      },
    });
  }
}
