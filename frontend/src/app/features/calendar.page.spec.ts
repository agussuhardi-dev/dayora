import { TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { describe, it, expect, beforeEach, vi } from 'vitest';
import { of } from 'rxjs';
import { CalendarPage } from './calendar.page';
import { WorkspaceService } from '../workspace.service';
import { TaskStore } from '../task-store.service';
import { Api, Event as CalendarEvent, Task } from '../api';

describe('CalendarPage', () => {
  let workspace: Partial<WorkspaceService>;
  let records: CalendarEvent[];
  let api: {
    online: ReturnType<typeof signal<boolean>>;
    events: ReturnType<typeof vi.fn>;
    projects: ReturnType<typeof vi.fn>;
    createEvent: ReturnType<typeof vi.fn>;
    updateEvent: ReturnType<typeof vi.fn>;
    deleteEvent: ReturnType<typeof vi.fn>;
  };

  beforeEach(() => {
    localStorage.clear();
    records = [];
    workspace = {
      selectedId: signal('w1'),
      workspaces: signal([{ id: 'w1', name: 'Main Workspace' }]),
      matches: (t: Task) => t.workspaceId === 'w1',
    };
    api = {
      online: signal(true),
      events: vi.fn(() => of(records)),
      projects: vi.fn(() => of([])),
      createEvent: vi.fn((input: Omit<CalendarEvent,'revision'|'id'>) => {
        const created = {...input,id:'event',revision:1};
        records.push(created);
        return of(created);
      }),
      updateEvent: vi.fn((input: CalendarEvent) => {
        const updated = {...input,revision:input.revision+1};
        records = records.map(event => event.id === updated.id ? updated : event);
        return of(updated);
      }),
      deleteEvent: vi.fn((event: CalendarEvent) => {
        records = records.filter(record => record.id !== event.id);
        return of(undefined);
      }),
    };
    TestBed.configureTestingModule({
      imports: [CalendarPage],
      providers: [
        { provide: WorkspaceService, useValue: workspace },
        { provide: TaskStore, useValue: {tasks:signal<Task[]>([]),load:()=>Promise.resolve()} },
        { provide: Api, useValue: api },
      ],
    });
  });

  async function open() {
    const fixture = TestBed.createComponent(CalendarPage);
    fixture.componentInstance.cursorDate.set(new Date(2026,10,25));
    fixture.detectChanges();
    await fixture.whenStable();
    return fixture.componentInstance;
  }

  it('requests the month in API-sized ranges with the active workspace', async () => {
    const component = await open();
    expect(component.events()).toHaveLength(0);
    expect(component.periodTitle()).toBe('November 2026');
    expect(api.events.mock.calls.length).toBeGreaterThan(1);
    for (const [start,end,workspaceId] of api.events.mock.calls) {
      expect(workspaceId).toBe('w1');
      expect(Date.parse(end) - Date.parse(start)).toBeLessThanOrEqual(7 * 86400000);
    }
    component.viewMode.set('week');
    expect(component.weekDays()).toHaveLength(7);
  });

  it('persists a time block and uses the server revision for edits and deletes', async () => {
    const component = await open();
    component.openCreateModal('2026-11-25', '10:00');
    component.modalTitle = 'Design Review';
    component.modalKind = 'TIME_BLOCK';
    component.modalProjectId = 'project';
    await component.saveModal();
    expect(api.createEvent).toHaveBeenCalledWith(expect.objectContaining({
      title:'Design Review', workspaceId:'w1', projectId:'project',kind:'TIME_BLOCK',
      startsAt:new Date('2026-11-25T10:00').toISOString(),
    }));

    component.openEditModal(component.events()[0]);
    component.modalTitle = 'Design Review Updated';
    component.modalProjectId = '';
    await component.saveModal();
    expect(api.updateEvent).toHaveBeenCalledWith(expect.objectContaining({id:'event',revision:1,projectId:null}));
    expect(component.events()[0].title).toBe('Design Review Updated');

    component.openEditModal(component.events()[0]);
    await component.deleteEvent('event');
    expect(api.deleteEvent).toHaveBeenCalledWith(expect.objectContaining({id:'event',revision:2}));
    expect(component.events()).toHaveLength(0);
  });

  it('deduplicates query results and clips time blocks spanning midnight', async () => {
    records = [{
      id:'overnight',workspaceId:'w1',title:'Overnight',timezone:'UTC',revision:1,
      startsAt:new Date('2026-11-25T23:00').toISOString(),endsAt:new Date('2026-11-26T01:00').toISOString(),
    }];
    const component = await open();
    expect(component.eventsOnDate('2026-11-25')).toMatchObject([{startTime:'23:00',endTime:'24:00'}]);
    expect(component.eventsOnDate('2026-11-26')).toMatchObject([{startTime:'00:00',endTime:'01:00'}]);
  });

  it('offers real local drafts for explicit import and ignores old sample events', async () => {
    const draft = {id:'ev_123',workspaceId:'w1',title:'Local draft',date:'2026-11-25',
      startTime:'08:30',endTime:'09:30',color:'#6366f1'};
    localStorage.setItem('dayora_planner_events_w1', JSON.stringify([draft,{...draft,id:'ev-1'}]));
    const component = await open();
    expect(component.localDrafts()).toEqual([draft]);
    expect(api.createEvent).not.toHaveBeenCalled();
    component.openLocalDraft(draft);
    await component.saveModal();
    expect(api.createEvent).toHaveBeenCalledWith(expect.objectContaining({title:'Local draft'}));
    expect(component.localDrafts()).toEqual([]);
  });

  it('moves and resizes a block using its latest API revision', async () => {
    records = [{id:'block',workspaceId:'w1',title:'Block',timezone:'UTC',revision:1,kind:'TIME_BLOCK',
      startsAt:new Date('2026-11-25T10:00').toISOString(),endsAt:new Date('2026-11-25T11:00').toISOString()}];
    const component = await open();
    const drag = {dataTransfer:{setData:vi.fn()},stopPropagation:vi.fn(),preventDefault:vi.fn()} as unknown as DragEvent;
    component.startDrag(drag,component.events()[0],false);
    await component.dropEvent(drag,'2026-11-26',9);
    expect(api.updateEvent).toHaveBeenLastCalledWith(expect.objectContaining({
      revision:1,startsAt:new Date('2026-11-26T09:00').toISOString(),endsAt:new Date('2026-11-26T10:00').toISOString()
    }));
    component.startDrag(drag,component.events()[0],true);
    await component.dropEvent(drag,'2026-11-26',12);
    expect(api.updateEvent).toHaveBeenLastCalledWith(expect.objectContaining({
      revision:2,startsAt:new Date('2026-11-26T09:00').toISOString(),endsAt:new Date('2026-11-26T12:00').toISOString()
    }));
  });

  it('schedules a task as a time block', async () => {
    const component = await open();
    component.scheduleTask({ id: 't1', title: 'Task 1', dueDate: '2026-12-10' });
    expect(component.modalOpen()).toBe(true);
    expect(component.modalTitle).toBe('Task 1');
    expect(component.modalTaskId).toBe('t1');
    expect(component.modalKind).toBe('TIME_BLOCK');
    expect(component.modalDate).toBe('2026-12-10');
    expect(component.modalEndDate).toBe('2026-12-10');
  });

  it('defaults new event start/end to current date and time when no date is passed', async () => {
    const component = await open();
    const before = new Date();
    component.openCreateModal();
    const yyyy = before.getFullYear();
    const mm = String(before.getMonth() + 1).padStart(2, '0');
    const dd = String(before.getDate()).padStart(2, '0');
    expect(component.modalDate).toBe(`${yyyy}-${mm}-${dd}`);
    expect(component.modalStart).toMatch(/^\d{2}:\d{2}$/);
    expect(component.modalEnd).toMatch(/^\d{2}:\d{2}$/);
  });
});
