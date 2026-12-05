import { TestbedHarnessEnvironment } from '@angular/cdk/testing/testbed';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { MatSelectHarness } from '@angular/material/select/testing';
import { of, throwError } from 'rxjs';
import { LocalStore } from '../../local-store';
import { ActivityApi, ActivityItem, ActivityReport, ActivityTime } from './activity.api';
import { ActivityPage } from './activity.page';
import { ActivityTargetIcon, activityTargetDisplay } from './activity-target-icon.component';

describe('ActivityPage',()=>{
  const coverage={dayMillis:86400000,screenMillis:3600000,timerMillis:0,manualMillis:0,
    unknownMillis:3600000,remainingMillis:79200000,
    gaps:[{from:'2026-12-03T01:00:00Z',to:'2026-12-03T02:00:00Z'}],
    startsAt:'2026-12-03T00:00:00Z', endsAt:'2026-12-04T00:00:00Z', elapsedUntil:'2026-12-03T02:00:00Z',
    details:[
      {kind:'FOCUS',key:'task:report',label:'Focus · Write report',device:null,from:'2026-12-03T00:00:00Z',to:'2026-12-03T00:25:00Z',mode:'POMODORO'},
      {kind:'HABIT',key:'reading',label:'Read',device:null,from:'2026-12-03T00:25:00Z',to:'2026-12-03T01:00:00Z'},
      {kind:'FOCUS',key:'task:review',label:'Focus · Review notes',device:null,from:'2026-12-03T01:00:00Z',to:'2026-12-03T01:15:00Z',mode:'NORMAL'},
    ]};

  it('renders account time and follows the timeline cursor',async()=>{
    const time:ActivityTime={totalMillis:80000,focusMillis:20000,habitMillis:30000,outsideTimerMillis:30000,blockedAttempts:1};
    const report:ActivityReport={from:'2026-12-02',to:'2026-12-03',timezone:'UTC',total:time,
      devices:[{type:'DEVICE',key:'phone',time}],targets:[
        {type:'APP',key:'com.sample.reader',time:{...time,totalMillis:20000}},
        {type:'DOMAIN',key:'example.com',pageTitle:'Example article',time},
        {type:'APP',key:'com.sample.blocked',time:{...time,totalMillis:0}},
      ],categories:[],
      days:[{type:'DAY',key:'2026-12-03',time}],states:[]};
    const row:ActivityItem={id:'event-one',deviceId:'phone',kind:'USAGE',targetType:'APP',target:'com.sample.reader',
      application:null,category:'STUDY',startedAt:'2026-12-03T02:00:00Z',endedAt:'2026-12-03T02:01:20Z',time};
    const api={
      coverage:vi.fn(()=>of(coverage)),
      devices:vi.fn(()=>of([
        {id:'phone',name:'Demo phone',platform:'ANDROID',syncEnabled:true},
        {id:'mac',name:'Demo Mac',platform:'MACOS',syncEnabled:true},
        {id:'offline',name:'Local phone',platform:'ANDROID',syncEnabled:false},
      ])),
      appIcons:vi.fn(()=>of([{target:'com.sample.reader',png:'aWNvbg=='}])),
      report:vi.fn(()=>of(report)),timeline:vi.fn()
        .mockReturnValueOnce(of({items:[row],nextCursor:'second'}))
        .mockReturnValueOnce(of({items:[{...row,id:'event-two',target:'com.sample.notes'}],nextCursor:null})),
    };
    TestBed.configureTestingModule({imports:[ActivityPage],providers:[{provide:ActivityApi,useValue:api}]});
    const fixture=TestBed.createComponent(ActivityPage);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('1m 20s');
    expect(api.coverage).toHaveBeenCalledWith(report.to,report.timezone,true);
    const dayTimeline=fixture.nativeElement.querySelector('.timeline-table');
    expect(dayTimeline.textContent).toContain('Focus · Write report');
    expect(dayTimeline.textContent).toContain('Pomodoro');
    expect(dayTimeline.textContent).toContain('Count Up');
    expect(dayTimeline.textContent).toContain('Read');
    const tabs = [...fixture.nativeElement.querySelectorAll('[role="tab"]')]
      .map(tab => (tab as HTMLElement).textContent?.trim());
    expect(tabs).toEqual(['Overview', 'Desktop agents', 'Privacy']);
    expect(fixture.nativeElement.textContent).toContain('Demo phone');
    const sources=fixture.nativeElement.querySelector('.usage-sources');
    expect(sources.textContent).toContain('1m 20s synced');
    expect(sources.textContent).toContain('No matching usage in this range');
    expect(sources.textContent).toContain('Sync to account is off');
    expect(fixture.componentInstance.topTargets().map(target=>target.key)).toEqual(['example.com','com.sample.reader']);
    expect(fixture.nativeElement.querySelector('.target-row img[src="/api/activity/site-icons/example.com"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.target-usage').textContent).toContain('Latest page: Example article');
    expect(fixture.nativeElement.querySelector('.target-row img[src="data:image/png;base64,aWNvbg=="]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.timeline-row img[src="data:image/png;base64,aWNvbg=="]')).not.toBeNull();
    expect(fixture.nativeElement.textContent).toContain('80%');
    expect(fixture.nativeElement.textContent).toContain('20%');
    await fixture.componentInstance.loadMore();
    fixture.detectChanges();
    expect(api.timeline).toHaveBeenLastCalledWith(expect.objectContaining({from:expect.any(String)}),'second');
    expect(fixture.nativeElement.textContent).toContain('com.sample.notes');
    expect(fixture.nativeElement.querySelector('.timeline-row:last-of-type .initials').textContent).toBe('NO');
    api.timeline.mockReturnValueOnce(throwError(()=>new Error('Timeline unavailable')));
    await fixture.componentInstance.load();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Could not load the device timeline');
    expect(fixture.componentInstance.topTargets().map(target=>target.key)).toEqual(['example.com','com.sample.reader']);
  });

  it('hides desktop apps across timeline pages and saves changes per account',async()=>{
    const finder='macos.bundle.id.com.apple.finder';
    const agent='macos.bundle.id.dev.agussuhardi.dayora.agent';
    const editor='macos.bundle.id.com.sample.editor';
    const owner=signal('activity-test');
    const storageKey='dayora-activity-hidden-apps:activity-test';
    const time:ActivityTime={totalMillis:60000,focusMillis:0,habitMillis:0,outsideTimerMillis:60000,blockedAttempts:0};
    const report:ActivityReport={from:'2026-12-02',to:'2026-12-03',timezone:'UTC',total:time,
      devices:[],targets:[finder,agent,editor].map(key=>({type:'APP',key,time})),categories:[],days:[],states:[]};
    const row=(target:string):ActivityItem=>({id:target,deviceId:'mac',kind:'USAGE',targetType:'APP',target,
      application:null,category:'OTHER',startedAt:'2026-12-03T02:00:00Z',endedAt:'2026-12-03T02:01:00Z',time});
    const api={
      coverage:vi.fn(()=>of(coverage)),
      devices:vi.fn(()=>of([])),appIcons:vi.fn(()=>of([])),report:vi.fn(()=>of(report)),
      timeline:vi.fn().mockReturnValueOnce(of({items:[row(finder)],nextCursor:'second'}))
        .mockReturnValue(of({items:[row(agent),row(editor)],nextCursor:null})),
    };
    localStorage.setItem(storageKey,JSON.stringify([finder,agent]));
    TestBed.configureTestingModule({imports:[ActivityPage],providers:[
      {provide:ActivityApi,useValue:api},{provide:LocalStore,useValue:{owner}},
    ]});
    try{
      const fixture=TestBed.createComponent(ActivityPage);
      const page=fixture.componentInstance;
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
      expect(page.topTargets().map(target=>target.key)).toEqual([editor]);
      expect(page.share(time.totalMillis)).toBe(100);
      expect(api.appIcons.mock.calls).toEqual([[[editor]]]);
      expect(fixture.nativeElement.textContent).toContain('No visible entries on this page.');
      await page.loadMore();
      expect(page.timeline().map(item=>item.target)).toEqual([editor]);

      page.filtersOpen.set(true);
      const select=await TestbedHarnessEnvironment.loader(fixture)
        .getHarness(MatSelectHarness.with({selector:'.hidden-app-filter mat-select'}));
      await select.open();
      const [finderOption]=await select.getOptions({text:/Finder/});
      const [editorOption]=await select.getOptions({text:editor});
      expect(await finderOption.isSelected()).toBe(true);
      await finderOption.click();
      await editorOption.click();
      expect(page.timeline().map(item=>item.target)).toEqual([finder]);
      expect(page.topTargets().map(target=>target.key)).toEqual([finder]);
      fixture.destroy();

      const revisited=TestBed.createComponent(ActivityPage).componentInstance;
      expect(revisited.hiddenApps()).toEqual(expect.arrayContaining([agent,editor]));
      expect(revisited.hiddenApps()).toHaveLength(2);
      owner.set('another-account');
      expect(revisited.hiddenApps()).toEqual([]);
    }finally{
      localStorage.removeItem(storageKey);
    }
  });
});
describe('Activity target icons', () => {
  it('uses official packaged app icons and HTTPS website favicons', () => {
    expect(activityTargetDisplay('APP','app.morphe.android.youtube').label).toBe('YouTube (Morphe)');
    expect(activityTargetDisplay('APP','macos.bundle.sha256.f238a5c8b2b01acfd4bd9f4f9fc9b4b5f68022f0a8de410d935997afdd1380d0').label)
      .toBe('Visual Studio Code');
    expect(activityTargetDisplay('APP', 'com.whatsapp')).toEqual({
      label: 'WhatsApp', icon: 'apps', image: 'icons/activity/com.whatsapp.webp', initials: 'WH',
    });
    expect(activityTargetDisplay('FEATURE', 'com.google.android.youtube/shorts').image)
      .toBe('icons/activity/com.google.android.youtube.webp');
    expect(activityTargetDisplay('DOMAIN', 'news.example.com', 'com.android.chrome').image)
      .toBe('/api/activity/site-icons/news.example.com');
    expect(activityTargetDisplay('DOMAIN', 'news.example.com').alternateImage)
      .toBe('https://news.example.com/favicon.ico');
    expect(activityTargetDisplay('FEATURE', 'youtube.com/shorts').image).toBe('https://youtube.com/favicon.ico');
    expect(activityTargetDisplay('APP', 'com.sample.reader').image).toBeUndefined();
    expect(activityTargetDisplay('APP', 'com.sample.reader').initials).toBe('RE');
    expect(activityTargetDisplay('APP', 'com.zhiliaoapp.musically').image)
      .toBe('icons/activity/com.ss.android.ugc.trill.webp');
    expect(activityTargetDisplay('DOMAIN', 'router.local').image).toBeUndefined();
    expect(activityTargetDisplay('DOMAIN', '192.168.0.1').image).toBeUndefined();
  });

  it('tries the packaged icon after a synced image fails, then shows initials', () => {
    const display = activityTargetDisplay('APP', 'com.whatsapp', null, 'aWNvbg==');
    const fixture = TestBed.createComponent(ActivityTargetIcon);
    fixture.componentRef.setInput('fallback', display.icon);
    fixture.componentRef.setInput('initials', display.initials);
    fixture.componentRef.setInput('image', display.image);
    fixture.componentRef.setInput('alternateImage', display.alternateImage);
    fixture.detectChanges();
    fixture.nativeElement.querySelector('img').dispatchEvent(new Event('error'));
    fixture.detectChanges();
    const alternate: HTMLImageElement = fixture.nativeElement.querySelector('img');
    expect(alternate.getAttribute('src')).toBe('icons/activity/com.whatsapp.webp');
    alternate.dispatchEvent(new Event('error'));
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('img')).toBeNull();
    expect(fixture.nativeElement.querySelector('.initials:not(.hidden)').textContent).toBe('WH');
  });

  it('keeps a visible Material fallback when no image is available or the favicon fails', () => {
    const fixture = TestBed.createComponent(ActivityTargetIcon);
    fixture.componentRef.setInput('fallback', 'language');
    fixture.detectChanges();
    const materialIcon: HTMLElement = fixture.nativeElement.querySelector('mat-icon');
    expect(materialIcon.classList.contains('hidden')).toBe(false);
    fixture.componentRef.setInput('image', 'https://example.com/favicon.ico');
    fixture.detectChanges();
    const image: HTMLImageElement = fixture.nativeElement.querySelector('img');
    expect(image.getAttribute('referrerpolicy')).toBe('no-referrer');
    image.dispatchEvent(new Event('load'));
    fixture.detectChanges();
    expect(materialIcon.classList.contains('hidden')).toBe(true);
    image.dispatchEvent(new Event('error'));
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('img')).toBeNull();
    expect(materialIcon.classList.contains('hidden')).toBe(false);
  });
});
