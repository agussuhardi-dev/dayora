import { Component, input, signal } from '@angular/core';
import { MatIconModule } from '@angular/material/icon';

export interface ActivityTargetDisplay {
  label: string;
  icon: string;
  image?: string;
}

const appLabels = new Map(Object.entries({
  'com.android.chrome': 'Chrome',
  'com.google.android.youtube': 'YouTube',
  'com.instagram.android': 'Instagram',
  'com.whatsapp': 'WhatsApp',
  'com.whatsapp.w4b': 'WhatsApp Business',
  'com.zhiliaoapp.musically': 'TikTok',
  'com.ss.android.ugc.trill': 'TikTok',
  'com.spotify.music': 'Spotify',
  'com.facebook.katana': 'Facebook',
  'com.facebook.lite': 'Facebook Lite',
  'com.facebook.orca': 'Messenger',
  'org.telegram.messenger': 'Telegram',
  'com.google.android.gm': 'Gmail',
  'com.google.android.apps.maps': 'Google Maps',
  'com.google.android.apps.photos': 'Google Photos',
  'com.google.android.apps.docs': 'Google Drive',
  'com.google.android.googlequicksearchbox': 'Google',
  'com.google.android.apps.youtube.music': 'YouTube Music',
  'com.openai.chatgpt': 'ChatGPT',
  'com.discord': 'Discord',
  'com.twitter.android': 'X',
  'com.netflix.mediaclient': 'Netflix',
  'com.microsoft.emmx': 'Microsoft Edge',
  'org.mozilla.firefox': 'Firefox',
  'com.gojek.app': 'Gojek',
  'com.grabtaxi.passenger': 'Grab',
  'com.shopee.id': 'Shopee',
  'com.tokopedia.tkpd': 'Tokopedia',
}));

const internalSuffixes = new Set(['example', 'home', 'internal', 'invalid', 'lan', 'local', 'localhost', 'onion', 'test']);

function favicon(host: string): string | undefined {
  const suffix = host.split('.').at(-1) ?? '';
  if (host.length > 253 || internalSuffixes.has(suffix) ||
      !/^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+(?:[a-z]{2,63}|xn--[a-z0-9-]{1,59})$/.test(host)) return;
  return 'https://' + host + '/favicon.ico';
}

export function activityTargetDisplay(type: string, target: string, application?: string | null, png?: string): ActivityTargetDisplay {
  const key = target.toLowerCase();
  const [host, feature] = key.split('/', 2);
  const packageName = type === 'FEATURE' ? host : key;
  const appLabel = appLabels.get(packageName);
  if (type === 'APP' || (type === 'FEATURE' && (png || appLabel || host === application?.toLowerCase()))) {
    const label = appLabel ?? (type === 'APP' ? target : host);
    return {
      label: feature ? label + ' · ' + feature.replace(/[-_]/g, ' ') : label,
      icon: type === 'APP' ? 'apps' : 'play_circle',
      image: png ? 'data:image/png;base64,' + png : appLabel ? 'icons/activity/' + packageName + '.webp' : undefined,
    };
  }
  if (type === 'DOMAIN' || type === 'FEATURE') {
    return { label: target, icon: type === 'DOMAIN' ? 'language' : 'play_circle', image: favicon(host) };
  }
  return { label: target, icon: 'lock_clock' };
}

@Component({
  selector: 'app-activity-target-icon',
  imports: [MatIconModule],
  template: `
    <mat-icon aria-hidden="true" [class.hidden]="image() && loaded() === image()">{{ fallback() }}</mat-icon>
    @if (image(); as src) {
      @if (failed() !== src) {
        <img [src]="src" [class.hidden]="loaded() !== src" (load)="loaded.set(src)"
          (error)="failed.set(src); loaded.set(undefined)" width="24" height="24"
          alt="" loading="lazy" decoding="async" referrerpolicy="no-referrer">
      }
    }
  `,
  styles: [`
    :host {
      display: inline-grid;
      place-items: center;
      flex: 0 0 24px;
      width: 24px;
      height: 24px;
      color: var(--dayora-primary);
    }
    :host > * { grid-area: 1 / 1; }
    img { object-fit: contain; border-radius: 5px; }
    .hidden { opacity: 0; }
  `],
})
export class ActivityTargetIcon {
  readonly image = input<string>();
  readonly fallback = input.required<string>();
  readonly loaded = signal<string | undefined>(undefined);
  readonly failed = signal<string | undefined>(undefined);
}
