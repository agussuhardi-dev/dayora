# Dayora — Status Fitur

Terakhir diaudit pada 3 Desember 2026 berdasarkan kode di workspace dan hasil pengujian yang tercatat. Status deployment produksi tidak diaudit.

## Ringkasan status

| Status | Fitur utama | Detail |
|---|---|---|
| **Tersedia** | Planner, Focus/Pomodoro, Time Entries, Analytics, Tasks, Habits, Workspace, dan Notes di web dan Android. | [Enam pilar](#enam-pilar) |
| **Tersedia** | Screen Time dan blokir aplikasi di Android, laporan Activity di web dan Android, serta pengelolaan perangkat login. | [Screen Time](#screen-time-dan-pemblokiran) · [Akun dan perangkat](#akun-platform-dan-operasional) |
| **Parsial** | Offline lintas modul, pendamping Wear OS, suspensi Device Owner, serta dukungan backend untuk domain dan fitur aplikasi. | [Screen Time](#screen-time-dan-pemblokiran) · [Platform](#akun-platform-dan-operasional) |
| **Pending verifikasi** | FCM langsung, skenario blocker/batas harian pada HP fisik, Wear OS pada jam fisik, serta backup dan restore. | [Verifikasi](#pending-verifikasi-dan-rilis) |
| **Pending rilis** | Batas harian per aplikasi Android sudah lulus uji emulator. Rilis memerlukan backend dan APK terbaru. | [Rilis](#pending-verifikasi-dan-rilis) |
| **Belum dibuat** | Collector desktop, ekstensi browser, dan pemblokiran bagian aplikasi seperti Stories dan Reels. | [Backlog fitur](#backlog-fitur) |
| **Dihapus** | WebSocket dan halaman terpisah `/focus` serta `/projects`. | [Rute dan mekanisme lama](#rute-dan-mekanisme-yang-dihentikan) |

## Enam pilar

| Pilar | Status | Yang sudah tersedia | Batas saat ini |
|---|---|---|---|
| **Plan** | Tersedia di web dan Android | Event kalender, planner, timetable dan time block dengan zona waktu serta relasi task/project opsional. Web punya tampilan minggu dan bulan, drag, dan resize. Android punya agenda harian/mingguan dan pemilih tanggal serta waktu. | Drag dan resize tersedia di web. Recurrence dan integrasi kalender eksternal belum dibuat. |
| **Focus** | Tersedia di web dan Android, parsial di Wear OS | Count Up, Pomodoro, start/pause/resume/complete/cancel, perpindahan fase, riwayat sesi, pengaturan durasi, dan task opsional. Timer web ada di Today, termasuk mini player di browser yang mendukungnya. Android punya notifikasi timer serta pemblokiran aplikasi. | Pengiriman FCM langsung dan regresi lifecycle Android/Wear OS masih pending verifikasi perangkat fisik. |
| **Track** | Tersedia di web dan Android | Focus otomatis mencatat durasi aktual. Time Entries mendukung catatan manual dan relasi task opsional. Analytics memuat ringkasan serta laporan harian per workspace dan zona laporan. Web menampilkan durasi dalam format mudah dibaca, tanggal terbaru di atas, dan pagination. | Pembuatan catatan manual memerlukan koneksi. Screen Time dan cakupan perangkat dijelaskan di bawah. |
| **Tasks** | Tersedia di web dan Android | Buat, ubah, hapus, atur prioritas, deadline, custom status, label, dan project. Project punya progres task dan arsip. | Android mengaitkan project dan label setelah task tersinkronisasi. Subtask dan pengulangan task belum dibuat. |
| **Habits** | Tersedia di web dan Android | Habit counter di tab **Today → Habits**, pilihan habit berbentuk tombol, ikon/emoji, warna, jadwal setiap hari atau hari yang dipilih, streak, target durasi harian, target mingguan, dan pengingat dengan audio. | Pengiriman pengingat end-to-end lewat Firebase masih pending verifikasi perangkat. |
| **Workspace** | Tersedia di web dan Android | Workspace Personal otomatis, pengelolaan multi-workspace, status, label, Projects, dan Notes. Notes mendukung pencarian judul serta isi, teks biasa, editor dan pratinjau Markdown. | Pratinjau Markdown Android mendukung judul, daftar, teks tebal/miring, dan cuplikan kode. Berbagi workspace dan kolaborasi antarakun belum dibuat. |

### Timer dan pengingat

- Backend menyimpan status kanonis, waktu server, sesi aktif, dan sesi terbaru. FCM memicu klien mengambil status lewat REST. Polling cadangan di web berhenti setelah FCM dan pembacaan status berhasil.
- Scheduler backend menyelesaikan fase Pomodoro yang mencapai batas durasi. Pergantian fase diproses oleh server, termasuk pemulihan setelah restart.
- Android mengecek jendela yang aktif saat status Focus berubah. Saat aplikasi dengan aturan blokir Focus atau layar blokir terlihat, Android mengecek server sekitar setiap lima detik sebagai cadangan. Setelah blokir dilepas, pengguna kembali ke aplikasi yang sedang dipakai.
- Habit berlaku di tingkat akun. Memulai habit counter menjeda Focus atau Pomodoro yang sedang berjalan. Backend mencatat progres otomatis ketika counter diakhiri setelah **lebih dari tiga menit**. Durasi tiga menit atau kurang belum memenuhi syarat.
- Pengingat habit mengikuti hari yang dipilih dan zona waktu akun. Pengingat hanya dikirim ketika habit aktif pada hari tersebut dan progresnya belum tercatat. Audio di web mengikuti izin browser.

## Screen Time dan pemblokiran

| Fitur | Status | Cakupan |
|---|---|---|
| Rekam waktu penggunaan aplikasi | **Tersedia di Android** | Mencatat aplikasi yang digunakan saat timer berjalan maupun mati, interval perangkat terkunci, dan percobaan membuka aplikasi yang diblokir. Penggunaan mengikuti data Usage Access Android. |
| Izin Android | **Tersedia** | Setup mewajibkan Accessibility untuk blocker dan Usage Access untuk pencatatan penggunaan. Riwayat lokal dapat digunakan dengan sinkronisasi akun dimatikan. |
| Riwayat dan laporan Activity | **Tersedia di web dan Android** | Android menampilkan riwayat perangkat, ringkasan, ranking penggunaan terlama, dan laporan akun. Web menampilkan perangkat, timeline, penggunaan terlama, serta waktu di dalam dan di luar timer dari data akun yang telah disinkronkan. |
| Sinkronisasi dan privasi Activity | **Tersedia** | Sinkronisasi penggunaan bersifat opsional. Backend mendukung ingest batch, deduplikasi, pengecualian target, dan penghapusan riwayat. Android bisa menghapus riwayat lokal. |
| Blokir aplikasi langsung, menurut jadwal, atau selama Focus | **Tersedia di Android** | Accessibility menegakkan aturan per aplikasi. Backend menyimpan aturan tingkat akun atau perangkat. Web dapat mengelola aturan untuk klien yang mendukungnya. |
| Batas durasi per sesi aplikasi | **Tersedia di Android** | Jenis aturan Session limit menghitung penggunaan dari awal sesi aplikasi di perangkat. |
| Batas harian per aplikasi | **Tersedia di Android, pending rilis** | **More → Activity → Limits** mengatur 1–1.440 menit per hari. Kolom kosong menghapus batas perangkat. Aturan akun yang sudah disetel turut berlaku. Pemakaian dijumlahkan di perangkat sejak tengah malam pada zona waktu aturan. Pemblokiran berlaku saat batas tercapai, termasuk ketika counter mati. |
| Suspensi aplikasi oleh sistem Android | **Parsial** | Opsi khusus Focus untuk instalasi yang sudah berstatus Device Owner. Instalasi biasa memakai Accessibility. Uji operasional membutuhkan perangkat khusus. [Panduan Device Owner](android/DEVICE_OWNER.md) |
| Pencatatan situs dan fitur aplikasi | **Parsial** | Backend menerima tipe target aplikasi, domain, fitur, dan interval perangkat. Android saat ini mengirim penggunaan berdasarkan paket aplikasi. Collector URL browser dan aktivitas spesifik di dalam aplikasi belum dibuat. |
| Pemblokiran situs dan fitur aplikasi | **Parsial di backend** | Backend dapat menyimpan aturan domain atau fitur, misalnya Stories dan video pendek. Klien penegak aturan di browser atau di dalam aplikasi Android belum dibuat. |

## Akun, platform, dan operasional

| Area | Status | Cakupan |
|---|---|---|
| Login dan masa berlaku sesi | **Tersedia di web dan Android** | Registrasi, login, dan sesi persisten di PostgreSQL. Sesi bertahan setelah restart backend dan berakhir setelah 24 jam tanpa aktivitas pengguna. Android menyimpan kredensial sesi secara terenkripsi. Backend punya operasi admin untuk membuat akun, mengaktifkan atau menonaktifkan akun, dan mengganti kata sandi. |
| Logout sesi sendiri | **Tersedia di web dan Android** | Tombol **Sign out** ada di Settings. Server mencabut sesi pemanggil. |
| Daftar perangkat dan logout jarak jauh | **Tersedia di web dan Android** | **Settings → Signed-in devices** menampilkan nama perangkat, waktu login, dan aktivitas terakhir. Pengguna bisa mengeluarkan satu atau semua perangkat lain. Pencabutan di server sudah diuji. FCM ke perangkat yang dicabut masih pending verifikasi langsung. |
| Sinkronisasi dan offline | **Parsial** | Backend menyediakan bootstrap, push/pull, revisi, cursor, dan deduplikasi. Web memiliki PWA dan penyimpanan lokal. Android memiliki Room, antrean offline untuk Tasks dan Planner, serta layar Sync issues. Sejumlah layar dan aksi timer masih memakai REST langsung. |
| Wear OS | **Parsial** | Companion timer Count Up/Pomodoro melalui relay ponsel, pairing, dan antrean aksi. Modul sudah pernah dibangun. Pairing, pemulihan koneksi, dan aksi saat offline perlu diuji end-to-end pada jam fisik. |
| Android native | **Tersedia** | Jetpack Compose Material 3, tema dan warna aksen, foto, animasi, serta efek suara. [Sumber dan lisensi aset](android/ASSETS.md) |
| Setup dan migrasi server | **Tersedia** | Spring Boot, PostgreSQL, Liquibase, `run.sh`, dan Docker Compose. Baseline telah diuji pada database kosong. Perubahan database tercatat hingga migrasi `013`. [Panduan backend](backend/README.md) |

### Catatan backend

- Server membatasi satu sesi Focus/Pomodoro aktif atau dijeda per akun. Satu sesi fokus menghasilkan paling banyak satu catatan waktu otomatis. Perubahan timer memakai Focus API dan hasilnya dapat dibaca lewat bootstrap dan pull.
- Baseline Liquibase mencakup akun, workspace, sesi login, model domain, sync, dan Wear. Migrasi `006`–`008` menambah target habit, pencarian/format Notes, dan pengingat. Migrasi `009`–`011` mencakup Focus dan Habit, counter tingkat akun, ikon, serta target durasi harian. Migrasi `012` menambah Activity. Migrasi `013` menautkan token FCM ke sesi login.
- Batas harian per perangkat memakai aturan Activity yang sudah ada. Endpoint baru tidak memerlukan perubahan skema.

### Rute dan mekanisme yang dihentikan

| Area | Status | Akses atau mekanisme saat ini |
|---|---|---|
| WebSocket | Dihapus | FCM memicu pembacaan ulang melalui REST atau sync. |
| Halaman web `/focus` | Dialihkan | Timer ada di Today. Riwayat tersedia di `/focus/history`. |
| Halaman web `/projects` | Dihapus | Project dikelola melalui Workspace Settings di web dan **More → Projects** di Android. |

## Pending verifikasi dan rilis

| Pekerjaan | Status | Langkah tersisa |
|---|---|---|
| FCM lintas perangkat | **Pending verifikasi** | Uji Start/Pause/Resume/Finish, pengingat habit dan audionya, serta logout jarak jauh memakai Firebase aktif pada perangkat penerima. |
| Android pada perangkat fisik | **Pending verifikasi** | Ulangi blokir saat timer dimulai dari web, batas harian dengan timer mati, reset tengah malam, dan pemulihan setelah layar terkunci atau proses dihentikan. |
| Batas harian per perangkat | **Pending rilis** | Pasang backend dengan endpoint terbaru dan APK Android. Verifikasi terakhir memakai backend lokal dan APK debug. |
| Wear OS | **Pending verifikasi** | Uji pairing, relay, pengiriman aksi tertunda, dan penggunaan harian pada jam fisik. |
| Backup dan restore | **Pending verifikasi** | Uji prosedur backup dan restore PostgreSQL beserta sesi, task, kalender, dan riwayat di lingkungan uji. |

## Backlog fitur

| Fitur | Status | Cakupan yang masih diperlukan |
|---|---|---|
| Collector desktop | **Belum dibuat** | Klien native macOS, Windows, dan Linux untuk mencatat pemakaian aplikasi di dalam maupun di luar timer. Backend Activity sudah menerima data perangkat desktop. |
| Pencatatan dan pemblokiran situs | **Belum dibuat di klien** | Ekstensi browser untuk mencatat domain dan menegakkan aturan blokir. Backend sudah mendukung data dan aturan domain. |
| Pemblokiran bagian dalam aplikasi | **Belum dibuat di klien** | Deteksi dan pemblokiran bagian seperti Stories, Reels, dan video pendek. |
| Offline penuh | **Parsial** | Jadikan modul dan aksi yang masih memerlukan REST langsung tersedia saat offline. |
| Ekspor data pengguna | **Belum dibuat** | Ekspor data akun melalui aplikasi. |
| Distribusi Wear OS | **Belum dirilis** | Distribusi companion Wear OS untuk penggunaan produksi. |
| Kalender lanjutan | **Belum dibuat** | Event berulang dan integrasi kalender eksternal. |
| Tasks dan Workspace lanjutan | **Belum dibuat** | Subtask, pengulangan task, dan kolaborasi antarakun. |
| Login SSO/OIDC | **Belum dibuat** | Konfigurasi provider dan pengaitan identitas ke akun Dayora. Dependensi backend tersedia. |
| iOS dan widget | **Gagasan roadmap** | Implementasi klien iOS dan widget. [Arah produk awal](product-foundation-personal-productivity-app.md) |

## Validasi terakhir yang tercatat

| Lingkungan | Hasil |
|---|---|
| **Backend** | 69 tes lulus dengan Java 25 dan PostgreSQL 17. Cakupan termasuk migrasi dari database kosong, sesi dan revokasi, Activity, serta penetapan/penghapusan batas perangkat. Enam tes Activity dijalankan ulang setelah menambah kasus aturan lama yang duplikat. |
| **Web** | 83 tes Angular dan build produksi lulus. Uji Chrome mencakup daftar perangkat, pembatalan konfirmasi, sign-out sendiri dan perangkat lain, serta percobaan ulang setelah kegagalan. Build masih mencatat peringatan anggaran ukuran stylesheet Focus. |
| **Android** | 12 tes unit dan build APK debug lulus. Emulator dengan backend lokal menguji blokir aplikasi saat sedang di-scroll serta respons saat Pause, Resume, fase istirahat, dan Cancel, dengan FCM dimatikan. |
| **Batas harian Android** | Uji UI emulator menyimpan batas satu menit, menjumlahkan pemakaian dari beberapa kali membuka aplikasi, memblokir saat Focus mati, dan mengembalikan penggunaan tanpa batas setelah aturan dihapus. |
| **Stabilitas sesi** | Uji sebelumnya mencakup login yang bertahan setelah restart, kedaluwarsa saat polling berjalan, dan sesi perangkat lain yang tetap sah setelah logout atau revokasi. |

Kontrak endpoint dan skema tersedia di [README backend](backend/README.md). Alur REST, FCM, dan Android dijelaskan di [panduan API dan arsitektur mobile](docs/api-and-mobile-architecture.md).
