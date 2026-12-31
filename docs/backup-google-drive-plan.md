# Perencanaan: Sinkronisasi & Backup Google Drive (Menu Pengaturan)

Status: P0-P5 selesai di kode 2026-12-28; verifikasi akun Google nyata, sync
dua HP, backup, restore, dan cabut akses masih menunggu perangkat/akun asli
(belum diverifikasi). Dokumen ini menggantikan rencana lama 2026-12-19 yang
hanya backup satu arah dengan folder picker.
Menemani `docs/laporan-import-export.md` (format JSONL v3; v2 untuk sync
sebelum fitur pembelian) dan
`docs/android-sync.md` (DataStore, Keystore, WorkManager).

## 1. Tujuan dan keputusan final

- **Bukan hanya backup**: data warung disinkronkan **dua arah** antar-HP aktif
  yang memakai **satu akun Google yang sama**, tanpa server.
- Transport: **Google Drive**; folder tetap buatan aplikasi:
  - `ShopYoo/Sync` untuk perubahan incremental per perangkat;
  - `ShopYoo/Backup` untuk snapshot backup.
  Tidak ada folder picker bebas.
- **Multi-perangkat aktif bersamaan** didukung. Perubahan incremental ditulis
  ke `ShopYoo/Sync/<device_id>/<seq>.jsonl`.
- Retensi file perubahan: **60 hari**. Perangkat yang offline lebih dari 60
  hari mengunggah perubahan lokalnya dulu, lalu melakukan **full resync** dari
  snapshot terbaru.
- Upload dipicu setelah simpan (debounce ±5 detik) saat online. Pull berjalan
  saat aplikasi dibuka, setiap ±15 menit, dan lewat tombol
  **"Sinkronkan sekarang"**.
- Konflik: **last-write-wins per baris** memakai `updated_at`, tie-break
  `device_id`. Penghapusan memakai tombstone; timestamp lebih baru menang.
  Log konflik lokal disimpan **60 hari** dan ditampilkan sebagai daftar
  ringkas/badge, tanpa notifikasi sistem.
- Login Google **opsional** dan hanya untuk sync/backup; Home, order, laporan,
  dan kamera tetap berjalan offline tanpa akun.
- Prinsip data: **DB -> Rust -> Kotlin** untuk format/validasi/konflik
  (`report-engine`), Room tetap satu-satunya penulis DB.

## 2. Cakupan data

| Data | Sync dua arah | Backup snapshot | Catatan |
| --- | --- | --- | --- |
| `orders` + `order_items` | Ya | Ya | Item mengikuti order; LWW per order; `orders.uid` global |
| `purchases` + `purchase_items` | Ya | Ya | Sejak v3/v19: LWW per pembelian; item selalu satu batch dengan header |
| `catalog_products` + `catalog_meta` | Ya | Ya | `updated_at` per produk |
| `payment_methods` + `payment_method_meta` | Ya | Ya | `updated_at` per metode |
| `store_settings` + logo | Ya | Ya | Logo PNG ikut; `updated_at` per baris |
| `camera_profiles` | Tidak | Ya | Password kamera tetap di Keystore per HP |
| `table_config_revisions` | Tidak | Ya | Konfigurasi meja untuk pindah/restore perangkat |
| `sync_tombstones` | Ya | Ya | Tombstone tidak ikut prune 60 hari |
| `device_settings` | Tidak | Tidak | Tuning perangkat tidak boleh menular |
| `outbox`, `table_logs` | Tidak | Tidak | Antrean/riwayat lokal, bukan data warung |
| Video/frame CCTV | Tidak | Tidak | Tidak pernah keluar perangkat |

## 3. Skema Room v18

> **Status 2026-12-30:** skema kini **v19**. Migrasi `MIGRATION_18_19`
> menambahkan `purchases`, `purchase_items`, serta
> `catalog_products.visible_in_order`/`purchase_unit`; `MAX_SCHEMA` Rust
> ikut naik ke **19**. Bagian di bawah tetap menjadi catatan keputusan v18.

Perubahan aditif di `MonitorDatabase` (`android/core/database`, `commonMain`):

- `orders`:
  - kolom `uid TEXT NOT NULL DEFAULT ''` berisi UUID global; baris lama
    di-backfill dengan UUID saat migrasi; `id` lokal tetap dipakai laporan;
  - kolom `updated_by TEXT NOT NULL DEFAULT ''` untuk tie-break perangkat;
  - unique index `index_orders_uid`.
