import { Component, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialog, MatDialogModule } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';

export interface SessionConfirmation {
  title: string;
  description: string;
  confirm: string;
  cancel: string;
  icon: string;
  transition?: { from: string; to: string };
}

@Component({
  imports: [MatButtonModule, MatDialogModule, MatIconModule],
  template: `
    <header class="session-hero">
      <div class="hero-media" aria-hidden="true">
        @if (animate) {
          <video autoplay [muted]="true" playsinline preload="metadata" poster="/images/session-hourglass.jpg" tabindex="-1">
            <source src="/images/session-hourglass.mp4" type="video/mp4" />
          </video>
        }
      </div>
      <div class="hero-copy">
        <span class="hero-icon"><mat-icon aria-hidden="true">{{ data.icon }}</mat-icon></span>
        <h2 mat-dialog-title>{{ data.title }}</h2>
      </div>
    </header>

    <mat-dialog-content>
      @if (data.transition; as transition) {
        <div class="transition">
          <div><span>Current session</span><strong>{{ transition.from }}</strong></div>
          <mat-icon aria-hidden="true">arrow_forward</mat-icon>
          <div><span>Next session</span><strong>{{ transition.to }}</strong></div>
        </div>
      }
      <p id="session-confirmation-description">{{ data.description }}</p>
    </mat-dialog-content>

    <mat-dialog-actions align="end">
      <button mat-stroked-button type="button" mat-dialog-close cdkFocusInitial>{{ data.cancel }}</button>
      <button mat-flat-button type="button" [mat-dialog-close]="true"><mat-icon aria-hidden="true">{{ data.icon }}</mat-icon>{{ data.confirm }}</button>
    </mat-dialog-actions>
  `,
  styles: [`
    :host { display: block; background: var(--dayora-solid); color: var(--dayora-text); }

    .session-hero {
      position: relative;
      isolation: isolate;
      display: grid;
      align-items: end;
      min-height: 154px;
      overflow: hidden;
      color: #fff;
      background: #241b43;
    }
    .hero-media {
      position: absolute;
      inset: 0 0 0 36%;
      background: #3b265e url('/images/session-hourglass.jpg') center / cover no-repeat;
      mask-image: linear-gradient(90deg, transparent, #000 27%);
    }
    .hero-media video { display: block; width: 100%; height: 100%; object-fit: cover; }
    .session-hero::after {
      content: '';
      position: absolute;
      z-index: 0;
      inset: 0;
      background: linear-gradient(100deg, #261c47 24%, #261c47f5 39%, #261c4799 60%, #261c471b 100%);
    }
    .hero-copy {
      z-index: 1;
      display: grid;
      justify-items: start;
      gap: 9px;
      padding: 22px 26px;
      animation: enter-title 240ms ease-out both;
    }
    .hero-icon {
      display: grid;
      place-items: center;
      width: 36px;
      height: 36px;
      border: 1px solid #fff4;
      border-radius: 12px;
      background: #fff2;
      color: #f2ebff;
    }
    .hero-copy h2 {
      max-width: 76%;
      margin: 0;
      padding: 0;
      color: inherit;
      font-size: clamp(1.45rem, 5vw, 1.85rem);
      font-weight: 700;
      line-height: 1.16;
      letter-spacing: -.032em;
    }
    .hero-copy h2::before { display: none; }
    :host mat-dialog-content { padding: 22px 26px 12px; }
    mat-dialog-content p { margin: 0; color: var(--dayora-muted); line-height: 1.55; }
    .transition {
      display: grid;
      grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr);
      align-items: center;
      gap: 10px;
      padding: 12px;
      margin-bottom: 14px;
      border: 1px solid color-mix(in srgb, var(--dayora-primary) 18%, transparent);
      border-radius: 15px;
      background: color-mix(in srgb, var(--dayora-primary) 7%, var(--dayora-solid));
      animation: enter-title 240ms 70ms ease-out both;
    }
    .transition div { display: grid; gap: 2px; }
    .transition span { color: var(--dayora-muted); font-size: .72rem; }
    .transition strong { color: var(--dayora-text); font-size: .88rem; overflow-wrap: anywhere; }
    .transition mat-icon { color: var(--dayora-primary-dark); }
    :host mat-dialog-actions { gap: 8px; padding: 8px 26px 22px; }
    mat-dialog-actions button { min-height: 44px; }
    mat-dialog-actions button + button { margin-left: 0; }

    @keyframes enter-title {
      from { opacity: 0; transform: translateY(8px); }
      to { opacity: 1; transform: translateY(0); }
    }
    @media (max-width: 420px) {
      .session-hero { min-height: 137px; }
      .hero-copy { padding: 18px; }
      :host mat-dialog-content { padding: 18px 18px 10px; }
      :host mat-dialog-actions { padding: 8px 18px 18px; }
    }
    @media (max-width: 340px) {
      mat-dialog-actions button { width: 100%; }
    }
    @media (prefers-reduced-motion: reduce) {
      .hero-copy, .transition { animation: none; }
      .hero-media video { display: none; }
    }
  `],
})
export class SessionConfirmationDialog {
  readonly data = inject<SessionConfirmation>(MAT_DIALOG_DATA);
  readonly animate = !window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;

  static open(dialog: MatDialog, data: SessionConfirmation) {
    return dialog.open<SessionConfirmationDialog, SessionConfirmation, boolean>(SessionConfirmationDialog, {
      data,
      role: 'alertdialog',
      ariaDescribedBy: 'session-confirmation-description',
      width: '460px',
      maxWidth: 'calc(100vw - 32px)',
      maxHeight: 'calc(100dvh - 32px)',
    });
  }
}
