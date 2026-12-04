import { Component, inject } from '@angular/core';
import { WorkspaceService } from '../workspace.service';
import { WorkspaceProjects } from './workspace-projects.component';

@Component({
  imports: [WorkspaceProjects],
  styleUrl: './planning.css',
  template: `
    <div class="planning-page">
      <header class="heading dayora-hero" data-hero="desk">
        <div>
          <h1>Projects</h1>
          <p class="subtitle">Group related tasks and track their progress in this workspace.</p>
        </div>
      </header>
      <app-workspace-projects [workspaceId]="workspace.selectedId()" [showTitle]="false" />
    </div>
  `,
})
export class ProjectsPage {
  readonly workspace = inject(WorkspaceService);
}
