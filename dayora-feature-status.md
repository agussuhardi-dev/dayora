# Dayora — Status Fitur

> Terakhir diaudit: 2026-12-03
> README adalah target produk. Status di bawah memisahkan fitur tersedia, parsial, dan belum ada.

## Ringkasan enam pilar

| Pilar README | Status sekarang | Sudah ada | Belum ada / batasan |
|---|---|---|---|
| **Plan** | Tersedia di web dan Android | Calendar mendukung event dan Time Block dengan relasi task/project. Android memiliki agenda harian dan mingguan serta pemilih tanggal dan waktu | Drag untuk memindah atau mengubah akhir blok tersedia di web |
| **Focus** | Parsial | Count Up dan Pomodoro dengan status dan counter lintas web dan Android, riwayat, Android focus blocking, Wear, FCM | Uji FCM dan perubahan status langsung di perangkat, app blocking web |
| **Track** | Tersedia di web dan Android | Riwayat fokus, catatan waktu manual dengan opsi task, ringkasan Analytics, dan laporan harian dengan zona laporan | Pembuatan catatan manual memerlukan koneksi backend |
| **Tasks** | Tersedia di web dan Android | CRUD, prioritas, due date, status kustom, label, assignment project, serta pengelolaan dan progres project | Android menautkan project dan label setelah task tersinkronisasi |
| **Habits** | Tersedia di web dan Android | Jadwal harian atau mingguan, check-in berdasarkan tanggal, streak, target mingguan, dan pengaturan pengingat | Pengiriman FCM masih perlu diuji di perangkat yang terhubung ke project Firebase uji |
| **Workspace** | Tersedia di web dan Android | Personal dan multi-workspace, pengaturan status dan label, Projects, serta Notes dengan pencarian judul/isi dan editor Markdown | Pratinjau Markdown Android mendukung judul, daftar, teks tebal/miring, serta cuplikan kode |

## Audit backend dan skema

