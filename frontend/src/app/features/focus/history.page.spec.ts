import { DestroyRef, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { Api } from '../../api';
import { LocalStore } from '../../local-store';
import { WorkspaceService } from '../../workspace.service';
import { FocusHistoryPage } from './history.page';

describe('FocusHistoryPage', () => {
  it('loads after asynchronous workspace initialization', async () => {
    const selectedId = signal('');
    const workspaces = signal<{ id: string; name: string }[]>([]);
    const owner = signal<string | null>(null);
    const focusHistory = vi.fn().mockReturnValue(of([]));
    const workspace = {
      selectedId, workspaces,
      open: async () => {
        await Promise.resolve();
        owner.set('user');
        workspaces.set([{ id: 'w1', name: 'Personal' }]);
        selectedId.set('w1');
      },
    } as unknown as WorkspaceService;
    const page = TestBed.runInInjectionContext(() => new FocusHistoryPage(
      { focusHistory } as unknown as Api, workspace,
      { owner } as unknown as LocalStore,
      { onDestroy: vi.fn() } as unknown as DestroyRef,
    ));
    await Promise.resolve();
    TestBed.tick();
    expect(focusHistory).toHaveBeenCalledWith('w1');
    expect(page.loading()).toBe(false);
    expect(page.error()).toBe('');
  });
});
