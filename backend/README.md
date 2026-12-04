# Dayora Backend

Java 25, Spring Boot 4.2, Maven, PostgreSQL, Liquibase.

## Jalankan lokal

Dari root repository, jalankan `./run.sh` dengan Java 25, Docker, Maven, dan dependensi npm yang sudah terpasang. Skrip memakai PostgreSQL lokal `dayora_fresh` pada `127.0.0.1:55432`. Liquibase menyiapkan skema saat backend mulai. Frontend berjalan di port 4200 setelah backend sehat di port 8080.

Untuk memakai koneksi dari `DATABASE_URL`, `DATABASE_USERNAME`, dan `DATABASE_PASSWORD` di `.env`, jalankan `./run.sh --remote`. Pastikan database tersebut kosong atau sudah menggunakan baseline Liquibase yang sekarang. Mode ini menjalankan backend dan frontend lokal dengan database yang Anda tentukan.

Untuk menjalankan backend saja dengan pengaturan dari `.env`, jalankan dari root repository.

```bash
set -a; source .env; set +a
cd backend
mvn spring-boot:run
```

DB lokal opsional:

```bash
cd backend
docker compose up -d
```

`DAYORA_BOOTSTRAP_ADMIN_*` hanya membuat admin pertama bila username belum ada. Hapus environment variable sesudahnya. Jangan gunakan password contoh di deployment.

## Baseline database

Arahkan `DATABASE_URL` ke database PostgreSQL kosong untuk baseline ini. Database lokal yang pernah menjalankan changelog `001`–`029` bisa disimpan sebagai arsip. Baseline baru memakai riwayat Liquibase berbeda, sehingga gunakan database dev baru dan pindahkan data yang perlu dipertahankan secara terpisah. Backend menggunakan Liquibase untuk membuat skema dan Hibernate untuk memvalidasinya.

| Pilar | Model dan aturan database |
| --- | --- |
| Plan | `calendar_event` menyimpan `EVENT` dan `TIME_BLOCK`. Keduanya dapat merujuk task dan project dalam workspace yang sama. Blok dapat overlap dan melewati tengah malam. Tampilan timetable menggunakan rentang event yang sama. |
| Focus | `focus_session` memvalidasi state, fase, durasi, dan timestamp. Maksimum satu sesi berjalan atau dijeda per akun. Preferensi app blocking tetap di account settings. |
| Track | `time_entry` menyimpan sumber `FOCUS` dan `MANUAL`. Sumber Focus wajib merujuk sesi dalam workspace yang sama dan hanya menghasilkan satu entry per sesi. Sumber Manual mengambil detik dari rentang input. |
| Tasks | `task`, `task_status`, `label`, `task_label`, dan `project` menjaga prioritas, status pengguna, dan relasi dalam satu workspace. Trigger mempertahankan status yang dibaca klien lama. |
| Habits | `habit` menyimpan jadwal tingkat akun dan Habit bawaan. `habit_log` membatasi satu check-in per tanggal, dan `habit_goal` menyimpan perubahan target per minggu. `habit_timer` menyimpan sumber sesi, waktu target alarm, dan penanda klaim alarm. `habit_template` menyimpan katalog bersama. |
| Workspace | `workspace` menjadi batas Project, Task, Calendar, Focus, dan Note. `note` menyimpan teks, revisi, dan penghapusan lunak. |

Baseline terdiri dari lima changeset di `src/main/resources/db/changelog/changes`. Tabel sync, receipt, sesi login, token FCM, dan Wear dipertahankan. Trigger sync membuat snapshot atau tombstone dengan cursor per akun dalam transaksi yang sama dengan perubahan domain.

Untuk memverifikasi skema, jalankan dengan Java 25 dan database test kosong.

```bash
DAYORA_POSTGRES_TEST=true DATABASE_URL=jdbc:postgresql://localhost:5432/dayora_test \
  DATABASE_USERNAME=dayora DATABASE_PASSWORD=dayora-dev mvn test
```

> Jalankan perintah dari direktori `backend` dan gunakan kredensial database test setempat.

## Calendar, time entry, dan sync

