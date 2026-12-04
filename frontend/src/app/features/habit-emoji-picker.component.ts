import { HttpClient } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatPaginatorModule } from '@angular/material/paginator';
import { MatSelectModule } from '@angular/material/select';

type Emoji = [symbol: string, name: string, group: number, keywords: string];

@Component({
  imports: [
    MatButtonModule, MatDialogModule, MatFormFieldModule, MatInputModule, MatPaginatorModule, MatSelectModule,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h2 mat-dialog-title>Choose an emoji</h2>
    <mat-dialog-content>
      <div class="picker-filters">
        <mat-form-field appearance="outline" subscriptSizing="dynamic">
          <mat-label>Search emoji</mat-label>
          <input matInput #search cdkFocusInitial type="search" (input)="setSearch(search.value)">
        </mat-form-field>
        <mat-form-field appearance="outline" subscriptSizing="dynamic">
          <mat-label>Category</mat-label>
          <mat-select [value]="group()" (selectionChange)="setGroup($event.value)">
            <mat-option [value]="null">All categories</mat-option>
            @for (category of categories; track category.id) {
              <mat-option [value]="category.id">{{ category.label }}</mat-option>
            }
          </mat-select>
        </mat-form-field>
      </div>
      @if (loading()) {
        <p role="status">Loading emoji…</p>
      } @else if (failed()) {
        <p role="alert">Emoji could not be loaded.</p>
        <button mat-button type="button" (click)="load()">Retry</button>
      } @else if (!results().length) {
        <p role="status">No emoji match your search.</p>
      } @else {
        <div class="emoji-grid" role="group" aria-label="Emoji results">
          @for (emoji of visible(); track emoji[0]) {
            <button mat-icon-button type="button" [mat-dialog-close]="emoji[0]"
              [aria-label]="emoji[1]" [attr.aria-pressed]="emoji[0] === selected" [title]="emoji[1]">
              <span aria-hidden="true">{{ emoji[0] }}</span>
            </button>
          }
        </div>
        @if (results().length > pageSize) {
          <mat-paginator aria-label="Emoji results pages" [length]="results().length" [pageSize]="pageSize"
            [pageIndex]="page()" [hidePageSize]="true" (page)="page.set($event.pageIndex)" />
        }
      }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button type="button" [mat-dialog-close]="''">Use default icon</button>
      <button mat-button type="button" mat-dialog-close>Cancel</button>
    </mat-dialog-actions>
  `,
  styles: [`
    .picker-filters {
      display: grid;
      grid-template-columns: minmax(0, 2fr) minmax(0, 1fr);
      gap: 12px;
      margin: 10px 0 16px;
    }
    .emoji-grid {
      display: grid;
      grid-template-columns: repeat(auto-fill, minmax(42px, 1fr));
      justify-items: center;
      gap: 4px;
    }
    .emoji-grid button {
      font: 1.5rem 'Apple Color Emoji', 'Segoe UI Emoji', 'Noto Color Emoji', sans-serif;
      border-radius: 12px;
    }
    .emoji-grid button[aria-pressed='true'] { background: var(--dayora-hover); }
    @media (max-width: 440px) {
      .picker-filters { grid-template-columns: 1fr; }
    }
  `],
})
export class HabitEmojiPicker {
  readonly selected = inject<string>(MAT_DIALOG_DATA);
  private readonly http = inject(HttpClient);
  private readonly destroyRef = inject(DestroyRef);
  private readonly catalog = signal<Emoji[]>([]);
  private readonly query = signal('');
  readonly group = signal<number | null>(null);
  readonly page = signal(0);
  readonly pageSize = 56;
  readonly loading = signal(false);
  readonly failed = signal(false);
  readonly categories = [
    { id: 0, label: 'Smileys & emotion' }, { id: 1, label: 'People & body' },
    { id: 3, label: 'Animals & nature' }, { id: 4, label: 'Food & drink' },
    { id: 5, label: 'Travel & places' }, { id: 6, label: 'Activities' },
    { id: 7, label: 'Objects' }, { id: 8, label: 'Symbols' }, { id: 9, label: 'Flags' },
  ];

  readonly results = computed(() => {
    const group = this.group();
    const terms = this.query().toLowerCase().trim().split(/\s+/).filter(Boolean);
    return this.catalog().filter(([symbol, name, category, tags]) => {
      if (group !== null && group !== category) return false;
      const text = `${symbol} ${name} ${tags}`.toLowerCase();
      return terms.every(term => text.includes(term));
    });
  });
  readonly visible = computed(() => this.results().slice(this.page() * this.pageSize, (this.page() + 1) * this.pageSize));

  constructor() {
    this.load();
  }

  load() {
    this.loading.set(true);
    this.failed.set(false);
    this.http.get<Emoji[]>('/emoji/catalog-17.json').pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: catalog => {
        this.catalog.set(catalog);
        this.loading.set(false);
      },
      error: () => {
        this.failed.set(true);
        this.loading.set(false);
      },
    });
  }

  setSearch(query: string) {
    this.query.set(query);
    this.page.set(0);
  }

  setGroup(group: number | null) {
    this.group.set(group);
    this.page.set(0);
  }
}
