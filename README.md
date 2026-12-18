# LayarID — Translator Layar Game Android Offline (EN → ID)

Proyek Android Kotlin stabil untuk Android 14/15/16 yang menerjemahkan teks layar game **Inggris → Indonesia** secara **offline**, **hemat baterai**, dan dilengkapi **120+ istilah khusus Graveyard Keeper**.

## Perbaikan Utama Versi 1.1.0
- **Stabil di Android 14 / 15 / 16**: Memanggil `startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` sebelum `getMediaProjection()`, memakai satu `VirtualDisplay` dengan `setSurface(null)` saat idle, serta proteksi penuh jika token layar kedaluwarsa.
- **Indikator Toast & Kamus Offline**: Menampilkan status unduh model ML Kit EN → ID (mendukung Wi-Fi dan seluler) serta progres *Memindai layar...* saat tombol melayang diketuk.
- **Kamus Graveyard Keeper (120+ Istilah)**: Melindungi nama NPC (Inquisitor, Bishop, Astrologer, Snake, Gerry, Horadric, Krezvold, Dig, Clotho, Ms. Charm, Merchant, Donkey, Vagner, Koukol, Yorick) serta menerjemahkan istilah otopsi, alkimia, dan gereja secara akurat.
