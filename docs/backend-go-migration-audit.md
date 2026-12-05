# Audit Migrasi Backend Dayora dari Spring ke Go

Buat backend Go di `backend-go/` dan gunakan backend Java sebagai acuan perilaku selama migrasi. Basis data target tetap PostgreSQL. Buat satu baseline SQL untuk instalasi baru, dengan jalur impor terpisah jika data lama perlu dipertahankan. Pindahkan Analytics lebih dulu untuk menguji kontrak dan mengukur biaya runtime. Pindahkan write path bersama dengan aturan transaksi, kompatibilitas klien, dan pengujian konkurensinya.

## Temuan utama

| Prioritas | Temuan di kode Java | Implikasi untuk Go |
| --- | --- | --- |
| Tinggi | Android punya antrean Room yang mengulang request per fitur. Create task mengirim header `Idempotency-Key`. Untuk sebagian POST lain, hasil jaringan yang ambigu disimpan sebagai `uncertain`. Spring juga menyediakan protokol batch `/api/sync`. | Uji kedua jalur secara terpisah. Protokol batch memiliki receipt sendiri. Meniru batch saja akan melewatkan jalur Android yang saat ini dipakai. [Data.kt](../android/app/src/main/java/dev/agussuhardi/dayora/Data.kt) · [TaskController.java](../backend/src/main/java/app/dayora/task/adapter/in/web/TaskController.java) · [SyncController.java](../backend/src/main/java/app/dayora/sync/SyncController.java) |
| Tinggi | REST dan sync sama-sama menulis Project, Note, Habit, Workspace, dan Settings. Task dan Calendar sudah memakai service bersama untuk sebagian besar operasi. Update Project di REST mempertahankan nilai `archived` saat field absen. Sync memakai default `false`, sehingga update dapat membuka kembali project yang diarsipkan. | Buat operasi domain bersama. Rekam perbedaan lama dalam fixture dan putuskan koreksi perilakunya secara eksplisit. Usulan untuk update parsial adalah mempertahankan `archived` bila absen di kedua jalur. [ProjectController.java](../backend/src/main/java/app/dayora/project/ProjectController.java) · [SyncController.java](../backend/src/main/java/app/dayora/sync/SyncController.java) · [NoteService.java](../backend/src/main/java/app/dayora/note/NoteService.java) |
| Tinggi | Trigger menurunkan nama tipe dan payload sync dari nama tabel dan kolom. Penghapusan `task.status` akan menghilangkan field `status` dari payload sync bila proyeksi tetap generik. Hitungan task selesai di Project juga membaca kolom tersebut. | Sebelum menghapus kolom, alihkan hitungan Project ke kategori status dan buat proyeksi yang mempertahankan `status` serta `statusId` di REST, snapshot, dan perubahan sync. Uji backfill dan arsip status. [baseline-05-domain-triggers.sql](../backend/src/main/resources/db/changelog/changes/baseline-05-domain-triggers.sql) · [ProjectController.java](../backend/src/main/java/app/dayora/project/ProjectController.java) |
| Tinggi | `account_event_counter` dipakai oleh trigger untuk cursor sync dan oleh `AccountEvents` untuk urutan invalidasi. Penulisan sinkron per akun juga memakai lock ini. | Pertahankan serialisasi perubahan per akun pada versi pertama. Cursor dapat melompat. Jangan asumsikan cursor rapat atau angka tertinggi dari satu batch mewakili perubahan yang sudah diterapkan klien. [AccountEvents.java](../backend/src/main/java/app/dayora/push/AccountEvents.java) · [baseline-05-domain-triggers.sql](../backend/src/main/resources/db/changelog/changes/baseline-05-domain-triggers.sql) |
| Tinggi | Sebagian GET Focus dapat menyelesaikan sesi kedaluwarsa dan memajukan Pomodoro. Penyelesaian fase kerja membuat time entry dengan proteksi duplikasi. Scheduler juga memproses Pomodoro jatuh tempo. | Pertahankan jalur transaksi yang sama untuk handler dan scheduler. Retry atau dua request bersamaan harus menghasilkan paling banyak satu time entry dan satu sesi aktif. [FocusService.java](../backend/src/main/java/app/dayora/focus/application/FocusService.java) · [SpringFocusRepository.java](../backend/src/main/java/app/dayora/focus/adapter/out/persistence/SpringFocusRepository.java) |
| Tinggi | Login memakai form, CSRF, sesi JDBC, bcrypt, dan batas idle aktivitas 24 jam. Endpoint aktivitas memperbarui sesi. Token push yang terikat sesi punya FK dengan penghapusan berantai. | Pertahankan cookie dan kontrak CSRF yang dibaca klien. Pilihan awal yang diusulkan adalah sesi Go baru dengan login ulang terencana dan registrasi ulang token. Pertahankan UUID akun serta origin API agar antrean Android tetap bisa dikaitkan ke akun yang sama. [SecurityConfiguration.java](../backend/src/main/java/app/dayora/identity/adapter/in/web/SecurityConfiguration.java) · [LoginSessionConfiguration.java](../backend/src/main/java/app/dayora/identity/adapter/in/web/LoginSessionConfiguration.java) · [AuthController.java](../backend/src/main/java/app/dayora/identity/adapter/in/web/AuthController.java) · [013-login-session-push.sql](../backend/src/main/resources/db/changelog/changes/013-login-session-push.sql) |
| Sedang | After-commit FCM memakai antrean memori terbatas yang dapat membuang pesan jika penuh. Reminder dan alarm memiliki mekanisme klaim yang berbeda. | Pisahkan kontrak invalidasi best-effort dari kebutuhan pengantaran reminder. Pertahankan eksekusi setelah commit. Tambahkan outbox dengan retry dan deduplikasi jika produk memang membutuhkan pemulihan pengiriman setelah restart. [FcmPushListener.java](../backend/src/main/java/app/dayora/push/FcmPushListener.java) · [HabitReminders.java](../backend/src/main/java/app/dayora/habit/HabitReminders.java) · [HabitGoalAlarms.java](../backend/src/main/java/app/dayora/habit/HabitGoalAlarms.java) |

