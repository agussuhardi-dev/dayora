import { A11yModule } from '@angular/cdk/a11y';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  afterNextRender,
  Component,
  computed,
  DestroyRef,
  effect,
  ElementRef,
  inject,
  Injector,
  signal,
  untracked,
  viewChild,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatCardModule } from '@angular/material/card';
import { MatChipsModule } from '@angular/material/chips';
import { MAT_DIALOG_DATA, MatDialog, MatDialogModule } from '@angular/material/dialog';
import { confirmWithDialog } from './confirm-dialog.component';
import { MatDividerModule } from '@angular/material/divider';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatSnackBar, MatSnackBarModule } from '@angular/material/snack-bar';
import { MatTooltipModule } from '@angular/material/tooltip';
import { Marked } from 'marked';
import { firstValueFrom } from 'rxjs';
import { Api, Note, NoteFormat } from '../api';
import { InvalidationService } from '../invalidation.service';
import { WorkspaceService } from '../workspace.service';

const markdown = new Marked({ renderer: { html: () => '', image: () => '' } });

const ASSETS = {
  emptyLibrary: 'https://api.iconify.design/fluent-emoji/notebook-with-decorative-cover.svg',
  emptySearch: 'https://api.iconify.design/fluent-emoji/magnifying-glass-tilted-right.svg',
  emptyEditor: 'https://api.iconify.design/fluent-emoji/spiral-notepad.svg',
  noWorkspace: 'https://api.iconify.design/fluent-emoji/open-file-folder.svg',
} as const;

@Component({
  selector: 'app-note-delete-dialog',
  imports: [A11yModule, MatDialogModule, MatButtonModule, MatIconModule],
  styles: [`
    :host { display: block; max-width: min(92vw, 420px); color: var(--dayora-text); }
    .dialog-head { display: flex; align-items: center; gap: 10px; }
    .dialog-head mat-icon { color: #b42318; }
    h2 { margin: 0; overflow-wrap: anywhere; }
    .warning { color: var(--dayora-muted); line-height: 1.5; margin-bottom: 0; }
    mat-dialog-actions { gap: 8px; padding: 8px 24px 20px; }
    .delete-btn { background: #b42318 !important; color: #fff !important; }
    @media (max-width: 480px) {
      mat-dialog-actions { flex-direction: column-reverse; align-items: stretch; }
      button { width: 100%; }
    }
  `],
  template: `
    <h2 mat-dialog-title class="dialog-head">
      <mat-icon aria-hidden="true">delete_forever</mat-icon>
      Delete note?
    </h2>
    <mat-dialog-content>
      <p><strong>{{ data.title }}</strong></p>
      <p class="warning">This note will be permanently deleted and cannot be recovered.</p>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button type="button" [mat-dialog-close]="false" cdkFocusInitial>Cancel</button>
      <button mat-flat-button type="button" class="delete-btn" [mat-dialog-close]="true">Delete</button>
    </mat-dialog-actions>
  `,
})
export class NoteDeleteDialogComponent {
  readonly data = inject<{ title: string }>(MAT_DIALOG_DATA);
}

