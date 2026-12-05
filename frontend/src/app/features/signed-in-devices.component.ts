import { DatePipe } from '@angular/common';
import { Component, TemplateRef, computed, inject, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatChipsModule } from '@angular/material/chips';
import { MatDialog, MatDialogModule } from '@angular/material/dialog';
import { MatIconModule } from '@angular/material/icon';
import { firstValueFrom } from 'rxjs';
import { Api, SignedInDevice } from '../api';
import { AndroidSignInDialog } from './android-sign-in-dialog.component';

@Component({
  selector: 'app-signed-in-devices',
  imports: [DatePipe, MatButtonModule, MatChipsModule, MatDialogModule, MatIconModule],
  template: `
    <section aria-labelledby="signed-in-title">
      <header>
        <mat-icon aria-hidden="true">devices</mat-icon>
        <h2 id="signed-in-title">Signed-in devices</h2>
        <button mat-icon-button type="button" aria-label="Refresh signed-in devices" [disabled]="loading() || busy()" (click)="load()">
          <mat-icon>refresh</mat-icon>
        </button>
      </header>
      @if (canPairAndroid) {
        <button mat-stroked-button type="button" class="add-device" (click)="addAndroid()">Add Android device</button>
      }
      @if (loading()) { <p role="status">Loading devices…</p> }
      @if (error()) { <p role="alert" class="error">{{ error() }}</p> }
      @if (devices().length) {
        <ul>
          @for (device of devices(); track device.id) {
            <li>
              <div>
                <strong>{{ device.name }}</strong>
                <span>Signed in {{ device.signedInAt | date:'medium' }}</span>
                <span>Last active {{ device.lastActivityAt | date:'medium' }}</span>
              </div>
              @if (device.current) {
                <mat-chip>This device</mat-chip>
              } @else {
                <button mat-stroked-button type="button" [attr.aria-label]="'Sign out ' + device.name" [disabled]="loading() || busy()"
                  (click)="confirm(confirmation, device)">Sign out</button>
              }
            </li>
          }
        </ul>
        @if (hasOthers()) {
          <button mat-stroked-button type="button" class="sign-out-others" [disabled]="loading() || busy()"
            (click)="confirm(confirmation, null)">Sign out all other devices</button>
        }
      }
      @if (feedback()) { <p role="status">{{ feedback() }}</p> }
    </section>

    <ng-template #confirmation let-device>
      <h2 mat-dialog-title>{{ device ? 'Sign out this device?' : 'Sign out all other devices?' }}</h2>
      <mat-dialog-content>
        {{ device ? device.name + ' will need to sign in again.' : 'Your other devices will need to sign in again.' }}
      </mat-dialog-content>
      <mat-dialog-actions align="end">
        <button mat-button mat-dialog-close cdkFocusInitial>Cancel</button>
        <button mat-flat-button [mat-dialog-close]="true">Sign out</button>
      </mat-dialog-actions>
    </ng-template>
  `,
  styles: [`
    section { padding: 20px; border: 1px solid var(--dayora-glass-border); border-radius: 24px; background: var(--dayora-glass); }
    header { display: flex; align-items: center; gap: 14px; }
    header > mat-icon { color: var(--dayora-primary-dark); }
    h2 { margin: 0; flex: 1; font-size: 1.15rem; }
    ul { list-style: none; margin: 12px 0 0; padding: 0; }
    li { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 14px 0; border-top: 1px solid var(--dayora-glass-border); }
    li > div { min-width: 0; display: grid; gap: 4px; overflow-wrap: anywhere; }
    li > :is(button, mat-chip) { flex: none; }
    li span, p { font-size: .85rem; color: var(--dayora-muted); }
    p { margin: 12px 0 0; }
    .error, .sign-out-others { color: var(--mat-sys-error); }
    .sign-out-others, .add-device { margin-top: 8px; }
  `],
})
export class SignedInDevicesComponent {
  private readonly api = inject(Api);
  private readonly dialog = inject(MatDialog);
  readonly canPairAndroid = location.protocol === 'https:';
  readonly devices = signal<SignedInDevice[]>([]);
  readonly hasOthers = computed(() => this.devices().some(device => !device.current));
  readonly loading = signal(false);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly feedback = signal('');

  constructor() { void this.load(); }

  async addAndroid() {
    const completed = await firstValueFrom(this.dialog.open(AndroidSignInDialog).afterClosed());
    if (completed) {
      this.feedback.set('Android device signed in.');
      await this.load();
    }
  }

  async load() {
    this.loading.set(true);
    this.error.set('');
    try { this.devices.set(await firstValueFrom(this.api.signedInDevices())); }
    catch { this.error.set('Could not load signed-in devices. Refresh to try again.'); }
    finally { this.loading.set(false); }
  }

  async confirm(template: TemplateRef<unknown>, device: SignedInDevice | null) {
    const confirmed = await firstValueFrom(this.dialog.open(template, {data: device}).afterClosed());
    if (!confirmed || this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.feedback.set('');
    try {
      if (device) {
        await firstValueFrom(this.api.signOutDevice(device.id));
        this.devices.update(items => items.filter(item => item.id !== device.id));
        this.feedback.set(`${device.name} signed out.`);
      } else {
        const {count} = await firstValueFrom(this.api.signOutOtherDevices());
        this.devices.update(items => items.filter(item => item.current));
        this.feedback.set(count === 1 ? '1 other device signed out.' : `${count} other devices signed out.`);
      }
      await this.load();
    } catch { this.error.set('Could not confirm sign-out. Refresh the list and try again.'); }
    finally { this.busy.set(false); }
  }
}
