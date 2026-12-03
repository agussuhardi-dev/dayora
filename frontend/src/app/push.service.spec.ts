import { HttpClient } from '@angular/common/http';
import { of } from 'rxjs';
import { PushService } from './push.service';
import { InvalidationService } from './invalidation.service';

const messaging = vi.hoisted(() => ({ onMessage: vi.fn(), getToken: vi.fn().mockResolvedValue('token'), isSupported: vi.fn().mockResolvedValue(true), getMessaging: vi.fn() }));
vi.mock('firebase/messaging', () => messaging);
vi.mock('firebase/app', () => ({ getApps: () => [], initializeApp: () => ({}) }));

describe('PushService', () => {
  it('handles foreground and background FCM and removes both listeners on stop', async () => {
    vi.stubGlobal('isSecureContext', true);
    vi.stubGlobal('Notification', {permission:'granted'});
    const showNotification=vi.fn().mockResolvedValue(undefined);
    const worker = new EventTarget();
    const serviceWorker = Object.assign(worker,{register:vi.fn().mockResolvedValue({showNotification})});
    vi.stubGlobal('navigator', {userAgent:'test', platform:'test', serviceWorker});
    const unsubscribe = vi.fn();
    messaging.onMessage.mockReturnValue(unsubscribe);
    const config = Object.fromEntries(['apiKey','authDomain','projectId','messagingSenderId','appId','vapidKey'].map(key => [key, 'value']));
    const http = {get: (url:string) => of(url.endsWith('/status') ? {enabled:true} : config), put: () => of({})};
    const invalidation = new InvalidationService();
    const received = vi.fn();
    invalidation.invalidated.subscribe(received);
    const service = new PushService(http as unknown as HttpClient, invalidation);
    expect(service.focusReady()).toBe(false);
    await service.start();
    expect(service.focusReady()).toBe(true);
    expect(messaging.onMessage).toHaveBeenCalledOnce();
    messaging.onMessage.mock.calls[0][1]({messageId:'test'});
    expect(received).toHaveBeenCalledWith({type:'INVALIDATE'});
    messaging.onMessage.mock.calls[0][1]({messageId:'reminder',data:{type:'habit_reminder',habitId:'one'}});
    expect(showNotification).toHaveBeenCalledWith('Dayora',expect.objectContaining({tag:'habit-one'}));
    expect(received).toHaveBeenCalledOnce();
    const backgroundMessage=(scriptURL:string)=>Object.assign(new Event('message'),{
      source:{scriptURL}, data:{type:'DAYORA_FOCUS_INVALIDATED'},
    });
    worker.dispatchEvent(backgroundMessage('https://example.org/firebase-messaging-sw.js'));
    worker.dispatchEvent(backgroundMessage(new URL('/ngsw-worker.js',location.href).href));
    expect(received).toHaveBeenCalledOnce();
    const scriptURL=new URL('/firebase-messaging-sw.js?projectId=test',location.href).href;
    worker.dispatchEvent(backgroundMessage(scriptURL));
    expect(received).toHaveBeenCalledTimes(2);
    service.stop();
    expect(service.focusReady()).toBe(false);
    expect(unsubscribe).toHaveBeenCalledOnce();
    worker.dispatchEvent(backgroundMessage(scriptURL));
    expect(received).toHaveBeenCalledTimes(2);
  });
  afterEach(() => { vi.unstubAllGlobals(); localStorage.clear(); });
  it('activates registration after first permission grant', async () => {
    vi.stubGlobal('Notification', { requestPermission: async () => 'granted' });
    const service = new PushService({} as HttpClient, {} as InvalidationService);
    const start = vi.spyOn(service, 'start').mockResolvedValue();
    await service.enable();
    expect(start).toHaveBeenCalledOnce();
  });
  it('reports missing config without attempting Firebase registration', async () => {
    const http = { get: (url:string) => of(url.endsWith('/status') ? {enabled:true,reason:'ready',tokenCount:0} : {}) };
    const service = new PushService(http as HttpClient, {} as InvalidationService);
    await service.start();
    expect(service.message()).toContain('Web push disabled: missing');
    expect(service.focusReady()).toBe(false);
    expect(service.busy()).toBe(false);
  });
});