## Struktur backend Go

```text
backend-go/
  go.mod
  cmd/dayora/          entry point dan wiring
  internal/
    identity/        akun, sesi, otorisasi, settings
    planning/        workspace, task, status, label, project, calendar, note
    focus/           state machine dan time entry terkait
    habit/           check-in, goal, timer, reminder, template
    activity/        perangkat, kebijakan, ingest, laporan penggunaan
    analytics/       ringkasan dan seri harian
    sync/            protokol batch dan receipt
    wear/            pairing, state, dan command
    push/            registrasi token dan pengiriman FCM
    postgres/        koneksi, helper transaksi, dan migrasi
  migrations/
    000001_initial.sql
```

Gunakan `net/http` dan `pgx` dengan pool bersama. Handler menangani decoding, identitas pemanggil, dan pemetaan error. Operasi fitur menangani validasi dan perubahan data. Simpan SQL dekat fitur pemiliknya. Gunakan helper bersama untuk transaksi dan error HTTP. Tambahkan interface ketika ada lebih dari satu implementasi atau kebutuhan tes yang konkret.

- REST, sync, dan Wear menggunakan operasi fitur yang sama jika aksi bisnisnya sama. Adapter masing-masing tetap menerjemahkan default, field absen, dan hasil sesuai kontrak publiknya.
- Teruskan transaksi aktif saat sync memanggil operasi domain. Semua write, receipt, snapshot, dan tombstone dalam satu batch harus ikut commit atau rollback. Hindari transaksi bersarang yang membuka koneksi dan commit mandiri.
- Turunkan `owner_id` dari sesi. Terapkan filter owner, workspace, revisi, dan status soft delete pada query yang relevan. Pertahankan FK komposit untuk relasi satu akun atau workspace dan constraint unik sebagai lapis terakhir saat terjadi race.
- Pertahankan batas waktu request dan worker, shutdown teratur, batas ukuran body, validasi tanggal dan enum, serta pemetaan constraint PostgreSQL ke error yang sesuai. Hindari menampilkan isi error SQL, token, atau payload pribadi di log.

## Baseline PostgreSQL baru

Changelog aktif punya **17 changeset SQL dan menghasilkan 37 tabel aplikasi**. Dump PostgreSQL dari instalasi kosong juga memuat dua tabel pencatatan Liquibase. Kurangi jumlah file dengan menulis satu baseline dari **hasil akhir skema**, termasuk constraint, partial index, generated column, fungsi, dan trigger yang masih dipakai. Simpan changeset Java sebagai riwayat untuk instalasi lama. [Changelog aktif](../backend/src/main/resources/db/changelog/db.changelog-master.yaml)

