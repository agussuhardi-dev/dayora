import { TestBed } from '@angular/core/testing';
import { MatDialogRef } from '@angular/material/dialog';
import { of } from 'rxjs';
import { Api } from '../api';
import { AndroidSignInDialog } from './android-sign-in-dialog.component';

const renderQr = vi.hoisted(() => vi.fn(async (_payload: string) => 'data:image/png;base64,AAAA'));
vi.mock('qrcode', () => ({ default: { toDataURL: renderQr } }));

describe('Android sign-in dialog', () => {
  const code = { id: 'pairing-id', challenge: 'test-challenge' };

  function open(completed: boolean) {
    const api = {
      createAndroidSignIn: vi.fn(() => of(code)),
      androidSignInStatus: vi.fn(() => of({
        deviceName: 'Test phone', confirmation: '123456', approved: completed, completed,
      })),
      approveAndroidSignIn: vi.fn(() => of(undefined)),
      cancelAndroidSignIn: vi.fn(() => of(undefined)),
    };
    const dialog = { close: vi.fn() };
    TestBed.configureTestingModule({
      imports: [AndroidSignInDialog],
      providers: [{ provide: Api, useValue: api }, { provide: MatDialogRef, useValue: dialog }],
    });
    const fixture = TestBed.createComponent(AndroidSignInDialog);
    fixture.detectChanges();
    return { api, dialog, fixture };
  }

  it('encodes the current web origin and approves only after confirmation', async () => {
    const { api, fixture } = open(false);
    await vi.waitFor(() => expect(api.androidSignInStatus).toHaveBeenCalledWith(code.id));
    fixture.detectChanges();
    expect(renderQr).toHaveBeenCalledWith(location.origin + '/android-sign-in#test-challenge', { width: 240 });
    expect(fixture.nativeElement.textContent).toContain('123456');
    expect(api.approveAndroidSignIn).not.toHaveBeenCalled();
    const approve = Array.from(fixture.nativeElement.querySelectorAll('button') as NodeListOf<HTMLButtonElement>)
      .find(button => button.textContent?.includes('Approve sign-in'));
    approve?.click();
    expect(api.approveAndroidSignIn).toHaveBeenCalledWith(code.id, '123456');
    await fixture.whenStable();
    fixture.destroy();
    expect(api.cancelAndroidSignIn).toHaveBeenCalledWith(code.id);
  });

  it('closes successfully when Android consumes the code', async () => {
    const { api, dialog, fixture } = open(true);
    await vi.waitFor(() => expect(dialog.close).toHaveBeenCalledWith(true));
    fixture.destroy();
    expect(api.cancelAndroidSignIn).not.toHaveBeenCalled();
  });
});
