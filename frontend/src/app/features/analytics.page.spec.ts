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
    const summary = {focusSeconds:2315,manualSeconds:3605,completedSessions:4,completedTasks:0,completedHabits:0};
    const api = {analyticsSummary:vi.fn(() => of(summary)),analyticsDaily:vi.fn(() => of([
      ...Array.from({length:10}, (_,index) => ({...summary,date:`2026-11-${20+index}`,focusSeconds:0,manualSeconds:0,completedSessions:0})),
      {...summary,date:'2026-12-03'},
    ]))};
    const workspace = {selectedId:signal('workspace'),workspaces:signal([{id:'workspace',name:'Personal'}])};
    TestBed.configureTestingModule({imports:[AnalyticsPage],providers:[
      provideRouter([]), {provide:Api,useValue:api}, {provide:WorkspaceService,useValue:workspace}, {provide:ActivityApi,useValue:{}},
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
    const durations = Array.from(fixture.nativeElement.querySelectorAll('tbody td'), (cell: Element) => cell.textContent);
    expect(durations.slice(0,2)).toEqual(['38m 35s','1h 5s']);
    const dates = () => Array.from(fixture.nativeElement.querySelectorAll('tbody th'), (cell: Element) => cell.textContent);
    expect(dates()).toHaveLength(10);
    expect(dates().slice(0,2)).toEqual(['2026-12-03','2026-11-29']);
    fixture.nativeElement.querySelector('.mat-mdc-paginator-navigation-next').click();
    fixture.detectChanges();
    expect(dates()).toEqual(['2026-11-20']);
    expect(page.duration(0)).toBe('0s');
  });
});
