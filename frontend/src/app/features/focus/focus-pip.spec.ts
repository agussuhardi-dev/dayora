import { TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { of, throwError } from 'rxjs';
import { Api, Focus } from '../../api';
import { InvalidationService } from '../../invalidation.service';
import { PushService } from '../../push.service';
import { FocusPipService } from './focus-pip.service';

const focus:Focus={id:'focus',state:'RUNNING',mode:'POMODORO',durationSeconds:1500,activeDurationSeconds:1500,runningSince:null};
describe('Independent focus mini player',()=>{
  let service:FocusPipService;
  const focusReady=signal(false);
  let completed=0;
  beforeEach(()=>{
    completed=0;
    focusReady.set(false);
    TestBed.configureTestingModule({providers:[
      {provide:Api,useValue:{online:()=>true,focusStatus:()=>of({current:focus,latest:focus,epochMillis:Date.now()}),focusAction:()=>{completed++;return of({...focus,state:'COMPLETED'});}}},
      {provide:PushService,useValue:{focusReady}},
    ]});
    service=TestBed.inject(FocusPipService);
  });
  afterEach(()=>service.close());
  it('opens a visible route-independent fallback; never calls legacy action callback',async()=>{
    let renders=0,actions=0;
    await service.open(()=>{renders++;return {title:'Initial title',timer:'25:00',mode:'Focus',progress:0,isRunning:true};},()=>actions++);
    await Promise.resolve();
    expect(service.active()).toBe(true);expect(service.fallback()).toBe(true);
    expect(document.querySelector('iframe[title="Dayora focus mini player"]')).not.toBeNull();
    expect(renders).toBe(1);expect(actions).toBe(0);
    service.close();expect(service.active()).toBe(false);expect(document.querySelector('iframe')).toBeNull();expect(completed).toBe(0);
  });
  it('reconciles an expired timer without sending a second completion mutation',async()=>{
    const s=service as any;
    s.active.set(true);s.recovered=true;s.session.set(focus);s.lastPoll=Date.now();
    s.tick();
    expect(completed).toBe(0);
    await Promise.resolve();
    await s.action('complete');
    expect(completed).toBe(1);
  });
  it('unconfirmed server errors disable actions; 401 clears title/session',async()=>{
    const s=service as any;
    s.active.set(true);s.recovered=true;s.session.set(focus);
    s.api.focusAction=()=>throwError(()=>({status:503}));
    await s.action('pause');expect(s.available()).toBe(false);expect(s.status).toContain('unconfirmed');
    s.failed({status:401});expect(service.active()).toBe(false);expect(service.session()).toBeNull();expect(s.title).toBe('Focus session');
  });
  it('retries failed status reads at the polling interval instead of every render tick',async()=>{
    vi.useFakeTimers();
    try {
      const s=service as any;
      const read=vi.fn(()=>throwError(()=>({status:503})));
      s.api.focusStatus=read;
      s.active.set(true);
      const start=new Date('2026-12-03T03:00:00Z').getTime();
      vi.setSystemTime(start);
      await s.recover();

      for(const elapsed of [250,500,1000,9999]){
        vi.setSystemTime(start+elapsed);
        s.tick();
      }
      expect(read).toHaveBeenCalledOnce();

      vi.setSystemTime(start+10_000);
      s.tick();
      expect(read).toHaveBeenCalledTimes(2);
      await Promise.resolve();
    } finally { vi.useRealTimers(); }
  });
  it('skips interval reads with FCM registered and still refreshes on invalidation',async()=>{
    const s=service as any;
    const read=vi.fn(()=>of({current:null,latest:null,epochMillis:Date.now()}));
    s.api.focusStatus=read;
    s.active.set(true);
    focusReady.set(true);
    await s.recover();
    s.lastPoll=Date.now()-20_000;
    s.tick();
    expect(read).toHaveBeenCalledOnce();
    TestBed.inject(InvalidationService).invalidate();
    expect(read).toHaveBeenCalledTimes(2);
    await Promise.resolve();
  });
  it('deduplicates opt-in completion notifications',()=>{
    const original=Object.getOwnPropertyDescriptor(window,'Notification');
    let calls=0;
    class FakeNotification {static permission='granted';constructor(){calls++;}}
    Object.defineProperty(window,'Notification',{configurable:true,value:FakeNotification});
    try{(service as any).notifications=true;service.notifyCompletion(focus);service.notifyCompletion(focus);expect(calls).toBe(1);}
    finally{if(original)Object.defineProperty(window,'Notification',original);else delete (window as any).Notification;}
  });
});