- `catalog_products`, `payment_methods`, `store_settings`:
  - kolom `updated_at INTEGER NOT NULL DEFAULT 0`;
  - kolom `updated_by TEXT NOT NULL DEFAULT ''`.
- Tabel baru:
  - `sync_tombstones(table_name, row_key, deleted_at, device_id)` dengan
    primary key `(table_name, row_key)`;
  - `sync_checkpoints(device_id PRIMARY KEY, last_seq, last_synced_at,
    last_pulled_at, last_uploaded_at)`;
  - `sync_conflicts(id AUTOINCREMENT, table_name, row_key, local_updated_at,
    remote_updated_at, remote_device_id, winner, detected_at)` dengan index
    `detected_at`.
- Retensi:
  - file perubahan Drive dan baris `sync_conflicts` dipangkas setelah 60 hari;
  - `sync_tombstones` **tidak** dipangkas oleh retensi 60 hari dan ikut
    snapshot backup.
- Migrasi `MIGRATION_17_18` diuji di Android (Robolectric, semua skema 1..18)
  dan iOS (`MonitorDatabaseIosTest`), bukan `fallbackToDestructiveMigration`.
- `rust-core/report-engine/src/db.rs` `MAX_SCHEMA` naik ke **18**.

## 4. Format JSONL v2

> **Status 2026-12-30:** format kini **v3**, menambahkan
> `purchase`/`purchase_item`. File v2 tetap diterima; file v2 yang membawa
> baris pembelian ditolak karena pembelian baru ada di v3. Aturan sync di
> bawah tetap berlaku untuk v3.

Format kanonik backup/import/sync adalah JSONL UTF-8 tanpa BOM:

- `version` format = **2**; import tetap menerima file `version` 1 lama.
- `meta` membawa `format`, `version`, `db_schema`, `device_id`, `app_version`,
  `exported_at`, `scope`.
- Setiap baris data membawa `uid` (order), `updated_at`, dan `device_id`
  (perangkat penulis terakhir).
- Baris hapus: `{"type":"tombstone","table":"orders","key":"<uid>",
  "deleted_at":1797681600000,"device_id":"android-..."}`.
- Snapshot backup (`since_millis = 0`, termasuk kamera/revisi meja dan logo)
  menyertakan tombstone.
- `footer` tetap membawa jumlah baris dan SHA-256 semua baris sebelum footer.
- Incremental sync memakai writer yang sama dengan filter `updated_at` /
  `deleted_at >= kursor perangkat`.
- Filter itu **hanya mengirim baris yang ditulis perangkat ini**
  (`updated_by = device_id`). Baris hasil impor dari perangkat lain tidak
  diteruskan, jadi tidak ada rantai A→B→C: setiap perangkat menarik file
  perubahan langsung dari folder pemiliknya. Snapshot penuh tetap memuat
  semua perangkat, sehingga perangkat baru atau yang offline lama tetap
  konvergen lewat snapshot, bukan lewat relai.
- Import v2 menentukan aksi per baris terhadap DB read-only:
  - `Insert` untuk kunci baru;
  - `Replace` bila baris file lebih baru (LWW `updated_at`, tie-break
    `device_id`);
  - `Delete` untuk tombstone yang lebih baru dari baris lokal;
  - `Skip` bila lokal lebih baru.
- Konflik yang terdeteksi dilaporkan Rust dalam preview untuk dicatat ke
  `sync_conflicts` oleh Kotlin.

## 5. Arsitektur dan modul

```text
Room (SQLite, Kotlin)
  |-- baca syncable rows + tombstone --+
  v                                    |
Rust report-engine::transfer           |
  |- format JSONL v2 (kini v3), validasi, SHA-256|
  |- preview konflik LWW + tombstone   |
  |- export_changes(since) / snapshot  |
  v                                    |
Kotlin SyncEngine (commonMain) --------+
  |- checkpoint per device             |
  |- upload debounce + pull            |
  |- catat konflik & prune 60 hari     |
  v
DriveClient (REST v3, Android)
  |- AppAuth (PKCE + Custom Tabs)      -> Google Drive
  |- Keystore refresh token            -> ShopYoo/Sync & ShopYoo/Backup
```

- **Rust** (`report-engine/src/transfer/`): format, validasi, checksum,
  konflik LWW, export perubahan/snapshot. Tidak pernah menulis DB.
