import { TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { provideRouter } from '@angular/router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { of, Subject, throwError } from 'rxjs';
import { Api, Habit } from '../api';
import { WorkspaceService } from '../workspace.service';
import { HabitsPage } from './habits.page';

const habit:Habit={id:'h1',name:'Walk',color:'#7561d8',frequency:'DAILY',weekdays:null,archived:false,revision:2,createdAt:'',updatedAt:''};
describe('HabitsPage',()=>{
  let api:any,workspace:any,page:HabitsPage;
  beforeEach(async()=>{
    api={online:signal(true),habits:vi.fn(()=>of([habit])),habitDailyProgress:vi.fn(()=>of([])),habitStreak:vi.fn(()=>of({current:3})),habitLogs:vi.fn(()=>of([])),createHabit:vi.fn(()=>of(habit)),updateHabit:vi.fn(()=>of(habit)),archiveHabit:vi.fn(()=>of({...habit,archived:true})),deleteHabit:vi.fn(()=>of(undefined)),completeHabit:vi.fn(()=>of({})),uncompleteHabit:vi.fn(()=>of(undefined))};
    workspace={accountId:signal('account1')};
    TestBed.configureTestingModule({imports:[HabitsPage],providers:[provideRouter([]),{provide:Api,useValue:api},{provide:WorkspaceService,useValue:workspace}]});
    const fixture=TestBed.createComponent(HabitsPage);page=fixture.componentInstance;fixture.detectChanges();await fixture.whenStable();
  });
  it('loads scoped habits, streak and bounded logs',()=>{
    expect(page.habits()).toEqual([habit]);expect(page.details()['h1'].streak).toBe(3);
    expect(api.habitLogs).toHaveBeenCalledWith('h1',page.fromDate(),page.date);
  });
  it('counts only active habits scheduled for the selected date',()=>{
    page.date='2026-12-03';
    const monday:Habit={...habit,id:'monday',frequency:'WEEKLY',weekdays:'1'};
    const thursday:Habit={...habit,id:'thursday',frequency:'WEEKLY',weekdays:'4'};
    const archived={...habit,id:'archived',archived:true};
    page.habits.set([monday,archived,habit,thursday]);
    page.details.set({h1:{streak:1,logs:[{habitId:'h1',date:page.date,createdAt:''}]}});
    expect(page.scheduledProgress()).toEqual({total:2,done:1});
    expect(page.visibleHabits()).toEqual([habit,thursday,monday]);
    page.showArchived.set(true);
    expect(page.visibleHabits().at(-1)).toEqual(archived);
  });
  it('creates daily habits with null weekdays; validates weekly schedule',async()=>{
    page.name=' Read ';await page.save();expect(api.createHabit).toHaveBeenCalledWith(expect.objectContaining({name:'Read',weekdays:null}));
    page.name='Read';page.frequency='WEEKLY';await page.save();expect(api.createHabit).toHaveBeenCalledTimes(1);
    page.selectDay(2,true);await page.save();expect(api.createHabit).toHaveBeenLastCalledWith(expect.objectContaining({frequency:'WEEKLY',weekdays:'2'}));
  });
  it('edits with revision; archives and confirms deletion',async()=>{
    page.edit(habit);page.name='Run';await page.save();expect(api.updateHabit).toHaveBeenCalledWith(expect.objectContaining({name:'Run',revision:2}));
    await page.archive(habit);expect(api.archiveHabit).toHaveBeenCalledWith(habit);
    const confirm=vi.spyOn(window,'confirm').mockReturnValue(false);await page.remove(habit);expect(api.deleteHabit).not.toHaveBeenCalled();confirm.mockReturnValue(true);await page.remove(habit);expect(api.deleteHabit).toHaveBeenCalledWith(habit);confirm.mockRestore();
  });
  it('uses the daily duration target when summarizing planned habits',()=>{
    page.habits.set([{...habit,dailyTargetMinutes:5}]);
    page.tracked.set({h1:240});
    expect(page.scheduledProgress()).toEqual({total:1,done:0});
    page.tracked.set({h1:305});
    expect(page.scheduledProgress()).toEqual({total:1,done:1});
  });
  it('retains failed edits and blocks offline or foreign mutations',async()=>{
    page.edit(habit);page.name='Run';api.updateHabit.mockReturnValue(throwError(()=>({status:409})));await page.save();expect(page.name).toBe('Run');expect(page.error()).toContain('changed elsewhere');
    await page.load();api.online.set(false);await page.archive(habit);expect(api.archiveHabit).not.toHaveBeenCalled();api.online.set(true);await page.archive({...habit,id:'unknown'});expect(api.archiveHabit).not.toHaveBeenCalled();
  });
  it('ignores stale responses following account changes',async()=>{
    const response=new Subject<Habit[]>();api.habits.mockReturnValueOnce(response);const pending=page.load();workspace.accountId.set('account2');api.habits.mockReturnValue(of([]));await page.load();response.next([habit]);response.complete();await pending;expect(page.habits()).toEqual([]);
  });
});
