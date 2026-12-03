import { Injectable, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { Api } from './api';
import { InvalidationService } from './invalidation.service';
import { LocalStore } from './local-store';

interface PushConfig { apiKey:string; authDomain:string; projectId:string; messagingSenderId:string; appId:string; vapidKey:string }
interface PushStatus { enabled:boolean; reason:string; tokenCount:number }

@Injectable({providedIn:'root'})
export class PushService {
  readonly message = signal('Push notifications have not been checked.');
  readonly busy = signal(false);
  private readonly focusDelivery = signal(false);
  readonly focusReady = this.focusDelivery.asReadonly();
  private token = this.savedToken();
  private unsubscribe?: () => void;
  private pending?: {generation:number; done:Promise<void>};
  private active = false;
  private generation = 0;
  private sessionKey?: string;
  private readonly clientInfo=`browser=${navigator.userAgent}, platform=${navigator.platform}`;
  private readonly onOnline = () => { void this.refresh(); };
  private readonly onWorkerMessage = (event:MessageEvent) => {
    if(!this.active || !event.source || !('scriptURL' in event.source))return;
    const script = new URL(event.source.scriptURL);
    if(script.origin!==location.origin || script.pathname!=='/firebase-messaging-sw.js')return;
    if(event.data?.type==='DAYORA_FOCUS_INVALIDATED')this.invalidation.invalidate();
    if(event.data?.type==='DAYORA_SESSION_REVOKED')void this.confirmRevocation(event.data.sessionKey);
  };
  constructor(private http:HttpClient, private invalidation:InvalidationService, private api:Api,
              private store:LocalStore, private router:Router) {}

  private savedToken() { try { return localStorage.getItem('dayora-web-push-token') || ''; } catch { return ''; } }
  private remember(token:string) { this.token=token; try { if(token)localStorage.setItem('dayora-web-push-token',token);else localStorage.removeItem('dayora-web-push-token'); } catch { /* Memory retains the token when storage is unavailable. */ } }
  start() {
    this.active=true;
    navigator.serviceWorker?.addEventListener('message',this.onWorkerMessage);
    window.addEventListener('online',this.onOnline);
    console.info('[DayoraPush] FCM client start',this.clientInfo);
    return this.refresh();
  }
  stop() {
    this.generation++;
    this.active=false;
    this.sessionKey=undefined;
    this.busy.set(false);
    this.focusDelivery.set(false);
    navigator.serviceWorker?.removeEventListener('message',this.onWorkerMessage);
    window.removeEventListener('online',this.onOnline);
    this.unsubscribe?.();
    this.unsubscribe=undefined;
  }
  async enable() {
    if(typeof Notification==='undefined') { this.message.set('Browser notifications are unsupported.'); return; }
    try {
      const permission=await Notification.requestPermission();
      if(permission!=='granted') { this.message.set('Notifications blocked. Allow notifications in browser site settings.'); return; }
      await this.start();
    } catch { this.message.set('Notification permission could not be requested.'); }
  }
  refresh():Promise<void> {
    const generation=this.generation;
    if(this.pending?.generation===generation)return this.pending.done;
    const done=this.register(generation).finally(()=>{
      if(this.pending?.generation!==generation)return;
      this.pending=undefined;
      this.busy.set(false);
    });
    this.pending={generation,done};
    return done;
  }
  private async register(generation:number) {
    this.busy.set(true);
    this.focusDelivery.set(false);
    try {
      const [config,status]=await Promise.all([
        firstValueFrom(this.http.get<PushConfig>('/api/push/config')),
        firstValueFrom(this.http.get<PushStatus>('/api/push/status')),
      ]);
      if(generation!==this.generation)return;
      const keys:(keyof PushConfig)[]=['apiKey','authDomain','projectId','messagingSenderId','appId','vapidKey'];
      const missing=keys.filter(key=>typeof config[key]!=='string'||!config[key].trim());
      if(missing.length) { console.info('[DayoraPush] FCM disabled: missing',missing.join(', ')); this.message.set(`Web push disabled: missing ${missing.join(', ')}.${status.enabled?'':` Backend: ${status.reason}`}`); return; }
      if(!status.enabled) { this.message.set(`Push disabled: ${status.reason}`); return; }
      if(!isSecureContext || !('serviceWorker' in navigator) || typeof Notification==='undefined') { this.message.set('Web push requires HTTPS and a supported browser.'); return; }
      if(Notification.permission!=='granted') { this.message.set(`Push not enabled: notification permission ${Notification.permission}.`); return; }
      const sdk=await import('firebase/messaging');
      if(!await sdk.isSupported()) { this.message.set('Web push is unsupported in this browser.'); return; }
      if(!this.active || generation!==this.generation)return;
      const {initializeApp,getApps}=await import('firebase/app');
      const app=getApps().find(app=>app.name==='dayora-push') || initializeApp(config,'dayora-push');
      const registration=await navigator.serviceWorker.register(`/firebase-messaging-sw.js?${new URLSearchParams(Object.fromEntries(keys.filter(k=>k!=='vapidKey').map(k=>[k,config[k]])))}`,{scope:'/firebase-cloud-messaging-push-scope'});
      const messaging=sdk.getMessaging(app);
      const token=await sdk.getToken(messaging,{vapidKey:config.vapidKey,serviceWorkerRegistration:registration});
      if(!token)throw new Error('No push token returned.');
      if(!this.active || generation!==this.generation)return;
      const session=await firstValueFrom(this.api.verifyPushSession());
      if(!this.active || generation!==this.generation)return;
      this.sessionKey=session.sessionKey;
      console.info('[DayoraPush] FCM token obtained; registering with backend',this.clientInfo);
      const previous=this.token;
      // Remember before HTTP: logout must remove even a registration whose response was lost.
      this.remember(token);
      await firstValueFrom(this.http.put('/api/push/token',{token,platform:'WEB'}));
      if(!this.active || generation!==this.generation)return;
      console.info('[DayoraPush] FCM token registered with backend');
      if(previous && previous!==token)await firstValueFrom(this.http.delete('/api/push/token',{body:{token:previous}}));
      if(!this.active || generation!==this.generation)return;
      this.unsubscribe?.();
      this.unsubscribe=sdk.onMessage(messaging,payload=>{
        console.info('[DayoraPush] FCM foreground message received', {messageId:payload.messageId});
        if(payload.data?.['type']==='session_revoked'){
          void this.confirmRevocation(payload.data['sessionKey']);
        } else if(payload.data?.['type']==='habit_reminder'){
          if(navigator.userActivation?.hasBeenActive)void new Audio('/sounds/alarm-clock-short.mp3').play().catch(()=>{});
          void registration.showNotification('Dayora',{
            body:payload.data['body'] ?? "It’s time for your habit.",
            tag:`habit-${payload.data['habitId'] ?? 'reminder'}`,
          }).catch(()=>this.message.set('A habit reminder could not be displayed.'));
        }else this.invalidation.invalidate();
      });
      this.focusDelivery.set(true);
      this.message.set('Web push enabled. Background sync alerts are available; completion alerts still require Dayora to stay open.');
    } catch(error) {
      if(generation!==this.generation)return;
      console.warn('[DayoraPush] FCM setup failed',error instanceof Error?error.message:'unknown error');
      this.message.set(`Web push failed: ${error instanceof Error?error.message:'check connection and server configuration'}`);
    }
  }
  private async confirmRevocation(sessionKey:unknown) {
    if(!this.active || typeof sessionKey!=='string' || sessionKey!==this.sessionKey)return;
    const generation=this.generation;
    try { await firstValueFrom(this.api.verifyPushSession()); }
    catch(error) {
      if(!(error instanceof HttpErrorResponse) || error.status!==401 || generation!==this.generation || sessionKey!==this.sessionKey)return;
      this.stop();
      this.api.csrf.set(null);
      this.store.setOwner(null);
      await this.router.navigateByUrl('/login');
    }
  }
  async unregister() {
    const pending=this.pending?.done;
    this.stop();
    await pending;
    const token=this.token || this.savedToken();
    if(token)await firstValueFrom(this.http.delete('/api/push/token',{body:{token}}));
    this.remember('');
  }
  async test() {
    await this.refresh();
    try {
      const registration=await navigator.serviceWorker.getRegistration('/firebase-cloud-messaging-push-scope');
      if(!registration || Notification.permission!=='granted')throw new Error('Enable web push first.');
      await registration.showNotification('Dayora',{body:'Local notification test. This does not test backend FCM delivery.',tag:'dayora-test',data:{url:'/'}});
    } catch(error) { this.message.set(error instanceof Error?error.message:'Notification test failed.'); }
  }
}
