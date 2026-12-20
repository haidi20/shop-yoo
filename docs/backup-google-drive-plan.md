# Perencanaan: Backup Otomatis ke Google Drive (Menu Pengaturan)

Status: perencanaan (belum diimplementasikan). Tanggal: 2026-12-19.
Menemani `docs/laporan-import-export.md` (format export/import di Rust) dan
`docs/android-sync.md` (DataStore, Keystore, WorkManager).

## 1. Tujuan dan keputusan

- Backup data warung dijadwalkan: **harian, mingguan, atau bulanan**.
- **Default: bulanan**, tujuan **Google Drive**.
- Ada tombol untuk **menghubungkan akun Google** ke aplikasi dan
  **menyinkronkan ulang** bila token kedaluwarsa.
- Pengguna bisa **memilih folder tujuan** di Google Drive.
- Backup tetap **opsional**: tanpa akun Google, aplikasi berjalan normal
  offline. Backup tidak boleh memblokir order, laporan, atau Home.
- Isi backup: data order, item order, katalog, pengaturan, dan data Room lain
  yang diekspor Rust. Tidak ada video/frame kamera.
- Inti pemrosesan: **DB -> Rust -> Kotlin**. Rust membaca DB dan menyiapkan
  hasil; Kotlin hanya menerima hasil lalu mengurus akun, folder, dan upload.

## 2. Posisi di menu Pengaturan

Saat ini "Pengaturan" adalah `SyncSettingsScreen` (`feature:settings`) dengan
tombol ke Retensi dan Deteksi. Tambahkan satu kartu **Backup otomatis** di bawah
kartu sinkronisasi server, dengan tombol menuju layar khusus.

```
Pengaturan
├─ Sinkronisasi server            (yang sudah ada)
├─ Retensi riwayat                (yang sudah ada)
├─ Deteksi                       (yang sudah ada)
└─ Backup ke Google Drive         (baru)
   "Bulanan · ShopYoo/Backup"
   "Terakhir 1 Des 2026, 02:03"        [Atur]
```

Alasan layar terpisah: satu layar berisi akun, folder, frekuensi, jam, tombol
backup sekarang, dan status terakhir - terlalu banyak untuk ditumpuk di layar
sinkronisasi. Pola ini sama dengan Retensi/Deteksi (`ShellDestination.Backup`
ditambahkan di `MainActivity.kt`).

## 3. Rancangan layar "Backup ke Google Drive"

```
┌──────────────────────────────────────────────┐
│ <  Backup ke Google Drive                    │
├──────────────────────────────────────────────┤
│ Akun Google                                  │
│  [ Hubungkan akun Google ]                   │
│  setelah terhubung:                          │
│  (G) pemilik@gmail.com     ✓ Terhubung        │
│  [ Sinkronkan ]   [ Putuskan ]                │
│                                              │
│ Folder tujuan                                │
│  ShopYoo/Backup                  [ Pilih ]   │
│                                              │
│ Frekuensi                                    │
│  [ Harian ] [ Mingguan ] [ Bulanan ]  ← default Bulanan
│                                              │
│ Jadwal                                       │
│  Jam  02:00                            [Ubah]│
│  (Mingguan) Hari  [ Sen ][ Sel ] ...          │
│  (Bulanan)  Tanggal [1] s/d [28]              │
│                                              │
│ [ Backup sekarang ]                          │
│                                              │
│ Terakhir: 1 Des 2026, 02:03 · 12,4 MB · Berhasil │
│ Catatan: backup berisi nama & nomor pelanggan.│
└──────────────────────────────────────────────┘
```

Aturan UI:

- Tombol akun berubah sesuai state: `Hubungkan akun Google` ->
  baris akun + `Sinkronkan` + `Putuskan` setelah terhubung.
- Setelah terhubung, tampil **avatar Gmail** (foto profil akun bila tersedia,
  fallback huruf awal email di lingkaran berwarna) + nama/email, dengan
  **centang hijau** dan label `Terhubung` di sebelahnya. Centang hijau hanya
  bila token valid; saat token kedaluwarsa diganti ikon peringatan kuning dan
  teks `Perlu hubungkan ulang`.
