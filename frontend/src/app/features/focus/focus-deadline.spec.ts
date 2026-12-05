import { signal } from '@angular/core';
import { describe, it, expect, vi } from 'vitest';
import { of } from 'rxjs';
import { Focus } from '../../api';
import { FocusPage } from './focus.page';

describe('Focus deadline recovery', () => {
  it('restores silently and cues observed Pomodoro transitions only once', () => {
    const page = Object.create(FocusPage.prototype) as any;
    const focus: Focus = {
      id: 'session', state: 'RUNNING', phase: 'FOCUS', mode: 'POMODORO',
      durationSeconds: 1500, activeDurationSeconds: 0, runningSince: '2026-12-05T07:00:00Z',
    };
    let status: {current: Focus|null; latest: Focus|null} = {
      current: null, latest: {...focus, state: 'COMPLETED', runningSince: null},
    };
    Object.assign(page, {
      api: {online: () => true, focusStatus: () => of(status)},
      workspace: {accountId: () => 'account', selectedId: () => 'workspace'},
      destroyRef: {onDestroy: () => () => {}},
      busy: signal(false), loading: signal(false), recovered: signal(false), recoveryGeneration: 0,
      session: signal<Focus|null>(null), habitCounterRunning: signal(false), soundEnabled: true,
      mode: signal('POMODORO'), now: signal(0), notice: signal(''), clockOffset: 0,
      validAccount: () => true, syncCounterView: vi.fn(), loadHistory: vi.fn(),
      resetFocusEditor: vi.fn(), cue: vi.fn(), startTicks: vi.fn(),
    });
    page.recover();
    expect(page.session()?.state).toBe('COMPLETED');
    expect(page.cue).not.toHaveBeenCalled();

    status = {current: focus, latest: null};
    page.recover();
    status = {current: {...focus, phase: 'SHORT_BREAK'}, latest: null};
    page.recover();
    page.recover();
    status = {current: focus, latest: null};
    page.recover();
    expect(page.cue.mock.calls).toEqual([['start'], ['break'], ['start']]);
    expect(page.startTicks).toHaveBeenCalledTimes(1);
  });

  it('refreshes expired sessions without manual completion and throttles duplicate ticks', () => {
    const page = Object.create(FocusPage.prototype) as any;
    let requests = 0;
    page.session = signal({ id: 'session', state: 'RUNNING' });
    page.remaining = () => 0;
    page.busy = page.loading = () => false;
    page.recovered = () => true;
    page.api = { online: () => true };
    page.deadlineAttempt = 0;
    page.scheduleRecovery = () => requests++;
    page.checkDeadline();
    page.checkDeadline();
    expect(requests).toBe(1);
    page.deadlineAttempt = Date.now() - 4000;
    page.checkDeadline();
    expect(requests).toBe(2);
    page.session.set({ id: 'session', state: 'PAUSED' });
    page.deadlineAttempt = 0;
    page.checkDeadline();
    expect(requests).toBe(2);
  });
});