- **Kotlin `commonMain`** (`feature:order`/domain sync): mesin sinkronisasi,
  checkpoint, LWW orchestration, retensi konflik; tidak tahu Android API.
- **Android app** (`app`): `DriveClient` REST v3 Ktor, AppAuth + Custom Tabs,
  refresh token di Keystore, WorkManager (`SyncWorker`/`BackupWorker`), DataStore.
- **`feature:settings`**: layar "Sinkronisasi & Backup Google Drive" + kartu
  baru di Pengaturan; kartu "Sinkronisasi server" CCTV yang lama tetap
  terpisah dan tidak diubah.

## 6. Autentikasi Google

- AppAuth **Authorization Code + PKCE** via Custom Tabs; scope
  `https://www.googleapis.com/auth/drive.file` dan `email`;
  `access_type=offline` agar refresh token didapat.
- Tidak membutuhkan Google Play Services.
- Refresh token disimpan terenkripsi di Android Keystore
  (`filesDir/drive/token.bin`), access token hanya di memori.
- Pengguna membuat Google Cloud project + OAuth consent screen dalam status
  **In production** (menghindari refresh token kedaluwarsa 7 hari) dan OAuth
  client Android untuk `id.warung.monitor` dengan SHA-1 debug/release.
- Redirect memakai custom scheme `id.warung.monitor:/oauth2redirect`.
- Tombol **"Putuskan akun"** menghentikan sync, menghapus token dan checkpoint
  lokal; data lokal dan file Drive tetap.
- Build rilis GitHub Actions meneruskan `GOOGLE_OAUTH_CLIENT_ID` dari repository
  variable (fallback secret dengan nama sama); bila kosong, login Google Drive
  nonaktif dan layar menampilkan status "belum dikonfigurasi".

## 7. Alur sync dan backup

### 7.1 Sync incremental

1. **Push lokal**: baca checkpoint `own` (`last_uploaded_at`), panggil Rust
   `export_changes(since = last_uploaded_at)`; bila ada baris, unggah ke
   `ShopYoo/Sync/<device_id>/<seq>.jsonl` dan naikkan `last_seq`.
2. **Pull remote**: daftar file `ShopYoo/Sync/*/*.jsonl`, lewati perangkat
   sendiri, urutkan per `seq`; lewati `seq <= last_seq` checkpoint device itu.
   Unduh, panggil Rust `ImportSession` + `UpdateIfNewer`; tulis batch lewat
   `TransferWriter` (Room), catat konflik, lalu majukan checkpoint.
3. **Perangkat baru/instal ulang atau offline > 60 hari**: push lokal dulu,
   lalu unduh snapshot terbaru dari `ShopYoo/Backup` dan terapkan. Setelah itu
   terapkan file perubahan yang masih tersedia (LWW idempotent), lalu reset
   checkpoint remote ke `seq` terbaru. Perangkat tanpa riwayat sync tetap
   memulihkan snapshot terbaru agar backup yang dibuat sebelum data lokal
   dihapus tidak hilang.
4. **Prune**: file perubahan lebih tua dari 60 hari dan konflik lokal > 60 hari
   dihapus setelah snapshot lengkap tersedia. Bila snapshot terbaru mungkin
   belum memuat file perubahan yang akan dipangkas, perangkat yang sudah pull
   mengunggah snapshot segar terlebih dahulu; tombstone tidak dihapus.

### 7.2 Backup snapshot

- Sebelum snapshot diunggah, perangkat mendorong perubahan lokal ke
  `ShopYoo/Sync/<device_id>`, memulihkan snapshot bila basi, lalu menarik semua
  file perubahan remote yang tersedia. Snapshot yang diunggah karenanya memuat
  state akun yang sudah konvergen dan ditandai `complete=true`; prune file
  perubahan lama hanya boleh berjalan setelah snapshot lengkap tersedia.
- Default **Bulanan 02:00**; pilihan Harian/Mingguan/Bulanan + toggle aktif.
- Simpan **12 file terbaru** di `ShopYoo/Backup` dengan nama
  `shop-yoo-backup-YYYYMMDD-HHmm.jsonl`; file lama dihapus setelah upload baru
  sukses.
- Default hanya saat **Wi-Fi**, dengan toggle boleh data seluler.
- Tombol **"Backup sekarang"** selalu tersedia.
- Tahap awal: JSONL polos. Opsi enkripsi kata sandi menyusul.