- Avatar dimuat dari URL foto profil Google yang dipilih lewat pemilih foto
  bawaan (`ActivityResultContracts.PickVisualMedia`), bukan library gambar
  baru; disimpan lokal sebagai file kecil di `filesDir/backup/avatar`.
  Bila tidak ada foto, fallback inisial agar tetap ringan dan offline-first.
- Folder menampilkan nama ramah (`ShopYoo/Backup`), bukan id Drive.
- Pilihan frekuensi memakai segmented button; pilihan tanggal bulanan dibatasi
  **1-28** agar aman di Februari.
- Jam default **02:00** (jam sepi), bisa diubah pengguna.
- Tombol `Backup sekarang` selalu tersedia (manual), termasuk saat jadwal mati.
- Semua teks UI Bahasa Indonesia; mode gelap default sesuai AGENTS.md.

## 4. Model pengaturan (DataStore)

Kunci baru, pola sama dengan retensi di `docs/android-sync.md`:

| Kunci | Tipe | Default |
| --- | --- | --- |
| `backup_frequency` | enum `OFF/DAILY/WEEKLY/MONTHLY` | `MONTHLY` |
| `backup_hour` / `backup_minute` | Int | `2` / `0` |
| `backup_weekday` | Int (ISO 1-7) | `1` |
| `backup_day_of_month` | Int 1-28 | `1` |
| `drive_folder_id` | String? | `null` (pakai folder default) |
| `drive_folder_label` | String? | `null` |
| `google_account_email` | String? | `null` |
| `last_backup_at` / `last_backup_status` / `last_backup_file` | status | kosong |
| `backup_keep_count` | Int | `12` |

Token **tidak** disimpan di DataStore. Refresh token disimpan terenkripsi di
Android Keystore, memakai pola `KeystoreSyncTokenStore` yang sudah ada
(`filesDir/backup/token.bin`, AES-256-GCM).

## 5. Arsitektur

Inti aturannya: **DB -> Rust -> Kotlin hanya menerima hasil.**

- Semua pemrosesan data ada di Rust: membaca DB, memilih baris, menyusun file
  backup, checksum, validasi, dan menyiapkan hasil restore. Kotlin tidak
  membaca tabel, tidak memfilter, dan tidak menyusun isi file.
- Kotlin adalah FE tipis: menampilkan ringkasan yang dikembalikan Rust
  (ukuran, jumlah baris, status), menangani akun Google, pemilih folder, dan
  mengunggah byte yang sudah jadi. Itu aksi platform, bukan logika data.
- Satu seam FFI: fungsi Rust mengembalikan hasil siap pakai (byte backup +
  ringkasan), Kotlin memakai hasil itu apa adanya.

```
Room (SQLite)  --baca-->  Rust report-engine::transfer::export_data()
                              |  byte JSON + sha256
                              v
                    Kotlin BackupWorker (WorkManager) - FE tipis
                    |- menerima byte + ringkasan dari Rust
                    |- DriveAuth (AppAuth, refresh token)
                    |- DriveUploader (REST v3 files.create)
                    |- DrivePruner (simpan 12 terbaru)
                    v
                 Google Drive  ShopYoo/Backup/
```

- **Rust** (`rust-core/report-engine/src/transfer/`): `export_data` +
  `preview_export` untuk ukuran/jumlah baris, checksum sha256 (sudah ada),
  serta jalur restore lewat import dengan preview dan aksi konflik
  (`laporan-import-export.md`). Kotlin tidak menyusun isi backup dan tidak
  memproses data backup.
- **Kotlin auth**: OAuth authorization code + PKCE lewat Custom Tabs
  (`AuthorizationClient` dari AppAuth), scope
  `https://www.googleapis.com/auth/drive.file` dan `email`,
  `access_type=offline` supaya WorkManager bisa jalan di latar tanpa pengguna.
  Redirect memakai custom scheme aplikasi.
