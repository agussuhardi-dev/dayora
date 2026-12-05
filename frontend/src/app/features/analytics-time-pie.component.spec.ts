import { TestBed } from '@angular/core/testing';
import { of, Subject } from 'rxjs';
import { Api, AnalyticsSummary } from '../api';
import { AnalyticsTimePie } from './analytics-time-pie.component';
import { analyticsDateInZone, analyticsPeriodRange } from './analytics-time';
import { ActivityApi } from './activity/activity.api';

const summary: AnalyticsSummary = {
  focusSeconds: 1800, manualSeconds: 900, habitSeconds: 900,
  focusHistorySeconds: 2100, breakSeconds: 300, habitHistorySeconds: 960,
  completedSessions: 1, completedTasks: 2, completedHabits: 1,
};

describe('Analytics time breakdown', () => {
  it('uses calendar weeks, leap months and the reporting time zone', () => {
    const now = new Date('2026-12-03T16:30:00Z');
    const today = analyticsDateInZone('Asia/Makassar', now);
    expect(today).toBe('2026-12-04');
    expect(analyticsPeriodRange(today, 'week', today)).toEqual({
      from: '2026-11-30', to: '2026-12-04', next: '2026-12-07',
    });
    expect(analyticsPeriodRange('2024-02-18', 'month', today)).toEqual({
      from: '2024-02-01', to: '2024-02-29', next: '2024-03-01',
    });
  });

  it('fetches the selected period and drops a result from the previous period', async () => {
    const first = new Subject<AnalyticsSummary>();
    const api = { analyticsSummary: vi.fn().mockReturnValueOnce(first).mockReturnValue(of(summary)) };
    const activityApi = { report: vi.fn(() => of({
      targets: [{ type: 'DOMAIN', key: 'example.com', time: { totalMillis: 900000 } }],
      total: { totalMillis: 900000, focusMillis: 300000, habitMillis: 0, outsideTimerMillis: 600000 },
    })) };
    TestBed.configureTestingModule({ imports: [AnalyticsTimePie], providers: [
      { provide: Api, useValue: api }, { provide: ActivityApi, useValue: activityApi },
    ] });
    const fixture = TestBed.createComponent(AnalyticsTimePie);
    fixture.componentRef.setInput('report', { end: '2024-02-18', timezone: 'Asia/Makassar', workspaceId: 'work' });
    fixture.detectChanges();
    expect(api.analyticsSummary).toHaveBeenLastCalledWith('2024-02-18', '2024-02-18', 'Asia/Makassar', 'work');

    (fixture.nativeElement.querySelector('mat-button-toggle[value="month"] button') as HTMLElement).click();
    fixture.detectChanges();
    await fixture.whenStable();
    expect(api.analyticsSummary).toHaveBeenLastCalledWith('2024-02-01', '2024-02-29', 'Asia/Makassar', 'work');
    first.next({ ...summary, focusSeconds: 0 });
    const rows = Array.from(fixture.nativeElement.querySelectorAll('.overview-row'), (row: Element) =>
      [row.querySelector('dt')?.textContent, row.querySelector('dd > span')?.textContent].join(' '));
    expect(rows).toEqual([
      'App & site usage · Account 15m', 'Focus 35m', 'Pomodoro breaks 5m', 'Habit time · Account 16m', 'Manual time 15m',
    ]);
    expect(fixture.nativeElement.textContent).toContain('Completed tasks 2 · Habit check-ins 1');
    expect(fixture.nativeElement.querySelector('.pie-percent')).toBeNull();

    fixture.componentInstance.changeSource('targets');
    fixture.detectChanges();
    await fixture.whenStable();
    expect(activityApi.report).toHaveBeenCalledWith({ from: '2024-02-01', to: '2024-02-29' }, 'Asia/Makassar', true);
    expect(fixture.componentInstance.slices()[0]).toMatchObject({ label: 'example.com', seconds: 900 });
    fixture.componentInstance.changeSource('context');
    expect(fixture.componentInstance.slices()).toContainEqual(expect.objectContaining({ label: 'Outside timers', seconds: 600 }));
  });
});
