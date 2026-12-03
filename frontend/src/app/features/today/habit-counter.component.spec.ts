import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of } from 'rxjs';
import { Api, HabitTimer, HabitTimerStatus } from '../../api';
import { WorkspaceService } from '../../workspace.service';
import { HabitCounterComponent } from './habit-counter.component';

describe('Habit', () => {
  it('selects a habit, starts its timer, and shows automatic recording on finish', async () => {
    const now=Date.now();
    const running:HabitTimer={id:'timer',habitId:'read',name:'Read',startedAt:new Date(now-181000).toISOString(),endedAt:null,date:null,checkedIn:false};
    const finished:HabitTimer={...running,endedAt:new Date(now).toISOString(),date:'2026-12-03',counted:true,checkedIn:true};
    let status:HabitTimerStatus={current:null,latest:null,epochMillis:now};
    const api={
      online:()=>true,
      habits:()=>of([{id:'read',name:'Read',archived:false}]),
      habitCounter:()=>of(status),
      startHabitTimer:vi.fn(()=>{
        status={...status,current:running};
        return of(running);
      }),
      finishHabitTimer:vi.fn(()=>{
        status={...status,current:null,latest:finished};
        return of(finished);
      }),
    };
    TestBed.configureTestingModule({imports:[HabitCounterComponent],providers:[
      provideRouter([]), {provide:Api,useValue:api},
      {provide:WorkspaceService,useValue:{accountId:()=> 'owner'}},
    ]});
    const fixture=TestBed.createComponent(HabitCounterComponent);
    const buttons=()=>Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('button'));
    const button=(label:string)=>buttons().find(item=>item.textContent?.trim().endsWith(label))!;
    const render=async()=>{fixture.detectChanges();await fixture.whenStable();fixture.detectChanges();};

    await render();
    expect(button('Play').disabled).toBe(true);
    button('Read').click();
    await render();
    expect(button('Read').getAttribute('aria-pressed')).toBe('true');
    button('Play').click();
    await vi.waitFor(()=>expect(fixture.componentInstance.busy()).toBe(false));
    await render();
    expect(api.startHabitTimer).toHaveBeenCalledWith('read');
    expect(fixture.componentInstance.elapsed()).toBe('00:03:01');
    button('Finish').click();
    await vi.waitFor(()=>expect(fixture.componentInstance.busy()).toBe(false));
    await render();
    expect(api.finishHabitTimer).toHaveBeenCalledWith('timer');
    expect(fixture.nativeElement.textContent).toContain('Recorded automatically');
    expect(button('Check in habit')).toBeUndefined();
  });
});