- **Kotlin folder**: `ACTION_OPEN_DOCUMENT_TREE` dengan provider Drive,
  izin persistable. Folder id Drive diambil dari document id uri tree; bila
  gagal di-parse, aplikasi membuat `ShopYoo/Backup` lewat API dan menyimpan id-nya.
- **Kotlin jadwal**: WorkManager (`androidx.work` sudah dipakai) dengan nama
  unik `drive-backup`, constraint jaringan tersambung.
- **Kotlin upload**: Drive REST v3 `files.create` multipart
  (`name`, `parents`, media JSON), `fields=id,name,size,modifiedTime`.

Contoh skenario S5 (penulis aktif saat laporan dibaca) tidak berlaku di sini;
backup membaca DB dengan cara yang sama seperti laporan (read-only).

## 6. Alur backup

1. Worker berjalan (jadwal atau `Backup sekarang`).
2. Cek akun + folder; token akses di-refresh. Bila refresh gagal:
   status `Perlu hubungkan ulang`, notifikasi, berhenti (tidak retry selamanya).
3. Rust mengekspor byte backup dan checksum.
4. Upload ke folder Drive dengan nama
   `shop-yoo-backup-YYYYMMDD-HHmm.json`.
5. Bila sukses: simpan status terakhir, jalankan pruner (sisakan 12 terbaru).
6. Bila gagal jaringan: WorkManager retry dengan backoff eksponensial
   (mulai 30 menit). Error lain (izin dicabut, folder hilang) tidak di-retry.

### 6.1 Sekali hubungkan atau perlu refresh?

Sekali login (consent), lalu token di-refresh otomatis - pengguna tidak perlu
login ulang setiap backup:

- Login OAuth menyimpan **refresh token** (jangka panjang) di Keystore.
- Setiap backup memakai **access token** berumur pendek (sekitar 1 jam),
  didapat dari refresh token tanpa membuka browser.
- Refresh token tetap berlaku selama pengguna tidak mencabut akses, mengubah
  password, atau Google menganggapnya tidak aktif lama (aplikasi yang tidak
  "in production" di consent screen bisa dibatasi masa berlaku 7 hari -
  pastikan status OAuth client di Google Cloud Console sudah `In production`).
- Bila refresh gagal (`invalid_grant`): status `Akun perlu dihubungkan ulang`,
  user cukup menekan `Sinkronkan` sekali. Folder dan jadwal tidak hilang.
- Access token disimpan di memori saja selama worker berjalan, tidak di
  DataStore/Keystore, agar tidak ada token kedaluwarsa yang dibaca ulang.

#### Kapan refresh terjadi?

- **On-demand (lazy), bukan timer**: access token diminta saat dibutuhkan,
  yaitu di awal setiap worker backup (dan saat tombol `Sinkronkan`/`Backup
  sekarang` dipicu). Tidak ada alarm atau service yang menahan token tetap
  hangat; token 1 jam sengaja tidak disimpan.
- Jadi bila jadwal backup 1 bulan sekali, refresh berjalan kira-kira sekali
  sebulan - cukup, karena access token hanya perlu valid selama worker
  berjalan (biasanya kurang dari beberapa menit).
- Bila server Drive membalas `401` di tengah upload (token kedaluwarsa lebih
  cepat), worker refresh sekali lalu mengulang request yang gagal; hanya
  setelah itu dianggap gagal.
- Google bisa menggilir (rotate) refresh token saat ditukar: simpan token
  baru ke Keystore bila dikembalikan, jangan pakai yang lama.

#### Berjalan di background dan dijadwalkan oleh sistem?

- Ya. Backup berjalan di **WorkManager** (`PeriodicWorkRequest` unik
  `drive-backup`), di dalam proses aplikasi tetapi tanpa UI, dan
  dijadwalkan oleh **sistem Android** (JobScheduler), bukan oleh timer di
  dalam aplikasi.
