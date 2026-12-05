# Backend Go Dayora

Go adalah backend default di `run.sh`, Compose, dan `deploy.sh`. API tetap dilayani dari origin yang sama dengan Angular. Android dan Wear memakai kontrak yang sama, dengan phone relay sebagai penghubung Wear.

## Jalankan lokal

Gunakan Go 1.25, PostgreSQL 18, Docker Compose, dan dependensi frontend yang sudah terpasang. Jalankan `./run.sh` dari root. Launcher memakai database Go lokal `dayora_go` pada port 55433, API pada port 8080, dan Angular pada port 4200. Untuk database Go terpisah, isi `DAYORA_GO_DATABASE_URL` di `.env` lalu gunakan `./run.sh --remote`.

Backend juga bisa dijalankan sendiri dari direktori ini.

```sh
export DAYORA_GO_DATABASE_URL='postgresql://dayora:dayora-dev@127.0.0.1:55433/dayora_go?sslmode=disable'
go run ./cmd/dayora migrate
go run ./cmd/dayora
curl http://127.0.0.1:8081/actuator/health
```

Untuk Angular yang dijalankan mandiri, set `DAYORA_API_PROXY_TARGET=http://127.0.0.1:8081` sebelum `npm start`. Untuk APK staging, set `DAYORA_API_URL=https://origin-staging` sebagai environment variable atau Gradle property. Origin Android tetap memerlukan HTTPS. Pakai origin lama saat cutover produksi supaya Android bisa memakai antrean offline dengan identitas akun yang sama setelah login ulang.

`DAYORA_GO_LISTEN` mengatur alamat server mandiri. Jalankan Compose dengan `SESSION_COOKIE_SECURE=true` pada origin HTTPS. Login memakai form `username` dan `password`. Ambil cookie dan header dari `GET /api/auth/csrf` sebelum register atau login, lalu ambil token baru setelah login.

Untuk membuat admin pertama, set `DAYORA_BOOTSTRAP_ADMIN_USERNAME` dan `DAYORA_BOOTSTRAP_ADMIN_PASSWORD` saat startup. `DAYORA_BOOTSTRAP_ADMIN_TIMEZONE` memakai UTC secara default. Akun yang sudah ada mempertahankan kredensialnya.

## Migrasi PostgreSQL dan perpindahan produksi

`migrate` menjalankan baseline dan perubahan berikutnya dengan lock PostgreSQL serta checksum. Setup baru memerlukan database yang kosong. Schema Spring tetap tersedia di `backend/` untuk referensi dan pemulihan.

1. Siapkan backup Spring dan database PostgreSQL Go yang terpisah. Terapkan `go run ./cmd/dayora migrate` ke database Go. Biarkan API Go dan worker berhenti selama impor.
2. Isi `DAYORA_SPRING_DATABASE_URL` dengan URL PostgreSQL sumber dan kredensial baca. Isi `DAYORA_GO_DATABASE_URL` dengan URL target. Dari direktori ini jalankan `go run ./cmd/dayora import-spring`.
3. Cocokkan data dan uji staging. Importir membaca snapshot Spring dengan isolasi `REPEATABLE READ` dan menulis target dalam satu transaksi. Importir menjaga ID akun, bcrypt hash, revisi, cursor, receipt, relasi data, dan pairing Wear aktif. Login dan pendaftaran push perlu diulang karena Go menerbitkan sesi dan registrasi push sendiri. Pairing yang masih menunggu konsumsi token juga perlu dimulai ulang.
4. Saat perpindahan produksi, hentikan HTTP write dan worker Spring, ambil backup akhir, lalu ulangi impor ke target Go kosong. Jalankan `deploy.sh` dengan `DAYORA_GO_DATABASE_URL` yang mengarah ke target hasil impor. Origin publik tetap sama.
5. Uji login web dan Android, antrean offline, Activity, reminder FCM, perintah Wear, dan pembaruan Focus lintas perangkat. Putuskan rollback ke Spring sebelum mengaktifkan write pengguna. Setelah Go menerima write, pemulihan Spring perlu rekonsiliasi data yang ditulis sejak perpindahan.

Pemetaan `sync_device` dan `activity_device` tetap terpisah sampai identitas perangkat lama dapat diverifikasi dari data deployment. Penggabungan kedua tabel tanpa pemetaan bisa mengubah kebijakan unggah Activity.

`deploy.sh` mengambil `DAYORA_GO_DATABASE_URL` dari `.env` dan mengharapkan URI `postgresql://` atau `postgres://`. Skrip menjalankan migrasi dengan image rilis sebelum mengaktifkan konfigurasi baru dan mengganti container. Jika startup gagal setelah migrasi, skrip menampilkan status Compose dan log backend.

## FCM dan pengujian

Isi `FIREBASE_PROJECT_ID`, path `GOOGLE_APPLICATION_CREDENTIALS`, dan konfigurasi web Firebase dari `.env.example` untuk mengaktifkan push. Migrasi 005 membangunkan worker FCM untuk perubahan Focus atau Habit setelah transaksi PostgreSQL commit. Worker tersebut memakai polling sebagai cadangan jika listener terputus. Pengiriman mengikuti semantik best-effort. Jika proses berhenti sesudah klaim, job yang sudah diklaim mungkin belum terkirim.

```sh
go test ./...
go vet ./...
DAYORA_GO_TEST_DATABASE_URL="$DAYORA_GO_DATABASE_URL" go test -race -count=1 ./...
```

Gunakan PostgreSQL uji terisolasi untuk tes integrasi. Tes menjalankan migrasi dua kali dan memeriksa API via HTTP. Tes pesan FCM memakai transport mock. Kirim ke Firebase live lewat proyek staging untuk verifikasi perangkat sebelum cutover.

Daftar task diurutkan berdasarkan ID agar pagination konsisten. Request Note via REST dibatasi 8 MiB. Update Project melalui Sync mempertahankan status arsip jika field `archived` absen, sesuai dengan REST.

Lihat [audit migrasi](../docs/backend-go-migration-audit.md) untuk kontrak lama dan skenario verifikasi.