## 8. UI Pengaturan

Kartu baru di `SyncSettingsScreen` (dan baris "Sinkronisasi & Backup Google
Drive" di `StoreSettingsScreen` alur order MVP yang aktif):

```text
Pengaturan
├─ Sinkronisasi server            (CCTV, yang sudah ada)
├─ Retensi riwayat                (yang sudah ada)
├─ Deteksi                        (yang sudah ada)
└─ Sinkronisasi & Backup Google Drive   (baru)
   "Terhubung sebagai pemilik@gmail.com"
   "Terakhir sinkron: ..."               [Atur]
```

Layar khusus (`BackupRoute` yang dibuka dari `MainActivity.kt`, lebar maks
560 dp, mode gelap default):

- Akun Google: `Hubungkan akun Google` / email + status + `Putuskan akun`.
- Tombol **Sinkronkan sekarang** dan **Backup sekarang**.
- Frekuensi backup (Harian/Mingguan/Bulanan), jam 02:00, toggle Wi-Fi saja.
- Daftar perangkat read-only: nama default model HP (bisa diubah), label
  "HP ini", terakhir sync. Tidak ada tombol hapus permanen; cabut akses lewat
  Akun Google.
- Ringkasan konflik 60 hari terakhir dengan badge/daftar, tanpa notifikasi
  sistem.
- Semua teks UI Bahasa Indonesia; tombol akun berubah sesuai state dan
  menampilkan `Perlu hubungkan ulang` bila refresh token gagal.

## 9. Tahapan implementasi

| Tahap | Isi |
| --- | --- |
| **P0** | Room v18 (Android + iOS) + format JSONL v2 Rust + `MAX_SCHEMA = 18` + test migrasi 1..18 - selesai. 2026-12-30: v19 + format v3 menambahkan pembelian |
| **P1** | Sync engine commonMain + checkpoint/tombstone/konflik + fake Drive + E2E/property/differential - selesai |
| **P2** | AppAuth + Drive REST v3 + Keystore token + folder `ShopYoo` - selesai |
| **P3** | Runtime sync: upload debounce 5 dtk, pull 15 menit, WorkManager, prune 60 hari, full resync, putus akun - selesai |
| **P4** | Snapshot backup: export all-time, jadwal, retensi 12 file, Wi-Fi only - selesai |
| **P5** | UI Pengaturan selesai (`BackupRoute`/`BackupScreen` + `GoogleDriveBackupViewModel`); integrasi akun Google nyata + uji manual belum diverifikasi |

Implementasi kode P0-P5 tersebar di `rust-core/report-engine/src/transfer/`,
`android/core/database/`, `android/feature/order/.../sync/`,
`android/app/.../drive/`, dan `android/feature/settings/.../ui/BackupScreen.kt`.
Gate otomatis (unit test, Robolectric, lint, assembleDebug) belum menggantikan
uji manual dengan akun Google dan dua HP.

## 10. Verifikasi

- **Rust**: round-trip v2, kompatibilitas import v1, tombstone, LWW +
  tie-break device, `export_changes(since)`, snapshot, checksum, `open_bytes`,
  differential vs v1, property test acak.
- **Kotlin common/unit**: sync engine dengan fake Drive (dua perangkat,
  konflik, offline >60 hari, full resync, prune 60 hari, putus akun),
  migrasi Room v1..v18 Android + iOS, test UI Compose.
- **Gate**: `cargo fmt --check`, `cargo clippy -D warnings`,
  `cargo test --workspace`, test Gradle modul terkait, `:app:lintDebug`,
  `:app:assembleDebug`.
- **Manual (belum bisa di-CI)**: login akun Google asli, cek folder Drive,
  sync dua HP, backup, restore, dan cabut akses. Tanpa perangkat/akun nyata,
  butir ini dicatat **belum diverifikasi**.

## 11. Risiko

- OAuth client Android wajib cocok dengan `applicationId` dan SHA-1 rilis;
  consent screen harus In production agar refresh token tidak kedaluwarsa 7
  hari.
- `drive.file` hanya memberi akses ke file/folder yang dibuat aplikasi ini;
  file di luar itu tidak terlihat (sesuai desain tanpa folder picker).
- WorkManager tidak menjamin jam tepat; UI menyebut "sekitar jam 02:00".
- Data pelanggan ada di file backup; tampilkan peringatan privasi dan jangan
  bagikan otomatis. Enkripsi opsional menyusul.