| Bagian | Keputusan untuk baseline |
| --- | --- |
| DDL historis | Jadikan skema dari PostgreSQL kosong yang telah menjalankan seluruh Liquibase sebagai acuan. Masukkan bentuk akhir kolom dan constraint langsung ke `CREATE TABLE`. Contoh konkret adalah Habit level akun setelah 010, tipe dan sumber timer setelah 014, dan kolom alarm setelah 015. |
| Seed dan backfill | Bawa seed default status, habit, dan katalog template yang dibutuhkan instalasi baru. Pindahkan penyesuaian data historis ke jalur impor. Contohnya pengenalan habit Sleep/Tidur lama, pengisian alarm timer lama, dan kenaikan revisi Habit akibat perubahan scope. Impor harus menjaga hasil seed dan menghindari membuat default dua kali. |
| `spring_session` dan `spring_session_attributes` | Desain satu `auth_session` dengan pemilik, expiry, aktivitas terakhir, dan metadata yang dibutuhkan daftar sesi. Review FK token push, revokasi, logout, dan cleanup sesi kedaluwarsa. Jika login ulang dipilih, pastikan klien bisa mendapatkan sesi dan registrasi push baru setelah cutover. |
| `sync_device` dan `activity_device` | Kandidat satu tabel `device` dengan status registrasi masing-masing fitur. Bootstrap sync saat ini mendaftarkan perangkat dengan UUID. Android Activity menyimpan UUID tingkat akun di preferensi lokal. Gabungkan baris hanya jika identitasnya terverifikasi. Registrasi sync tidak boleh otomatis mengaktifkan unggahan Activity. |
| Wear dan FCM | Pertahankan artefak yang punya lifecycle sendiri. ID Wear berupa string, pairing token habis masa berlaku dan sekali pakai, receipt command menjaga retry, dan token FCM bisa berganti atau dicabut per sesi. Tautkan ke perangkat kanonis hanya jika pemetaannya tersedia. |
| `task.status` dan `task.status_id` | Jadikan `status_id` sumber domain. Jika `status` dilepas dari tabel, hasilkan nilainya dari kategori untuk REST dan sync. Pertahankan aturan `completed_at`, status default, dan pemindahan task saat status diarsipkan. |
| `sync_entity`, `sync_change`, dan `sync_receipt` | Pertahankan fungsi ketiganya di baseline pertama. Masing-masing menyediakan snapshot, riwayat pull, dan hasil operasi idempoten. Penggabungan memerlukan desain ulang bootstrap, retention, serta pemulihan perangkat dengan cursor lama. |
| `focus_session`, `time_entry`, `habit_timer`, dan `activity_focus_period` | Pertahankan lifecycle masing-masing. Riwayat interval kerja Focus menyimpan informasi yang dipakai laporan Activity. Time entry juga mendukung sumber manual. Habit timer punya klaim alarm sendiri. |
| `external_identity` | Kandidat dikeluarkan jika inventaris pemakai dan data mengonfirmasi tabel tidak digunakan. Pencarian source Java tidak menemukan akses langsung ke tabel ini atau konfigurasi login OAuth pada rantai keamanan aktif. |

Acuan konsolidasi. [010-account-habit-counter.sql](../backend/src/main/resources/db/changelog/changes/010-account-habit-counter.sql) · [014-habit-defaults-sleep.sql](../backend/src/main/resources/db/changelog/changes/014-habit-defaults-sleep.sql) · [015-habit-goal-alarm.sql](../backend/src/main/resources/db/changelog/changes/015-habit-goal-alarm.sql) · [016-habit-templates.sql](../backend/src/main/resources/db/changelog/changes/016-habit-templates.sql) · [ActivityUsage.kt](../android/app/src/main/java/dev/agussuhardi/dayora/ActivityUsage.kt)

### Inventaris tabel untuk latihan impor

| Cakupan | Tabel pada skema Java |
| --- | --- |
| Akun dan sesi (5) | `app_user`, `external_identity`, `account_settings`, `spring_session`, `spring_session_attributes` |
| Planning (8) | `workspace`, `project`, `task`, `task_status`, `label`, `task_label`, `calendar_event`, `note` |
| Focus dan Habit (8) | `focus_session`, `time_entry`, `habit`, `habit_log`, `habit_goal`, `habit_timer`, `habit_reminder`, `habit_template` |
| Activity (7) | `activity_device`, `activity_event`, `activity_exclusion`, `activity_purge`, `activity_rule`, `activity_focus_period`, `activity_app_icon` |
| Sync dan perangkat (9) | `account_event_counter`, `sync_device`, `sync_entity`, `sync_change`, `sync_receipt`, `push_device_token`, `wear_device`, `wear_pairing_token`, `wear_command` |