- `POST /api/calendar` dan `PUT /api/calendar/{id}?baseRevision=N` menerima `kind` dengan nilai `EVENT` atau `TIME_BLOCK` serta `projectId` opsional. Create tanpa `kind` menghasilkan `EVENT`. Edit tanpa kedua field mempertahankan nilai sebelumnya. Kirim `kind` bersama `projectId: null` untuk melepas project. Operasi `CALENDAR_EVENT` di sync mengikuti aturan yang sama.
- `GET /api/time-entries?from=<instant>&to=<instant>&workspaceId=<uuid>` memuat riwayat Focus dan Manual yang beririsan dengan rentang. `workspaceId` opsional.
- `POST /api/time-entries` mencatat durasi manual dari `startedAt` dan `endedAt`, dengan `workspaceId` dan `taskId` opsional. `PUT` dan `DELETE /api/time-entries/{id}?baseRevision=N` berlaku untuk catatan manual. Focus API tetap mengelola hasil sesi.
- `GET /api/analytics/summary` mengembalikan `manualSeconds` di samping metrik yang sudah ada. Detik manual dipotong pada batas rentang tanggal sesuai zona laporan. Durasi aktif Focus tetap dikelompokkan berdasarkan waktu mulai sesi karena data jeda tersimpan sebagai agregat.
- `GET /api/analytics/daily?from=YYYY-MM-DD&to=YYYY-MM-DD&timezone=Asia/Makassar` mengembalikan metrik yang sama per tanggal, termasuk tanggal tanpa aktivitas. Rentang bersifat inklusif, maksimal 366 tanggal, dan bisa dibatasi ke satu `workspaceId`.
- Sync push menerima `TASK`, `CALENDAR_EVENT`, `PROJECT`, `HABIT`, `HABIT_LOG`, `NOTE`, `WORKSPACE` (buat atau ubah nama), dan `SETTINGS`. `TIME_ENTRY` dan `FOCUS_SESSION` tersedia melalui bootstrap dan pull.
- Penghapusan project lewat sync memakai `workspaceId` dan revisi project saat ini. Workspace milik akun yang keliru atau revisi usang menghasilkan HTTP 409. Penghapusan yang berhasil melepas project dari task aktif dan menerbitkan perubahan keduanya lewat pull.

## Habit Goals

Target mingguan bisa dibaca dan diubah melalui `/api/workspaces/{workspaceId}/habits/{habitId}/goal`.

- `GET` mengembalikan `weekStart`, `weekEndExclusive`, `effectiveWeek`, `targetCount`, `completedCount`, dan `reached`. Parameter opsional `week=YYYY-MM-DD` memilih minggu yang memuat tanggal tersebut. Default memakai minggu berjalan di zona waktu akun.
- `PUT` menerima body seperti `{"targetCount":3}` untuk menetapkan target minggu berjalan. Target berkisar dari 1 sampai 7. Field opsional `effectiveWeek` harus berupa tanggal Senin pada minggu berjalan atau berikutnya.
- `DELETE` menonaktifkan target mulai minggu berjalan. Gunakan `?effectiveWeek=YYYY-MM-DD` untuk menjadwalkan penonaktifan. Target aktif atau nonaktif berlaku sampai ada perubahan berikutnya. Respons `GET` menampilkan `targetCount: null` saat target tidak aktif.

Pekan berlangsung dari Senin sampai Minggu. Progres menghitung check-in berdasarkan tanggal log, termasuk check-in di luar jadwal habit yang sudah tercatat. Check-in bertanggal setelah hari ini di zona akun belum dihitung. Perubahan target tidak mengubah target minggu yang sudah berakhir. Penghapusan check-in langsung memperbarui jumlah progres. Target dikelola lewat REST, sedangkan check-in tetap dapat ditulis lewat REST dan sync.

## Habit Reminders

`GET`, `PUT`, dan `DELETE /api/workspaces/{workspaceId}/habits/{habitId}/reminder` membaca, menetapkan, dan menghapus pengingat. Body PUT seperti `{"localTime":"08:00"}` memakai waktu lokal dan zona akun. Pengingat hanya berlaku pada hari dalam jadwal habit yang aktif dan belum dicentang. Pengiriman FCM bersifat best-effort. Scheduler melewati jadwal yang tertinggal lebih dari 15 menit.

## Habit templates

`GET /api/habits/templates` mengembalikan katalog untuk akun yang sudah login, termasuk kategori, nama Inggris (`name`), nama Indonesia (`nameId`), emoji, jadwal, dan saran target durasi opsional. Pemilihan template mengisi draft di klien. Klien membuat habit melalui `POST /api/habits` setelah pengguna menyimpan draft.

