import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { Api } from '../api';
import { WorkspaceService } from '../workspace.service';
import { AnalyticsPage } from './analytics.page';
import { ActivityApi } from './activity/activity.api';

describe('AnalyticsPage Material date filters', () => {
  it('sends selected calendar dates to both reports without timezone conversion', async () => {
    const summary = {focusSeconds:2315,focusHistorySeconds:2400,manualSeconds:3605,completedSessions:4,
      completedTasks:2,completedHabits:1,breakSeconds:300,habitHistorySeconds:420};
    const empty = {focusSeconds:0,focusHistorySeconds:0,manualSeconds:0,completedSessions:0,
      completedTasks:0,completedHabits:0,breakSeconds:0,habitHistorySeconds:0,usageMillis:0};
    const api = {analyticsSummary:vi.fn(() => of(summary)),analyticsDaily:vi.fn(() => of([
      ...Array.from({length:10}, (_,index) => ({...empty,date:`2026-11-${20+index}`})),
      {...summary,date:'2026-12-03',usageMillis:5400000},
    ]))};
    const activity = {
      devices: () => of([{id:'mac',name:'Mac',platform:'MACOS',syncEnabled:true}]),
      report: vi.fn(() => of({total:{totalMillis:0}})),
      coverage: vi.fn(() => of({dayMillis:86400000,screenMillis:3600000,timerMillis:0,
        unknownMillis:82800000,remainingMillis:0,gaps:[],
        startsAt:'2026-12-02T16:00:00Z',endsAt:'2026-12-03T16:00:00Z',elapsedUntil:'2026-12-03T16:00:00Z',
        details:[{kind:'DOMAIN',key:'youtube.com',label:'youtube.com',device:'Mac',from:'2026-12-03T02:00:00Z',to:'2026-12-03T03:00:00Z'}]})),
    };
    const workspace = {selectedId:signal('workspace'),workspaces:signal([{id:'workspace',name:'Personal'}])};
    TestBed.configureTestingModule({imports:[AnalyticsPage],providers:[
      provideRouter([]), {provide:Api,useValue:api}, {provide:WorkspaceService,useValue:workspace},
      {provide:ActivityApi,useValue:activity},
    ]});
    const fixture = TestBed.createComponent(AnalyticsPage);
    fixture.detectChanges();
    await fixture.whenStable();

    const page = fixture.componentInstance;
    page.from = new Date(2026,10,20);
    page.to = new Date(2026,11,3);
    page.timezone = 'Asia/Makassar';
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.nativeElement.querySelector('form').dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));
    expect(fixture.nativeElement.querySelectorAll('mat-datepicker-toggle')).toHaveLength(2);
    expect(api.analyticsSummary).toHaveBeenLastCalledWith('2026-11-20','2026-12-03','Asia/Makassar','workspace');
    expect(api.analyticsDaily).toHaveBeenLastCalledWith('2026-11-20','2026-12-03','Asia/Makassar','workspace');
    await fixture.whenStable();
    fixture.detectChanges();
    const durations = Array.from(fixture.nativeElement.querySelectorAll('.report tbody td'), (cell: Element) => cell.textContent);
    expect(durations.slice(0,8)).toEqual(['1h 30m','40m','5m','7m','1h 5s','4','2','1']);
    expect(fixture.nativeElement.querySelector('.timeline-table tbody').textContent).toContain('youtube.com');
    expect(fixture.nativeElement.querySelector('.group-list').textContent).toContain('4.17%');
    expect(page.chart().at(-1)?.series.map(item => item.seconds)).toEqual([5400,2400,300,420,3605]);
    expect(page.chartMax()).toBe(5400);
    expect(page.metricCards(summary).find(card => card.tone === 'usage')?.value).toBe(5400);
    expect(fixture.nativeElement.textContent).toContain('Activity trends');
    const dates = () => Array.from(fixture.nativeElement.querySelectorAll('tbody th'), (cell: Element) => cell.textContent);
    expect(dates()).toHaveLength(10);
    expect(dates().slice(0,2)).toEqual(['2026-12-03','2026-11-29']);
    fixture.nativeElement.querySelector('.mat-mdc-paginator-navigation-next').click();
    fixture.detectChanges();
    expect(dates()).toEqual(['2026-11-20']);
    page.device = 'mac';
    page.category = 'ENTERTAINMENT';
    page.refresh();
    await fixture.whenStable();
    fixture.detectChanges();
    const filters = {deviceId:'mac',category:'ENTERTAINMENT'};
    expect(api.analyticsDaily).toHaveBeenLastCalledWith('2026-11-20','2026-12-03','Asia/Makassar','workspace',filters);
    expect(activity.coverage).toHaveBeenLastCalledWith('2026-12-03','Asia/Makassar',true,filters);
    expect(activity.report).toHaveBeenLastCalledWith({from:'2026-12-03',to:'2026-12-03',...filters},'Asia/Makassar',true);
    expect(fixture.nativeElement.textContent).toContain('Mac · ENTERTAINMENT');
    expect(page.duration(0)).toBe('0s');
  });
});