- Aplikasi hanya meminta "jalankan kira-kira setiap hari/minggu/bulan,
  pertama setelah jam 02:00 tanggal X". Setelah itu OS yang memutuskan
  kapan worker benar-benar dijalankan; Doze/hemat baterai bisa menundanya,
  dan worker juga menunggu `NetworkType.CONNECTED`.
- Bila aplikasi ditutup atau perangkat di-restart, jadwal tetap ada
  (WorkManager menyimpan pekerjaan di disk dan memulihkannya setelah boot).
- Kode OAuth (menukar refresh token ke access token) berjalan di dalam
  worker itu - bukan di foreground service - dan Google yang menentukan
  apakah refresh token masih berlaku.

## 7. Penjadwalan

- `PeriodicWorkRequest` dengan `initialDelay` dihitung ke kemunculan
  berikutnya (hari ini/jam, hari minggu, atau tanggal bulan) di zona
  `Asia/Makassar` perangkat.
- Setiap perubahan pengaturan: `cancelUniqueWork("drive-backup")` lalu
  enqueue ulang.
- WorkManager **tidak menjamin jam tepat**: Doze/baterai hemat bisa menunda
  beberapa jam. Dokumen UI menyebut "sekitar jam 02:00", dan tombol
  `Backup sekarang` menutupi kebutuhan mendesak.
- `backup_frequency = OFF` menghentikan jadwal tanpa menghapus akun/folder.
- Worker dibatasi waktunya; bila DB sangat besar, worker memakai
  `setForeground` (notifikasi progres) agar tidak dibunuh.

## 8. Nama file dan retensi

- Pola nama: `shop-yoo-backup-YYYYMMDD-HHmm.json`.
- Metadata di dalam file (versi schema, tanggal, nama warung) ditulis Rust.
- Retensi default 12 file (bulanan = 1 tahun); pruner hanya menghapus file
  dengan prefix di atas di folder yang dipilih, tidak pernah file lain.
- File lama dihapus **setelah** upload baru sukses.

## 9. Teks UI

| Keadaan | Teks |
| --- | --- |
| Belum terhubung | `Hubungkan akun Google` |
| Terhubung | `Terhubung sebagai <email>` + `Sinkronkan` / `Putuskan` |
| Token kedaluwarsa | `Akun perlu dihubungkan ulang` |
| Folder belum dipilih | `ShopYoo/Backup (bawaan)` |
| Backup berjalan | `Mencadangkan…` |
| Sukses | `Terakhir: <tanggal> · <ukuran> · Berhasil` |
| Gagal jaringan | `Gagal terhubung ke Drive. Dicoba lagi otomatis.` |
| Gagal izin | `Akses Drive dicabut. Hubungkan ulang akun.` |
| Offline | `Tidak ada internet. Backup menunggu koneksi.` |

## 10. Rencana uji lengkap (mock, tanpa Drive nyata)

Prinsip: semua logika data diuji di Rust; Kotlin diuji dengan fake untuk
auth/upload/SAF; UI diuji dengan Compose test. Tidak ada test yang memanggil
Google Drive, Google login, atau jaringan nyata. Fixture DB dibuat di
`temp_dir` dan dihapus setelah test.

### 10.1 Rust - isi backup (fungsional)

| No | Kasus | Harapan |
| --- | --- | --- |
| R1 | Export DB kosong | File valid dengan 0 baris, checksum cocok |
| R2 | Export 1 order + 3 item | Round-trip import menghasilkan data identik |
| R3 | Export 10.000 order | Ukuran dan jumlah baris di ringkasan cocok dengan import |
| R4 | Checksum dirusak 1 byte | Import menolak dengan error checksum, bukan panic |
| R5 | File terpotong di tengah | Error terstruktur (JSON tidak valid) |
| R6 | Field wajib hilang / tipe salah | Error validasi yang menyebut field |
| R7 | `schema_version` lebih baru dari Rust | Error "versi tidak dikenal", tanpa menimpa data |
| R8 | Import ke DB yang sudah punya order sama | Aksi konflik (skip/replace) sesuai pilihan |
| R9 | Preview export | Ukuran dan jumlah baris sama dengan export nyata |
| R10 | Export saat penulis aktif (WAL) | Hasil konsisten, tidak ada lock error |
| R11 | Nama file berisi karakter aneh (folder) | Ditangani sebagai data, tidak merusak nama Drive |
| R12 | Unicode nama produk/pelanggan | Round-trip byte-identik |