- Sesi login web dan Android memakai PostgreSQL dan bertahan setelah restart backend. Sesi perangkat berakhir setelah 24 jam tanpa aktivitas pengguna. Polling Focus dan sinkronisasi background tidak memperbarui masa aktif.
- **Settings → Signed-in devices** di web dan Android menampilkan waktu masuk dan aktivitas terakhir. Pengguna dapat mengeluarkan satu perangkat atau semua perangkat lain. Uji HTTP mencakup penolakan sesi yang dicabut, perlindungan sesi saat ini, dan isolasi antar akun. Pengiriman FCM untuk sign-out jarak jauh masih perlu diuji dengan project Firebase dan perangkat aktif.
- Baseline Liquibase membangun skema aktif dari PostgreSQL kosong. Model domain utama serta infrastruktur sync, JDBC session, FCM, dan Wear dipertahankan.
- Time Block memakai `calendar_event` dengan `kind` dan referensi project opsional. Relasi workspace divalidasi di database. Timetable bisa membaca rentang Calendar yang sama.
- Catatan fokus dan manual berbagi `time_entry` dengan atribut `source`. Catatan manual bisa diubah melalui REST. Keduanya tersedia lewat bootstrap dan pull sync.
- Habit dan check-in memakai relasi owner yang sama, dengan satu check-in per tanggal. REST dan sync menerapkan validasi jadwal yang sama.
- Habit Goals menyimpan perubahan target mingguan tanpa mengubah riwayat target minggu sebelumnya. Progres dihitung langsung dari check-in.
- Habit Reminders memakai jadwal lokal akun dan hanya dikirim ketika habit aktif pada hari tersebut dan belum tercatat selesai.
- Notes mendukung pencarian PostgreSQL dan format Markdown melalui REST dan sync. Analytics menyediakan laporan harian dengan pembagian waktu manual pada batas tanggal.
- Detail kontrak API, dependensi skema, dan petunjuk database kosong ada di [README backend](backend/README.md#baseline-database).

## Perbaikan fokus yang sudah diterapkan

### Backend
- Mutation `FOCUS_SESSION` melalui sync ditolak; lifecycle memakai Focus API.
- Baseline Focus menjamin satu sesi RUNNING/PAUSED per akun dan satu `time_entry` per sesi.
- Insert `time_entry` idempotent.
- Lock owner dilakukan sebelum lock focus session.
- `GET /api/focus/status` mengambil sesi aktif, sesi terbaru, dan waktu server dalam satu transaksi per akun.
- Scheduler hanya mengambil maksimal 100 Pomodoro overdue; fase setelah downtime mulai saat recovery, tanpa catch-up historis.
- Next setelah Pomodoro diakhiri lebih awal memulai istirahat pendek. Istirahat panjang mengikuti jumlah fase fokus yang selesai sesuai durasi.
- Detail phase FCM hanya dikirim untuk Pomodoro RUNNING.

### Frontend
- Pomodoro Next memakai `/api/focus/{id}/next`.
- Invalidation yang datang saat mutation diproses setelah mutation selesai.
- Mutation timeout/error melakukan authoritative recovery tanpa mengulang mutation.
- FCM Focus yang diterima di foreground atau lewat service worker memicu refresh status tab Dayora melalui `InvalidationService`.
- Clock tampilan di Today dan Focus berjalan saat sesi `RUNNING` dan tab terlihat. Polling cadangan di web berhenti ketika FCM terdaftar dan status server sudah berhasil dimuat.
- Calendar web membaca state server dan menyediakan opsi untuk meninjau serta menyimpan ulang event lokal lama ke workspace yang sama. Acara contoh lama disaring.

### Android / Wear
- Status tanpa sesi aktif menghapus sesi aktif lama dari penyimpanan lokal dan melepas blocker. Layanan timer berhenti kecuali mode selalu berjalan di background diaktifkan.
- Block state disimpan sebelum best-effort start FGS.
- Pengambilan/registrasi token FCM diberi timeout dan tidak menghalangi focus reconciliation.
- Android langsung mengambil status saat dibuka dan setelah menerima FCM Focus. Refresh berkala berjalan selama aplikasi terbuka atau layanan timer aktif, termasuk saat jeda dan istirahat.
- Aksi fokus phone langsung mencoba sinkronisasi Wear.
- Wear me-resolve node dan retry sekali jika node lama gagal/recipient nol.
- Phone mengirim `serverNow`; watch menyimpan offset untuk timer.

## Android

- Navigasi utama memakai Material 3. Notes, Projects, Analytics, Time Entries, dan Workspace Settings bisa dibuka dari **More**. Izin Accessibility diperlukan untuk pemblokiran aplikasi ketika Focus aktif.
- Tasks dan Planner mempertahankan antrean perubahan lokal. Halaman Habits, Notes, Projects, Analytics, Time Entries, dan Workspace Settings memanggil REST dalam lingkup workspace aktif. Setelah perubahan disimpan, halaman mengambil data terbaru.
- Foto, indikator loading animasi, dan tiga efek suara diunduh dari sumber publik dan disertakan di APK. Efek suara bisa diaktifkan dari Settings. [Sumber dan lisensi aset](android/ASSETS.md).

## Validasi terakhir

- Backend lulus 59 tes dengan Java 25 dan PostgreSQL 18, termasuk perubahan sesi Focus dan pencatatan waktu ketika Count Up mencapai batas.
- Uji HTTP dengan dua sesi login independen pada satu akun lulus untuk Start, Pause, Resume, Stop, Next, dan Cancel. Counter tetap pada nilai yang sama selama jeda.
- Frontend lulus 76 tes dan build produksi, termasuk pemulihan sesi, pembaruan Focus lintas perangkat, dan penghentian polling ketika FCM siap. Build masih melaporkan warning ukuran stylesheet halaman Focus. Smoke test Chrome untuk halaman utama tercatat lulus pada audit sebelumnya.
- Android lulus 5 unit test dan menghasilkan APK debug. Wear berhasil dikompilasi.
- Uji Android di emulator dengan backend PostgreSQL lokal lulus untuk login, membuka Tasks dan Time Block, check-in habit, membuat catatan dan entri waktu, serta membaca Projects, Analytics, dan Workspace Settings. Focus di emulator mengikuti Start, Pause, dan Stop dari klien HTTP lain melalui polling. Pengiriman FCM langsung masih perlu diuji.
- Uji restart mempertahankan login saat cookie browser dimuat kembali dan saat Android dimulai ulang di emulator. Uji integrasi sesi memverifikasi bahwa polling tidak memperpanjang sesi dan logout mengakhiri sesi perangkat terkait.

## Aturan pengembangan

- Server adalah sumber kebenaran focus session; FCM hanya trigger fetch/reconciliation.
- Jangan menambah fitur yang dianggap sudah ada tanpa memeriksa modul/API di repository.
- Entity tersinkronisasi perlu owner scoping dan revision/optimistic locking sesuai pola yang berlaku.
- Schema dikelola Liquibase: `backend/src/main/resources/db/changelog/changes/`.
- Invalidasi lintas perangkat memakai FCM. Klien mengambil data terbaru lewat REST atau sync.
