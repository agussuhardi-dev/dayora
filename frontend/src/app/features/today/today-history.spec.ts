import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { TestbedHarnessEnvironment } from '@angular/cdk/testing/testbed';
import { MatChipListboxHarness } from '@angular/material/chips/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';
import { Api, Focus, Task, TimeEntry } from '../../api';
import { WorkspaceService } from '../../workspace.service';
import { ActivityApi, ActivityItem } from '../activity/activity.api';
import { TodayHistoryComponent } from './today-history.component';
import { todayHistoryRows, todayRange } from './today-history';

function activity(id: string, startedAt: string): ActivityItem {
  return {
    id, startedAt, deviceId: 'phone', kind: 'USAGE', targetType: 'APP', target: 'com.example.app',
    application: null, category: 'OTHER', endedAt: null,
    time: { totalMillis: 60000, focusMillis: 0, habitMillis: 0, outsideTimerMillis: 60000, blockedAttempts: 0 },
  };
}

describe('Today history', () => {
  it('orders today’s entries, clips overnight time, and avoids duplicating Focus or Habit', () => {
    const range = { from: '2026-12-04T00:00:00Z', to: '2026-12-05T00:00:00Z' };
    const tasks: Task[] = [
      { id: 'task', revision: 1, title: 'Review notes', completedAt: '2026-12-04T09:30:00Z' },
      { id: 'old', revision: 1, title: 'Yesterday', completedAt: '2026-12-03T23:00:00Z' },
    ];
    const focus: Focus[] = [{
      id: 'focus', taskId: 'task', state: 'COMPLETED', mode: 'POMODORO', runningSince: null,
      startedAt: '2026-12-04T09:00:00Z', endedAt: '2026-12-04T09:25:00Z', durationSeconds: 1500, activeDurationSeconds: 1500,
    }];
    const manual: TimeEntry[] = [
      { id: 'manual', revision: 1, source: 'MANUAL', startedAt: '2026-12-03T23:45:00Z', endedAt: '2026-12-04T00:10:00Z', durationSeconds: 1500 },
      { id: 'automatic', revision: 1, source: 'FOCUS', startedAt: '2026-12-04T09:00:00Z', endedAt: '2026-12-04T09:25:00Z', durationSeconds: 1500 },
    ];
    const rows = todayHistoryRows(range, 'w', tasks, focus, [
      { id: 'focus', context: 'FOCUS', workspaceId: 'w', from: '2026-12-04T09:00:00Z', to: '2026-12-04T09:25:00Z' },
      { id: 'habit', context: 'HABIT', workspaceId: null, from: '2026-12-04T08:00:00Z', to: '2026-12-04T08:20:00Z' },
      { id: 'older', context: 'HABIT', workspaceId: null, from: '2026-12-04T06:00:00Z', to: '2026-12-04T06:10:00Z' },
      { id: 'other', context: 'FOCUS', workspaceId: 'other', from: '2026-12-04T04:00:00Z', to: '2026-12-04T04:10:00Z' },
    ], {
      current: null, epochMillis: Date.parse('2026-12-04T10:00:00Z'),
      latest: { id: 'habit', habitId: 'walk', name: 'Walk', startedAt: '2026-12-04T08:00:00Z',
        endedAt: '2026-12-04T08:20:00Z', date: '2026-12-04', checkedIn: true, counted: true },
    }, [
      activity('app', '2026-12-04T08:45:00Z'),
      { ...activity('website', '2026-12-04T08:30:00Z'), targetType: 'DOMAIN', target: 'www.wikipedia.org', pageTitle: 'Example article' },
    ], manual);

    expect(rows.map(row => row.id)).toEqual(['task:task', 'focus:focus', 'activity:phone:app', 'activity:phone:website', 'habit:habit', 'habit:older', 'manual:manual']);
    expect(rows.find(row => row.id === 'habit:habit')?.title).toBe('Walk');
    expect(rows.find(row => row.id === 'activity:phone:website')?.image).toBe('/api/activity/site-icons/www.wikipedia.org');
    expect(rows.find(row => row.id === 'activity:phone:website')).toMatchObject({title:'Example article',detail:'www.wikipedia.org'});
    expect(rows.at(-1)?.seconds).toBe(600);
  });

  it('keeps working sources visible on a partial error and loads an earlier Activity page only on demand', async () => {
    const range = todayRange();
    const morning = new Date(Date.parse(range.from) + 8 * 3600_000).toISOString();
    const earlier = new Date(Date.parse(range.from) + 7 * 3600_000).toISOString();
    const timeline = vi.fn().mockReturnValueOnce(of({ items: [activity('new', morning)], nextCursor: 'older' }))
      .mockReturnValueOnce(of({ items: [activity('old', earlier)], nextCursor: null }));
    TestBed.configureTestingModule({ providers: [
      provideRouter([]),
      { provide: WorkspaceService, useValue: { selectedId: signal('w'), accountId: signal('owner') } },
      { provide: Api, useValue: {
        online: signal(true),
        focusHistory: () => throwError(() => new Error('Focus unavailable')),
        habitCounter: () => of({ current: null, latest: null, epochMillis: 0 }),
        timeEntries: () => of([]),
      } },
      { provide: ActivityApi, useValue: { timeline, contexts: () => of([]), appIcons: () => of([{ target: activity('new', morning).target, png: 'icon' }]) } },
    ] });
    const fixture = TestBed.createComponent(TodayHistoryComponent);
    fixture.componentRef.setInput('tasks', [{ id: 'task', title: 'Early finished task', revision: 1, completedAt: earlier }]);
    fixture.detectChanges();
    const history = fixture.componentInstance;
    const filters = await TestbedHarnessEnvironment.loader(fixture).getHarness(MatChipListboxHarness);
    expect(history.failed()).toEqual(['Focus']);
    expect(history.rows().map(row => row.id)).toEqual(['activity:phone:new']);
    expect(history.rows()[0].image).toBe('data:image/png;base64,icon');
    await filters.selectChips({ text: 'Tasks' });
    expect(history.rows().map(row => row.id)).toEqual(['task:task']);
    expect(timeline).toHaveBeenCalledTimes(1);
    await filters.selectChips({ text: 'Activity' });
    history.showMore();
    expect(timeline).toHaveBeenLastCalledWith(range, 'older');
    expect(history.rows().map(row => row.id)).toEqual(['activity:phone:new', 'activity:phone:old']);
  });
});
