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
    page.newNote();
    page.draft = {title:'Planning',bodyFormat:'MARKDOWN',body:'**Plan**\n\n<b>Raw HTML</b>\n\n![Remote image](https://example.invalid/pixel.png)'};
    page.previewOpen.set(true);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.markdown-preview strong')?.textContent).toBe('Plan');
    expect(fixture.nativeElement.querySelector('.markdown-preview b, .markdown-preview img')).toBeNull();
    await page.save(new Event('submit'));
    expect(api.createNote).toHaveBeenCalledWith(expect.objectContaining({title:'Planning',workspaceId:'w1',bodyFormat:'MARKDOWN'}));
    expect(api.notes).toHaveBeenLastCalledWith('w1','habit notes');
  });
});
