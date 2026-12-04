# Dayora API & Mobile Implementation Guide

Dokumen panduan arsitektur, flow data, endpoint REST, invalidasi FCM, serta spesifikasi klien Android native (Kotlin / Jetpack Compose).

Ketersediaan fitur per platform, batas implementasi, dan hasil pengujian ada di [status fitur Dayora](../dayora-feature-status.md).

---

## 1. Perubahan Arsitektur (Changelog)

- **Offline sync** memakai `GET /api/sync/bootstrap?deviceId={uuid}`, `GET /api/sync/pull?deviceId={uuid}&cursor={n}&limit=500`, dan `POST /api/sync/push`. Bootstrap mendaftarkan perangkat. Push menerima `{deviceId,operations:[{operationId,entityType,entityId,baseRevision,action,payload}]}`. Batch atomik, retry memakai operation ID yang sama, dan konflik revisi menghasilkan HTTP 409. Pull dan bootstrap mengembalikan `{cursor,changes:[{cursor,entityType,entityId,revision,deleted,payload}],hasMore}`. Akun berasal dari sesi.
- **Entity push** mencakup `TASK`, `CALENDAR_EVENT`, `PROJECT`, `HABIT`, `HABIT_LOG`, `NOTE`, `WORKSPACE` untuk buat atau ubah nama, dan `SETTINGS`. Perubahan sesi fokus memakai Focus API dan catatan manual memakai Time Entries API. `FOCUS_SESSION` dan `TIME_ENTRY` tersedia saat bootstrap dan pull.
- **REST** melayani Web dan implementasi Android native. Dukungan tiap entity di klien dapat berbeda.
- **Database** memakai [baseline PostgreSQL Go](../backend-go/README.md). Importir membaca database Spring setelah semua changeset Liquibase diterapkan. Calendar menerima Time Block dan project opsional. Time Entry menyimpan hasil Focus serta waktu manual.
- **Invalidasi via FCM**: Pesan data FCM memicu sync atau refetch REST. Mutasi sync yang menyimpan perubahan langsung mengirim satu invalidasi setelah batch commit. Klien melakukan reconciliation saat aktif kembali karena pesan dapat terlewat.

---

## 2. Autentikasi & Session

### Endpoints
- `GET /api/auth/csrf`: Mendapatkan token CSRF (`{headerName: string, token: string}`).
- `POST /api/auth/login`: Form-encoded body `username` dan `password`.
  - Header: `[csrf.headerName]: [csrf.token]`
  - Respons sukses `204 No Content`. Cookie persisten `SESSION` menunjuk ke sesi di PostgreSQL.
- `GET /api/auth/me` mengembalikan ID akun dan `sessionKey`, yaitu ID publik untuk sesi saat ini.
- `POST /api/auth/activity` memperbarui masa aktif 24 jam untuk sesi perangkat setelah aktivitas pengguna. Endpoint memerlukan cookie sesi dan header CSRF.
- `POST /api/auth/logout` hanya menghapus sesi perangkat yang dipakai oleh permintaan.
- `GET /api/auth/sessions` menampilkan sesi aktif akun dan menandai sesi saat ini. `DELETE /api/auth/sessions/{id}` mencabut satu sesi lain. `DELETE /api/auth/sessions/others` mencabut semua sesi lain. Permintaan mutasi dilindungi CSRF.

Android menyimpan cookie `SESSION` melalui penyimpanan terenkripsi dengan Android Keystore dan mengirim header CSRF untuk setiap mutasi. Web memakai cookie `HttpOnly` yang disimpan browser. Pembukaan aplikasi atau tab serta interaksi pengguna di foreground memperbarui masa aktif sesi bila masih sah. Polling Focus, FCM, dan sinkronisasi background tidak memperbarui masa aktif pengguna.

---

## 3. Workspaces

Setiap resource (Task, Event, Focus) terisolasi per Workspace milik user. User baru otomatis memiliki workspace default `Personal`.

- `GET /api/workspaces`: Mengambil daftar workspace user `[{id, name}]`.
- `POST /api/workspaces`: Membuat workspace baru `{"name": "Work"}` (maks 120 karakter).

---

## 4. REST Endpoints & Data Models

