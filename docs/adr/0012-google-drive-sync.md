# ADR 0012: Sinkronisasi Dua Arah Google Drive dengan AppAuth dan Room v18

- Status: diterima
- Tanggal: 2026-12-28

## Konteks

Aplikasi order/struk warung dipakai di lebih dari satu HP aktif. Data warung
(order, katalog, metode bayar, identitas toko) harus konsisten antarperangkat
tanpa server tambahan. Backup satu arah dari rencana lama (`docs/backup-google-drive-plan.md`
2026-12-19) tidak cukup karena perubahan dari HP kasir dan pemilik bisa saling
menimpa atau hilang.

Batasan yang sudah berlaku: Home dan order harus tetap offline-first tanpa
login; Room (Kotlin) satu-satunya penulis/migrator DB; Rust hanya membaca DB
read-only dan menangani format/validasi; tanpa Google Play Services bila
memungkinkan.

## Keputusan

1. **Transport Google Drive, satu akun Google, tanpa server.** Aplikasi
   membuat folder `ShopYoo/Sync` dan `ShopYoo/Backup`; tidak ada folder picker.
2. **Sync dua arah incremental** lewat
   `ShopYoo/Sync/<device_id>/<seq>.jsonl`, retensi file 60 hari, pull saat app
   dibuka + tiap 15 menit + tombol manual. Perangkat offline >60 hari
   melakukan push lalu full resync dari snapshot terbaru.
3. **Konflik LWW per baris** `(updated_at, device_id)`; penghapusan memakai
   `sync_tombstones`; log konflik lokal 60 hari.
4. **Room v18**: `orders.uid` UUID, `updated_at`/`updated_by` untuk tabel
   syncable, tabel `sync_tombstones`, `sync_checkpoints`, `sync_conflicts`.
   `MAX_SCHEMA` Rust ikut naik ke 18.
5. **Format JSONL v2** membawa `uid`, `updated_at`, `device_id`, dan tombstone;
   import tetap menerima v1. Export/validasi/konflik dilakukan Rust.
6. **Auth AppAuth Authorization Code + PKCE via Custom Tabs**, scope
   `drive.file` + `email`, `access_type=offline`. Refresh token di Android
   Keystore, access token di memori. Tanpa Play Services.
7. **Backup snapshot** bulanan 02:00 (bisa harian/mingguan, toggle), simpan 12
   file terbaru, default Wi-Fi, tombol manual selalu tersedia.
8. **Login opsional**: tidak mengunci Home atau fitur lokal.

## Konsekuensi

- Butuh OAuth client Android di Google Cloud Console (`id.warung.monitor` +
  SHA-1) dan consent screen In production; tanpa itu refresh token bisa
  kedaluwarsa 7 hari.
- Room v18 wajib punya migrasi non-destruktif dan test upgrade 1..18 di
  Android + iOS.
- Sinkronisasi menjadi state-based per baris: perubahan pada perangkat berbeda
  dapat memicu konflik yang dicatat, bukan merge field-per-field.
- `drive.file` membatasi akses ke file yang dibuat aplikasi; pengguna tidak
  bisa memilih folder Drive lain (disengaja).
- Backup memuat data pelanggan; opsi enkripsi kata sandi ditunda ke tahap
  berikutnya.
- Perubahan ini menambah dependensi Android AppAuth; iOS menyusul setelah
  Tahap 5-6 migrasi iOS selesai.

## Alternatif yang ditolak

- **Backup satu arah + folder picker SAF**: tidak memenuhi multi-perangkat
  aktif dan bergantung pada URI provider Drive.
- **Server VPS sebagai relay sync**: menambah biaya, login, dan ketergantungan
  jaringan; bertentangan dengan offline-first.
- **Firebase/Play Services**: menambah dependensi berat dan tidak diperlukan
  untuk OAuth/Drive REST.
- **LWW per field**: terlalu kompleks untuk data warung yang ditulis per
  baris; LWW per baris dengan tombstone sudah cukup.
