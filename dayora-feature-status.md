# Dayora — Status Fitur

Bagian Activity, Analytics, dan perekam perangkat diperbarui pada 6 Desember 2026. Hasil uji produksi untuk bagian tersebut dicantumkan di bawah.

## Ringkasan status

| Status | Fitur utama | Detail |
|---|---|---|
| **Tersedia** | Planner, Focus/Pomodoro, Time Entries, Analytics, Tasks, Projects, Habits, Workspace, dan Notes di web dan Android. | [Enam pilar](#enam-pilar) |
| **Tersedia** | Screen Time dan blokir aplikasi di Android, laporan Activity di web dan Android, serta pengelolaan perangkat login. | [Screen Time](#screen-time-dan-pemblokiran) · [Akun dan perangkat](#akun-platform-dan-operasional) |
| **Tersedia di Android** | Detail task Planner, status optimisasi baterai, aturan Shorts, Reels, dan Stories, serta alarm target Habit. | [Pembaruan Android](#pemblokiran-habit-dan-planner-android) |
| **Parsial** | Offline lintas modul, pendamping Wear OS, suspensi Device Owner, serta pencatatan dan pemblokiran domain. | [Screen Time](#screen-time-dan-pemblokiran) · [Platform](#akun-platform-dan-operasional) |
| **Pending verifikasi** | Deteksi fitur aplikasi dan alarm Habit melalui FCM pada HP fisik, skenario blocker dan batas harian, Wear OS, serta backup dan restore. | [Verifikasi](#pending-verifikasi-dan-rilis) |
| **Pending rilis** | Batas harian per aplikasi dan pembaruan Android terakhir. Rilis alarm target Habit memerlukan migrasi 015. | [Rilis](#pending-verifikasi-dan-rilis) |
| **Belum dibuat** | Collector desktop dan ekstensi browser untuk mencatat serta memblokir situs. | [Backlog fitur](#backlog-fitur) |
| **Dihapus** | WebSocket dan halaman terpisah `/focus`. | [Rute dan mekanisme lama](#rute-dan-mekanisme-yang-dihentikan) |

## Enam pilar

Halaman web memakai foto lokal dan transisi masuk yang mengikuti pola Activity. Animasi mengikuti preferensi reduced motion perangkat.

| Pilar | Status | Yang sudah tersedia | Batas saat ini |
|---|---|---|---|
| **Plan** | Tersedia di web dan Android | Event kalender, planner, timetable dan time block dengan zona waktu serta relasi task/project opsional. Web punya tampilan minggu dan bulan, drag, dan resize. Android punya kalender bulanan, agenda harian/mingguan, serta pemilih tanggal dan waktu. | Drag dan resize tersedia di web. Recurrence dan integrasi kalender eksternal belum dibuat. |
| **Focus** | Tersedia di web dan Android, parsial di Wear OS | Count Up, Pomodoro, start/pause/resume/complete/cancel, perpindahan fase, riwayat sesi, pengaturan durasi, dan task opsional. Timer web ada di Today, termasuk mini player di browser yang mendukungnya. Android punya notifikasi timer serta pemblokiran aplikasi. | Pengiriman FCM langsung dan regresi lifecycle Android/Wear OS masih pending verifikasi perangkat fisik. |
| **Track** | Tersedia di web dan Android | Focus otomatis mencatat durasi aktual. Time Entries mendukung catatan manual dan relasi task opsional. Analytics menampilkan ringkasan, tren, serta laporan harian dengan format durasi yang mudah dibaca dan pagination terbaru di atas. Web dan Android menyediakan Pie Chart harian/mingguan/bulanan untuk proporsi waktu Focus, Manual, dan Habit. Android juga menyediakan tren interaktif, pilihan periode 7/30/90 hari, serta ekspor CSV. Habit tetap dihitung per akun. | Pembuatan catatan manual memerlukan koneksi. Screen Time dan cakupan perangkat dijelaskan di bawah. |
| **Tasks** | Tersedia di web dan Android | Buat, ubah, hapus, atur prioritas, deadline, custom status, label, dan project. Menu **Projects** di web (`/projects`) dan Android (**More → Projects**) menampilkan progres task serta menyediakan pengelolaan arsip per workspace. | Android mengaitkan project dan label setelah task tersinkronisasi. Subtask dan pengulangan task belum dibuat. |
| **Habits** | Tersedia di web dan Android | Habit counter di tab **Today → Habits**, pilihan habit berbentuk tombol, ikon/emoji, warna, jadwal setiap hari atau hari yang dipilih, streak, target durasi harian, target mingguan, dan pengingat dengan audio. Android memakai kalender Material untuk memilih tanggal riwayat, pemilih jam untuk pengingat, serta pilihan cepat untuk hari dan target. Detail **Reminder** menampilkan status suara, tombol tes, dan pengaturan notifikasi Android. | Pengiriman FCM ke HP fisik teramati di log. Pemutaran kanal baru pada HP fisik masih perlu diverifikasi. |
| **Workspace** | Tersedia di web dan Android | Workspace Personal otomatis, pengelolaan multi-workspace, status, label, Projects, dan Notes. Notes mendukung pencarian judul serta isi, teks biasa, editor dan pratinjau Markdown. | Pratinjau Markdown Android mendukung judul, daftar, teks tebal/miring, dan cuplikan kode. Berbagi workspace dan kolaborasi antarakun belum dibuat. |

### Timer dan pengingat

- Backend menyimpan status kanonis, waktu server, sesi aktif, dan sesi terbaru. FCM memicu klien mengambil status lewat REST. Polling cadangan di web berhenti setelah FCM dan pembacaan status berhasil.
- Scheduler backend menyelesaikan fase Pomodoro yang mencapai batas durasi. Pergantian fase diproses oleh server, termasuk pemulihan setelah restart.
- Saat halaman Today pertama kali dibuka, timer memulihkan sesi secara senyap. Jika suara diaktifkan, isyarat audio mengikuti perubahan sesi seperti mulai, jeda, lanjut, pindah ke istirahat, atau selesai.
- Android mengecek jendela yang aktif saat status Focus berubah. Saat aplikasi dengan aturan blokir Focus atau layar blokir terlihat, Android mengecek server sekitar setiap lima detik sebagai cadangan. Setelah blokir dilepas, pengguna kembali ke aplikasi yang sedang dipakai.
- Habit berlaku di tingkat akun. Memulai habit counter menjeda Focus atau Pomodoro yang sedang berjalan. Backend mencatat progres otomatis ketika counter diakhiri setelah **lebih dari tiga menit**. Durasi tiga menit atau kurang belum memenuhi syarat.
- Web dan Android menampilkan daftar Habit yang ringkas. Target, pengingat, dan riwayat tersedia saat membuka rincian habit. Form Material memakai katalog emoji Unicode yang sama, dengan kategori dan pencarian kata kunci Inggris serta Indonesia.
- Web dan Android menyediakan **Habits → Templates** untuk mencari 70 kegiatan dalam bahasa Inggris atau Indonesia. Katalog bersama mencakup makan, jalan kaki, bermain, perawatan diri, pekerjaan rumah, belajar, serta kegiatan keluarga. Memilih template mengisi draft yang bisa diubah sebelum disimpan. Migrasi Liquibase 016 mengisi kembali katalog setelah database dibuat ulang.
- Today dapat memulai Focus untuk task **To do**. Backend mengubah task terpilih menjadi **In progress** dalam transaksi yang sama. Perubahan Focus/Habit memicu pembacaan ulang lewat FCM dan menutup kontrol sesi yang sudah kedaluwarsa.
- **Today → Today's history** di web menampilkan sesi Focus dan Habit, penggunaan aplikasi atau situs yang tersinkronisasi, catatan waktu manual, dan task selesai. Daftar memakai batas hari lokal browser, urutan terbaru, filter kategori, dan **Show more**. Focus, catatan manual, dan task mengikuti workspace aktif, sedangkan Activity dan Habit mengikuti akun. API yang ada hanya menyediakan nama untuk sesi Habit aktif atau terakhir. Sesi Habit lain tampil sebagai **Habit session**.
- Di web, task baru memakai project yang dipilih pada halaman **Tasks**. Tombol **Add task** di kartu **Projects** membuka form dengan project terpilih. Backend menyimpan relasi saat membuat task dan memvalidasi project aktif di workspace terkait.
- **Analytics → How the day was spent** menampilkan **Daily timeline** per interval dan **Time by activity** per aplikasi, situs, Focus, atau Habit. Keduanya menampilkan durasi dan persentase dari panjang hari setempat. Warna membedakan jenis aktivitas. Bagian waktu yang sudah lewat tanpa data dipisahkan dari waktu yang masih akan datang. Nama Focus dan Habit ditampilkan jika tersedia untuk sesi tersebut.
- **Activity trends** dan kartu Analytics memakai data yang sudah difilter oleh aturan Privacy. Pada **Activity**, ringkasan, ranking, dan timeline juga mengikuti pengecualian tersebut.
- Target durasi harian Habit di Android bisa dipilih tanpa keyboard melalui pilihan cepat atau pemilih jam dan menit.
- Habit bawaan akun adalah **Sleep**, **Shower**, **Exercise**, dan **Read**. Migrasi mempertahankan data habit yang sudah ada dan memakai habit **Sleep** atau **Tidur** yang sudah ada untuk estimasi.
- **Habits → Sleep → Automatic sleep** mengaktifkan estimasi per perangkat Android. Setelah layar aktif kembali, periode layar tidak aktif selama 3–12 jam dengan minimal dua jam antara tengah malam dan pukul 06.00 dapat dicatat sebagai sesi Sleep. Backend melewati sesi manual yang beririsan dan menerima maksimal satu estimasi per tanggal bangun. Android dan web menandai sumber estimasi. Pengujian langsung di perangkat masih pending.
- Di halaman Today web dan Android, dialog menampilkan sesi aktif dan habit yang dipilih sebelum pengguna mengonfirmasi perpindahan. Animasi jam pasir mengikuti preferensi reduced motion.
- Pengingat habit mengikuti hari yang dipilih dan zona waktu akun. Pengingat hanya dikirim ketika habit aktif pada hari tersebut dan progresnya belum tercatat. Audio di web mengikuti izin browser.

## Screen Time dan pemblokiran

| Fitur | Status | Cakupan |
|---|---|---|
| Rekam waktu penggunaan aplikasi | **Tersedia di Android** | Mencatat aplikasi yang digunakan saat timer berjalan maupun mati, interval perangkat terkunci, dan percobaan membuka aplikasi yang diblokir. Penggunaan mengikuti data Usage Access Android. |
| Izin Android | **Tersedia** | Setup mewajibkan Accessibility untuk blocker dan Usage Access untuk pencatatan penggunaan. Riwayat lokal dapat digunakan dengan sinkronisasi akun dimatikan. |
| Riwayat dan laporan Activity | **Tersedia di web dan Android** | Android menampilkan riwayat perangkat, ringkasan, ranking penggunaan terlama, dan laporan akun. Web menampilkan perangkat, timeline, penggunaan terlama, serta waktu di dalam dan di luar timer dari data akun yang telah disinkronkan. |
| Pengelompokan perangkat di Activity | **Tersedia di web** | **Activity → Devices** memungkinkan pengguna memilih dan memberi nama grup untuk beberapa entri perangkat. Grup muncul sebagai satu pilihan di **Timeline device**. Ungroup mengembalikan entri ke daftar perangkat. Riwayat tetap memakai ID perangkat asal dan ringkasan grup menghitung waktu yang bertumpuk sekali. |
| Ikon Activity | **Tersedia** | Android dan agent macOS menyinkronkan ikon asli aplikasi. Web memakai favicon yang diambil dan disimpan oleh backend untuk domain yang tercatat. Jika gambar belum tersedia, web memakai ikon cadangan. |
| Sinkronisasi dan privasi Activity | **Tersedia** | Sinkronisasi Android aktif secara default saat pencatatan diaktifkan. **Activity → Privacy** mengecualikan aplikasi atau domain dari perekaman dan laporan. Android bisa menghapus riwayat lokal. |
| Blokir aplikasi langsung, menurut jadwal, atau selama Focus | **Tersedia di Android** | Accessibility menegakkan aturan per aplikasi. Backend menyimpan aturan tingkat akun atau perangkat. Aturan dikelola dari Android. |
| Batas durasi per sesi aplikasi | **Tersedia di Android** | Jenis aturan Session limit menghitung penggunaan dari awal sesi aplikasi di perangkat. |
| Batas harian per aplikasi | **Pengaturan tersedia di Android, pending rilis** | **More → Activity → Limits** di Android mengatur batas perangkat, dengan durasi 1–1.440 menit per hari. Kolom kosong menghapus batas perangkat. Aturan akun yang sudah disetel turut berlaku. Pemakaian dijumlahkan di perangkat sejak tengah malam pada zona waktu aturan. Pemblokiran berlaku saat batas tercapai, termasuk ketika counter mati. |
| Suspensi aplikasi oleh sistem Android | **Parsial** | Opsi khusus Focus untuk instalasi yang sudah berstatus Device Owner. Instalasi biasa memakai Accessibility. Uji operasional membutuhkan perangkat khusus. [Panduan Device Owner](android/DEVICE_OWNER.md) |
| Pencatatan situs Android | **Tersedia pada browser yang kompatibel** | Usage Access mengukur durasi aplikasi. Accessibility membaca domain serta judul yang tersedia pada browser. Durasi situs mengambil bagian dari durasi penggunaan browser. Android menjadwalkan sinkronisasi otomatis setelah menangkap aktivitas situs. |
| Perekam desktop | **Tersedia** | Agent macOS, Windows, dan Linux merekam aplikasi yang didukung di foreground. Agent macOS juga mendukung domain dan judul tab pada browser yang kompatibel, ikon asli aplikasi, dan judul jendela selagi izin Accessibility diberikan. [Panduan agent](desktop-agent/README.md) |
| Pemblokiran bagian dalam aplikasi | **Tersedia di Android · Pending verifikasi perangkat fisik** | Aturan Shorts, Reels, dan Stories diterapkan melalui Accessibility pada versi aplikasi yang kompatibel. Lihat jalur pengaturan dan cakupan di [Pembaruan Android](#pemblokiran-habit-dan-planner-android). |
| Pemblokiran situs | **Tersedia di backend · Klien dalam backlog** | Backend menyimpan aturan domain. Penerapannya membutuhkan ekstensi browser. |

## Akun, platform, dan operasional

| Area | Status | Cakupan |
|---|---|---|
| Login dan masa berlaku sesi | **Tersedia di web dan Android** | Registrasi, login, dan sesi persisten di PostgreSQL. Sesi bertahan setelah restart backend dan berakhir setelah 24 jam tanpa aktivitas pengguna. Android menyimpan kredensial sesi secara terenkripsi. Backend punya operasi admin untuk membuat akun, mengaktifkan atau menonaktifkan akun, dan mengganti kata sandi. |
| Logout sesi sendiri | **Tersedia di web dan Android** | Tombol **Sign out** ada di Settings. Server mencabut sesi pemanggil. |
| Daftar perangkat dan logout jarak jauh | **Tersedia di web dan Android** | **Settings → Signed-in devices** menampilkan nama perangkat, waktu login, dan aktivitas terakhir. Pengguna bisa mengeluarkan satu atau semua perangkat lain. Pencabutan di server sudah diuji. FCM ke perangkat yang dicabut masih pending verifikasi langsung. |
| Sinkronisasi dan offline | **Parsial** | Backend menyediakan bootstrap, push/pull, revisi, cursor, dan deduplikasi. Web memiliki PWA dan penyimpanan lokal. Android memiliki Room, antrean offline untuk Tasks dan Planner, serta layar Sync issues. Sejumlah layar dan aksi timer masih memakai REST langsung. |
| Wear OS | **Parsial** | Companion timer Count Up/Pomodoro melalui relay ponsel, pairing, dan antrean aksi. Modul sudah pernah dibangun. Pairing, pemulihan koneksi, dan aksi saat offline perlu diuji end-to-end pada jam fisik. |
| Android native | **Tersedia** | Jetpack Compose Material 3, tema dan warna aksen, serta header foto dan transisi masuk yang konsisten. Foto dan efek suara dibundel di APK. Animasi mengikuti pengaturan perangkat. [Sumber dan lisensi aset](android/ASSETS.md) |
| App lock Android | **Tersedia di APK debug, pending verifikasi perangkat** | Opsi **Settings → App lock** otomatis membuka prompt biometrik atau PIN layar saat Dayora dibuka dalam keadaan terkunci. Tombol **Unlock** tersedia setelah prompt ditutup. Pengaturan berlaku per akun di perangkat tersebut. |
| Pengaturan latar belakang Android | **Tersedia di APK debug · Status startup terverifikasi di emulator** | **Set up Dayora**, **Settings → Android**, dan kartu **App blocking** menampilkan status pengecualian optimisasi serta pembatasan aktivitas latar belakang. Dayora membaca ulang status ketika pengguna kembali dari pengaturan Android. Pengecualian baterai bersifat opsional. Sakelar **Always run in background** tersedia di **Settings → Android**. |
| Setup izin Android | **Tersedia di APK debug, pending verifikasi perangkat** | Layar setup muncul saat pertama kali atau ketika App blocking nonaktif, lalu menunggu tombol **Continue**. Kartu **App blocking** di Settings dan Activity menampilkan status serta pintasan Accessibility, Usage Access, optimasi baterai, dan notifikasi. |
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

### Pemblokiran, Habit, dan Planner Android

| Fitur | Status | Cakupan |
|---|---|---|
| Pemblokiran bagian dalam aplikasi | **Tersedia · Pending verifikasi perangkat** | **Activity → Rules → Block Shorts, Reels or Stories** mengelompokkan YouTube Shorts, Instagram Reels dan Stories, Facebook Stories dan Reels, serta TikTok For You. Facebook Reels dan TikTok For You berstatus eksperimental. Aturan mendukung blokir langsung, saat Focus, jadwal, batas harian, dan batas per sesi. |
| Battery optimization | **Tersedia** | Startup dan kartu App blocking menampilkan pengecualian optimisasi dan pembatasan aktivitas latar belakang. Tombol membuka pengaturan baterai dan halaman aplikasi. |
| Agenda tanggal pada Planner | **Tersedia di APK debug · Pending rilis** | Ketuk tanggal di kalender bulanan untuk melihat event, time block, dan task jatuh tempo. Setiap item dapat dibuka untuk melihat detail. Tanggal kosong menampilkan pesan dan tombol tambah, sedangkan task dimuat dari workspace aktif dengan dukungan cache saat offline. |
| Alarm target durasi Habit | **Tersedia · Pending verifikasi FCM di perangkat fisik** | Alarm dipicu sekali per sesi saat durasi target yang ditetapkan ketika sesi dimulai tercapai. Sesi yang dihentikan sebelum target tidak menghasilkan alarm target. Android dapat memicu alarm saat counter terlihat, dan FCM menangani notifikasi di latar belakang. Timer terus mencatat durasi sampai Finish. |

### Rencana pemblokiran fitur Android

| Tahap | Status | Cakupan dan kriteria selesai |
|---|---|---|
| Verifikasi fitur yang sudah ada | **Pending uji perangkat fisik** | Uji YouTube Shorts, Instagram Reels dan Stories, serta Facebook Stories di aplikasi asli. Pastikan video biasa, feed, dan chat tetap bisa dipakai sesuai aturan yang dipilih. |
| Facebook Reels dan TikTok For You | **Eksperimental · Pending uji perangkat fisik** | Deteksi memakai identitas pemutar atau label tab yang sedang dipilih. Verifikasi jalur pembukaan dari tab, feed, dan tautan pada aplikasi asli. Facebook Lite belum tercakup. |
| Pengaturan dan prioritas | **Tersedia di Android** | Aturan dikelompokkan per aplikasi. Katalog mengutamakan aplikasi yang terpasang dan mengurutkannya berdasarkan pemakaian lokal tujuh hari. Kartu App blocking menampilkan status izin. |
| Batas durasi per fitur | **Tersedia · Pending uji perangkat fisik** | Kuota dihitung lokal per perangkat ketika fitur terdeteksi dan aturan batas aktif. Kuota harian tersimpan lintas restart dan reset tengah malam sesuai zona aturan. Kuota per sesi reset saat keluar dari aplikasi, layar terkunci, atau layanan dimulai ulang. Durasi kuota tidak menambah total Screen Time aplikasi. |

## Pending verifikasi dan rilis

| Pekerjaan | Status | Langkah tersisa |
|---|---|---|
| FCM lintas perangkat | **Pending verifikasi** | Uji Start/Pause/Resume/Finish, pengingat jadwal Habit, alarm target Habit di latar belakang, dan logout jarak jauh memakai Firebase aktif pada perangkat penerima. Periksa juga bunyi alarm pada perangkat fisik. |
| Android pada perangkat fisik | **Pending verifikasi** | Uji deteksi Shorts, Reels, dan Stories pada aplikasi asli, blokir saat timer dimulai dari web, batas harian dengan timer mati, reset tengah malam, dan pemulihan setelah layar terkunci atau proses dihentikan. |
| Batas harian per perangkat | **Pending rilis** | Pasang backend dengan endpoint terbaru dan APK Android. Verifikasi terakhir memakai backend lokal dan APK debug. |
| Pembaruan Android terakhir | **Pending rilis** | Pasang backend dengan migrasi Liquibase `015-habit-goal-alarm`, aktifkan FCM untuk alarm latar belakang, dan distribusikan APK terbaru. |
| Katalog template Habit | **Pending rilis** | Pasang backend dengan migrasi Liquibase `016-habit-templates`, lalu rilis web dan APK yang membaca katalog bersama. |
| Verifikasi Activity Android | **Sebagian terverifikasi di produksi** | Chrome mengirim domain halaman uji. APK yang dipasang di HP mengirim domain, judul, dan durasi halaman uji dari Firefox. Cakupan browser lain, mode privat, dan favicon pada sesi uji tersebut belum diverifikasi. |
| Verifikasi judul jendela macOS | **Pending verifikasi izin** | Agent berhasil merekam penggunaan Preview dan mengambil ikonnya. Judul PDF asli belum terverifikasi di produksi karena macOS menolak akses pada pengujian. |
| Wear OS | **Pending verifikasi** | Uji pairing, relay, pengiriman aksi tertunda, dan penggunaan harian pada jam fisik. |
| Backup dan restore | **Pending verifikasi** | Uji prosedur backup dan restore PostgreSQL beserta sesi, task, kalender, dan riwayat di lingkungan uji. |

## Backlog fitur

| Fitur | Status | Cakupan yang masih diperlukan |
|---|---|---|
| Pemblokiran situs di browser | **Dalam backlog klien** | Terapkan aturan blokir domain di browser. |
| Offline penuh | **Parsial** | Jadikan modul dan aksi yang masih memerlukan REST langsung tersedia saat offline. |
| Ekspor data pengguna | **Belum dibuat** | Ekspor data akun melalui aplikasi. |
| Distribusi Wear OS | **Belum dirilis** | Distribusi companion Wear OS untuk penggunaan produksi. |
| Kalender lanjutan | **Belum dibuat** | Event berulang dan integrasi kalender eksternal. |
| Tasks dan Workspace lanjutan | **Belum dibuat** | Subtask, pengulangan task, dan kolaborasi antarakun. |
| Login SSO/OIDC | **Belum dibuat** | Konfigurasi provider dan pengaitan identitas ke akun Dayora. Dependensi backend tersedia. |
| iOS dan widget | **Gagasan roadmap** | Implementasi klien iOS dan widget. [Arah produk awal](product-foundation-personal-productivity-app.md) |
| Pengingat ulang Habit | **Pending** | Jadwalkan ulang pengingat berdasarkan sisa target ketika sesi dihentikan terlalu awal. |

## Validasi terakhir yang tercatat

| Lingkungan | Hasil |
|---|---|
| **Backend** | Suite terakhir mencatat 75 tes lulus. Tujuh tes integrasi Activity dijalankan ulang pada PostgreSQL 18, termasuk penyimpanan aturan batas Facebook Reels dan pengirimannya dalam kebijakan perangkat. |
| **Web** | 93 tes Angular dan build produksi lulus. Tes Activity memverifikasi penggunaan ikon PNG yang tersimpan, favicon situs, dan fallback. Build masih mencatat peringatan ukuran stylesheet Focus. |
| **Android** | 27 tes unit dan build APK debug lulus. Tes baru mencakup penanda layar Facebook Reels dan TikTok For You, isolasi kuota per akun, reset tengah malam, dan waktu yang tersimpan setelah restart. Deteksi aplikasi asli serta unggah ikon masih perlu diuji di perangkat fisik. |
| **Batas harian Android** | Uji UI emulator menyimpan batas satu menit, menjumlahkan pemakaian dari beberapa kali membuka aplikasi, memblokir saat Focus mati, dan mengembalikan penggunaan tanpa batas setelah aturan dihapus. |
| **Stabilitas sesi** | Uji sebelumnya mencakup login yang bertahan setelah restart, kedaluwarsa saat polling berjalan, dan sesi perangkat lain yang tetap sah setelah logout atau revokasi. |

Kontrak endpoint dan skema tersedia di [README backend](backend/README.md). Alur REST, FCM, dan Android dijelaskan di [panduan API dan arsitektur mobile](docs/api-and-mobile-architecture.md).