### A. Tasks (`/api/tasks`)
Model:
```json
{
  "id": "UUID",
  "workspaceId": "UUID",
  "title": "string (maks 240 char)",
  "notes": "string (opsional, maks 10000 char)",
  "status": "TODO | IN_PROGRESS | DONE | CANCELED",
  "statusId": "UUID status kustom di workspace",
  "projectId": "UUID (opsional)",
  "priority": "NONE | LOW | MEDIUM | HIGH",
  "dueDate": "YYYY-MM-DD (opsional)",
  "completedAt": "ISO-8601 Instant (opsional)",
  "revision": 1
}
```

- `GET /api/tasks?page=0&size=100&workspaceId={uuid}`: Pageable list task.
- `POST /api/tasks` membuat task baru dengan status default `TODO` dan prioritas `NONE`. Field opsional `projectId` menetapkan project aktif dalam workspace yang sama pada saat task dibuat.
- `PUT /api/tasks/{id}?baseRevision={revision}`: Update task.
  - Jika `baseRevision` tidak cocok dengan server, mengembalikan HTTP `409 Conflict`. Klien harus me-reload data terbaru.
- `PUT /api/tasks/{id}/project?baseRevision={revision}`: Tetapkan project melalui `{"projectId":"UUID"}` atau lepas dengan `{"projectId":null}`.
- `DELETE /api/tasks/{id}?baseRevision={revision}`: Hapus task.

### B. Planner & Calendar (`/api/calendar`)
Model:
```json
{
  "id": "UUID",
  "workspaceId": "UUID",
  "taskId": "UUID (opsional)",
  "projectId": "UUID project di workspace yang sama (opsional)",
  "kind": "EVENT | TIME_BLOCK",
  "title": "string (maks 240 char)",
  "startsAt": "ISO-8601 Instant",
  "endsAt": "ISO-8601 Instant (harus > startsAt)",
  "timezone": "string (e.g. Asia/Jakarta)",
  "category": "string (opsional)",
  "color": "string (opsional)",
  "revision": 1
}
```

- `GET /api/calendar?from={iso}&to={iso}&workspaceId={uuid}`: Mengambil agenda dalam rentang waktu.
- `POST /api/calendar`: Buat jadwal atau time block. Create tanpa `kind` memakai `EVENT`.
- `PUT /api/calendar/{id}?baseRevision={revision}`: Update jadwal (menolak `409 Conflict` jika revisi beda).
- `DELETE /api/calendar/{id}?baseRevision={revision}`: Hapus event.

### C. Focus Timer (`/api/focus`)
Model:
```json
{
  "id": "UUID",
  "workspaceId": "UUID",
  "state": "RUNNING | PAUSED | COMPLETED | CANCELLED",
  "mode": "NORMAL | POMODORO",
  "phase": "FOCUS | SHORT_BREAK | LONG_BREAK",
  "durationSeconds": 1500,
  "activeDurationSeconds": 0,
  "runningSince": "ISO-8601 Instant | null",
  "taskId": "UUID | null",
  "completedFocusCount": 0,
  "focusDurationMinutes": 25,
  "shortBreakDurationMinutes": 5,
  "longBreakDurationMinutes": 15
}
```

- `GET /api/focus/current`: Mengembalikan sesi fokus yang sedang aktif (`RUNNING` / `PAUSED`), atau `204 No Content` jika tidak ada.
- `GET /api/focus/status` mengembalikan `current`, `latest`, `epochMillis`, dan `habitCounterRunning`. Klien memakai waktu server dan status kanonis untuk pemulihan timer dan pemblokiran.
- `POST /api/focus`: Memulai sesi fokus. Body:
  ```json
  {
    "mode": "POMODORO",
    "workspaceId": "UUID",
    "taskId": "UUID (opsional)",
    "focusDurationMinutes": 25,
    "shortBreakDurationMinutes": 5,
    "longBreakDurationMinutes": 15
  }
  ```
- `POST /api/focus/{id}/pause`: Jeda sesi yang sedang `RUNNING`.
- `POST /api/focus/{id}/resume`: Lanjutkan sesi `PAUSED`.
- `POST /api/focus/{id}/complete`: Selesaikan sesi aktif.
- `POST /api/focus/{id}/cancel`: Batalkan sesi aktif.
- `POST /api/focus/{id}/next` memulai fase berikutnya setelah sesi Pomodoro terakhir selesai. Sesudah fase fokus, server memilih istirahat pendek atau panjang menurut jumlah fase yang selesai. Sesudah istirahat, fase berikutnya adalah fokus.
- `GET /api/focus/history?workspaceId={uuid}`: Riwayat sesi di workspace, termasuk sesi aktif, dijeda, selesai, dan dibatalkan.