### 10.1a Simulasi: file backup dari Drive di-import kembali di menu Laporan

Alur nyata yang harus dibuktikan: backup dibuat Rust -> diunggah ke Drive ->
dari HP lain (atau setelah data dihapus) file itu diunduh lewat pemilih Drive
di menu Laporan -> `ImportSession` Rust -> batch ditulis Room -> laporan
menampilkan angka yang sama. Di test, "Drive" diganti fake yang menerima byte
hasil export lalu menyajikannya kembali sebagai input import.

| No | Kasus simulasi | Harapan |
| --- | --- | --- |
| B1 | Export DB A -> import ke DB kosong B | Jumlah order, item, produk, dan total omset A = B |
| B2 | Setelah B1, buka laporan di B | Omset, item terjual, produk unik sama dengan laporan A |
| B3 | Import file yang sama dua kali | Kali kedua semua `skip`, tanpa dobel (idempotent) |
| B4 | DB B sudah berisi data lama, kebijakan `Lewati` | Data lama tidak berubah |
| B5 | Kebijakan `Perbarui bila file lebih baru` | Hanya baris dengan `updated_at` lebih baru yang diganti |
| B6 | Kebijakan `Ganti semua` di DB kosong + ketik `GANTI` | DB B sama persis dengan A |
| B7 | File yang diunduh dari Drive terpotong | Error checksum/JSON, DB B tidak berubah |
| B8 | Batal saat import di tengah (batch ke-2) | Prefix konsisten; import ulang melanjutkan tanpa dobel |
| B9 | Backup dengan folder produk tersembunyi | Visibilitas produk ikut pulih di B |
| B10 | File backup 1 tahun data (10 ribu order) | Memory import di bawah budget, waktu tercatat |

Implementasi test:

- Rust: helper `FakeDrive` (`Vec<u8>` file) yang menerima hasil `export_data`
  dan mengembalikannya ke `ImportSession::open`; lalu bandingkan ringkasan
  laporan kedua DB dengan `summarize_from_db`.
- Kotlin: test Room host yang memanggil session Rust dengan fake file dan DAO
  upsert asli pada DB in-memory.
- UI: test menu Laporan memilih file dari fake SAF provider Drive dan
  menampilkan pratinjau konflik.

### 10.1b Simulasi konfirmasi berhasil atau gagal (dengan alasan)

Setiap akhir proses (backup maupun import) harus menampilkan hasil yang jelas,
bukan hanya "berhasil/gagal". Sumber data konfirmasi:

- Backup sukses: ringkasan yang dikembalikan Rust (jumlah order, item, produk,
  ukuran byte, sha256) + respons Drive (`id`, `size`).
- Import sukses: `TransferPreview.counts` (`insert`, `update`, `skip`, `error`)
  dan ringkasan batch yang sudah ditulis.
- Gagal: `TransferError` (Rust) atau kode error Drive (Kotlin), masing-masing
  dengan `user_message()` yang sudah ada di `error.rs`.

Teks hasil yang diharapkan:

| Keadaan | Teks UI |
| --- | --- |
| Backup sukses | `Backup berhasil · 12.345 order · 18,2 MB · 19 Des 2026, 02:03` |
| Backup dilewati (tanpa perubahan) | `Tidak ada perubahan sejak backup terakhir` |
| Import sukses | `Berhasil · 12.345 baru · 230 diperbarui · 12 dilewati` |
| Import sebagian (ada baris error) | `Berhasil dengan catatan · 3 baris ditolak` + daftar `baris N: alasan` |
| Import dibatalkan | `Dibatalkan · sebagian sudah tersimpan` |
| Checksum salah | `Gagal · File rusak atau tidak lengkap` |
| Versi file lebih baru | `Gagal · File dari versi aplikasi lebih baru, perbarui aplikasi` |
| Bukan file cadangan | `Gagal · Bukan file cadangan aplikasi ini` |
| DB sedang dipakai | `Gagal · Data sedang dipakai, coba lagi` |
| Tanpa koneksi | `Gagal · Tidak ada internet. Backup menunggu koneksi.` |
| Token dicabut | `Gagal · Akses Drive dicabut. Hubungkan ulang akun.` |
| Folder hilang | `Gagal · Folder tujuan tidak ditemukan. Pilih folder lain.` |

Test yang memastikan alasan ikut tampil:

| No | Kasus | Harapan |
| --- | --- | --- |
| C1 | Backup sukses | Snackbar/dialog berisi jumlah order, ukuran, tanggal; status terakhir tersimpan |
| C2 | Upload gagal jaringan | Pesan alasan jaringan tampil, bukan "berhasil" |
| C3 | Token kedaluwarsa | Alasan akses dicabut tampil, tombol hubungkan ulang muncul |
| C4 | Import sukses | Angka insert/update/skip sama dengan `TransferPreview.counts` |
| C5 | Import dengan baris rusak | Pesan "Berhasil dengan catatan" + `baris N: alasan` maks 100 |
| C6 | Import checksum salah | Pesan file rusak, DB tidak berubah |
| C7 | Import versi lebih baru | Pesan perbarui aplikasi |
| C8 | Import dibatalkan | Pesan "sebagian sudah tersimpan", bukan gagal total |
| C9 | Export Rust gagal sebelum upload | Alasan data gagal tampil, tidak ada file di Drive |
| C10 | Dua proses cepat (double tap) | Hanya satu konfirmasi hasil |

Asersi di test: teks yang muncul di UI (`onNodeWithText`) cocok dengan
`user_message()` dari error yang disuntikkan fake, dan status terakhir di
DataStore sama dengan hasil yang ditampilkan.

### 10.2 Scheduler (unit, jam disuntik)

| No | Kasus | Harapan |
| --- | --- | --- |
| J1 | Harian jam 02:00, sekarang 01:59 | Backup berikut 1 menit lagi |
| J2 | Harian jam 02:00, sekarang 02:01 | Besok 02:00 |
| J3 | Mingguan Senin, sekarang Selasa | Senin depan |
| J4 | Bulanan tanggal 1, sekarang 31 Jan | 1 Feb |
| J5 | Bulanan tanggal 28, Maret | 28 Maret (Feb tidak relevan), lalu 28 April |
| J6 | Tanggal 31 dipilih | Ditolak UI / dijepit ke 28 |
| J7 | Pergantian tahun 31 Des -> 1 Jan | Tanggal benar |
| J8 | `Nonaktif` | Tidak ada work dijadwalkan |
| J9 | Zona perangkat berbeda zona | Waktu dihitung di zona perangkat |
| J10 | Ubah jam saat work sudah antre | Work lama dibatalkan, yang baru dipasang |

### 10.3 Worker dan auth (unit, fake)