@Component({
  selector: 'app-notes',
  imports: [
    FormsModule,
    MatButtonModule,
    MatButtonToggleModule,
    MatCardModule,
    MatChipsModule,
    MatDialogModule,
    MatDividerModule,
    MatFormFieldModule,
    MatIconModule,
    MatInputModule,
    MatProgressBarModule,
    MatSnackBarModule,
    MatTooltipModule,
  ],
  template: `
    <section class="workspace-feature notes-page">
      <header class="feature-heading dayora-hero" data-hero="desk">
        <div class="heading-copy">
          <p class="feature-context">
            {{ workspaceName() }} · {{ notes().length }} {{ notes().length === 1 ? 'note' : 'notes' }}
          </p>
          <div class="notes-title">
            <span class="title-badge" aria-hidden="true"><mat-icon>sticky_note_2</mat-icon></span>
            <div>
              <h1>Notes</h1>
              <p class="notes-subtitle">Capture ideas, meeting notes, and quick drafts.</p>
            </div>
          </div>
        </div>
        <button
          mat-flat-button
          type="button"
          class="new-note-cta"
          (click)="newNote()"
          [disabled]="busy() || !workspace.selectedId()"
          aria-label="New note"
        >
          <mat-icon>add</mat-icon>
          New note
        </button>
      </header>

      @if (!api.online()) {
        <div class="notes-banner offline" role="status">
          <mat-icon aria-hidden="true">wifi_off</mat-icon>
          <span>You are offline. You can read notes, and reconnect to save changes.</span>
        </div>
      }
      @if (error()) {
        <div class="notes-banner error" role="alert">
          <mat-icon aria-hidden="true">error_outline</mat-icon>
          <span>{{ error() }}</span>
          <button mat-icon-button type="button" (click)="error.set('')" aria-label="Dismiss error">
            <mat-icon>close</mat-icon>
          </button>
        </div>
      }

      <div class="notes-layout dayora-reveal" [class.mobile-editing]="!!editing()">
        <section class="feature-panel library" aria-label="Note library">
          <form class="search-form" (ngSubmit)="search()">
            <mat-form-field appearance="outline" subscriptSizing="dynamic" class="search-field">
              <mat-icon matPrefix>search</mat-icon>
              <input
                matInput
                type="search"
                name="query"
                [(ngModel)]="query"
                maxlength="240"
                placeholder="Search title or content…"
                aria-label="Search notes"
              />
              @if (query || activeQuery) {
                <button
                  matSuffix
                  mat-icon-button
                  type="button"
                  (click)="clearSearch()"
                  [disabled]="busy()"
                  matTooltip="Clear search"
                  aria-label="Clear search"
                >
                  <mat-icon>close</mat-icon>
                </button>
              }
            </mat-form-field>
          </form>

          @if (activeQuery) {
            <div class="active-filter">
              <span class="filter-chip">
                <mat-icon aria-hidden="true">filter_alt</mat-icon>
                Showing results for “{{ activeQuery }}”
              </span>
              <button mat-button type="button" (click)="clearSearch()" [disabled]="busy()">Reset</button>
            </div>
          }

          @if (loading()) {
            <mat-progress-bar mode="indeterminate" aria-label="Loading notes" />
          } @else if (!notes().length) {
            <div class="feature-empty library-empty">
              <img
                class="empty-illustration"
                [src]="!workspace.selectedId() ? assets.noWorkspace : activeQuery ? assets.emptySearch : assets.emptyLibrary"
                alt=""
                loading="lazy"
              />
              <h3>
                {{
                  !workspace.selectedId()
                    ? 'No workspace selected'
                    : activeQuery
                      ? 'No matching notes'
                      : 'No notes yet'
                }}
              </h3>
              <p>
                {{
                  !workspace.selectedId()
                    ? 'Choose a workspace from the top bar to view or create notes.'
                    : activeQuery
                      ? 'Try a different keyword or clear the current filter.'
                      : 'Keep everything organized in one place. Start with your first note.'
                }}
              </p>
              @if (activeQuery) {
                <button mat-stroked-button type="button" (click)="clearSearch()">
                  <mat-icon>close</mat-icon>Clear search
                </button>
              } @else if (workspace.selectedId()) {
                <button mat-flat-button type="button" (click)="newNote()" [disabled]="busy()">
                  <mat-icon>add</mat-icon>Create your first note
                </button>
              }
            </div>
          } @else {
            <ul class="note-list">
              @for (n of notes(); track n.id) {
                <li [class.selected]="editing()?.id === n.id">
                  <button
                    type="button"
                    class="note-item"
                    (click)="openNote(n)"
                    [disabled]="busy()"
                    [attr.aria-pressed]="editing()?.id === n.id"
                  >
                    <div class="note-item-top">
                      <span class="note-item-title">{{ n.title }}</span>
                      <span class="format-pill" [class.markdown]="n.bodyFormat === 'MARKDOWN'">
                        {{ n.bodyFormat === 'MARKDOWN' ? 'MD' : 'Text' }}
                      </span>
                    </div>
                    <p class="note-item-snippet">{{ snippet(n) }}</p>
                    @if (n.updatedAt || n.createdAt) {
                      <span class="note-item-date">{{ formatDate(n.updatedAt || n.createdAt) }}</span>
                    }
                  </button>
                  <button
                    mat-icon-button
                    type="button"
                    class="note-delete"
                    (click)="remove(n)"
                    [disabled]="busy()"
                    matTooltip="Delete note"
                    [attr.aria-label]="'Delete ' + n.title"
                  >
                    <mat-icon>delete_outline</mat-icon>
                  </button>
                </li>
              }
            </ul>
          }
        </section>

        <section class="feature-panel editor" aria-label="Note editor">
          @if (editing(); as note) {
            <div class="editor-toolbar">
              <div class="editor-meta">
                <button
                  mat-icon-button
                  type="button"
                  class="mobile-back"
                  (click)="cancel()"
                  [disabled]="busy()"
                  aria-label="Back to note list"
                  matTooltip="Back to list"
                >
                  <mat-icon>arrow_back</mat-icon>
                </button>
                <span class="editor-badge" aria-hidden="true">
                  <mat-icon>{{ viewMode() ? 'description' : note.id ? 'edit_note' : 'note_add' }}</mat-icon>
                </span>
                <div class="editor-heading-meta">
                  <strong>{{ viewMode() ? 'Viewing note' : note.id ? 'Editing note' : 'New note' }}</strong>
                  @if (!viewMode()) {
                    @if (autosaving() || busy()) {
                      <span class="saving-pill">Saving…</span>
                    } @else if (hasUnsavedChanges()) {
                      <span class="unsaved-pill">Unsaved changes</span>
                    } @else if (note.id) {
                      <span class="saved-pill">Saved</span>
                    }
                  } @else {
                    <span class="saved-pill">{{ note.bodyFormat === 'MARKDOWN' ? 'Markdown' : 'Plain text' }}</span>
                  }
                </div>
              </div>

              <div class="editor-tools">
                @if (viewMode()) {
                  <button
                    mat-flat-button
                    type="button"
                    (click)="startEdit()"
                    [disabled]="busy()"
                  >
                    <mat-icon>edit</mat-icon>
                    Edit
                  </button>
                  <button
                    mat-icon-button
                    type="button"
                    (click)="remove(note)"
                    [disabled]="busy()"
                    matTooltip="Delete note"
                    [attr.aria-label]="'Delete ' + note.title"
                  >
                    <mat-icon>delete_outline</mat-icon>
                  </button>
                } @else {
                  <mat-button-toggle-group
                    name="bodyFormat"
                    [(ngModel)]="draft.bodyFormat"
                    (ngModelChange)="scheduleAutosave()"
                    [disabled]="busy()"
                    aria-label="Note format"
                  >
                    <mat-button-toggle value="PLAIN_TEXT" matTooltip="Plain text">
                      <mat-icon>notes</mat-icon>
                      <span class="toggle-label">Text</span>
                    </mat-button-toggle>
                    <mat-button-toggle value="MARKDOWN" matTooltip="Markdown">
                      <mat-icon>code</mat-icon>
                      <span class="toggle-label">Markdown</span>
                    </mat-button-toggle>
                  </mat-button-toggle-group>

                  @if (draft.bodyFormat === 'MARKDOWN') {
                    <button
                      mat-stroked-button
                      type="button"
                      (click)="previewOpen.set(!previewOpen())"
                      [class.active-tool]="previewOpen()"
                      [attr.aria-label]="previewOpen() ? 'Edit' : 'Markdown preview'"
                    >
                      <mat-icon>{{ previewOpen() ? 'edit' : 'visibility' }}</mat-icon>
                      <span>{{ previewOpen() ? 'Edit' : 'Preview' }}</span>
                    </button>
                  }
                }
              </div>
            </div>

            <mat-divider class="editor-divider" />

            @if (viewMode()) {
              <article class="note-view">
                <h2 class="note-view-title">{{ note.title }}</h2>
                @if (note.createdAt || note.updatedAt) {
                  <div class="note-timestamps">
                    @if (note.createdAt) {
                      <span><mat-icon aria-hidden="true">schedule</mat-icon>Created {{ formatDate(note.createdAt) }}</span>
                    }
                    @if (note.updatedAt) {
                      <span><mat-icon aria-hidden="true">update</mat-icon>Updated {{ formatDate(note.updatedAt) }}</span>
                    }
                  </div>
                }
                @if (note.bodyFormat === 'MARKDOWN') {
                  <div class="markdown-preview" [innerHTML]="renderMarkdown(note.body)"></div>
                } @else {
                  <div class="note-read-body">{{ note.body || 'Empty note' }}</div>
                }
              </article>
            } @else {
              @if (note.workspaceId !== workspace.selectedId()) {
                <p class="notes-status" role="status">
                  <mat-icon>swap_horiz</mat-icon>
                  Switch back to the note's original workspace to save changes.
                </p>
              }

              @if (note.id && (note.createdAt || note.updatedAt)) {
                <div class="note-timestamps">
                  @if (note.createdAt) {
                    <span><mat-icon aria-hidden="true">schedule</mat-icon>Created {{ formatDate(note.createdAt) }}</span>
                  }
                  @if (note.updatedAt) {
                    <span><mat-icon aria-hidden="true">update</mat-icon>Updated {{ formatDate(note.updatedAt) }}</span>
                  }
                </div>
              }

              <form class="dayora-form-stack editor-form" (submit)="save($event)">
                <mat-form-field appearance="outline" subscriptSizing="dynamic">
                  <mat-label>Title</mat-label>
                  <mat-icon matPrefix>title</mat-icon>
                  <input
                    #noteTitle
                    matInput
                    name="title"
                    [(ngModel)]="draft.title"
                    (ngModelChange)="scheduleAutosave()"
                    maxlength="240"
                    required
                    placeholder="Give your note a clear title…"
                    aria-label="Title"
                    [disabled]="busy()"
                  />
                  <mat-hint align="end">{{ draft.title.length }}/240</mat-hint>
                </mat-form-field>

                @if (draft.bodyFormat === 'MARKDOWN' && previewOpen()) {
                  <div class="markdown-preview" [innerHTML]="preview()"></div>
                } @else {
                  <mat-form-field appearance="outline" subscriptSizing="dynamic">
                    <mat-label>Content</mat-label>
                    <textarea
                      matInput
                      name="body"
                      rows="11"
                      [(ngModel)]="draft.body"
                      (ngModelChange)="scheduleAutosave()"
                      [placeholder]="
                        draft.bodyFormat === 'MARKDOWN'
                          ? 'Write using Markdown (**bold**, # headings, - lists)…'
                          : 'Write your note…'
                      "
                      aria-label="Body"
                      [disabled]="busy()"
                    ></textarea>
                  </mat-form-field>
                }

                <div class="note-actions">
                  <button
                    mat-stroked-button
                    type="button"
                    (click)="cancel()"
                    [disabled]="busy()"
                    aria-label="Cancel"
                  >
                    <mat-icon>close</mat-icon>
                    Cancel
                  </button>
                  <button
                    mat-flat-button
                    type="submit"
                    [disabled]="
                      busy() ||
                      conflict() ||
                      note.workspaceId !== workspace.selectedId() ||
                      !api.online()
                    "
                    aria-label="Save"
                  >
                    <mat-icon>save</mat-icon>
                    {{ busy() ? 'Saving…' : 'Save note' }}
                  </button>
                </div>
              </form>
            }
          } @else {
            <div class="feature-empty editor-empty">
              <img class="empty-illustration large" [src]="assets.emptyEditor" alt="" loading="lazy" />
              <h2>Ready when you are</h2>
              <p>Select a note from the list to view or edit it, or start a new draft.</p>
              <button
                mat-flat-button
                type="button"
                (click)="newNote()"
                [disabled]="busy() || !workspace.selectedId()"
              >
                <mat-icon>add</mat-icon>Create new note
              </button>
            </div>
          }

          @if (conflict(); as latest) {
            <mat-card class="conflict-box" appearance="outlined" aria-label="Revision conflict">
              <div class="conflict-head">
                <mat-icon>warning_amber</mat-icon>
                <div>
                  <strong>Revision conflict: {{ latest.title }}</strong>
                  <p>Someone else updated this note. Compare the latest version before saving.</p>
                </div>
              </div>
              <pre>{{ latest.body || '(Empty note)' }}</pre>
              <div class="note-actions">
                <button mat-stroked-button type="button" (click)="useLatest()">
                  <mat-icon>history</mat-icon>Use latest version
                </button>
                <button mat-flat-button type="button" (click)="rebase()">
                  <mat-icon>edit</mat-icon>Keep my draft
                </button>
              </div>
            </mat-card>
          }
        </section>
      </div>
    </section>
  `,
  styles: [`
    .heading-copy { min-width: 0; }
    .notes-title { display: flex; align-items: center; gap: 14px; }
    .title-badge {
      display: grid;
      place-items: center;
      width: 48px;
      height: 48px;
      border-radius: 15px;
      color: #fff;
      background: linear-gradient(145deg, var(--dayora-primary), var(--dayora-primary-dark));
      box-shadow: 0 10px 24px color-mix(in srgb, var(--dayora-primary) 28%, transparent);
      flex-shrink: 0;
    }
    .title-badge mat-icon { width: 24px; height: 24px; font-size: 24px; }
    .notes-subtitle { margin: 4px 0 0; color: var(--dayora-muted); font-size: .92rem; }
    .new-note-cta { min-height: 44px; padding-inline: 20px; border-radius: 13px; }

    .notes-banner {
      display: flex;
      align-items: center;
      gap: 10px;
      margin: 0 0 16px;
      padding: 10px 14px;
      border-radius: 14px;
      border: 1px solid var(--feature-border);
      background: var(--dayora-glass-strong);
      font-size: .9rem;
    }
    .notes-banner.error { border-color: color-mix(in srgb, #b42318 35%, transparent); color: #b42318; }
    .notes-banner.offline { color: var(--dayora-muted); }
    .notes-banner span { flex: 1; }

    .notes-layout {
      display: grid;
      grid-template-columns: minmax(270px, 320px) minmax(0, 1fr);
      gap: 20px;
      align-items: start;
    }

    .library { display: grid; gap: 12px; }
    .search-form, .search-field { width: 100%; }

    .active-filter {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 8px;
      padding: 4px 8px;
      border-radius: 10px;
      background: color-mix(in srgb, var(--dayora-primary) 10%, transparent);
      font-size: .8rem;
      color: var(--dayora-text);
    }
    .filter-chip { display: inline-flex; align-items: center; gap: 6px; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .filter-chip mat-icon { width: 16px; height: 16px; font-size: 16px; color: var(--dayora-primary); }

    .note-list { display: grid; gap: 8px; list-style: none; margin: 0; padding: 0; max-height: 62vh; overflow-y: auto; }
    .note-list li {
      display: flex;
      align-items: stretch;
      gap: 4px;
      border-radius: 14px;
      border: 1px solid var(--feature-border);
      background: color-mix(in srgb, var(--dayora-surface) 65%, transparent);
      transition: background .15s, border-color .15s, transform .15s, box-shadow .15s;
    }
    .note-list li:hover {
      background: var(--dayora-hover);
      border-color: color-mix(in srgb, var(--dayora-primary) 35%, transparent);
    }
    .note-list li.selected {
      border-color: var(--dayora-primary);
      background: color-mix(in srgb, var(--dayora-primary) 10%, var(--dayora-glass-strong));
      box-shadow: 0 8px 20px color-mix(in srgb, var(--dayora-primary) 14%, transparent);
    }

    .note-item {
      flex: 1;
      min-width: 0;
      display: grid;
      gap: 5px;
      padding: 11px 12px;
      border: 0;
      background: transparent;
      color: inherit;
      text-align: left;
      cursor: pointer;
    }
    .note-item:disabled { cursor: not-allowed; opacity: .6; }
    .note-item-top { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
    .note-item-title {
      font-weight: 650;
      font-size: .92rem;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }
    .format-pill {
      flex-shrink: 0;
      padding: 2px 7px;
      border-radius: 999px;
      font-size: .68rem;
      font-weight: 700;
      letter-spacing: .03em;
      text-transform: uppercase;
      color: var(--dayora-muted);
      background: color-mix(in srgb, var(--dayora-muted) 12%, transparent);
    }
    .format-pill.markdown {
      color: var(--dayora-primary-dark);
      background: color-mix(in srgb, var(--dayora-primary) 15%, transparent);
    }
    .note-item-snippet {
      margin: 0;
      color: var(--dayora-muted);
      font-size: .8rem;
      line-height: 1.35;
      display: -webkit-box;
      -webkit-line-clamp: 2;
      -webkit-box-orient: vertical;
      overflow: hidden;
    }
    .note-item-date {
      font-size: .72rem;
      color: var(--dayora-muted);
      opacity: .85;
    }
    .note-delete { align-self: center; margin-right: 4px; opacity: .65; }
    .note-list li:hover .note-delete,
    .note-list li.selected .note-delete { opacity: 1; }

    .editor { display: grid; gap: 14px; }
    .editor-toolbar {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      justify-content: space-between;
      gap: 10px;
    }
    .editor-meta { display: flex; align-items: center; gap: 10px; min-width: 0; }
    .mobile-back { display: none; }
    .editor-badge {
      display: grid;
      place-items: center;
      width: 38px;
      height: 38px;
      border-radius: 11px;
      background: color-mix(in srgb, var(--dayora-primary) 14%, transparent);
      color: var(--dayora-primary);
      flex-shrink: 0;
    }
    .editor-heading-meta { display: grid; gap: 2px; }
    .editor-heading-meta strong { font-size: .95rem; }
    .unsaved-pill, .saved-pill, .saving-pill { font-size: .74rem; font-weight: 600; }
    .saving-pill { color: var(--dayora-primary); }
    .unsaved-pill { color: #b45309; }
    .saved-pill { color: var(--dayora-muted); }

    .editor-tools { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
    .toggle-label { margin-left: 4px; }
    .active-tool {
      color: var(--dayora-primary) !important;
      background: color-mix(in srgb, var(--dayora-primary) 12%, transparent) !important;
      border-color: var(--dayora-primary) !important;
    }
    .editor-divider { opacity: .6; }
    .notes-status { display: flex; align-items: center; gap: 8px; margin: 0; font-size: .88rem; color: var(--dayora-muted); }

    .editor-form { gap: 16px; }
    .note-view { display: grid; gap: 14px; }
    .note-view-title { margin: 0; font-size: 1.4rem; line-height: 1.25; letter-spacing: -.02em; overflow-wrap: anywhere; }
    .note-timestamps {
      display: flex;
      flex-wrap: wrap;
      gap: 8px 18px;
      color: var(--dayora-muted);
      font-size: .78rem;
    }
    .note-timestamps span { display: inline-flex; align-items: center; gap: 5px; }
    .note-timestamps mat-icon { width: 15px; height: 15px; font-size: 15px; }
    .note-read-body {
      min-height: 200px;
      padding: 16px 18px;
      border: 1px solid var(--feature-border);
      border-radius: 14px;
      background: color-mix(in srgb, var(--dayora-surface) 55%, transparent);
      white-space: pre-wrap;
      line-height: 1.65;
      overflow-wrap: anywhere;
    }
    .note-actions { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px; }

    .markdown-preview { max-width: 740px; line-height: 1.65;
      min-height: 240px;
      padding: 16px 18px;
      border: 1px solid var(--feature-border);
      border-radius: 14px;
      background: color-mix(in srgb, var(--dayora-surface) 55%, transparent);
      line-height: 1.65;
      overflow-wrap: anywhere;
    }
    .markdown-preview :first-child { margin-top: 0; }
    .markdown-preview :last-child { margin-bottom: 0; }
    .markdown-preview pre, .markdown-preview code {
      background: color-mix(in srgb, var(--dayora-muted) 14%, transparent);
      border-radius: 6px;
      padding: 2px 6px;
      font-size: .88em;
    }
    .markdown-preview pre { padding: 12px; overflow-x: auto; }
    .markdown-preview blockquote {
      margin: 12px 0;
      padding: 4px 12px;
      border-left: 3px solid var(--dayora-primary);
      color: var(--dayora-muted);
    }

    .library-empty, .editor-empty {
      display: grid;
      justify-items: center;
      align-content: center;
      gap: 10px;
      padding: 28px 16px;
      text-align: center;
    }
    .editor-empty { min-height: 340px; }
    .library-empty h3, .editor-empty h2 { margin: 4px 0 0; font-size: 1.1rem; color: var(--dayora-text); }
    .library-empty p, .editor-empty p { margin: 0 0 6px; max-width: 320px; font-size: .88rem; line-height: 1.45; }
    .empty-illustration { width: 72px; height: 72px; object-fit: contain; }
    .empty-illustration.large { width: 92px; height: 92px; }

    .conflict-box {
      padding: 14px;
      border-radius: 14px;
      border-color: color-mix(in srgb, #b45309 45%, transparent);
      display: grid;
      gap: 12px;
    }
    .conflict-head { display: flex; align-items: flex-start; gap: 10px; color: #b45309; }
    .conflict-head p { margin: 4px 0 0; font-size: .85rem; color: var(--dayora-muted); }
    pre {
      margin: 0;
      padding: 10px;
      border-radius: 10px;
      background: color-mix(in srgb, var(--dayora-muted) 10%, transparent);
      white-space: pre-wrap;
      overflow-wrap: anywhere;
      font-size: .85rem;
    }

    @media (max-width: 720px) {
      .notes-layout { grid-template-columns: 1fr; }
      .notes-layout.mobile-editing .library { display: none; }
      .notes-layout:not(.mobile-editing) .editor { display: none; }
      .mobile-back { display: inline-flex; }
      .editor-empty { min-height: 220px; }
    }
  `],
})
export class NotesPage {
  readonly assets = ASSETS;
  readonly notes = signal<Note[]>([]);
  readonly editing = signal<Note | null>(null);
  readonly conflict = signal<Note | null>(null);
  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly autosaving = signal(false);
  readonly error = signal('');
  readonly previewOpen = signal(false);
  readonly viewMode = signal(false);

