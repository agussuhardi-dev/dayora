import { Component, effect, input, signal, untracked } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { firstValueFrom, Observable } from 'rxjs';
import { Api, Project } from '../api';

@Component({
  selector:'app-workspace-projects',
  imports:[FormsModule,MatButtonModule,MatFormFieldModule,MatInputModule],
  template:`
    <section class="projects-panel glass-surface" aria-label="Workspace projects">
      <h2>Projects</h2>
      <form class="dayora-form-row" (ngSubmit)="save()">
        <mat-form-field appearance="outline" subscriptSizing="dynamic">
          <mat-label>Project name</mat-label>
          <input matInput name="projectName" [(ngModel)]="name" maxlength="160" required [disabled]="!canWrite()">
        </mat-form-field>
        <button mat-flat-button [disabled]="!canWrite() || !name.trim()">{{editing() ? 'Save project' : 'Add project'}}</button>
        @if(editing()){<button mat-button type="button" (click)="reset()" [disabled]="busy()">Cancel</button>}
      </form>
      @if(error()){<p role="alert">{{error()}} <button mat-button type="button" (click)="load()" [disabled]="busy() || loading()">Retry</button></p>}
      @if(loading()){<p role="status">Loading projects…</p>}
      <ul>
        @for(project of projects();track project.id){
          <li>
            <div><strong>{{project.name}}</strong><p>{{project.completedTasks}} / {{project.totalTasks}} tasks complete{{project.archived ? ' · Archived' : ''}}</p></div>
            <div class="project-actions">
              <button mat-button type="button" (click)="startEdit(project)" [disabled]="!canWrite()">Edit</button>
              <button mat-button type="button" (click)="toggleArchive(project)" [disabled]="!canWrite()">{{project.archived ? 'Restore' : 'Archive'}}</button>
              <button mat-button type="button" (click)="remove(project)" [disabled]="!canWrite()">Delete</button>
            </div>
          </li>
        } @empty { @if(!loading() && !error()){<li>No projects in this workspace.</li>} }
      </ul>
    </section>
  `,
  styles:[`
    .projects-panel{margin-top:20px;padding:clamp(14px,3vw,24px);border-radius:20px}
    h2{margin-top:0}ul{list-style:none;padding:0;margin:0}
    li{display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:8px;padding:12px 0;border-top:1px solid var(--dayora-border);overflow-wrap:anywhere}
    p{margin:4px 0;color:var(--dayora-muted)}.project-actions{display:flex;flex-wrap:wrap;gap:4px}
  `]
})
export class WorkspaceProjects {
  workspaceId=input.required<string>();
  projects=signal<Project[]>([]);
  editing=signal<Project|null>(null);
  loading=signal(false);
  busy=signal(false);
  error=signal('');
  name='';
  private request=0;

  constructor(private api:Api){
    effect(()=>{
      this.workspaceId();
      this.api.online();
      untracked(()=>{
        this.reset();
        this.projects.set([]);
        void this.load();
      });
    });
  }

  canWrite(){return !!this.workspaceId() && this.api.online() && !this.busy() && !this.loading();}

  async load(){
    const workspace=this.workspaceId(), request=++this.request;
    this.error.set('');
    if(!workspace||!this.api.online()){this.loading.set(false);return;}
    this.loading.set(true);
    try{
      const projects=await firstValueFrom(this.api.projects(workspace));
      if(this.current(workspace,request)){
        this.projects.set(projects);
        const edited=this.editing();
        if(edited){
          const latest=projects.find(project=>project.id===edited.id);
          if(latest)this.editing.set(latest);
          else this.reset();
        }
      }
    }catch{
      if(this.current(workspace,request))this.error.set('Could not load projects.');
    }finally{
      if(this.current(workspace,request))this.loading.set(false);
    }
  }

  reset(){this.editing.set(null);this.name='';}
  startEdit(project:Project){
    if(this.canWrite()&&project.workspaceId===this.workspaceId()){this.name=project.name;this.editing.set(project);}
  }
  async save(){
    const name=this.name.trim(), project=this.editing();
    if(!name||name.length>160||project&&project.workspaceId!==this.workspaceId())return;
    await this.mutate(id=>project ? this.api.updateProject(id,{...project,name}) : this.api.createProject(id,{name}),true);
  }
  async toggleArchive(project:Project){
    if(project.workspaceId!==this.workspaceId())return;
    await this.mutate(id=>this.api.updateProject(id,{...project,archived:!project.archived}),this.editing()?.id===project.id);
  }
  async remove(project:Project){
    if(!this.canWrite()||project.workspaceId!==this.workspaceId()||!confirm(`Delete “${project.name}”? Linked tasks will be kept.`))return;
    await this.mutate(id=>this.api.deleteProject(id,project),this.editing()?.id===project.id);
  }

  private current(workspace:string,request:number){return workspace===this.workspaceId()&&request===this.request;}
  private async mutate(action:(workspace:string)=>Observable<unknown>,reset:boolean){
    if(!this.canWrite())return;
    const workspace=this.workspaceId();
    this.busy.set(true);
    this.error.set('');
    try{
      await firstValueFrom(action(workspace));
      if(workspace!==this.workspaceId())return;
      if(reset)this.reset();
      await this.load();
    }catch(error){
      if(workspace===this.workspaceId())this.error.set((error as {status?:number}).status===409
        ? 'Project changed elsewhere. Reload projects before saving again.' : 'Could not save the project.');
    }finally{
      this.busy.set(false);
    }
  }
}