| No | Kasus | Harapan |
| --- | --- | --- |
| W1 | Akun terhubung, upload sukses | Status `Berhasil`, nama file `shop-yoo-backup-YYYYMMDD-HHmm.json`, pruner berjalan |
| W2 | Access token kedaluwarsa, refresh token valid | Refresh otomatis lalu upload sukses |
| W3 | Refresh token dicabut | Status `Perlu hubungkan ulang`, tidak retry terus |
| W4 | Offline | Di-retry oleh WorkManager dengan backoff |
| W5 | Folder tujuan terhapus | Error jelas, tidak diam-diam membuat folder lain |
| W6 | Upload gagal di tengah | Tidak ada file setengah di Drive (upload multipart atomik) |
| W7 | Pruner dengan 13 file | File tertua dihapus, 12 tersisa |
| W8 | Pruner melihat file bukan milik aplikasi | File itu tidak disentuh |
| W9 | Folder id tidak bisa di-parse dari SAF uri | Fallback ke `ShopYoo/Backup` |
| W10 | Backup sekarang ditekan dua kali cepat | Hanya satu work berjalan (unique work) |
| W11 | Export Rust gagal | Upload tidak dipanggil, status error data |
| W12 | DB sedang dikunci penulis | Tetap berhasil (busy timeout), bukan crash |
| W13 | Access token kedaluwarsa tapi refresh valid | Backup berikutnya sukses tanpa membuka browser |
| W14 | Refresh token tidak aktif 7 hari (OAuth belum in production) | Dokumen menyebut batas ini; status meminta hubungkan ulang, bukan crash |

### 10.4 UI (Compose/Robolectric test)

| No | Kasus | Harapan |
| --- | --- | --- |
| U1 | Belum terhubung | Tombol `Hubungkan akun Google` tampil |
| U2 | Terhubung | Avatar Gmail, email, centang hijau + `Terhubung`, tombol `Sinkronkan` dan `Putuskan` muncul |
| U2a | Terhubung tanpa foto profil | Fallback inisial email tampil, bukan gambar kosong |
| U3 | Token kedaluwarsa | Ikon peringatan kuning dan teks `Akun perlu dihubungkan ulang`, centang hijau hilang |
| U4 | Default pertama dibuka | Frekuensi `Bulanan` terpilih, jam 02:00, folder bawaan |
| U5 | Pilih Harian/Mingguan | Kontrol jam tetap, kontrol hari/tanggal muncul sesuai pilihan |
| U6 | Tanggal 31 diketik | Ditolak atau dijepit 28 dengan pesan |
| U7 | Belum pilih folder | Menampilkan `ShopYoo/Backup (bawaan)` |
| U8 | Backup berjalan | Tombol manual disabled, teks `Mencadangkan…` |
| U9 | Status terakhir ada | `Terakhir: <tanggal> · <ukuran> · Berhasil` |
| U10 | Gagal jaringan | Pesan `Gagal terhubung ke Drive. Dicoba lagi otomatis.` |
| U11 | Mode gelap dan terang | Keduanya terbaca, default gelap |
| U12 | Layar sempit (HP) dan lebar (tablet) | Tidak ada teks terpotong, lebar maks 560 dp |
| U13 | Putuskan akun | Dialog konfirmasi dulu, lalu kembali ke state U1 |

### 10.5 End-to-end manual (akun Google asli)

1. Hubungkan akun, pastikan email benar.
2. Backup sekarang, buka Drive dan cek nama, ukuran, dan isi file.
3. Ubah folder, backup lagi, pastikan masuk folder baru.
4. Ubah frekuensi ke Harian, tutup aplikasi, tunggu jadwal (atau ubah jam ke
   dekat sekarang), cek file baru muncul.
5. Cabut akses dari akun Google di browser, tekan backup, pastikan muncul
   `Akun perlu dihubungkan ulang`.
6. Restore: hapus data aplikasi, hubungkan akun, import file dari Drive,
   bandingkan jumlah order/laporan sebelum dan sesudah. Lakukan juga dari HP
   lain untuk memastikan backup bisa di-import di perangkat berbeda.

### 10.6 Gate

```powershell
cd rust-core
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
cd ..\android
.\gradlew.bat :feature:settings:testDebugUnitTest :app:testDebugUnitTest :app:lintDebug
```

Test manual (10.5) tidak bisa jadi gate CI karena butuh akun Google nyata;
hasilnya dicatat dengan tanggal saat dijalankan.

## 11. Tahapan pengerjaan

