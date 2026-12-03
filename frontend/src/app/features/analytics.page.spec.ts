import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { Api } from '../api';
import { WorkspaceService } from '../workspace.service';
import { AnalyticsPage } from './analytics.page';

describe('AnalyticsPage Material date filters', () => {
  it('sends selected calendar dates to both reports without timezone conversion', async () => {
    const summary = {focusSeconds:0,manualSeconds:0,completedSessions:0,completedTasks:0,completedHabits:0};
    const api = {analyticsSummary:vi.fn(() => of(summary)),analyticsDaily:vi.fn(() => of([]))};
    const workspace = {selectedId:signal('workspace'),workspaces:signal([{id:'workspace',name:'Personal'}])};
    TestBed.configureTestingModule({imports:[AnalyticsPage],providers:[
      provideRouter([]), {provide:Api,useValue:api}, {provide:WorkspaceService,useValue:workspace},
    ]});
    const fixture = TestBed.createComponent(AnalyticsPage);
    fixture.detectChanges();
    await fixture.whenStable();

    const page = fixture.componentInstance;
    page.from = new Date(2026,11,1);
    page.to = new Date(2026,11,3);
    page.timezone = 'Asia/Makassar';
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.nativeElement.querySelector('form').dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));
    expect(fixture.nativeElement.querySelectorAll('mat-datepicker-toggle')).toHaveLength(2);
    expect(api.analyticsSummary).toHaveBeenLastCalledWith('2026-12-01','2026-12-03','Asia/Makassar','workspace');
    expect(api.analyticsDaily).toHaveBeenLastCalledWith('2026-12-01','2026-12-03','Asia/Makassar','workspace');
  });
});
