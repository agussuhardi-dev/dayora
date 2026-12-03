import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRouteSnapshot, Router, RouterStateSnapshot } from '@angular/router';
import { defer, firstValueFrom, of, throwError } from 'rxjs';
import { Api, AuthGuard } from './api';

describe('AuthGuard session recovery',()=>{
  const state={url:'/focus'} as RouterStateSnapshot;
  const route={} as ActivatedRouteSnapshot;

  it('asks for login on an expired session',async()=>{
    const me=vi.fn(()=>throwError(()=>new HttpErrorResponse({status:401})));
    const createUrlTree=vi.fn(()=>({login:true}));
    const guard=new AuthGuard({me} as unknown as Api,{createUrlTree} as unknown as Router);
    await expect(firstValueFrom(guard.canActivate(route,state))).resolves.toEqual({login:true});
    expect(createUrlTree).toHaveBeenCalledWith(['/login']);
  });

  it('retries an uninterrupted browser session after the backend becomes available',async()=>{
    vi.useFakeTimers();
    try {
      let available=false;
      const me=()=>defer(()=>available?of({id:'account'}):throwError(()=>new HttpErrorResponse({status:503})));
      const guard=new AuthGuard({me} as unknown as Api,{} as Router);
      const validation=firstValueFrom(guard.canActivate(route,state));
      available=true;
      await vi.advanceTimersByTimeAsync(750);
      await expect(validation).resolves.toBe(true);
    } finally { vi.useRealTimers(); }
  });
});
