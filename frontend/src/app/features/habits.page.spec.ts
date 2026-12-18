import { ComponentFixture, TestBed } from '@angular/core/testing';
import { MatDialog } from '@angular/material/dialog';
import { TestbedHarnessEnvironment } from '@angular/cdk/testing/testbed';
import { MatSelectHarness } from '@angular/material/select/testing';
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
  let fixture: ComponentFixture<HabitsPage>;
  beforeEach(async()=>{
    api={online:signal(true),habits:vi.fn(()=>of([habit])),habitDailyProgress:vi.fn(()=>of([])),habitStreak:vi.fn(()=>of({current:3})),habitLogs:vi.fn(()=>of([])),createHabit:vi.fn(()=>of(habit)),updateHabit:vi.fn(()=>of(habit)),archiveHabit:vi.fn(()=>of({...habit,archived:true})),deleteHabit:vi.fn(()=>of(undefined)),completeHabit:vi.fn(()=>of({})),uncompleteHabit:vi.fn(()=>of(undefined))};
    workspace={accountId:signal('account1')};
    TestBed.configureTestingModule({imports:[HabitsPage],providers:[provideRouter([]),{provide:Api,useValue:api},{provide:WorkspaceService,useValue:workspace}]});
    fixture=TestBed.createComponent(HabitsPage);page=fixture.componentInstance;fixture.detectChanges();await fixture.whenStable();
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
    page.selectDay(2,true);page.selectDay(5,true);page.selectDay(7,true);page.selectDay(5,false);
    await page.save();expect(api.createHabit).toHaveBeenLastCalledWith(expect.objectContaining({frequency:'WEEKLY',weekdays:'2,7'}));
  });
  it('marks each selected weekday and clears the mark when deselected', async () => {
    fixture.detectChanges();
    const add: HTMLButtonElement = fixture.nativeElement.querySelector('.habit-header-actions button[mat-flat-button]');
    add.click();
    await fixture.whenStable();
    const repeat = await TestbedHarnessEnvironment.documentRootLoader(fixture)
      .getHarness(MatSelectHarness.with({ selector: '[name="frequency"]' }));
    await repeat.open();
    await repeat.clickOptions({ text: 'Selected weekdays' });
    const monday = document.querySelector<HTMLButtonElement>('.weekday-option[aria-label="Monday"]')!;
    const sunday = document.querySelector<HTMLButtonElement>('.weekday-option[aria-label="Sunday"]')!;
    const visibleMark = (button: HTMLButtonElement) =>
      getComputedStyle(button.querySelector('.weekday-option-mark')!).visibility;
    expect(visibleMark(monday)).toBe('hidden');
    monday.click();
    sunday.click();
    fixture.detectChanges();
    expect(monday.getAttribute('aria-pressed')).toBe('true');
    expect(sunday.getAttribute('aria-pressed')).toBe('true');
    expect(visibleMark(monday)).toBe('visible');
    expect(visibleMark(sunday)).toBe('visible');
    monday.click();
    fixture.detectChanges();
    expect(visibleMark(monday)).toBe('hidden');
    expect(visibleMark(sunday)).toBe('visible');
  });
  it('edits with revision; archives and confirms deletion',async()=>{
    page.edit(habit);page.name='Run';await page.save();expect(api.updateHabit).toHaveBeenCalledWith(expect.objectContaining({name:'Run',revision:2}));
    await page.archive(habit);expect(api.archiveHabit).toHaveBeenCalledWith(habit);
    const dialogOpen=vi.spyOn(MatDialog.prototype,'open').mockReturnValue({afterClosed:()=>of(false)} as never);await page.remove(habit);expect(api.deleteHabit).not.toHaveBeenCalled();dialogOpen.mockReturnValue({afterClosed:()=>of(true)} as never);await page.remove(habit);expect(api.deleteHabit).toHaveBeenCalledWith(habit);dialogOpen.mockRestore();
  });
  it('uses the daily duration target when summarizing planned habits',()=>{
    page.habits.set([{...habit,dailyTargetMinutes:5}]);
    page.tracked.set({h1:240});
    expect(page.scheduledProgress()).toEqual({total:1,done:0});
    page.tracked.set({h1:305});
    expect(page.scheduledProgress()).toEqual({total:1,done:1});
  });
  it('finds a server template by its Indonesian name and prefills an editable draft', async () => {
    api.habitTemplates = vi.fn(() => of([
      { code: 'walk', category: 'Movement', name: 'Walk', nameId: 'Jalan kaki', emoji: '🚶',
        dailyTargetMinutes: 20, frequency: 'DAILY', weekdays: null },
      { code: 'meal_prep', category: 'Food and drink', name: 'Meal prep', nameId: 'Siapkan bekal', emoji: '🍲',
        dailyTargetMinutes: 30, frequency: 'WEEKLY', weekdays: '6,7' },
    ]));
    fixture.detectChanges();
    const button: HTMLButtonElement = fixture.nativeElement.querySelector('.habit-header-actions button');
    expect(button.disabled).toBe(false);
    button.click();
    await vi.waitFor(() => expect(page.templates()).toHaveLength(2));
    page.templateQuery.set('bekal');
    fixture.detectChanges();
    expect(page.visibleTemplates().map(item => item.code)).toEqual(['meal_prep']);
    document.querySelector<HTMLButtonElement>('[aria-label="Use Meal prep template"]')!.click();
    await vi.waitFor(() => expect(page.name).toBe('Meal prep'));
    expect(api.habitTemplates).toHaveBeenCalledTimes(1);
    expect(page.emoji()).toBe('🍲');
    expect(page.dailyTargetMinutes).toBe(30);
    expect(page.weekdays).toEqual([6, 7]);
    expect(api.createHabit).not.toHaveBeenCalled();
  });
  it('retains failed edits and blocks offline or foreign mutations',async()=>{
    page.edit(habit);page.name='Run';api.updateHabit.mockReturnValue(throwError(()=>({status:409})));await page.save();expect(page.name).toBe('Run');expect(page.error()).toContain('changed elsewhere');
    await page.load();api.online.set(false);await page.archive(habit);expect(api.archiveHabit).not.toHaveBeenCalled();api.online.set(true);await page.archive({...habit,id:'unknown'});expect(api.archiveHabit).not.toHaveBeenCalled();
  });
  it('ignores stale responses following account changes',async()=>{
    const response=new Subject<Habit[]>();api.habits.mockReturnValueOnce(response);const pending=page.load();workspace.accountId.set('account2');api.habits.mockReturnValue(of([]));await page.load();response.next([habit]);response.complete();await pending;expect(page.habits()).toEqual([]);
  });
});
