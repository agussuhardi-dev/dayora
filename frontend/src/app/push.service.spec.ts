import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { signal } from '@angular/core';
import { Router } from '@angular/router';
import { of, throwError } from 'rxjs';
import { Api } from './api';
import { PushService } from './push.service';
import { InvalidationService } from './invalidation.service';
import { LocalStore } from './local-store';

const messaging = vi.hoisted(() => ({ onMessage: vi.fn(), getToken: vi.fn().mockResolvedValue('token'), isSupported: vi.fn().mockResolvedValue(true), getMessaging: vi.fn() }));
vi.mock('firebase/messaging', () => messaging);
vi.mock('firebase/app', () => ({ getApps: () => [], initializeApp: () => ({}) }));

describe('PushService', () => {
  function setup(http: HttpClient, invalidation = new InvalidationService()) {
    const verifyPushSession = vi.fn().mockReturnValue(of({sessionKey:'current'}));
    const api = {verifyPushSession, csrf: signal<{headerName:string;token:string}|null>({headerName:'csrf',token:'token'})};
    const setOwner = vi.fn();
    const navigateByUrl = vi.fn().mockResolvedValue(true);
    const service = new PushService(http, invalidation, api as unknown as Api, {setOwner} as unknown as LocalStore, {navigateByUrl} as unknown as Router);
    return {service, api, verifyPushSession, setOwner, navigateByUrl};
  }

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
    const {service, api, verifyPushSession, setOwner, navigateByUrl} = setup(http as unknown as HttpClient, invalidation);
    expect(service.focusReady()).toBe(false);
    await service.start();
    expect(service.focusReady()).toBe(true);
    expect(messaging.onMessage).toHaveBeenCalledOnce();
    messaging.onMessage.mock.calls[0][1]({messageId:'test'});
    expect(received).toHaveBeenCalledWith({type:'INVALIDATE'});
    messaging.onMessage.mock.calls[0][1]({messageId:'reminder',data:{type:'habit_reminder',habitId:'one'}});
    expect(showNotification).toHaveBeenCalledWith('Dayora',expect.objectContaining({tag:'habit-one'}));
    expect(received).toHaveBeenCalledOnce();
    const backgroundMessage=(scriptURL:string, type='DAYORA_FOCUS_INVALIDATED', sessionKey?:string)=>Object.assign(new Event('message'),{
      source:{scriptURL}, data:{type,sessionKey},
    });
    worker.dispatchEvent(backgroundMessage('https://example.org/firebase-messaging-sw.js'));
    worker.dispatchEvent(backgroundMessage(new URL('/ngsw-worker.js',location.href).href));
    expect(received).toHaveBeenCalledOnce();
    const scriptURL=new URL('/firebase-messaging-sw.js?projectId=test',location.href).href;
    worker.dispatchEvent(backgroundMessage(scriptURL));
    expect(received).toHaveBeenCalledTimes(2);
    messaging.onMessage.mock.calls[0][1]({data:{type:'session_revoked',sessionKey:'older'}});
    expect(verifyPushSession).toHaveBeenCalledTimes(1);
    worker.dispatchEvent(backgroundMessage(scriptURL,'DAYORA_SESSION_REVOKED','current'));
    await vi.waitFor(() => expect(verifyPushSession).toHaveBeenCalledTimes(2));
    expect(setOwner).not.toHaveBeenCalled();
    expect(navigateByUrl).not.toHaveBeenCalled();

    verifyPushSession.mockReturnValueOnce(throwError(() => new HttpErrorResponse({status:401})));
    messaging.onMessage.mock.calls[0][1]({data:{type:'session_revoked',sessionKey:'current'}});
    await vi.waitFor(() => expect(navigateByUrl).toHaveBeenCalledWith('/login'));
    expect(setOwner).toHaveBeenCalledWith(null);
    expect(api.csrf()).toBeNull();
    expect(service.focusReady()).toBe(false);
    expect(unsubscribe).toHaveBeenCalledOnce();
    worker.dispatchEvent(backgroundMessage(scriptURL));
    expect(received).toHaveBeenCalledTimes(2);
  });
  afterEach(() => { vi.unstubAllGlobals(); localStorage.clear(); });
  it('activates registration after first permission grant', async () => {
    vi.stubGlobal('Notification', { requestPermission: async () => 'granted' });
    const {service} = setup({} as HttpClient);
    const start = vi.spyOn(service, 'start').mockResolvedValue();
    await service.enable();
    expect(start).toHaveBeenCalledOnce();
  });
  it('reports missing config without attempting Firebase registration', async () => {
    const http = { get: (url:string) => of(url.endsWith('/status') ? {enabled:true,reason:'ready',tokenCount:0} : {}) };
    const {service} = setup(http as HttpClient);
    await service.start();
    expect(service.message()).toContain('Web push disabled: missing');
    expect(service.focusReady()).toBe(false);
    expect(service.busy()).toBe(false);
  });
});
