import { Injectable, computed, inject, linkedSignal } from '@angular/core';
import { LocalStore } from '../../local-store';

@Injectable({providedIn: 'root'})
export class ActivityHiddenApps {
  private readonly owner = inject(LocalStore).owner;
  private readonly key = computed(() => {
    const owner = this.owner();
    return owner ? `dayora-activity-hidden-apps:${owner}` : null;
  });
  private readonly value = linkedSignal(() => {
    const key = this.key();
    if (key) {
      try {
        const saved: unknown = JSON.parse(localStorage.getItem(key) ?? 'null');
        if (Array.isArray(saved) && saved.every(id => typeof id === 'string')) return saved as string[];
      } catch { /* Ignore unavailable or invalid browser preferences. */ }
    }
    return [];
  });
  readonly apps = this.value.asReadonly();
  readonly ids = computed(() => new Set(this.apps()));

  set(ids: string[]) {
    const key = this.key();
    this.value.set(ids);
    if (key) {
      try { localStorage.setItem(key, JSON.stringify(ids)); }
      catch { /* Keep the preference for this visit. */ }
    }
  }
}
