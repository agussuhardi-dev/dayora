import { TestbedHarnessEnvironment } from '@angular/cdk/testing/testbed';
import { MatDialog } from '@angular/material/dialog';
import { MatButtonHarness } from '@angular/material/button/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { firstValueFrom, of, Subject } from 'rxjs';
import { Api, Project } from '../api';
import { WorkspaceProjects } from './workspace-projects.component';

describe('WorkspaceProjects', () => {
  it('loads the current workspace and ignores a late response for the previous workspace', async () => {
    const first = new Subject<Project[]>();
    const project = {id:'p2',workspaceId:'w2',name:'Current project',color:'#167d79',archived:false,revision:3,totalTasks:2,completedTasks:1};
    const api = {
      online:signal(true),
      projects:vi.fn((id:string)=>id==='w1' ? first : of([project])),
      updateProject:vi.fn(()=>of({...project,name:'Renamed',revision:4})),
    };
    TestBed.configureTestingModule({imports:[WorkspaceProjects],providers:[provideRouter([]),{provide:Api,useValue:api}]});
    const fixture = TestBed.createComponent(WorkspaceProjects);
    fixture.componentRef.setInput('workspaceId','w1');
    fixture.detectChanges();
    expect(api.projects).toHaveBeenCalledWith('w1');

    fixture.componentRef.setInput('workspaceId','w2');
    fixture.detectChanges();
    await fixture.whenStable();
    first.next([{...project,id:'p1',workspaceId:'w1',name:'Previous project'}]);
    first.complete();
    await fixture.whenStable();
    expect(fixture.componentInstance.projects()).toEqual([project]);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('a[aria-label="Add task to Current project"]').getAttribute('href')).toBe('/tasks?project=p2');
    expect(fixture.nativeElement.querySelector('.project-icon').style.getPropertyValue('--project-color')).toBe(project.color);
    const initialSwatch = fixture.nativeElement.querySelector('.project-swatch[aria-pressed="true"]');
    expect(initialSwatch).not.toBeNull();
    expect(fixture.componentInstance.palette).toContain(fixture.componentInstance.color);
    fixture.componentInstance.startEdit(project);
    fixture.detectChanges();
    const loader = TestbedHarnessEnvironment.documentRootLoader(fixture);
    await (await loader.getHarness(MatButtonHarness.with({ text: 'Custom' }))).click();
    const color = document.querySelector<HTMLInputElement>('input[type="color"]')!;
    expect(color.value).toBe(project.color);
    color.value = '#123abc';
    color.dispatchEvent(new Event('input', { bubbles: true }));
    fixture.detectChanges();
    expect(fixture.componentInstance.customColor).toBe('#123abc');
    const closed = firstValueFrom(TestBed.inject(MatDialog).afterAllClosed);
    await (await loader.getHarness(MatButtonHarness.with({ text: 'Apply color' }))).click();
    await closed;
    await fixture.whenStable();
    fixture.componentInstance.name='Renamed';
    await fixture.componentInstance.save();
    expect(api.updateProject).toHaveBeenCalledWith('w2',expect.objectContaining({name:'Renamed',color:'#123ABC',revision:3}));
  });
});
