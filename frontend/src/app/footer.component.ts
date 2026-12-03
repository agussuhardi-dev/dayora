import { Component } from '@angular/core';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';

@Component({
  standalone: true,
  selector: 'app-footer',
  imports: [RouterLink, MatButtonModule, MatIconModule],
  template: `
    <footer class="app-footer" aria-label="Footer">
      <div class="footer-brand">
        <span class="footer-mark" aria-hidden="true">✳</span>
        <span>Dayora</span>
        <span class="footer-dot" aria-hidden="true">·</span>
        <span class="footer-copy">© {{ year }}</span>
      </div>
      <nav class="footer-links" aria-label="Footer navigation">
        <a routerLink="/today">Today</a>
        <a routerLink="/tasks">Tasks</a>
        <a routerLink="/notes">Notes</a>
        <a routerLink="/settings">Settings</a>
        <button mat-button type="button" class="top-btn" (click)="scrollToTop()" aria-label="Back to top">
          <mat-icon>arrow_upward</mat-icon>
          Top
        </button>
      </nav>
    </footer>
  `,
  styles: [`
    :host { display: block; margin-top: auto; padding-top: 24px; }
    .app-footer {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      justify-content: space-between;
      gap: 12px 20px;
      padding: 14px 18px;
      border-top: 1px solid var(--dayora-glass-border);
      color: var(--dayora-muted);
      font-size: .8rem;
    }
    .footer-brand { display: inline-flex; align-items: center; gap: 8px; font-weight: 600; }
    .footer-mark {
      display: inline-grid;
      place-items: center;
      width: 22px;
      height: 22px;
      border-radius: 7px;
      color: #fff;
      font-size: .75rem;
      background: linear-gradient(145deg, var(--dayora-primary), var(--dayora-primary-dark));
    }
    .footer-dot { opacity: .6; }
    .footer-links { display: flex; flex-wrap: wrap; align-items: center; gap: 16px; }
    .footer-links a { color: var(--dayora-muted); text-decoration: none; font-weight: 500; transition: color .15s; }
    .footer-links a:hover { color: var(--dayora-link); }
    .top-btn { min-width: 0; padding: 0 8px; height: 30px; font-size: .78rem; color: var(--dayora-muted); }
    .top-btn mat-icon { width: 16px; height: 16px; font-size: 16px; margin-right: 2px; }
    @media (max-width: 600px) {
      .app-footer { justify-content: center; text-align: center; }
    }
  `],
})
export class FooterComponent {
  readonly year = new Date().getFullYear();

  scrollToTop() {
    window.scrollTo({ top: 0, behavior: 'smooth' });
  }
}
