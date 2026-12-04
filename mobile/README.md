# Dayora Flutter

Flutter adalah jalur pengganti aplikasi Dayora Android lama dan basis aplikasi iOS. Pengguna memakai backend Go dan akun Dayora yang sama. Android dan iOS memakai ID aplikasi `dev.agussuhardi.dayora`. Di Android, ID ini dipasang sebagai aplikasi terpisah dari versi lama.

## Menjalankan

Gunakan Flutter 3.50 atau toolchain sesuai `pubspec.yaml`. Gunakan akun uji pada backend Go. Untuk emulator Android dengan backend yang dijalankan lewat `./run.sh` di host, gunakan alamat berikut.

```sh
cd mobile
flutter pub get
flutter run --dart-define=DAYORA_API_URL=http://10.0.2.2:8080
```

Untuk perangkat fisik atau build rilis, gunakan origin HTTPS milik staging. Origin harus berisi skema, host, dan port opsional. Build iOS menargetkan iOS 16 ke atas. Buka `ios/Runner.xcworkspace` di Xcode setelah menyiapkan dependensi Flutter dan pilih tim signing untuk `Runner` dan `DayoraFocusMonitor`.

## Hasil audit dan keputusan migrasi

| Alur Android saat ini | Implementasi atau jalur migrasi Flutter |
| --- | --- |
| Login, workspace, Hari ini | Daftar, masuk, pilih atau buat ruang kerja. Sesi cookie Go disimpan di penyimpanan aman. Hari ini menyediakan tugas bertanggal hari ini, tugas tanpa tanggal, agenda, dan fokus. |
| Tugas | Judul, catatan, prioritas, tanggal, selesai, dan buka kembali tersimpan di antrean offline. Proyek, status, label, dan penghapusan dikelola melalui tindakan online. |
| Room dan sinkronisasi offline | Flutter membaca `Operation` dari Room lama setelah akun Go diverifikasi. SQLite Flutter menjaga ID dan status lama. Pembuatan tugas memakai `Idempotency-Key` yang sama. Antrean dipakai bersama oleh sinkronisasi dari layar, Android WorkManager, dan iOS BGProcessing. Jenis pembuatan lama lainnya ditandai `uncertain` sebelum dikirim agar kegagalan ambigu tidak memicu pengulangan. Perubahan bermasalah tersedia di menu Lainnya. |
| Catatan dan Proyek | Pencarian catatan, editor dan pratinjau Markdown, penghapusan, arsip proyek, dan progres tugas dari Go. Penulisan membutuhkan koneksi dan memakai revisi server. |
| Agenda dan Catatan waktu | Agenda hari atau minggu, pemilih tanggal, Time Block, acara, tautan tugas, dan pencatatan waktu manual. Riwayat fokus tersedia di menu terpisah. |
| Kebiasaan | Templat, jadwal, arsip, check-in, histori, timer, notifikasi target, dan pengingat terjadwal melalui FCM. Catatan tidur otomatis bersifat opsional. Android memperkirakan waktu tidur dari aktivitas layar. iOS membaca waktu tidur dari Apple Health dengan izin baca. Go mencegah entri otomatis ganda dari kedua platform. |
| Analitik dan Aktivitas | Ringkasan produktivitas dan riwayat aktivitas dari Go. Android mendukung unggah aktivitas dengan persetujuan pengguna, kontrol per aplikasi dan kuota berdasarkan statistik perangkat. iOS menyediakan kuota harian gabungan untuk aplikasi, kategori, dan situs yang dipilih melalui Screen Time. Detail penggunaan Screen Time dikelola di perangkat. |
| Fokus dan pemblokiran | Mulai, jeda, lanjutkan, selesaikan, batalkan, dan jalankan Pomodoro memakai waktu Go. Timer memakai notifikasi lokal dengan FCM untuk pengingat server terkait. Android mendukung Accessibility dan pilihan Device Owner pada perangkat yang sudah terdaftar serta mengizinkan alarm presisi. iOS memakai Family Controls, Managed Settings, dan ekstensi Device Activity. |
| Pengaturan | Tema, warna, durasi Pomodoro, perangkat yang masuk, pencabutan sesi, pengelolaan label dan status, kunci biometrik atau kode perangkat, layar tetap menyala, dan suara opsional dari aset Dayora. |
| FCM dan Wear OS | Registrasi token Flutter Android dan iOS, payload APNs, izin pemberitahuan, pairing Wear, dan relay perintah fokus tersedia pada kode. Perlu verifikasi Firebase/APNs dengan konfigurasi rilis. Wear OS memerlukan ponsel Android dan jam dengan ID paket serta signature yang sama. Uji relay saat aplikasi berjalan dan saat Android membangunkannya. |

Acuan audit. [Navigasi Android](../android/app/src/main/java/app/dayora/android/MainActivity.kt) · [Room, sesi, dan worker Android](../android/app/src/main/java/app/dayora/android/Data.kt) · [Sync Push Go](../backend-go/internal/syncapi/push.go) · [Registrasi token Go](../backend-go/internal/push/push.go)

### Penggantian aplikasi Android lama

