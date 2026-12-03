import { Injectable } from '@angular/core';
import { Subject } from 'rxjs';

export interface InvalidateEvent { type: 'INVALIDATE' }

@Injectable({providedIn:'root'})
export class InvalidationService {
  private readonly events = new Subject<InvalidateEvent>();
  readonly invalidated = this.events.asObservable();
  invalidate() { this.events.next({type:'INVALIDATE'}); }
}
