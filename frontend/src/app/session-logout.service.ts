import { HttpErrorResponse } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { Api } from './api';
import { LocalStore } from './local-store';
import { PushService } from './push.service';

@Injectable({providedIn: 'root'})
export class SessionLogoutService {
  private readonly api = inject(Api);
  private readonly push = inject(PushService);
  private readonly store = inject(LocalStore);
  private readonly router = inject(Router);
  readonly pending = signal(false);
  readonly error = signal('');

  async signOut() {
    if (this.pending()) return;
    this.pending.set(true);
    this.error.set('');
    try {
      await this.push.unregister().catch(() => {});
      try { await firstValueFrom(this.api.logout()); }
      catch (error) {
        if (!(error instanceof HttpErrorResponse) || error.status !== 401) throw error;
      }
      this.store.setOwner(null);
      this.api.csrf.set(null);
      await this.router.navigateByUrl('/login', {replaceUrl: true});
    } catch {
      this.error.set('Could not confirm sign-out. Check your connection and try again.');
      if (typeof Notification !== 'undefined' && Notification.permission === 'granted') void this.push.start();
    } finally {
      this.pending.set(false);
    }
  }
}