1. Gunakan `DAYORA_ANDROID_UPGRADE=true` untuk memilih ID `app.dayora.android`. Pilih `--build-number` di atas versi yang terpasang dan gunakan sertifikat rilis yang kompatibel. Varian ini memakai ID lama untuk impor Room saat upgrade. [Persyaratan upgrade Android](https://developer.android.com/google/play/app-updates)
2. Uji APK lama dengan operasi buat, ubah, hapus, dan permintaan berstatus tidak pasti yang masih tersimpan. Pasang build upgrade, masuk dengan akun dan origin yang sama, lalu verifikasi impor, replay, peninjauan konflik, dan isolasi akun. Sumber Room dibuka read-only. Komponen admin dan penerima lama memakai nama yang sama untuk pelepasan paket saat upgrade.
3. Uji mode aksesibilitas dan Device Owner setelah jeda, selesai, logout, reboot, dan pencabutan izin alarm. Flutter melepaskan suspensi lama saat pergantian versi atau reboot. Pengguna mengaktifkan mode Device Owner dari pengaturan fokus setelah perangkat didaftarkan melalui jalur perangkat terkelola. Verifikasi Wear pada jam yang berpasangan.

Pada emulator, APK Flutter berhasil dipasang di atas APK Android lama dengan sertifikat debug yang sama. Tugas Room berstatus `pending` masuk ke PostgreSQL dan tugas `uncertain` tetap lokal. WorkManager mengirim tugas saat koneksi kembali tanpa membuka ulang Dayora. Setelah worker selesai, pengguna bisa membuka Dayora dan menyimpan tugas berikutnya. Pada emulator yang terdaftar sebagai Device Owner, mulai fokus menangguhkan aplikasi yang dipilih dan menjeda fokus melepaskannya. Signing rilis, pemulihan pada perangkat terkelola, dan pairing jam masih perlu diuji pada perangkat fisik.

### Menyiapkan iOS

1. Aktifkan Push Notifications, Family Controls, HealthKit, serta App Groups sesuai entitlement `Runner`. Aktifkan Family Controls dan App Groups pada `DayoraFocusMonitor`. Daftarkan `group.dev.agussuhardi.dayora.usage` pada kedua App ID dan pastikan profil signing menyertakannya. Distribusi Family Controls memerlukan persetujuan untuk kedua target. [App Groups](https://developer.apple.com/documentation/xcode/configuring-app-groups) · [Persetujuan Family Controls](https://developer.apple.com/documentation/familycontrols/requesting-the-family-controls-entitlement)
2. Uji pemilihan aplikasi dan pelepasan shield saat fokus berakhir. Uji apakah kuota dimulai saat diaktifkan dan direset harian. Mengganti pilihan aplikasi menonaktifkan kuota lama supaya batasnya tidak otomatis diterapkan ke pilihan baru. [Ambang Device Activity](https://developer.apple.com/documentation/deviceactivity/deviceactivityevent/threshold)
3. Uji antrean offline dengan aplikasi di latar belakang, Face ID atau passcode, Apple Health menggunakan data tidur, timer, serta FCM melalui APNs. iOS menentukan kapan pekerjaan latar belakang dijalankan dan Flutter mencoba sinkronisasi kembali saat aplikasi dibuka. [HealthKit](https://developer.apple.com/documentation/healthkit/setting-up-healthkit) · [Workmanager](https://docs.page/fluttercommunity/flutter_workmanager~647/quickstart)

### Konfigurasi FCM

Jalankan migrasi Go sebelum menerapkan backend untuk Flutter. Migrasi `000003_ios_push.sql` menambahkan platform token iOS dan `000004_ios_sleep.sql` menambahkan sumber catatan `IOS_HEALTHKIT` pada tabel `habit_timer` yang sama. Migrasi bersifat aditif pada database Go yang sudah ada.

Berikan `DAYORA_FIREBASE_APP_ID`, `DAYORA_FIREBASE_API_KEY`, `DAYORA_FIREBASE_PROJECT_ID`, dan `DAYORA_FIREBASE_SENDER_ID` lewat `--dart-define` untuk setiap build. Pilih konfigurasi Firebase yang sesuai dengan ID aplikasi `dev.agussuhardi.dayora` pada platform terkait, atau `app.dayora.android` pada varian upgrade. Untuk iOS dengan bundle ID lain, sertakan `DAYORA_FIREBASE_IOS_BUNDLE_ID`. Siapkan APNs pada Firebase serta signing dengan entitlement push yang sesuai. Izin pengguna tersedia di Pengaturan → Pemberitahuan. [Konfigurasi FCM Flutter](https://firebase.google.com/docs/cloud-messaging/flutter/get-started)

Wear Data Layer Android memakai ID dan sertifikat yang sama pada ponsel dan jam. Aplikasi jam di `android/wear` memakai ID `app.dayora.android` dan berpasangan dengan varian Android upgrade yang ditandatangani dengan sertifikat yang sama. [Kompatibilitas Wear Data Layer](https://developer.android.com/training/wearables/data/overview)

## Pengujian

```sh
flutter analyze
flutter test
```

Tes integrasi Go menggunakan akun uji terisolasi dan mencakup tugas, catatan, proyek, agenda, catatan waktu, kebiasaan, sesi fokus, tidur lintas platform, serta token FCM sintetis. Fixture impor Room memeriksa kepemilikan akun, deduplikasi, dan status tidak pasti. Gunakan kredensial uji sekali pakai.

```sh
flutter test --dart-define=DAYORA_TEST_ORIGIN=http://127.0.0.1:8080 \
  --dart-define=DAYORA_TEST_USERNAME=fixture \
  --dart-define=DAYORA_TEST_PASSWORD=fixture-password
```
