import { signal } from '@angular/core';
import { of, throwError } from 'rxjs';
import { FocusPage } from './focus.page';
import { Focus } from '../../api';

describe('Focus ring progress', () => {
  it('validates text durations as whole minutes', () => {
    const page=Object.create(FocusPage.prototype) as FocusPage;
    page.focusMinutes=25;page.shortBreakMinutes=5;page.longBreakMinutes=15;
    page.setDuration('focusMinutes','30');expect(page.validDurations()).toBe(true);
    for(const value of ['', '1.5', '1e2', 'abc', '0', '1441']){
      page.setDuration('focusMinutes',value);expect(page.validDurations()).toBe(false);
    }
  });
  it('continues the server-selected Pomodoro phase without reopening settings', () => {
    const page=Object.create(FocusPage.prototype) as FocusPage;
    const session:Focus={id:'focus',mode:'POMODORO',phase:'FOCUS',completedFocusCount:1,state:'COMPLETED',durationSeconds:1500,activeDurationSeconds:1500,runningSince:null};
    page.session=signal<Focus|null>(session);page.busy=signal(false);page.loading=signal(false);page.recovered=signal(true);page.notice=signal('');
    let requested='';let restored:Focus|null=null;
    const next={...session,id:'break',phase:'SHORT_BREAK' as const,state:'RUNNING'};
    Object.assign(page,{api:{online:()=>true,nextFocus:(id:string)=>{requested=id;return of(next)}},restore:(s:Focus)=>{restored=s}});
    page.next();expect(requested).toBe('focus');expect(restored).toBe(next);expect(page.settingsOpen).toBe(false);
    for(const count of [1,2,3,4,5,8]){
      page.session.set({...session,completedFocusCount:count});expect(page.nextLabel()).toBe(count%4===0?'Start long break':'Start short break');
    }
    page.session.set({...session,phase:'LONG_BREAK'});expect(page.nextLabel()).toBe('Start focus');
  });
  it('drains one queued invalidation after a mutation', () => {
    const page=Object.create(FocusPage.prototype) as FocusPage;
    page.busy=signal(true);Object.assign(page,{destroyed:false,recoveryPending:true,uncertainMutation:false});
    let recoveries=0;Object.assign(page,{recover:()=>recoveries++});
    (page as any).finishAction();expect(page.busy()).toBe(false);expect(recoveries).toBe(1);expect((page as any).recoveryPending).toBe(false);
  });
  it('adopts a remote pause and stop during the fallback refresh', () => {
    const page=Object.create(FocusPage.prototype) as FocusPage;
    const running:Focus={id:'remote',workspaceId:'work',state:'RUNNING',mode:'NORMAL',durationSeconds:86400,activeDurationSeconds:0,runningSince:new Date(0).toISOString()};
    const paused:Focus={...running,state:'PAUSED',activeDurationSeconds:45,runningSince:null};
    const finished:Focus={...paused,state:'COMPLETED'};
    const focusStatus=vi.fn()
      .mockReturnValueOnce(of({current:paused,latest:paused,epochMillis:60_000}))
      .mockReturnValueOnce(of({current:null,latest:finished,epochMillis:70_000}));
    Object.assign(page,{
      api:{online:()=>true,focusStatus},workspace:{accountId:()=> 'account',selectedId:()=> 'work'},destroyRef:{onDestroy:()=>()=>{}},
      recoveryGeneration:0,session:signal(running),mode:signal('NORMAL'),now:signal(0),notice:signal(''),
      busy:signal(false),loading:signal(false),recovered:signal(true),habitCounterRunning:signal(false),loadHistory:vi.fn(),taskDisplay:()=>'',
      counterChanged: { emit: vi.fn() },
    });
    page.recover(false);
    expect(page.display()).toBe('00:00:45');
    expect(page.notice()).toBe('Session paused.');
    page.taskId='draft';
    page.settingsOpen=true;
    page.recover(false);
    expect(page.session()).toBe(finished);
    expect(page.active()).toBe(false);
    expect(page.display()).toBe('00:00:00');
    expect(page.taskId).toBe('');
    expect(page.settingsOpen).toBe(false);
    expect(page.notice()).toBe('Session finished.');
  });
  it('keeps the local clock active only for a running session on a visible tab', () => {
    vi.useFakeTimers();
    const visibility=vi.spyOn(document,'visibilityState','get').mockReturnValue('visible');
    try {
      const page=Object.create(FocusPage.prototype) as FocusPage;
      const running:Focus={id:'clock',state:'RUNNING',durationSeconds:60,activeDurationSeconds:0,runningSince:new Date().toISOString()};
      page.session=signal<Focus|null>(null);
      page.now=signal(0);
      const checkDeadline=vi.fn();
      Object.assign(page,{clockOffset:0,checkDeadline});
      const clock=page as unknown as {restartClock():void};

      clock.restartClock();
      expect(vi.getTimerCount()).toBe(0);
      page.session.set(running);
      clock.restartClock();
      expect(vi.getTimerCount()).toBe(1);
      vi.advanceTimersByTime(1000);
      expect(checkDeadline).toHaveBeenCalledTimes(2);

      visibility.mockReturnValue('hidden');
      clock.restartClock();
      expect(vi.getTimerCount()).toBe(0);
      visibility.mockReturnValue('visible');
      page.session.set({...running,state:'PAUSED',runningSince:null});
      clock.restartClock();
      expect(vi.getTimerCount()).toBe(0);
    } finally { visibility.mockRestore(); vi.useRealTimers(); }
  });
  it('polls a visible page only while push or the latest server state is unavailable', () => {
    vi.useFakeTimers();
    const visibility=vi.spyOn(document,'visibilityState','get').mockReturnValue('visible');
    try {
      const page=Object.create(FocusPage.prototype) as FocusPage;
      const focusReady=signal(false);
      const recover=vi.fn();
      page.recovered=signal(true);
      Object.assign(page,{push:{focusReady},api:{online:()=>true},workspace:{accountId:()=> 'account'},recover});
      const polling=page as unknown as {updatePolling():void};
      polling.updatePolling();
      vi.advanceTimersByTime(10_000);
      expect(recover).toHaveBeenCalledOnce();

      focusReady.set(true);
      polling.updatePolling();
      vi.advanceTimersByTime(30_000);
      expect(recover).toHaveBeenCalledOnce();

      page.recovered.set(false);
      polling.updatePolling();
      vi.advanceTimersByTime(10_000);
      expect(recover).toHaveBeenCalledTimes(2);

      visibility.mockReturnValue('hidden');
      polling.updatePolling();
      vi.advanceTimersByTime(10_000);
      expect(recover).toHaveBeenCalledTimes(2);
    } finally { visibility.mockRestore(); vi.useRealTimers(); }
  });
  it('recovers authoritative state once after an uncertain next response', () => {
    const page=Object.create(FocusPage.prototype) as FocusPage;
    page.session=signal<Focus|null>({id:'focus',mode:'POMODORO',phase:'FOCUS',state:'COMPLETED',durationSeconds:1500,activeDurationSeconds:1500,runningSince:null});
    page.busy=signal(false);page.loading=signal(false);page.recovered=signal(true);page.notice=signal('');
    let recoveries=0;Object.assign(page,{destroyed:false,recoveryPending:false,uncertainMutation:false,api:{online:()=>true,nextFocus:()=>throwError(()=>new Error('timeout'))},recover:()=>recoveries++});
    page.next();expect(recoveries).toBe(1);expect(page.notice()).toBe('Checking server state…');
  });
  it('uses the server-selected phase after manual Pomodoro finish', () => {
    const page=Object.create(FocusPage.prototype) as FocusPage;
    page.session=signal<Focus|null>({id:'done',mode:'POMODORO',phase:'FOCUS',state:'COMPLETED',durationSeconds:1500,activeDurationSeconds:300,runningSince:null});
    page.busy=signal(false);page.loading=signal(false);page.recovered=signal(true);page.mode=signal<'NORMAL'|'POMODORO'>('POMODORO');
    page.focusMinutes=25;page.shortBreakMinutes=5;page.longBreakMinutes=15;
    const next={...page.session()!,id:'break',state:'RUNNING',phase:'LONG_BREAK' as const};
    const nextFocus=vi.fn(()=>of(next));
    page.notice=signal('');
    Object.assign(page,{api:{online:()=>true,nextFocus},settingsOpen:false,restore:(value:Focus)=>page.session.set(value)});
    page.next();
    expect(nextFocus).toHaveBeenCalledWith('done');
    expect(page.session()).toBe(next);
    expect(page.settingsOpen).toBe(false);
  });
  it('counts down, freezes paused, restores session mode, clamps at zero', () => {
    const page = Object.create(FocusPage.prototype) as FocusPage;
    page.mode = signal<'NORMAL'|'POMODORO'>('NORMAL');
    page.now = signal(750000);
    page.session = signal<Focus|null>({id:'1',mode:'POMODORO',state:'RUNNING',durationSeconds:1500,activeDurationSeconds:0,runningSince:new Date(0).toISOString()});
    expect(page.progress()).toBe(0.5);
    expect(page.display()).toBe('12:30');
    page.session.update(s=>({...s!,state:'PAUSED',activeDurationSeconds:750,runningSince:null}));
    page.now.set(1500000);
    expect(page.progress()).toBe(0.5);
    page.session.update(s=>({...s!,state:'RUNNING',runningSince:new Date(0).toISOString()}));
    expect(page.progress()).toBe(0);
  });
  it('applies server clock offset to countdown', () => {
    const page=Object.create(FocusPage.prototype) as FocusPage;
    page.mode=signal<'NORMAL'|'POMODORO'>('POMODORO');page.now=signal(11000);
    page.session=signal<Focus|null>({id:'clock',mode:'POMODORO',state:'RUNNING',durationSeconds:20,activeDurationSeconds:0,runningSince:new Date(0).toISOString()});
    expect(page.remaining()).toBe(9);expect(page.display()).toBe('00:09');
  });
  it('fills normal stopwatch against its 24 hour limit', () => {
    const page = Object.create(FocusPage.prototype) as FocusPage;
    page.mode = signal<'NORMAL'|'POMODORO'>('POMODORO');
    page.now = signal(43200000);
    page.session = signal<Focus|null>({id:'2',mode:'NORMAL',state:'RUNNING',durationSeconds:86400,activeDurationSeconds:0,runningSince:new Date(0).toISOString()});
    expect(page.progress()).toBe(0.5);
    page.now.set(86400000);
    expect(page.progress()).toBe(1);
  });
});
