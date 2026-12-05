# Device-owner focus suspension

Dayora normally uses Accessibility blocking. Android system suspension activates only when this installed app is already the **device owner**. The app never provisions itself or wipes a device.

## Test provisioning

**Factory reset data loss warning:** `dpm set-device-owner` is allowed only on a fresh/eligible test device or emulator. Preparing one often requires a factory reset, which permanently deletes local data. Back up first. Never run it on a personal or production device.

Install a debug build, then on a fresh eligible device:

```sh
adb shell dpm set-device-owner dev.agussuhardi.dayora/.DayoraDeviceAdminReceiver
```

Start a focus session after choosing apps. Dayora suspends only accepted non-system packages. Home, default dialer, Settings, device-admin, system/OEM apps, Dayora, blank/unresolved entries are excluded. Android refusals appear in Settings. Accessibility remains the fallback.

## Safety/recovery

An exact elapsed-realtime alarm is scheduled *before* suspension. If exact alarms are unavailable, no packages are suspended. Alarm delivery cannot be guaranteed after an OEM force-stop; do not force-stop Dayora during focus. Opening Dayora, boot, clock/timezone change, package update release tracked packages instead of resuming suspension.

Use **Settings → App blocking → Emergency release**. If release reports failure, reopen Dayora and retry, then reboot. Last resort: with USB debugging, clear device owner only on the dedicated test device (`adb shell dpm remove-active-admin dev.agussuhardi.dayora/.DayoraDeviceAdminReceiver` where permitted), then manually unsuspend/reprovision; factory reset remains the guaranteed recovery for a managed test device.