Migrasi Liquibase `016-habit-templates` membuat tabel dan mengisi 70 template. Katalog kembali ketika database kosong dibuat ulang melalui Liquibase. Untuk menambah template setelah migrasi diterapkan, gunakan changeset baru. Kategori dan contoh aktivitas mengacu pada [American Time Use Survey](https://www.bls.gov/news.release/atus.htm) dan [WHO tentang aktivitas fisik](https://www.who.int/europe/publications/i/item/9789240014886). Durasi dan jadwal awal adalah saran Dayora yang bisa diubah.

## Habit counter

`GET /api/habit-counter` membaca sesi aktif, sesi terakhir, dan waktu server. `POST /api/habit-counter` menerima `habitId`, memulai counter pada tingkat akun, dan menjeda Focus yang sedang berjalan. `POST /api/habit-counter/{id}/finish` mengakhiri counter. Backend mencatat progres otomatis untuk durasi lebih dari tiga menit. Endpoint habit, target, dan pengingat tingkat akun berada di `/api/habits`; rute workspace tetap tersedia untuk kompatibilitas.

Migrasi Liquibase `015-habit-goal-alarm` menambahkan penyimpanan batas waktu alarm per sesi. Jika habit memiliki target durasi, respons sesi memuat `goalAlarmAt` berdasarkan waktu mulai dan target saat sesi dibuat. Scheduler mengklaim alarm satu kali per sesi. Sesi yang selesai sebelum target dilewati. Setelah commit, backend mengirim pesan FCM `habit_goal_reached` ke Android. Counter tetap dapat berjalan setelah alarm.

## Notes

`GET /api/notes?q=catatan+pekan&workspaceId=<uuid>` mencari judul dan isi. Semua kata pencarian harus cocok. Parameter workspace opsional dan pencarian dibatasi 100 hasil. Create dan update menerima `bodyFormat` dengan nilai `PLAIN_TEXT` atau `MARKDOWN`. Catatan baru default ke teks biasa dan update yang tidak mengirim format mempertahankan format sebelumnya. Server menyimpan sumber Markdown sebagai teks. Klien yang menampilkan pratinjau perlu merendernya secara aman. Sync `NOTE` menerima field yang sama, dan payload lama menggunakan teks biasa sebagai default.

## Docker deployment

```bash
cp .env.example .env
# Isi DATABASE_URL, DATABASE_USERNAME, DATABASE_PASSWORD.
# Set SESSION_COOKIE_SECURE=true di HTTPS production.
docker compose up -d --build
```

`compose.yaml` root membangun backend dan frontend. Frontend Nginx meneruskan `/api` dan `/actuator` ke backend. Cloudflare Tunnel meneruskan traffic ke frontend internal pada `http://frontend:80`; atur Public Hostname di Cloudflare Tunnel ke service tersebut. Backend/frontend tidak dipublikasikan langsung ke host. Database eksternal diatur melalui `DATABASE_*`; tidak ada PostgreSQL container pada stack deploy ini.

FCM opsional. Simpan service-account JSON di luar repo dan isi `FIREBASE_CREDENTIALS_FILE` dengan lokasi file sumber. `deploy.sh` menempatkan file di direktori `secrets` privat pada server, lalu memasangnya secara read-only. Container backend mendapat izin baca melalui `FIREBASE_CREDENTIALS_GID`. Untuk menjalankan Compose secara manual, isi nilai tersebut dengan GID file dan pastikan grup memiliki izin baca.

- `GET /actuator/health`
- `GET /api/auth/csrf`
- `POST /api/auth/login` — form fields `username`, `password`, dengan header CSRF.
- `GET /api/auth/me`
- `POST /api/auth/activity` memperbarui masa aktif sesi perangkat dan cookie `SESSION` dengan header CSRF.
- `POST /api/auth/logout` mengakhiri sesi perangkat yang mengirim permintaan.
- `GET /api/auth/sessions` mengembalikan sesi aktif akun, termasuk nama perangkat, waktu masuk, waktu aktivitas terakhir, dan penanda sesi saat ini.
- `DELETE /api/auth/sessions/{id}` mencabut satu sesi lain milik akun dan mengembalikan `204`. ID pada daftar bersifat publik dan berbeda dari nilai cookie. Aksi pada sesi saat ini mendapat `400`, dan sesi yang tidak tersedia mendapat `404`.
- `DELETE /api/auth/sessions/others` mencabut semua sesi aktif lainnya dan mengembalikan `{"count":…}`. Kedua aksi pencabutan memerlukan header CSRF.
- `GET /api/tasks`, `POST /api/tasks`, `GET|PUT|DELETE /api/tasks/{id}`
- `GET /api/calendar`, `POST /api/calendar`, `PUT|DELETE /api/calendar/{id}`
- `POST /api/focus`, `GET /api/focus/status`, `GET /api/focus/current`, `GET /api/focus/history`, `POST /api/focus/{id}/{pause|resume|complete|cancel|next}`
- `GET|PUT /api/settings`
- `PUT|DELETE /api/push/token` — JSON body `{"token":"..."}`; authenticated + CSRF protected.

Sesi login disimpan di PostgreSQL dan bertahan selama backend menggunakan database yang sama. Cookie `SESSION` bersifat persisten, `HttpOnly`, dan `SameSite=Lax`. Aktifkan `SESSION_COOKIE_SECURE=true` untuk deployment HTTPS di belakang reverse proxy.

Setiap perangkat harus masuk ulang pada akses berikutnya setelah 24 jam tanpa aktivitas yang tercatat. Membuka kembali Dayora atau berinteraksi di foreground dapat memperpanjang sesi yang masih berlaku. Polling Focus, FCM, dan pekerjaan sinkronisasi background tidak memperpanjangnya. Sesi lama yang tersimpan di memori backend perlu dibuat kembali dengan login satu kali ketika versi ini pertama kali digunakan.

Web dan Android menyediakan pengelolaan sesi di **Settings → Signed-in devices**. Pencabutan berlaku di server segera setelah transaksi selesai. FCM bertindak sebagai pemberitahuan ke perangkat yang token push-nya sudah tertaut ke sesi itu. Klien mengonfirmasi status sesi ke server sebelum kembali ke halaman login. Jika push tertunda atau perangkat sedang offline, permintaan terautentikasi berikutnya akan ditolak. Migrasi mempertahankan sesi JDBC yang sudah ada, dan label perangkat sesi lama bisa tampil sebagai `Unknown device` hingga login berikutnya.

`GET /api/focus/status` membaca `current` (sesi aktif atau `null`), `latest` (sesi terbaru atau `null`), dan `epochMillis` (jam server) dalam satu transaksi per akun. Web dan Android menggunakan respons ini untuk menghitung counter dan mengikuti perubahan sesi dari perangkat lain. Aksi Focus melalui REST memicu FCM setelah commit. Klien yang menerima FCM mengambil status terbaru, termasuk tab web tersembunyi yang masih bisa menerima pesan dari service worker. Scheduler backend memproses fase Pomodoro yang mencapai batas waktu.

Web memakai FCM untuk memperbarui Today, Focus, dan mini player setelah browser berhasil mendaftarkan token. Polling cadangan sekitar 10 detik hanya berjalan ketika FCM belum siap atau status server belum berhasil dimuat. Android tetap mengecek secara berkala saat aplikasi atau layanan timer berjalan.

## Curl smoke test

Login memakai session cookie + CSRF token:

```bash
BASE=http://localhost:8080
curl -c cookies.txt "$BASE/api/auth/csrf"
curl -c cookies.txt -b cookies.txt -X POST "$BASE/api/auth/login" \
  -H 'Content-Type: application/x-www-form-urlencoded' \
  -H 'X-XSRF-TOKEN: <csrf-token>' \
  --data-urlencode username=admin --data-urlencode password='change-this-password'
curl -b cookies.txt "$BASE/api/auth/me"
curl -b cookies.txt "$BASE/api/tasks"
```

## FCM invalidations

Optional FCM uses Google Application Default Credentials. Set `GOOGLE_APPLICATION_CREDENTIALS` to a protected service-account JSON path and `FIREBASE_PROJECT_ID` to the Firebase project ID (see root `.env.example`). Never put the service-account JSON in `.env`, Git, or the Android app. For deployment, mount it as a read-only secret file and set the path in the environment. Without project ID or valid ADC, startup continues with a warning; push stays disabled.

After login and each Firebase token refresh, Android registers with authenticated `PUT /api/push/token`; logout unregisters with `DELETE /api/push/token`. Both accept `{"token":"..."}` and require session cookie plus CSRF header (`X-XSRF-TOKEN`). Token must be nonblank and at most 4096 characters. Registration is idempotent and transfers a token when another account registers it. Stored token is durable; unregister only removes the caller's token.

Sync invalidations include a `cursor`. On Android, `focus_invalidated` uses HIGH priority and `sync_invalidated` uses NORMAL priority. Android fetches the authoritative focus state, updates local block state, and refreshes the visible notification for an already-running focus foreground service. An Android `habit_goal_reached` payload uses HIGH priority and carries `timerId` and `habitName`. Its FCM time to live is five minutes. Android deduplicates the notification by timer ID when the visible counter and FCM both reach the same target. Delivery depends on Firebase and Android background policy.

Dispatch uses a bounded asynchronous queue after transaction commit. Saturation drops the invalidation and logs owner ID; clients must reconcile through sync. Firebase `UNREGISTERED` tokens are removed. Other send failures log error category only; token values and credentials are never logged.

Untuk uji pengiriman, gunakan project Firebase dan akun Dayora test dengan satu perangkat atau emulator Google Play. Hubungkan aplikasi ke backend test, login, lalu periksa `GET /api/push/status` untuk memastikan FCM aktif dan token terdaftar. Atur reminder habit pada waktu lokal terdekat, biarkan habit belum dicentang, lalu pindahkan aplikasi ke background. Catatan backend `FCM accepted` membuktikan penerimaan oleh Firebase. Verifikasi pengiriman selesai setelah notifikasi terlihat di perangkat.

## OIDC dalam roadmap

Dependensi OAuth2 client dan resource server sudah ada. Login OIDC masih memerlukan konfigurasi security chain, pemilihan provider, serta alur eksplisit untuk menautkan `(issuer, subject)` ke akun Dayora.

## Activity dan Screen Time

Semua endpoint di bawah memakai autentikasi akun Dayora. Data Activity berlaku untuk akun, dengan filter perangkat opsional. Workspace tetap tersedia pada interval Focus untuk membuka aktivitas dari sesi terkait.

| Endpoint | Kegunaan |
| --- | --- |
| `PUT /api/activity/devices/{id}` dan `GET /api/activity/devices` | Daftarkan UUID perangkat yang stabil dengan `name`, `platform` dan pilihan eksplisit `syncEnabled`. Platform yang tersedia adalah `ANDROID`, `MACOS`, `WINDOWS`, `LINUX`, dan `BROWSER`. |
| `POST /api/activity/devices/{id}/events` | Kirim maksimal 500 event per batch ketika sinkronisasi diaktifkan. Respons berisi jumlah `stored`, `duplicates`, dan `ignored`. |
| `GET /api/activity/devices/{id}/icons/missing` | Android membaca maksimal 100 paket aplikasi dari riwayat perangkat yang belum memiliki ikon. Gunakan paket terakhir sebagai `after` untuk halaman selanjutnya. |
| `PUT /api/activity/devices/{id}/icons` | Android dengan sinkronisasi aktif dapat mengirim hingga 40 ikon dalam `{"icons":[{"target":"com.example.app","png":"…"}]}`. Server menerima PNG Base64 berukuran 48 × 48 piksel untuk aplikasi yang tercatat pada perangkat tersebut. |
| `GET /api/activity/icons?targets=…` | Baca ikon maksimal 40 paket yang dipisahkan koma dari akun yang sedang login. |
| `GET /api/activity/timeline` | Gunakan `from` dan `to` sebagai waktu ISO 8601. Filter opsionalnya `deviceId` dan `category`. Gunakan `after` dari `nextCursor` untuk halaman berikutnya. |
| `GET /api/activity/contexts` | Ambil interval Focus dan Habit sesuai rentang waktu ISO 8601. Pakai hasilnya untuk memberi konteks pada timeline. |
| `GET /api/activity/report` | Gunakan `from` dan `to` sebagai tanggal inklusif. Filter opsionalnya `timezone`, `deviceId`, dan `category`. Zona waktu bawaan mengikuti akun. |
| `GET/POST/DELETE /api/activity/exclusions` | Kelola pengecualian berdasarkan `targetType` dan `target`. Pengecualian domain juga berlaku pada subdomain dan fitur di domain itu. |
| `DELETE /api/activity/history` | Hapus event yang beririsan dengan rentang waktu ISO 8601 `from` sampai `to`, dengan `deviceId` opsional. Tanpa rentang, hapus riwayat hingga waktu permintaan. Backend juga mengabaikan pengiriman ulang yang beririsan dengan rentang yang dihapus. |
| `GET/POST /api/activity/rules` dan `PUT/DELETE /api/activity/rules/{id}?baseRevision=…` | Kelola aturan akun atau perangkat dengan revisi untuk mencegah penimpaan perubahan antarperangkat. |
| `PUT/DELETE /api/activity/devices/{id}/daily-limits/{app}` | Atur atau hapus batas harian aplikasi pada satu perangkat. `PUT` menerima `limitSeconds` (1–86.400) dan `timezone` IANA. Kedua operasi mengembalikan `204` serta mempertahankan aturan untuk akun dan perangkat lain. |
| `GET /api/activity/devices/{id}/policy` | Ambil pengecualian, status Focus, dan aturan untuk perangkat. Aturan batas durasi bertanda `requiresLocalUsage` agar perangkat bisa menerapkannya berdasarkan data lokal saat offline. |

Android menyediakan pengaturan di **Activity → Limits**. Isi durasi 1–1.440 menit atau kosongkan kolom untuk menghapus batas perangkat. Android menghitung total penggunaan aplikasi melalui Usage Access sejak tengah malam pada zona yang disimpan bersama aturan. Layanan Accessibility memblokir aplikasi saat total mencapai batas, termasuk di luar Focus. Aturan akun yang sudah disetel juga berlaku.

Android menyediakan **Activity → Rules → Block Shorts, Reels or Stories** untuk membuat aturan target `FEATURE`, misalnya `com.google.android.youtube/shorts`. Android menerapkan blokir langsung, jadwal, Focus, batas harian, dan batas per sesi pada fitur yang dikenali. Backend menyimpan aturannya, sedangkan Android menghitung durasi kuota secara lokal pada setiap perangkat. Jika pencatatan aktif, peristiwa pemblokiran dapat dicatat sebagai `BLOCKED` dengan `targetType=FEATURE` dan paket asal pada `application`.

Migrasi `017-activity-app-icons` menyimpan satu ikon PNG per paket dan akun. Sinkronisasi Android mengisi ikon dari riwayat yang sudah ada jika aplikasi masih terpasang dan dapat diakses. Penghapusan riwayat ikut membersihkan ikon yang sudah kehilangan semua entri terkait.

Contoh batch penggunaan browser yang masih bisa dikelompokkan ke aplikasi desktop.

```json
{
  "events": [
    {
      "id": "7bd372a9-4af9-45d2-b51d-e6cbb40314f9",
      "kind": "USAGE",
      "targetType": "FEATURE",
      "target": "youtube.com/shorts",
      "application": "com.google.chrome",
      "category": "ENTERTAINMENT",
      "startedAt": "2026-12-02T09:00:00Z",
      "endedAt": "2026-12-02T09:03:00Z"
    }
  ]
}
```

- Gunakan `USAGE` untuk interval penggunaan, `BLOCKED` untuk percobaan yang diblokir pada satu waktu, dan `STATE` dengan tipe `DEVICE` untuk interval `idle`, `locked`, dan `paused`. Pecah interval di atas 24 jam. ID event stabil saat retry. Isi berbeda dengan ID yang sama menghasilkan HTTP 409 dan membatalkan batch. Klien browser dapat memakai UUID perangkat fisik yang sama untuk mengaitkan penggunaan browser dan desktop.
- Ringkasan durasi menggunakan milidetik dan menggabungkan interval yang tumpang tindih untuk total unik. Kelompok perangkat, kategori, aplikasi, dan situs masing-masing tetap bisa dibandingkan. Interval tidak aktif mengurangi durasi penggunaan perangkat tersebut. Percobaan blokir dihitung terpisah.
- Ambil aplikasi dari ID paket atau executable, situs dari domain, dan fitur dari pengenal seperti `youtube.com/shorts`. Payload tidak memerlukan URL penuh, judul dokumen, isi pesan, atau ketikan. Pengecualian menghentikan penerimaan event berikutnya. Gunakan penghapusan riwayat untuk data yang sudah tersimpan.
- Aturan mendukung `BLOCK_NOW` dengan `until` opsional, `SCHEDULE` dengan `schedule` berisi `timezone`, `startsAt`, `endsAt`, dan `weekdays` (Senin bernilai 1), `DAILY_LIMIT` dengan `limitSeconds` dan `limitTimezone` opsional, `SESSION_LIMIT` dengan `limitSeconds`, serta `FOCUS` selama fase kerja berjalan. Perangkat menjalankan pemblokiran; API menyediakan konfigurasinya dan status aturan berbasis waktu.
- Interval Focus mulai direkam saat migrasi 012, termasuk fase kerja yang sedang berjalan. Riwayat jeda pada sesi yang telah selesai sebelum migrasi tidak direkonstruksi.
