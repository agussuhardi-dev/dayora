import { HttpErrorResponse } from '@angular/common/http';
import { Component, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MatButtonModule } from '@angular/material/button';
import { MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { EMPTY, catchError, exhaustMap, firstValueFrom, timer } from 'rxjs';
import { AndroidSignInStatus, Api } from '../api';

@Component({
  imports: [MatButtonModule, MatDialogModule],
  template: `
    <h2 mat-dialog-title>Sign in on Android</h2>
    <mat-dialog-content>
      @if (error()) {
        <p role="alert">{{ error() }}</p>
      } @else if (status()?.approved) {
        <p role="status">Approved. Finishing sign-in on Android…</p>
      } @else if (status()?.confirmation; as confirmation) {
        <p>Check that this code matches the one shown on {{ status()?.deviceName }}.</p>
        <strong class="confirmation">{{ confirmation }}</strong>
      } @else if (image()) {
        <p>Open Dayora on Android, choose Scan QR, and point your phone at this code.</p>
        <img [src]="image()" width="240" height="240" alt="Dayora Android sign-in QR code">
        <p>The code expires after three minutes.</p>
      } @else {
        <p role="status">Generating QR code…</p>
      }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button mat-dialog-close>{{ error() ? 'Close' : 'Cancel' }}</button>
      @if (!error() && status()?.confirmation && !status()?.approved) {
        <button mat-flat-button type="button" (click)="approve()" [disabled]="approving()">Approve sign-in</button>
      }
    </mat-dialog-actions>
  `,
  styles: [`
    img { display: block; max-width: 100%; height: auto; margin-inline: auto; }
    .confirmation { display: block; font-size: 1.8rem; text-align: center; letter-spacing: .2em; }
  `],
})
export class AndroidSignInDialog {
  private readonly api = inject(Api);
  private readonly destroy = inject(DestroyRef);
  private readonly dialog = inject(MatDialogRef<AndroidSignInDialog, boolean>);
  protected readonly image = signal('');
  protected readonly status = signal<AndroidSignInStatus | null>(null);
  protected readonly error = signal('');
  protected readonly approving = signal(false);
  private id = '';
  private completed = false;

  constructor() {
    this.destroy.onDestroy(() => {
      if (this.id && !this.completed) this.cancel(this.id);
    });
    void this.start();
  }

  private async start() {
    try {
      const { default: qr } = await import('qrcode');
      if (this.destroy.destroyed) return;
      const { id, challenge } = await firstValueFrom(this.api.createAndroidSignIn());
      if (this.destroy.destroyed) {
        this.cancel(id);
        return;
      }
      this.id = id;
      const payload = new URL('/android-sign-in', location.origin);
      payload.hash = challenge;
      const image = await qr.toDataURL(payload.href, { width: 240 });
      if (this.destroy.destroyed) return;
      this.image.set(image);
      timer(0, 2000).pipe(
        exhaustMap(() => this.api.androidSignInStatus(id)),
        catchError((error: HttpErrorResponse) => {
          this.error.set(error.status === 404 ? 'This QR code expired or was replaced. Open a new code.' : 'Could not check sign-in. Open a new code.');
          return EMPTY;
        }),
        takeUntilDestroyed(this.destroy),
      ).subscribe(status => {
        this.status.set(status);
        if (status.completed) {
          this.completed = true;
          this.dialog.close(true);
        }
      });
    } catch (error) {
      if (this.destroy.destroyed) return;
      if (error instanceof HttpErrorResponse) {
        this.error.set(error.status === 401 || error.status === 403
          ? 'Your web session could not authorize a QR code. Sign in again and retry.'
          : 'The server could not create a sign-in code. Try again.');
      } else {
        this.error.set('The browser could not display the QR code. Reload Dayora and try again.');
      }
    }
  }

  protected async approve() {
    const confirmation = this.status()?.confirmation;
    if (!this.id || !confirmation || this.approving()) return;
    this.approving.set(true);
    try {
      await firstValueFrom(this.api.approveAndroidSignIn(this.id, confirmation));
      this.status.update(status => status ? { ...status, approved: true } : status);
    } catch {
      this.error.set('Could not approve sign-in. Open a new code.');
    } finally {
      this.approving.set(false);
    }
  }

  private cancel(id: string) {
    this.api.cancelAndroidSignIn(id).subscribe({ error: () => {} });
  }
}
