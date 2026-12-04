import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { ActivityApi, ActivityItem, ActivityReport, ActivityTime } from './activity.api';
import { ActivityPage } from './activity.page';
import { ActivityTargetIcon, activityTargetDisplay } from './activity-target-icon.component';

describe('ActivityPage',()=>{
  it('renders account time and follows the timeline cursor, then saves an app rule',async()=>{
    const time:ActivityTime={totalMillis:80000,focusMillis:20000,habitMillis:30000,outsideTimerMillis:30000,blockedAttempts:1};
    const report:ActivityReport={from:'2026-12-02',to:'2026-12-03',timezone:'UTC',total:time,
      devices:[],targets:[
        {type:'APP',key:'com.sample.reader',time:{...time,totalMillis:20000}},
        {type:'DOMAIN',key:'example.com',time},
        {type:'APP',key:'com.sample.blocked',time:{...time,totalMillis:0}},
      ],categories:[],
      days:[{type:'DAY',key:'2026-12-03',time}],states:[]};
    const row:ActivityItem={id:'event-one',deviceId:'phone',kind:'USAGE',targetType:'APP',target:'com.sample.reader',
      application:null,category:'STUDY',startedAt:'2026-12-03T02:00:00Z',endedAt:'2026-12-03T02:01:20Z',time};
    const api={
      devices:vi.fn(()=>of([{id:'phone',name:'Demo phone',platform:'ANDROID',syncEnabled:true}])),
      appIcons:vi.fn(()=>of([{target:'com.sample.reader',png:'aWNvbg=='}])),
      report:vi.fn(()=>of(report)),timeline:vi.fn()
        .mockReturnValueOnce(of({items:[row],nextCursor:'second'}))
        .mockReturnValueOnce(of({items:[{...row,id:'event-two',target:'com.sample.notes'}],nextCursor:null})),
      rules:vi.fn(()=>of([])),exclusions:vi.fn(()=>of([])),saveRule:vi.fn(()=>of({})),setDailyLimit:vi.fn(()=>of(undefined))
    };
    TestBed.configureTestingModule({imports:[ActivityPage],providers:[{provide:ActivityApi,useValue:api}]});
    const fixture=TestBed.createComponent(ActivityPage);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('1m 20s');
    expect(fixture.nativeElement.textContent).toContain('Demo phone');
    expect(fixture.componentInstance.topTargets().map(target=>target.key)).toEqual(['example.com','com.sample.reader']);
    expect(fixture.nativeElement.querySelector('.target-row img[src="https://example.com/favicon.ico"]')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.target-row img[src="data:image/png;base64,aWNvbg=="]')).not.toBeNull();
    expect(fixture.nativeElement.textContent).toContain('80%');
    expect(fixture.nativeElement.textContent).toContain('20%');
    await fixture.componentInstance.loadMore();
    fixture.detectChanges();
    expect(api.timeline).toHaveBeenLastCalledWith(expect.objectContaining({from:expect.any(String)}),'second');
    expect(fixture.nativeElement.textContent).toContain('com.sample.notes');
    const page=fixture.componentInstance;
    page.draft.target='com.sample.reader';
    page.draft.mode='DAILY_LIMIT';
    page.draft.minutes=15;
    page.save();
    expect(api.saveRule).toHaveBeenCalledWith(expect.objectContaining({
      target:'com.sample.reader',mode:'DAILY_LIMIT',limitSeconds:900
    }),undefined);

    await fixture.whenStable();
    page.limitDevice='phone';
    page.limitApp='com.sample.reader';
    page.limitMinutes=30;
    page.saveDailyLimit();
    expect(api.setDailyLimit).toHaveBeenLastCalledWith('phone','com.sample.reader',30,expect.any(String));
    await fixture.whenStable();
    page.limitMinutes=null;
    page.saveDailyLimit();
    expect(api.setDailyLimit).toHaveBeenLastCalledWith('phone','com.sample.reader',null,expect.any(String));
  });
});
describe('Activity target icons', () => {
  it('uses official packaged app icons and HTTPS website favicons', () => {
    expect(activityTargetDisplay('APP', 'com.whatsapp')).toEqual({
      label: 'WhatsApp', icon: 'apps', image: 'icons/activity/com.whatsapp.webp',
    });
    expect(activityTargetDisplay('FEATURE', 'com.google.android.youtube/shorts').image)
      .toBe('icons/activity/com.google.android.youtube.webp');
    expect(activityTargetDisplay('DOMAIN', 'news.example.com', 'com.android.chrome').image)
      .toBe('https://news.example.com/favicon.ico');
    expect(activityTargetDisplay('FEATURE', 'youtube.com/shorts').image).toBe('https://youtube.com/favicon.ico');
    expect(activityTargetDisplay('APP', 'com.sample.reader').image).toBeUndefined();
    expect(activityTargetDisplay('DOMAIN', 'router.local').image).toBeUndefined();
    expect(activityTargetDisplay('DOMAIN', '192.168.0.1').image).toBeUndefined();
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
