import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { Api } from '../api';
import { WorkspaceService } from '../workspace.service';
import { NotesPage } from './notes.page';

describe('NotesPage', () => {
  it('sends workspace-scoped search and saves Markdown without rendering raw HTML or remote images', async () => {
    const api = {online:signal(true), notes:vi.fn(()=>of([])), createNote:vi.fn(()=>of({}))};
    const workspace = {selectedId:signal('w1'),workspaces:signal([{id:'w1',name:'Personal'}])};
    TestBed.configureTestingModule({imports:[NotesPage],providers:[
      {provide:Api,useValue:api},{provide:WorkspaceService,useValue:workspace},
    ]});
    const fixture = TestBed.createComponent(NotesPage);
    const page = fixture.componentInstance;
    fixture.detectChanges();
    await fixture.whenStable();
    page.query = ' habit notes ';
    page.search();
    expect(api.notes).toHaveBeenLastCalledWith('w1','habit notes');
    await page.newNote();
    page.draft = {title:'Planning',bodyFormat:'MARKDOWN',body:'**Plan**\n\n<b>Raw HTML</b>\n\n![Remote image](https://example.invalid/pixel.png)'};
    page.previewOpen.set(true);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.markdown-preview strong')?.textContent).toBe('Plan');
    expect(fixture.nativeElement.querySelector('.markdown-preview b, .markdown-preview img')).toBeNull();
    await page.save(new Event('submit'));
    expect(api.createNote).toHaveBeenCalledWith(expect.objectContaining({title:'Planning',workspaceId:'w1',bodyFormat:'MARKDOWN'}));
    expect(api.notes).toHaveBeenLastCalledWith('w1','habit notes');
  });

  it('autosaves new and existing notes after typing stops without closing the editor', async () => {
    vi.useFakeTimers();
    try {
      const api = {
        online: signal(true),
        notes: vi.fn(() => of([])),
        createNote: vi.fn((v) => of({ ...v, id: 'n1', revision: 1 })),
        updateNote: vi.fn((v) => of({ ...v, revision: 2 })),
      };
      const workspace = { selectedId: signal('w1'), workspaces: signal([{ id: 'w1', name: 'Personal' }]) };
      TestBed.configureTestingModule({
        imports: [NotesPage],
        providers: [
          { provide: Api, useValue: api },
          { provide: WorkspaceService, useValue: workspace },
        ],
      });
      const fixture = TestBed.createComponent(NotesPage);
      const page = fixture.componentInstance;
      fixture.detectChanges();

      await page.newNote();
      page.draft.title = 'Draft title';
      page.draft.body = 'First line';
      page.scheduleAutosave();

      await vi.advanceTimersByTimeAsync(1200);
      expect(api.createNote).toHaveBeenCalledWith(expect.objectContaining({ title: 'Draft title', body: 'First line', workspaceId: 'w1' }));
      expect(page.editing()?.id).toBe('n1');
      expect(page.editing()?.revision).toBe(1);

      page.draft.body = 'First line updated';
      page.scheduleAutosave();
      await vi.advanceTimersByTimeAsync(1200);
      expect(api.updateNote).toHaveBeenCalledWith(expect.objectContaining({ id: 'n1', revision: 1, body: 'First line updated' }));
      expect(page.editing()?.revision).toBe(2);
    } finally {
      vi.useRealTimers();
    }
  });

  it('opens a clicked note in view mode before switching to edit mode', async () => {
    const note = {
      id: 'n1',
      workspaceId: 'w1',
      title: 'Meeting',
      body: '**Agenda**',
      bodyFormat: 'MARKDOWN' as const,
      revision: 1,
      createdAt: '2026-12-01T10:00:00Z',
      updatedAt: '2026-12-02T14:30:00Z',
    };
    const api = { online: signal(true), notes: vi.fn(() => of([note])) };
    const workspace = { selectedId: signal('w1'), workspaces: signal([{ id: 'w1', name: 'Personal' }]) };
    TestBed.configureTestingModule({
      imports: [NotesPage],
      providers: [
        { provide: Api, useValue: api },
        { provide: WorkspaceService, useValue: workspace },
      ],
    });
    const fixture = TestBed.createComponent(NotesPage);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const item = fixture.nativeElement.querySelector('.note-item') as HTMLButtonElement;
    item.click();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.note-view-title')?.textContent).toBe('Meeting');
    expect(fixture.nativeElement.querySelector('.note-timestamps')?.textContent).toContain('Created');
    expect(fixture.nativeElement.querySelector('.note-timestamps')?.textContent).toContain('Updated');
    expect(fixture.nativeElement.querySelector('input[name="title"]')).toBeNull();

    fixture.componentInstance.startEdit();
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('input[name="title"]')).not.toBeNull();
  });
});