**Instalasi baru.** Terapkan baseline sekali lewat perintah migrasi di pipeline sebelum aplikasi siap menerima trafik. Gunakan ledger versi dan lock agar dua deployment tidak menjalankan DDL yang sama. Tambah file versi baru untuk perubahan setelah baseline dirilis. Bandingkan katalog PostgreSQL dari baseline baru dengan hasil seluruh Liquibase. Catat setiap perbedaan yang disengaja seperti nama tabel sesi, lalu jalankan tes perilaku dengan kedua skema.

**Pemindahan data lama.** Jalankan latihan impor pada salinan database terisolasi. Pindahkan akun, bcrypt hash, PK, FK, revisi, timestamps, dan soft delete. Pertahankan ID proyek, task, habit, log, serta ID pengenal perangkat yang dilihat klien. Untuk menjaga kontinuitas sync, pindahkan snapshot, perubahan, receipt, dan counter dengan cursor asal. Jika perubahan skema memaksa reset, siapkan protokol bootstrap ulang yang menjaga antrean pending dan membedakan cursor lama dari cursor baru. Kontrol trigger capture dan seed selama impor agar penyalinan tidak menghasilkan event atau default tambahan. Setelahnya cek row count per tabel dan akun, orphan, seed, payload, revisi, serta posisi cursor. Sesuaikan sequence identity setelah mengimpor ID eksplisit. Uji restore backup pada database uji sebelum cutover.

## Urutan porting dan bukti kompatibilitas

| Tahap | Cakupan | Bukti sebelum maju |
| --- | --- | --- |
| 0. Bekukan kontrak | Inventaris route dari controller, filter keamanan, Android, Wear bridge, dan web. Simpan fixture respons Java dengan data uji dan waktu yang bisa dikontrol. | Java hijau pada PostgreSQL kosong. Fixture merekam path, method, status, header, bentuk error, null, field absen, pagination, dan timezone. |
| 1. Infrastruktur dan Analytics | Health check, konfigurasi, pool, baseline, serta `/api/analytics/summary` dan `/api/analytics/daily`. Panggil dengan identitas fixture di tes sampai Identity tersedia untuk akses staging. | Hasil Spring dan Go sama untuk hari kosong, perpotongan waktu manual, filter workspace, timezone, dan batas 366 hari. |
| 2. Identity dan Planning | Register, login, logout, CSRF, sesi, revoke, admin, settings, workspace, project, task/status/label, note, calendar. | Uji login web dan Android, sesi kedaluwarsa saat polling, pencabutan, akun nonaktif, isolasi akun, konflik revisi, status lama, note Markdown, dan update Calendar dari klien lama yang menghilangkan field perencanaan. |
| 3. Focus, Tracking, dan Habit | Focus state machine, status dan history, time entry, habit log/streak, goal, reminder, timer, sleep, template. | Jalankan start bersamaan, pause/resume lintas perangkat, auto-expiry, long break, `next` retry, hanya satu time entry, dan Focus versus Habit Counter. Uji check-in berdasarkan tanggal lokal serta pekerja reminder dan alarm paralel. |
| 4. Sync, Activity, Wear, dan Push | Batch offline, ingest, aturan/limits, timeline/report, history purge, ikon, pairing dan command Wear, token dan notifikasi. | Batch gagal sebagian harus rollback utuh. Retry identik mendapat receipt, ID sama dengan isi lain mendapat 409. Uji cursor bertahap, tombstone, timeline overlap dan idle, restore policy, purge yang menolak replay, pairing sekali pakai, retry command, dan FCM setelah commit. |
| 5. Cutover | Compose, Dockerfile, nginx, skrip lokal dan deploy, health check, konfigurasi TLS/proxy dan kredensial FCM. | Android, Wear, dan web lulus smoke test di lingkungan staging. Backup bisa dipulihkan, rencana pemulihan penulisan setelah cutover telah diuji, dan satu backend memegang hak tulis serta scheduler pada satu waktu. |

Bandingkan efek database bersama respons HTTP. Assert status `400/401/403/404/409`, respons `204` tanpa body, dan `null` serta `[]` yang dipakai klien. Di Go, gunakan representasi yang bisa membedakan omitted, explicit null, dan nilai ketika kontrak memerlukannya. Pertahankan percobaan HTTP yang memvalidasi CSRF, scope owner/workspace, tanggal lokal, format timestamp, `sessionKey`, dan pagination. Pakai integration test Java sebagai sumber skenario serta tambah uji diferensial Java/Go pada fixture terpisah. [ApiExceptionHandler.java](../backend/src/main/java/app/dayora/identity/adapter/in/web/ApiExceptionHandler.java) · [Tes backend](../backend/src/test/java/app/dayora) · [Klien web](../frontend/src/app/api.ts)

