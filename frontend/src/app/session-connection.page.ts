import { Component, inject } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';

@Component({
  imports:[RouterLink,MatButtonModule],
  template:`<main class="session-status dayora-hero" data-hero="morning">
    <h1>Dayora is temporarily unavailable</h1>
    <p>We couldn't check your session. Try again when your connection is back.</p>
    <a mat-flat-button [routerLink]="returnTo">Try again</a>
  </main>`,
  styles:[`.session-status{max-width:32rem;margin:12vh auto;padding:1.5rem} a{margin-top:.75rem}`],
})
export class SessionConnectionPage {
  private readonly path = inject(ActivatedRoute).snapshot.queryParamMap.get('returnTo');
  readonly returnTo = this.path?.startsWith('/') && !this.path.startsWith('//') && !this.path.startsWith('/session-unavailable')
    ? this.path : '/today';
}
