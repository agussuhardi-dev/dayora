# Dayora Desktop Agent

Dayora Agent mencatat durasi penggunaan aplikasi dan menyinkronkannya ke
Activity Dayora. SQLite dibuat otomatis di direktori data pengguna.

## Install dan hubungkan

1. Jalankan installer dan buka **Dayora Agent** dari Applications atau menu aplikasi.
2. Di Dayora web, buka **Activity → Desktop agents**, pilih OS perangkat dan
   buat kode koneksi. Backend-go dan frontend harus sudah dirilis dengan
   dukungan kode koneksi.
3. Klik **Copy code** di web. Di Mac, klik **Paste code** pada dialog agent, lalu **Connect**. Di Windows atau Linux, tempel kode saat diminta. Agent menyimpannya untuk peluncuran berikutnya
   dan mulai merekam. Server bawaan adalah `https://dayora.mocking.biz.id`.

Di macOS, menu bar menampilkan **Connected**, **Not connected**, atau **Server unreachable** dari pemeriksaan server. Gunakan menu yang sama untuk menjeda perekaman, mengganti koneksi, atau
mengaktifkan **Open at Login**. Di Windows dan Linux, hentikan agent dengan
Ctrl+C di terminal yang membukanya. Untuk mencabut akses dari mana saja,
pilih **Disconnect** di web. Histori yang sudah tersimpan tetap tersedia.

Di Mac, ikon centang berarti terhubung, sedangkan ikon X berarti belum
terhubung atau server tidak dapat dijangkau. Menu **Log Out** menghentikan
rekaman, mencabut akses perangkat, dan menghapus kredensial lokal ketika
server dapat dihubungi. Antrean lokal dan histori yang sudah tersinkron tidak
dihapus oleh Log Out.

### Kecualikan aplikasi dari perekaman

Kelola pengecualian aplikasi seperti Finder melalui **Activity → Privacy**.
Gunakan ID lengkap dari `dayora-agent probe` jika aplikasi belum tampil sebagai
saran di halaman Activity. Pindahkan aturan dari `excluded-apps.txt` lama
ke Privacy agar diterapkan oleh agent terbaru.

### Perekaman otomatis

Agent merekam aplikasi di foreground, termasuk game yang muncul sebagai
aplikasi terpisah. Di macOS, agent juga membaca domain tab yang aktif di
Safari, Google Chrome, Microsoft Edge, dan Brave. Izinkan permintaan macOS
Automation saat pertama kali browser digunakan. Agent menyimpan domain situs HTTP(S) dan judul tab jika tersedia. Alamat lengkap, parameter, dan fragmen tidak disimpan. Jika akses browser tidak tersedia, penggunaan tetap tercatat sebagai aktivitas aplikasi browser. Perekaman domain memerlukan
agent dan backend yang sudah diperbarui.

Agent macOS menyinkronkan ikon asli aplikasi yang digunakan. Menu **Window
Titles** menampilkan status izin Accessibility. Jika izin tersedia, agent
juga mencatat judul jendela aktif yang disediakan aplikasi, seperti nama PDF
di Preview. Nama aplikasi dan ikon tetap tersedia ketika judul jendela kosong.

Agent mengambil pengecualian dari **Activity → Privacy** ketika terhubung
dan memakai salinan terakhir saat offline. **Activity** dan **Analytics**
menampilkan ringkasan harian dan rentang waktu yang belum diketahui, termasuk
waktu di luar perangkat yang belum dilengkapi catatan waktu.

### Build installer

Dari Linux amd64, installer Windows juga dapat dibangun dengan target Rust
`x86_64-pc-windows-gnu`, compiler MinGW-w64 x64, dan NSIS. Jalankan
`./packaging/windows/build-cross.sh`. File `.exe` yang dihasilkan adalah
installer per pengguna dengan shortcut di Start menu. Paket Linux amd64 yang
dibangun dengan Debian 12 ditujukan untuk Debian 12 atau Ubuntu 24.04 ke atas
dalam sesi X11.


| Platform | Jalankan dari folder `desktop-agent` | Hasil |
|---|---|---|
| macOS 13+, native | `./packaging/macos/build.sh` dengan Rust dan Xcode Command Line Tools | `target/macos-package/Dayora-Agent-macOS-<arsitektur>.pkg` |
| Windows x64 | `./packaging/windows/build.ps1` dengan Rust MSVC dan Inno Setup (`ISCC.exe` di PATH) | `target/installers/Dayora-Agent-Windows-x64.exe` |
| Debian/Ubuntu X11, native | `./packaging/linux/build.sh` dengan Rust, compiler C, dan `dpkg-deb` | `target/installers/dayora-agent_0.1.0_<arsitektur>.deb` |

Paket macOS memasang aplikasi ke `/Applications`. Build lokal memakai
tanda tangan ad-hoc. Untuk distribusi, siapkan identitas sertifikat Developer
ID Application dan Developer ID Installer, lalu notariskan paket sebelum
disebar. Skrip menerima `DAYORA_APP_SIGN_IDENTITY` dan
`DAYORA_INSTALLER_SIGN_IDENTITY` jika sertifikat sudah tersedia.
Untuk server Dayora sendiri, set `DAYORA_BUILD_ORIGIN` saat build installer.

## Build dan probe

```sh
cd desktop-agent
cargo build --release --locked
cargo run --locked -- probe
```

Probe menampilkan satu status: identitas aplikasi, idle, atau alasan identitas
tidak tersedia. Untuk mengecek aplikasi lain, jalankan probe dengan jeda dan
pindah aplikasi, misalnya `sleep 3; ./target/release/dayora-agent probe` di Mac
atau Linux. Di Windows, binary bernama `dayora-agent.exe`.

- macOS memakai bundle ID dari AppKit.
- Windows memakai AppUserModelID bila tersedia dan hash path executable lokal sebagai fallback.
- Linux X11 memerlukan `xprop` dan `xprintidle`. Agen memakai application ID GTK
  atau hash path executable lokal yang dapat diidentifikasi.
- Mode Wayland melaporkan bahwa deteksi fokus belum tersedia.

Identitas memakai awalan platform. Agent tidak mengirim path executable,
judul jendela, isi layar, atau input pengguna. Agent mengambil sampel tiap
detik dan menandai idle setelah 60 detik tanpa input mouse atau keyboard di
macOS, Windows, dan Linux X11. Di macOS, layar tidur atau terkunci juga
menandai idle. Agent hanya membaca waktu sejak event input terakhir; isi atau
tekanan tombol tidak dibaca. Playback media tanpa input tetap akan dianggap
idle karena agent belum memiliki sinyal playback yang andal. Interval
terkonfirmasi disimpan ke SQLite saat aplikasi berganti atau setiap 10 detik.

## Rekam dan sinkronkan

Untuk uji tanpa akun:

```sh
./target/release/dayora-agent record queue.sqlite
```

Tekan Ctrl+C untuk menghentikan dengan menyimpan interval yang terkonfirmasi.
Gunakan path antrean berbeda untuk tiap perangkat atau akun.

Jika ingin memakai CLI yang sudah dipasangkan, jalankan `dayora-agent` tanpa
argumen. Perintah diagnostik `run <queue.sqlite>` dan `sync <queue.sqlite>`
masih menerima kredensial dari environment untuk antrean manual.
Agent tidak menyimpan token di file SQLite. Kode koneksi disimpan terpisah
di direktori data pengguna dengan izin file 0600 pada Unix.

Pencatatan website, deteksi foreground Wayland, serta nama dan ikon
aplikasi desktop masih di luar rilis ini.