| Tahap | Isi | Perkiraan |
| --- | --- | --- |
| P0 | Layar Backup + DataStore + `ShellDestination.Backup` + kartu di Pengaturan | 1-2 jam |
| P1 | Auth Google (AppAuth, Keystore) + tombol hubungkan/sinkronkan/putuskan | 2-3 jam |
| P2 | Folder picker + DriveUploader + WorkManager + pruner | 2-3 jam |
| P3 | Backup sekarang, status, notifikasi, retry | 1-2 jam |
| P4 | Restore dari Drive (pakai import Rust) | 1-2 jam |
| P5 | Test mock + uji manual | 2 jam |

### 11.1 Skill yang disarankan untuk pengerjaan

Berdasarkan skill yang tersedia di lingkungan repo (AGENTS.md §2) dan hasil
`$find-skills` (2026-12-19), berikut pemetaannya:

| Bagian pekerjaan | Skill yang disarankan |
| --- | --- |
| Layar Backup: state, `remember`, koleksi Flow ke UI | `compose-state-and-effects` |
| Komponen kartu akun/avatar, slot konten, `modifier` | `compose-component-design` |
| Rekomposisi avatar dan segmented frekuensi | `compose-performance` |
| Navigasi `ShellDestination.Backup` dari Pengaturan | `navigation-3` |
| Worker, coroutine, `StateFlow` status backup | `kotlin-concurrency-and-flow` |
| Seam platform (auth/upload/SAF) dan model state | `kotlin-api-design` |
| `when` pada state machine `Idle -> ... -> Done/Error` | `kotlin-control-flow` |
| Layout HP/tablet, lebar maks 560 dp | `adaptive` |
| Inset status bar/IME di layar Backup | `edge-to-edge` |
| Manifest, permission internet, worker/foreground service | `android-permissions-security` |
| Redirect OAuth (custom scheme, intent masuk) | `android-intent-security` |
| Harness test unit/UI dan fake Drive | `testing-setup` |
| Test Compose: teks status, centang hijau, avatar fallback | `compose-ui-testing-patterns` |
| Menjalankan `./gradlew` dan diagnosis kegagalan build | `gradle-run` |
| Cek artefak/test di perangkat/emulator | `android-cli` |
| Ukur memori/PSS bila diuji di perangkat | `android-profiler` |
| Export/import di Rust (`transfer/`) | `rust-skills`, `rust-best-practices` |
| Batas FFI bila fungsi backup diekspos ke Kotlin | `android-jni-security` (hanya bila menyentuh boundary) |
| Selesai task | `gitpush` |

Catatan `find-skills`: pencarian `oauth`, `android compose`, dan `google drive`
tidak menemukan skill yang cocok dan layak dipasang (kebanyakan skill web/
backend lain dengan install rendah). Jadi pekerjaan OAuth/Drive/avatar
dikerjakan langsung dengan skill Compose/Kotlin di atas.

## 12. Risiko dan keputusan terbuka

- **OAuth**: `drive.file` adalah scope non-sensitif, tetapi consent screen dan
  client id OAuth tetap harus dibuat di Google Cloud Console; refresh token
  memerlukan `access_type=offline`. Tanpa ini backup latar tidak bisa.
- **Data pribadi**: file backup memuat nama dan nomor pelanggan. Keputusan
  terbuka: enkripsi dengan kata sandi (lihat `laporan-import-export.md`) atau
  cukup Drive pribadi pengguna. Rekomendasi: mulai plain JSON, tambahkan opsi
  kata sandi di tahap P4.
- **Folder id**: parsing document id uri SAF bergantung provider; fallback
  membuat folder bawaan harus tersedia.
- **Tanpa Google Play Services**: Custom Tabs + browser tetap bisa login;
  aplikasi Drive tidak wajib terpasang.
- **Ukuran**: DB besar -> upload lama. Worker foreground + resume belum
  dirancang detail.
- **Multi-akun**: satu akun aktif saja di MVP.
- **Dependensi baru** (AppAuth atau setara) harus disetujui sesuai AGENTS.md §3
  dan dicatat di `docs/`.

Semua di atas masih perencanaan; belum ada kode yang diubah.
