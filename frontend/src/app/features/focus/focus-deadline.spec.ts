import { signal } from '@angular/core';
import { describe, it, expect } from 'vitest';
import { FocusPage } from './focus.page';

describe('Focus deadline recovery', () => {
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
