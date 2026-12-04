# Dayora

> Own Your Time. Focus on What Matters.
> Personal Productivity Workspace

Dayora menggabungkan perencanaan, fokus, pelacakan waktu, kebiasaan, dan pengelolaan workspace. Aplikasi tersedia dalam kode sebagai web Angular dan Android native, dengan companion timer Wear OS yang masih memerlukan pengujian perangkat.

## Enam pilar

| Pilar | Fokus |
|---|---|
| **Plan** | Kalender, planner, timetable, time blocking, dan detail task dari kalender Android |
| **Focus** | Pomodoro, focus session, pemblokiran aplikasi, dan aturan untuk fitur tertentu di Android |
| **Track** | Time tracking, activity history, screen time, dan analytics |
| **Tasks** | Task management, projects, dan priorities |
| **Habits** | Rutinitas, 70 template dari database, target harian dan mingguan, habit counter, pengingat jadwal, dan alarm target durasi di Android |
| **Workspace** | Personal workspace, notes, projects, dan pengaturan kerja |

## Status pengembangan

- [Tabel status fitur Dayora](dayora-feature-status.md#ringkasan-status) mencatat fitur yang tersedia, parsial, belum dibuat, pending verifikasi atau rilis, serta hasil pengujian terakhir.
- [Pembaruan Android](dayora-feature-status.md#pemblokiran-habit-dan-planner-android) mencatat aturan Shorts, Reels, dan Stories, pengaturan baterai, alarm target Habit, dan detail task Planner. Alarm di latar belakang memerlukan backend dengan migrasi 015, FCM aktif, serta APK terbaru.
- [Backend Go](backend-go/README.md) memuat cara menjalankan Dayora, konfigurasi klien, dan impor PostgreSQL. [Backend Spring](backend/README.md) menjadi rujukan skema dan kontrak sebelumnya.
- [Pilot Flutter](mobile/README.md) memuat audit migrasi Android dan iOS, alur Task yang tersedia, serta cara menguji sinkronisasi dengan backend Go.
- [Panduan API dan arsitektur mobile](docs/api-and-mobile-architecture.md) memuat alur REST, sinkronisasi, FCM, dan Android.
- [Product foundation](product-foundation-personal-productivity-app.md) menyimpan visi serta keputusan awal produk. Rencana lanjutan Screen Time mencakup collector desktop, pencatatan dan pemblokiran situs, serta perluasan cakupan aturan fitur Android. [Referensi produk Screen Time](https://stayfreeapps.com/)
