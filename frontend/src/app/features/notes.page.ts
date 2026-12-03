import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { InvalidationService } from '../invalidation.service';
import { afterNextRender, Component, effect, ElementRef, inject, Injector, signal, untracked, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { firstValueFrom } from 'rxjs';
import { Api, Note, NoteFormat } from '../api';
import { Marked } from 'marked';
import { WorkspaceService } from '../workspace.service';

const markdown = new Marked({renderer:{html:()=>'',image:()=>''}});

@Component({
  selector:'app-notes',imports:[FormsModule, MatButtonModule, MatFormFieldModule, MatInputModule, MatSelectModule, MatIconModule],
  template:`<section class="workspace-feature">
    <header class="feature-heading">
      <h1>Notes</h1>
      <button mat-flat-button type="button" (click)="newNote()" [disabled]="busy() || !workspace.selectedId()"><mat-icon>add</mat-icon>New note</button>
    </header>
    @if(error()){<p role="alert">{{error()}}</p>}
    <div class="notes-layout">
      <section class="feature-panel library" aria-labelledby="library-title">
        <div class="library-heading">
          <h2 id="library-title">Note library</h2>
          <button mat-icon-button type="button" (click)="load(workspace.selectedId())" aria-label="Refresh list"
            [disabled]="loading() || busy() || !workspace.selectedId()"><mat-icon>refresh</mat-icon></button>
        </div>
        <mat-form-field appearance="outline" subscriptSizing="dynamic">
          <mat-label>Workspace</mat-label>
          <mat-select [ngModel]="workspace.selectedId()" (ngModelChange)="workspace.select($event)">
            @for(w of workspace.workspaces();track w.id){<mat-option [value]="w.id">{{w.name}}</mat-option>}
          </mat-select>
        </mat-form-field>
        <form class="dayora-form-row" (ngSubmit)="search()">
          <mat-form-field appearance="outline" subscriptSizing="dynamic">
            <mat-label>Search notes</mat-label>
            <mat-icon matPrefix>search</mat-icon>
            <input matInput type="search" name="query" [(ngModel)]="query" maxlength="240">
          </mat-form-field>
          <button mat-stroked-button type="submit" [disabled]="!workspace.selectedId() || busy()">Search</button>
          @if(query || activeQuery){
            <button mat-button type="button" (click)="clearSearch()" [disabled]="busy()">Clear search</button>
          }
        </form>
        @if(loading()){<p role="status">Loading notes…</p>}
        @else if(!notes().length){
          <div class="feature-empty"><mat-icon>description</mat-icon><p>{{!workspace.selectedId() ? 'Select a workspace.' : activeQuery ? 'No notes match your search.' : 'No notes yet.'}}</p></div>
        }
        <ul class="note-list">
          @for(n of notes();track n.id){
            <li [class.selected]="editing()?.id===n.id">
              <button mat-button type="button" class="note-item" (click)="edit(n)" [disabled]="busy()" [attr.aria-pressed]="editing()?.id===n.id">
                <mat-icon>{{n.bodyFormat==='MARKDOWN' ? 'article' : 'notes'}}</mat-icon>{{n.title}}
              </button>
              <button mat-icon-button type="button" (click)="remove(n)" [disabled]="busy()" [attr.aria-label]="'Delete '+n.title"><mat-icon>delete_outline</mat-icon></button>
            </li>
          }
        </ul>
      </section>
      <section class="feature-panel editor" aria-label="Note editor">
    @if(editing();as note){
      <h2>{{note.id ? 'Edit note' : 'New note'}}</h2>
      @if(note.workspaceId!==workspace.selectedId()){<p role="status">Draft retained in its original workspace. Switch back to save.</p>}
      <form class="dayora-form-stack" (submit)="save($event)">
        <mat-form-field appearance="outline" subscriptSizing="dynamic">
          <mat-label>Title</mat-label>
          <input #noteTitle matInput name="title" [(ngModel)]="draft.title" maxlength="240" required [disabled]="busy()">
        </mat-form-field>
        <mat-form-field appearance="outline" subscriptSizing="dynamic">
          <mat-label>Format</mat-label>
          <mat-select name="bodyFormat" [(ngModel)]="draft.bodyFormat" [disabled]="busy()">
            <mat-option value="PLAIN_TEXT">Plain text</mat-option><mat-option value="MARKDOWN">Markdown</mat-option>
          </mat-select>
        </mat-form-field>
        <mat-form-field appearance="outline" subscriptSizing="dynamic">
          <mat-label>Body</mat-label>
          <textarea matInput name="body" rows="7" [(ngModel)]="draft.body" [disabled]="busy()"></textarea>
        </mat-form-field>
        @if(draft.bodyFormat==='MARKDOWN'){
          <details (toggle)="previewOpen.set($any($event.target).open)"><summary>Markdown preview</summary>
            @if(previewOpen()){<div class="markdown-preview" [innerHTML]="preview()"></div>}
          </details>
        }
        <div class="note-actions">
          <button mat-flat-button type="submit" [disabled]="busy() || conflict() || note.workspaceId!==workspace.selectedId() || !api.online()">Save</button>
          <button mat-button type="button" (click)="cancel()" [disabled]="busy()">Cancel</button>
        </div>
      </form>
    } @else {
      <div class="feature-empty editor-empty"><mat-icon>edit_note</mat-icon><h2>Select a note to edit</h2>
        <button mat-stroked-button type="button" (click)="newNote()" [disabled]="busy() || !workspace.selectedId()">Create a note</button>
      </div>
    }
    @if(conflict();as latest){<section aria-label="Revision conflict"><h2>Note changed elsewhere</h2><p>Your draft is retained. Compare the latest version before trying again.</p><h3>{{latest.title}}</h3><pre>{{latest.body}}</pre>
      <button mat-button type="button" (click)="useLatest()">Discard draft, use latest</button>
      <button mat-button type="button" (click)="rebase()">Keep draft for next explicit save</button>
    </section>}
      </section>
    </div>
  </section>`,
  styles:[`
    .notes-layout{display:grid;grid-template-columns:minmax(250px,1fr) minmax(0,1.6fr);gap:16px;align-items:start}
    .library-heading{display:flex;align-items:center;justify-content:space-between;gap:8px}
    .library-heading h2{margin:0}.library>mat-form-field{width:100%}
    .library form mat-form-field{flex-basis:100%}
    .note-list{display:grid;gap:6px;list-style:none;margin:0;padding:0}
    .note-list li{display:flex;align-items:center;gap:4px;border-radius:12px;border:1px solid transparent}
    .note-list li.selected{border-color:var(--feature-border);background:var(--dayora-hover)}
    .note-item{flex:1;height:auto;min-height:44px;min-width:0;justify-content:flex-start;text-align:left;overflow-wrap:anywhere}
    .editor-empty{display:grid;justify-items:center;align-content:center;gap:10px;min-height:235px}
    .editor-empty h2{color:var(--dayora-text)}
    .note-actions{display:flex;flex-wrap:wrap;gap:8px}
    details{border:1px solid var(--feature-border);padding:12px;border-radius:12px}summary{cursor:pointer}
    .markdown-preview,pre{overflow-wrap:anywhere}pre{white-space:pre-wrap}
    @media(max-width:720px){.notes-layout{grid-template-columns:1fr}.editor-empty{min-height:0}}
  `]
})
export class NotesPage {
  notes=signal<Note[]>([]); editing=signal<Note|null>(null); conflict=signal<Note|null>(null);
  loading=signal(false); busy=signal(false); error=signal(''); draft:{title:string;body:string;bodyFormat:NoteFormat}={title:'',body:'',bodyFormat:'PLAIN_TEXT'};
  private readonly injector=inject(Injector);
  private readonly noteTitle=viewChild<ElementRef<HTMLInputElement>>('noteTitle');
  query=''; activeQuery=''; previewOpen=signal(false); private request=0;
  constructor(public api:Api,public workspace:WorkspaceService, invalidation:InvalidationService){
    invalidation.invalidated.pipe(takeUntilDestroyed()).subscribe(()=>{if(!this.busy())void this.load(this.workspace.selectedId());});
    effect(()=>{const id=workspace.selectedId();untracked(()=>{this.query='';this.activeQuery='';void this.load(id);});});}
  search(){this.activeQuery=this.query.trim();void this.load(this.workspace.selectedId());}
  clearSearch(){this.query='';this.search();}
  preview(){return markdown.parse(this.draft.body,{async:false});}
  async load(id:string){
    const r=++this.request;this.notes.set([]);this.error.set('');this.loading.set(!!id);if(!id)return;
    try{const notes=await firstValueFrom(this.api.notes(id,this.activeQuery));if(r===this.request&&id===this.workspace.selectedId())this.notes.set(notes);}
    catch{if(r===this.request)this.error.set('Could not load notes. Refresh to retry.');}
    finally{if(r===this.request)this.loading.set(false);}
  }
  private discard(){const n=this.editing();return !n || (this.draft.title===n.title && this.draft.body===n.body && this.draft.bodyFormat===(n.bodyFormat??'PLAIN_TEXT')) || confirm('Discard unsaved changes?');}
  cancel(){if(this.discard()){this.editing.set(null);this.conflict.set(null);}}
  newNote(){if(this.busy()||!this.workspace.selectedId()||!this.discard())return;this.editing.set({id:'',workspaceId:this.workspace.selectedId(),title:'',body:'',revision:0,bodyFormat:'PLAIN_TEXT'});this.draft={title:'',body:'',bodyFormat:'PLAIN_TEXT'};this.previewOpen.set(false);this.conflict.set(null);this.error.set('');this.focusEditor();}
  edit(n:Note){if(this.busy()||!this.discard())return;this.draft={title:n.title,body:n.body,bodyFormat:n.bodyFormat??'PLAIN_TEXT'};this.previewOpen.set(false);this.editing.set(n);this.conflict.set(null);this.error.set('');this.focusEditor();}
  private focusEditor(){afterNextRender(()=>this.noteTitle()?.nativeElement.focus(),{injector:this.injector});}
  async save(e:Event){
    e.preventDefault();const n=this.editing();
    if(this.busy()||this.conflict()||!n||n.workspaceId!==this.workspace.selectedId()||!this.api.online())return;
    if(!this.draft.title.trim()||this.draft.title.length>240){this.error.set('Title must be 1–240 characters.');return;}
    this.busy.set(true);this.error.set('');
    try{
      const value={...n,...this.draft,title:this.draft.title.trim()};
      await firstValueFrom(n.id?this.api.updateNote(value):this.api.createNote(value));
      this.editing.set(null);
      if(n.workspaceId===this.workspace.selectedId())await this.load(n.workspaceId);
    }catch(e:unknown){
      if((e as {status?:number})?.status===409){
        this.error.set('Revision conflict. Your draft has not been overwritten.');
        try{this.conflict.set(await firstValueFrom(this.api.note(n.id)));}catch{this.error.set('Latest note unavailable. Draft retained. Refresh the list to retry.');}
      }else this.error.set('Could not save note. Draft retained; retry when connected.');
    }finally{this.busy.set(false);}
  }
  useLatest(){const latest=this.conflict();if(latest&&confirm('Discard your draft and use the latest version?')){this.editing.set(latest);this.draft={title:latest.title,body:latest.body,bodyFormat:latest.bodyFormat??'PLAIN_TEXT'};this.conflict.set(null);this.error.set('');}}
  rebase(){const latest=this.conflict();if(latest){this.editing.set(latest);this.conflict.set(null);this.error.set('Latest revision selected. Review your draft, then Save explicitly.');}}
  async remove(n:Note){
    if(this.busy()||n.workspaceId!==this.workspace.selectedId()||!this.api.online()||!confirm(`Delete “${n.title}”?`))return;
    this.busy.set(true);this.error.set('');
    try{await firstValueFrom(this.api.deleteNote(n));if(n.workspaceId===this.workspace.selectedId())this.notes.update(v=>v.filter(x=>x.id!==n.id));if(this.editing()?.id===n.id){this.editing.set(null);this.conflict.set(null);}}
    catch(e:unknown){this.error.set((e as {status?:number})?.status===409?'This note changed elsewhere. Refresh the list, review it, then delete explicitly.':'Could not delete note. Refresh the list to retry.');}
    finally{this.busy.set(false);}
  }
}