  draft: { title: string; body: string; bodyFormat: NoteFormat } = {
    title: '',
    body: '',
    bodyFormat: 'PLAIN_TEXT',
  };
  query = '';
  activeQuery = '';

  private readonly injector = inject(Injector);
  private readonly destroyRef = inject(DestroyRef);
  private readonly dialog = inject(MatDialog);
  private readonly snackBar = inject(MatSnackBar);
  private readonly noteTitle = viewChild<ElementRef<HTMLInputElement>>('noteTitle');
  private request = 0;
  private autosaveTimer?: ReturnType<typeof setTimeout>;

  readonly workspaceName = computed(
    () =>
      this.workspace.workspaces().find((w) => w.id === this.workspace.selectedId())?.name ||
      'Workspace',
  );

  constructor(
    public api: Api,
    public workspace: WorkspaceService,
    invalidation: InvalidationService,
  ) {
    invalidation.invalidated.pipe(takeUntilDestroyed()).subscribe(() => {
      if (!this.busy() && !this.autosaving()) void this.load(this.workspace.selectedId());
    });
    this.destroyRef.onDestroy(() => this.clearAutosave());
    effect(() => {
      const id = workspace.selectedId();
      untracked(() => {
        this.query = '';
        this.activeQuery = '';
        void this.load(id);
      });
    });
  }

