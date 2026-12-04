import { Component, effect, ElementRef, input, signal, TemplateRef, untracked, viewChild, ViewContainerRef } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatDialog, MatDialogModule } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { RouterLink } from '@angular/router';
import { firstValueFrom, Observable } from 'rxjs';
import { Api, Project } from '../api';

@Component({
  selector:'app-workspace-projects',
  imports: [
    FormsModule, MatButtonModule, MatCardModule, MatDialogModule, MatFormFieldModule, MatIconModule,
    MatInputModule, MatProgressBarModule, RouterLink,
  ],
  templateUrl: './workspace-projects.component.html',
  styleUrl: './workspace-projects.component.scss',
})
export class WorkspaceProjects {
  workspaceId=input.required<string>();
  showTitle=input(true);
  projects=signal<Project[]>([]);
  editing=signal<Project|null>(null);
  loading=signal(false);
  busy=signal(false);
  error=signal('');
  name='';
  private request=0;
  private readonly projectName = viewChild<ElementRef<HTMLInputElement>>('projectName');

  constructor(readonly api:Api, private dialog:MatDialog, private viewContainer:ViewContainerRef){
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
    if(this.canWrite()&&project.workspaceId===this.workspaceId()){
      this.name=project.name;
      this.editing.set(project);
      this.projectName()?.nativeElement.focus();
    }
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
  async remove(project:Project, confirmation:TemplateRef<unknown>){
    if(!this.canWrite()||project.workspaceId!==this.workspaceId())return;
    const confirmed=await firstValueFrom(this.dialog.open(confirmation,{
      data:project,
      viewContainerRef:this.viewContainer,
      autoFocus:'first-tabbable',
      ariaLabel:'Delete project',
    }).afterClosed());
    if(confirmed && project.workspaceId===this.workspaceId()){
      await this.mutate(id=>this.api.deleteProject(id,project),this.editing()?.id===project.id);
    }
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