**Cutover dengan data lama.** Siapkan backup, hentikan write dan scheduler Java, ambil snapshot final, impor dan cocokkan data, lalu alihkan origin yang sama ke Go dan jalankan smoke test. Untuk rollback setelah Go menerima write, gunakan jalur salin balik yang telah dilatih atau pertahankan write freeze sampai keputusan cutover. Mengarahkan nginx kembali ke database Java yang tertinggal akan membuat write baru tidak terlihat. [compose.yaml](../compose.yaml) · [nginx.conf](../frontend/nginx.conf) · [run.sh](../run.sh) · [deploy.sh](../deploy.sh)

## Optimasi yang layak diuji

| Sasaran | Observasi dan eksperimen | Ukuran |
| --- | --- | --- |
| Focus history | Riwayat difilter per workspace setelah hasil dibaca. Pindahkan filter ke SQL, dan pada `next` ambil satu sesi terbaru karena hanya baris pertama yang dibutuhkan. Cocokkan ordering lama. | Baris terbaca, alokasi, dan p95 untuk akun dengan riwayat panjang. [FocusService.java](../backend/src/main/java/app/dayora/focus/application/FocusService.java) |
| Project detail | Handler detail mengambil daftar project workspace lalu memfilter ID. Pakai query terarah dengan owner, workspace, dan ID. | Row scan dan p95 untuk GET detail. [ProjectController.java](../backend/src/main/java/app/dayora/project/ProjectController.java) |
| Sync pull dan bootstrap | Pull menulis last-seen setiap request dan bootstrap mengirim semua snapshot sekaligus sambil memegang lock akun. Ukur churn dan wait lebih dulu. Perubahan freshness, pagination bootstrap, atau retention membutuhkan aturan yang cocok dengan klien. | Lock wait, jumlah write, ukuran response, waktu bootstrap, dan keberhasilan reconnect perangkat lama. [SyncController.java](../backend/src/main/java/app/dayora/sync/SyncController.java) |
| Analytics dan Activity | `summary` memakai beberapa query agregat. `daily` memakai lateral query per tanggal. Activity memakai range/multirange untuk kliping dan penghitungan interval unik. Profilkan dengan `EXPLAIN (ANALYZE, BUFFERS)` pada fixture besar sebelum mengubah SQL atau indeks. | Waktu SQL, rows, buffers, CPU DB, dan kesetaraan angka per zona waktu. [AnalyticsController.java](../backend/src/main/java/app/dayora/analytics/AnalyticsController.java) · [ActivityReports.java](../backend/src/main/java/app/dayora/activity/ActivityReports.java) |
| API dan worker | Tetapkan pool berdasarkan budget koneksi PostgreSQL untuk seluruh replika. Gunakan transaksi singkat, klaim job yang aman, serta batas concurrency FCM. Ukur poll scheduler dan FCM drop pada beban representatif. | RSS idle dan beban, startup, throughput, p95/p99, error rate, pool wait, job lag, dan pengiriman push gagal. |

Bandingkan Spring dan Go di host dan konfigurasi PostgreSQL yang sama. Gunakan data kecil dan data besar, campuran baca/tulis yang sama, dan sertakan sync dan Activity selain Analytics. Batas memori Compose Spring sebesar 768 MB adalah konfigurasi. Target penghematan perlu ditetapkan setelah baseline pemakaian aktual tersedia.

## Status verifikasi

Semua **75 tes Java lulus** dengan `DAYORA_POSTGRES_TEST=true` pada PostgreSQL 18 sementara yang dimulai dari database kosong. Liquibase berhasil menjalankan 17 changeset. Dump skema mencatat 37 tabel aplikasi, 9 fungsi, dan 14 trigger. Pengiriman FCM ke layanan eksternal memakai konfigurasi nonaktif saat pengujian.

Go sekarang dipakai oleh launcher lokal dan konfigurasi deployment di repo. Latihan impor menggunakan fixture Spring dan PostgreSQL terpisah telah lulus. Pencocokan ID perangkat pada data produksi, pengukuran performa lintas backend, dan perpindahan produksi masih terbuka. [Cara menjalankan dan memindahkan database](../backend-go/README.md)