  hasUnsavedChanges() {
    const n = this.editing();
    if (!n) return false;
    return (
      this.draft.title !== n.title ||
      this.draft.body !== n.body ||
      this.draft.bodyFormat !== (n.bodyFormat ?? 'PLAIN_TEXT')
    );
  }

  snippet(n: Note) {
    const clean = n.body.replace(/[#*_`>[\]()!]/g, ' ').replace(/\s+/g, ' ').trim();
    return clean || 'Empty note';
  }

  formatDate(iso?: string) {
    if (!iso) return '';
    const d = new Date(iso);
    if (Number.isNaN(d.getTime())) return '';
    return new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' }).format(d);
  }

  search() {
    this.activeQuery = this.query.trim();
    void this.load(this.workspace.selectedId());
  }

  clearSearch() {
    this.query = '';
    this.search();
  }

  preview() {
    return this.renderMarkdown(this.draft.body);
  }

  renderMarkdown(body: string) {
    return markdown.parse(body, { async: false });
  }

  async load(id: string) {
    const r = ++this.request;
    this.notes.set([]);
    this.error.set('');
    this.loading.set(!!id);
    if (!id) return;
    try {
      const notes = await firstValueFrom(this.api.notes(id, this.activeQuery));
      if (r === this.request && id === this.workspace.selectedId()) this.notes.set(notes);
    } catch {
      if (r === this.request) this.error.set('Could not load notes. Refresh to retry.');
    } finally {
      if (r === this.request) this.loading.set(false);
    }
  }

  private async discard() {
    if (!this.hasUnsavedChanges()) return true;
    return confirmWithDialog(this.dialog, {
      title: 'Discard changes',
      message: 'Discard unsaved changes?',
      confirmLabel: 'Discard',
      danger: true,
    });
  }

  private clearAutosave() {
    if (this.autosaveTimer !== undefined) {
      clearTimeout(this.autosaveTimer);
      this.autosaveTimer = undefined;
    }
  }

  scheduleAutosave() {
    this.clearAutosave();
    const n = this.editing();
    if (!n || !this.hasUnsavedChanges()) return;
    this.autosaveTimer = setTimeout(() => void this.runAutosave(), 1200);
  }

  private async runAutosave() {
    this.autosaveTimer = undefined;
    const n = this.editing();
    if (
      !n ||
      this.busy() ||
      this.autosaving() ||
      this.conflict() ||
      !this.hasUnsavedChanges() ||
      n.workspaceId !== this.workspace.selectedId() ||
      !this.api.online()
    ) {
      return;
    }
    const title = this.draft.title.trim();
    if (!title || this.draft.title.length > 240) return;

    this.autosaving.set(true);
    this.error.set('');
    const snapshot = { ...this.draft, title };
    try {
      const value = { ...n, ...snapshot };
      const saved = await firstValueFrom(
        n.id ? this.api.updateNote(value) : this.api.createNote(value),
      );
      const merged: Note = { ...value, ...saved };
      if (this.editing() === n) this.editing.set(merged);
      if (merged.workspaceId === this.workspace.selectedId()) {
        this.notes.update((list) => {
          const idx = list.findIndex((x) => x.id === merged.id);
          if (idx >= 0) return list.map((x) => (x.id === merged.id ? merged : x));
          return merged.id ? [merged, ...list] : list;
        });
      }
    } catch (err: unknown) {
      if ((err as { status?: number })?.status === 409 && n.id) {
        this.error.set('Revision conflict. Your draft has not been overwritten.');
        try {
          this.conflict.set(await firstValueFrom(this.api.note(n.id)));
        } catch {
          this.error.set('Latest note unavailable. Draft retained. Refresh the list to retry.');
        }
      }
    } finally {
      this.autosaving.set(false);
      if (this.hasUnsavedChanges() && !this.conflict()) this.scheduleAutosave();
    }
  }

  async cancel() {
    if (!(await this.discard())) return;
    this.clearAutosave();
    const n = this.editing();
    if (n?.id && !this.viewMode()) {
      this.draft = {
        title: n.title,
        body: n.body,
        bodyFormat: n.bodyFormat ?? 'PLAIN_TEXT',
      };
      this.viewMode.set(true);
      this.conflict.set(null);
      return;
    }
    this.editing.set(null);
    this.viewMode.set(false);
    this.conflict.set(null);
  }

  async newNote() {
    if (this.busy() || !this.workspace.selectedId() || !(await this.discard())) return;
    this.clearAutosave();
    this.editing.set({
      id: '',
      workspaceId: this.workspace.selectedId(),
      title: '',
      body: '',
      revision: 0,
      bodyFormat: 'PLAIN_TEXT',
    });
    this.draft = { title: '', body: '', bodyFormat: 'PLAIN_TEXT' };
    this.previewOpen.set(false);
    this.viewMode.set(false);
    this.conflict.set(null);
    this.error.set('');
    this.focusEditor();
  }

  async openNote(n: Note) {
    if (this.busy() || !(await this.discard())) return;
    this.clearAutosave();
    this.draft = {
      title: n.title,
      body: n.body,
      bodyFormat: n.bodyFormat ?? 'PLAIN_TEXT',
    };
    this.previewOpen.set(false);
    this.viewMode.set(true);
    this.editing.set(n);
    this.conflict.set(null);
    this.error.set('');
  }

  startEdit() {
    if (this.busy() || !this.editing()) return;
    this.viewMode.set(false);
    this.previewOpen.set(false);
    this.focusEditor();
  }

  edit(n: Note) {
    this.openNote(n);
    this.startEdit();
  }

  private focusEditor() {
    afterNextRender(() => this.noteTitle()?.nativeElement.focus(), { injector: this.injector });
  }

  async save(e: Event) {
    e.preventDefault();
    this.clearAutosave();
    const n = this.editing();
    if (
      this.busy() ||
      this.conflict() ||
      !n ||
      n.workspaceId !== this.workspace.selectedId() ||
      !this.api.online()
    ) {
      return;
    }
    if (!this.draft.title.trim() || this.draft.title.length > 240) {
      this.error.set('Title must be 1–240 characters.');
      return;
    }
    this.busy.set(true);
    this.error.set('');
    try {
      const value = { ...n, ...this.draft, title: this.draft.title.trim() };
      await firstValueFrom(n.id ? this.api.updateNote(value) : this.api.createNote(value));
      this.editing.set(null);
      this.snackBar.open(n.id ? 'Note updated' : 'Note created', 'OK', { duration: 2500 });
      if (n.workspaceId === this.workspace.selectedId()) await this.load(n.workspaceId);
    } catch (err: unknown) {
      if ((err as { status?: number })?.status === 409) {
        this.error.set('Revision conflict. Your draft has not been overwritten.');
        try {
          this.conflict.set(await firstValueFrom(this.api.note(n.id)));
        } catch {
          this.error.set('Latest note unavailable. Draft retained. Refresh the list to retry.');
        }
      } else {
        this.error.set('Could not save note. Draft retained; retry when connected.');
      }
    } finally {
      this.busy.set(false);
    }
  }

  async useLatest() {
    const latest = this.conflict();
    if (
      latest &&
      (await confirmWithDialog(this.dialog, {
        title: 'Use latest version',
        message: 'Discard your draft and use the latest version?',
        confirmLabel: 'Use latest',
        danger: true,
      }))
    ) {
      this.editing.set(latest);
      this.draft = {
        title: latest.title,
        body: latest.body,
        bodyFormat: latest.bodyFormat ?? 'PLAIN_TEXT',
      };
      this.conflict.set(null);
      this.error.set('');
    }
  }

  rebase() {
    const latest = this.conflict();
    if (latest) {
      this.editing.set(latest);
      this.conflict.set(null);
      this.error.set('Latest revision selected. Review your draft, then Save explicitly.');
    }
  }

  async remove(n: Note) {
    if (this.busy() || n.workspaceId !== this.workspace.selectedId() || !this.api.online()) return;
    const confirmed = await firstValueFrom(
      this.dialog
        .open(NoteDeleteDialogComponent, { data: { title: n.title } })
        .afterClosed(),
    );
    if (!confirmed) return;
    this.busy.set(true);
    this.error.set('');
    try {
      await firstValueFrom(this.api.deleteNote(n));
      if (n.workspaceId === this.workspace.selectedId()) {
        this.notes.update((v) => v.filter((x) => x.id !== n.id));
      }
      if (this.editing()?.id === n.id) {
        this.editing.set(null);
        this.conflict.set(null);
      }
      this.snackBar.open('Note deleted', 'OK', { duration: 2500 });
    } catch (err: unknown) {
      this.error.set(
        (err as { status?: number })?.status === 409
          ? 'This note changed elsewhere. Refresh the list, review it, then delete explicitly.'
          : 'Could not delete note. Refresh the list to retry.',
      );
    } finally {
      this.busy.set(false);
    }
  }
}