### D. Settings (`/api/settings`)
- `GET /api/settings`: Mengambil preferensi pengguna (Pomodoro durations, sound, appearance theme & accent).
- `GET` mengembalikan `{revision, settings}`. `PUT` wajib mengirim revision terakhir beserta seluruh settings. Revision usang menghasilkan `409`.
- `PUT /api/settings`:
  ```json
  {
    "revision": 0,
    "settings": {
      "schemaVersion": 1,
      "pomodoro": {"focusMinutes": 25, "shortBreakMinutes": 5, "longBreakMinutes": 15, "mode": "POMODORO"},
      "sound": {"enabled": true, "breakTicking": false},
      "appearance": {"theme": "system", "accent": "#7561d8"}
    }
  }
  ```
- Durasi Pomodoro settings: 1–240 menit. Theme: `system`, `light`, `dark`; accent: hex enam digit.

### E. Habit counter dan Activity

- Habit counter memakai `/api/habit-counter`, berlaku untuk akun, dan menjeda sesi Focus yang sedang berjalan. Backend mencatat progres otomatis saat durasi yang diakhiri melebihi tiga menit.
- Activity menerima penggunaan perangkat dan menyediakan laporan, timeline, aturan, dan policy per perangkat. Android menyetel dan menghapus batas harian dengan `PUT` atau `DELETE /api/activity/devices/{id}/daily-limits/{app}`. [Kontrak API Activity](../backend/README.md#activity-dan-screen-time)

---

## 5. Invalidasi lintas perangkat via FCM

- FCM data-only message menjadi pemicu refresh/sync.
- Klien mengambil state kanonis melalui REST/sync; payload FCM bukan sumber data.
- FCM tidak menjamin delivery; klien wajib melakukan reconciliation saat aplikasi aktif.

---

## 6. Panduan Implementasi Android Native

### A. Arsitektur Android

- Kotlin, Jetpack Compose Material 3, coroutine, StateFlow, dan Room.
- Repository memakai OkHttp dan menyimpan cookie sesi secara terenkripsi melalui Android Keystore.
- Foreground service menampilkan timer. WorkManager menangani sinkronisasi. AccessibilityService menegakkan blokir aplikasi, dan Usage Access menyediakan data durasi.

### B. Flow & Siklus Aplikasi
1. **Startup / Login:**
   - Cek session dengan memanggil `GET /api/auth/me`.
   - Jika `401 Unauthorized` → arahkan ke Login Screen.
   - Panggil `GET /api/auth/csrf` sebelum login.
   - Setelah `POST /api/auth/login` sukses, ambil ulang CSRF token (token dapat berubah saat autentikasi), simpan session secara aman, lalu buka Dashboard. Jangan mencatat cookie/token dalam log.
2. **Dashboard (Today):**
   - Ambil workspace aktif via `GET /api/workspaces`.
   - Fetch tasks aktif (`GET /api/tasks?workspaceId=...`) dan jadwal hari ini (`GET /api/calendar?from=...&to=...`).
   - Ambil sesi aktif, sesi terbaru, dan waktu server melalui `GET /api/focus/status`.
3. **Focus Session & App Blocker (Native Only):**
   - Jalankan Foreground Service dengan notifikasi persisten saat Focus aktif.
   - AccessibilityService memeriksa paket aplikasi yang sedang tampil saat aturan atau status Focus berubah. Android membaca status Focus sekitar setiap lima detik sebagai cadangan ketika aplikasi dengan aturan Focus atau layar blokir terlihat.
   - **Activity → Limits** memakai data Usage Access untuk menegakkan batas harian saat Focus berjalan maupun mati. Pencatatan pemakaian dapat disimpan lokal. Sinkronisasi riwayat bersifat opsional.
   - Suspensi paket tersedia untuk instalasi yang sudah berstatus Device Owner. Pengujian exact alarm dan proses yang dihentikan memerlukan perangkat uji khusus. [Panduan Device Owner](../android/DEVICE_OWNER.md)
   - Sinkronkan progress timer ke server via `POST /api/focus/{id}/complete` atau `next`.
4. **FCM Listener:**
   - Daftarkan token perangkat melalui `/api/push/token`.
   - Saat pesan invalidasi diterima, ambil ulang state melalui REST/sync.
   - Refresh saat kembali ke foreground untuk memulihkan pesan yang terlewat.
