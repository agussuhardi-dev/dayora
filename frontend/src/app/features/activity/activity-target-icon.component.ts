import { Component, computed, input, linkedSignal } from '@angular/core';
import { MatIconModule } from '@angular/material/icon';

export interface ActivityTargetDisplay {
  label: string;
  icon: string;
  image?: string;
  alternateImage?: string;
  initials?: string;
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

export function activityAppIconTarget(type: string, target: string): string | undefined {
  if (type === 'APP' || type === 'FEATURE') return target.toLowerCase().split('/', 1)[0];
  return undefined;
}

export function activityTargetDisplay(type: string, target: string, application?: string | null, png?: string): ActivityTargetDisplay {
  const key = target.toLowerCase();
  const [host, feature] = key.split('/', 2);
  const packageName = type === 'FEATURE' ? host : key;
  const appLabel = appLabels.get(packageName);
  if (type === 'APP' || (type === 'FEATURE' && (png || appLabel || host === application?.toLowerCase()))) {
    const label = appLabel ?? (type === 'APP' ? target : host);
    const assetPackage = packageName === 'com.zhiliaoapp.musically' ? 'com.ss.android.ugc.trill' : packageName;
    const asset = appLabel ? 'icons/activity/' + assetPackage + '.webp' : undefined;
    return {
      label: feature ? label + ' · ' + feature.replace(/[-_]/g, ' ') : label,
      icon: type === 'APP' ? 'apps' : 'play_circle',
      image: png ? 'data:image/png;base64,' + png : asset,
      alternateImage: png ? asset : undefined,
      initials: (appLabel ?? packageName.split('.').at(-1))?.slice(0, 2).toUpperCase(),
    };
  }
  if (type === 'DOMAIN' || type === 'FEATURE') {
    const image = favicon(host);
    const initials = image ? host.replace(/^www\./, '').slice(0, 2).toUpperCase() : undefined;
    return { label: target, icon: type === 'DOMAIN' ? 'language' : 'play_circle', image, initials };
  }
  return { label: target, icon: 'lock_clock' };
}

@Component({
  selector: 'app-activity-target-icon',
  imports: [MatIconModule],
  template: `
    @if (initials(); as label) {
      <span class="initials" aria-hidden="true" [class.hidden]="imageLoaded()">{{ label }}</span>
    } @else {
      <mat-icon aria-hidden="true" [class.hidden]="imageLoaded()">{{ fallback() }}</mat-icon>
    }
    @for (src of sources(); track src) {
      @if (src === activeImage()) {
        <img [src]="src" [class.hidden]="!imageLoaded()" (load)="imageLoaded.set(true)"
          (error)="failedCount.update(count => count + 1)" width="24" height="24"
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
    .initials {
      display: grid;
      place-items: center;
      width: 100%;
      height: 100%;
      border-radius: 5px;
      background: color-mix(in srgb, currentColor 12%, transparent);
      font-size: 10px;
      font-weight: 700;
    }
    .hidden { opacity: 0; }
  `],
})
export class ActivityTargetIcon {
  readonly image = input<string>();
  readonly alternateImage = input<string>();
  readonly initials = input<string>();
  readonly fallback = input.required<string>();
  protected readonly sources = computed(() => [this.image(), this.alternateImage()].filter(src => src !== undefined));
  protected readonly failedCount = linkedSignal({ source: this.sources, computation: () => 0 });
  protected readonly activeImage = computed(() => this.sources()[this.failedCount()]);
  protected readonly imageLoaded = linkedSignal({ source: this.activeImage, computation: () => false });
}
