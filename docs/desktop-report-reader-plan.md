# Perencanaan: Aplikasi Desktop Pembaca Laporan (100% Rust)

Status: perencanaan (belum diimplementasikan). Tanggal: 2026-12-19.
Menemani `docs/laporan-import-export.md` dan `docs/report-rust-db-plan.md`.

## 1. Tujuan

- Desktop membaca laporan dari HP user lewat jaringan lokal, tanpa cloud.
- Desktop **100% Rust** (UI, HTTP client, pairing, export).
- HP tetap pemilik data: Room satu-satunya penulis DB; HP menyajikan data
  read-only.

## 2. Jaringan (keputusan)

- Hanya **satu jaringan lokal**:
  - HP dan desktop di **WiFi yang sama**, atau
  - desktop terhubung ke **hotspot HP** (HP menjadi gateway, mis.
    `192.168.43.1`).
- **Tidak** memakai VPN, **tidak** port forwarding, **tidak** relay cloud.
- Batasan yang diterima: router tertentu memblokir client-to-client; bila
  terjadi, pakai hotspot HP.

### 2.1 Pembagian kerja

- **Jalur data: Rust HP -> Rust desktop.** Logika laporan, export JSONL, dan
  server HTTP di HP berada di Rust (`report-engine` lewat `core-ffi`);
  desktop 100% Rust (`egui`, `ureq`, `rusqlite`).
- Di HP, Kotlin tetap shell UI Compose (layar pairing, dialog izin) dan
  Room tetap satu-satunya penulis DB.
- **Semua logika berat di Rust**, di kedua sisi: agregasi, filter, format,
  validasi, keputusan konflik, dan penyusunan payload. Kotlin dan egui hanya
  merender apa yang dikirim Rust.

### 2.2 Realtime di kedua sisi

- **HP -> desktop: push, bukan polling.** Server Rust di HP membuka
  **WebSocket** (`/v1/live`) atau Server-Sent Events (`/v1/events`).
  Setiap perubahan `orders`/`order_items` (di-observe Room Flow di Kotlin,
  lalu diteruskan ke Rust) dikirim sebagai event kecil
  `{table, id, updated_at}`.
- Desktop Rust menerima event, meminta delta (`/v1/report?since=<cursor>`)
  hanya untuk periode yang sedang tampil, lalu mem-upsert ke salinan lokal.
- **Cursor monoton** dari HP (mis. `updated_at` maksimum yang terkirim)
  sehingga reconnect melanjutkan dari titik terakhir tanpa kehilangan event.
- Fallback bila WebSocket gagal: reconnect dengan backoff eksponensial,
  lalu kembali ke sinkron berkala 60 detik.
- **Realtime di HP**: layar HP juga memakai data yang sama (Room Flow ->
  Rust) sehingga angka di HP dan desktop berasal dari sumber yang sama.
- Hanya event ringan yang dikirim; isi laporan tetap dihitung Rust dari DB
  saat diminta, agar data besar tidak membanjiri jaringan.

## 3. Arsitektur

```text
HP (Android)                          Desktop (Rust)
Room SQLite
  |  Rust report-engine (read-only)
  v
HTTP server lokal read-only  <--WiFi/hotspot-->  desktop-reader
  (report-engine + core-ffi)                    (egui + ureq)
  127.0.0.1:0 -> 0.0.0.0:<port> saat pairing
```

- HP menjalankan server HTTP kecil (hanya saat layar "Hubungkan desktop"
  dibuka), membaca DB lewat `report-engine` read-only.
- Desktop hanya mengirim permintaan baca. Tidak ada endpoint tulis.
- Format respons memakai JSONL laporan yang sama dengan fitur export,
  sehingga parser `report-engine` dapat dipakai ulang.

### 3.1 Mode data: stream + salinan lokal

- **Stream (saat terhubung)**: desktop meminta ringkasan langsung dari HP,
  selalu data terbaru.
- **Salinan lokal (saat tidak terhubung)**: desktop menyimpan hasil
  `/v1/export` (JSONL) ke SQLite lokalnya sendiri, sehingga laporan tetap
  bisa dibuka walau HP tidak ada di jaringan.
- Di desktop, DB adalah milik desktop 100% dikelola Rust (`rusqlite`); aturan
  "Room satu-satunya penulis" hanya berlaku di HP. Rust desktop boleh
  menulis DB-nya sendiri.
- Sinkronisasi salinan memakai aturan upsert yang sama dengan
  `docs/laporan-import-export.md` §8: kunci `orders.id` + `updated_at`,
  idempotent, dan tahap 2 memakai `external_id` (UUID).
- **Sinkronisasi otomatis**: begitu terhubung, desktop langsung menarik
  `/v1/export` dan mem-upsert ke DB lokal, lalu menyegarkan ulang secara
  berkala (mis. setiap 60 detik) selama sesi terhubung. Tidak ada tombol
  `Sinkronkan` manual; tetap ada `Hapus salinan` untuk membersihkan data.
- Salinan berlabel jelas: "Salinan per 2026-12-19 08:15", agar user tidak
  mengira data basi adalah data terkini.
- Default: buka salinan bila offline, dengan banner `Menampilkan salinan,
  bukan data terbaru`.

## 4. Pairing (penemuan perangkat otomatis)

- **Konsepnya seperti pairing Bluetooth**, tetapi transportnya WiFi/LAN,
  bukan Bluetooth: scan perangkat sekitar -> pilih -> konfirmasi di kedua
  sisi -> tersimpan sebagai perangkat tepercaya.
- **Tanpa login di desktop.** User tidak mengetik token/kredensial apa pun;
   desktop cukup memilih perangkat (atau alamat:port fallback) dan HP yang
   menampilkan dialog izin. Token sesi hanya disimpan internal oleh kedua
   aplikasi setelah `Izinkan`.
- **Tanpa QR, tanpa barcode, tanpa kamera.** Desktop men-scan jaringan lokal
  dan **menampilkan daftar perangkat HP** yang bisa dihubungkan; user
  memilih satu.
- Penemuan memakai **mDNS** (`_shopyoo._tcp.local`) dari Rust di HP
  (`axum`/`mdns` service) dan Rust di desktop (`mdns-sd`). Nama perangkat
  tampil sebagai `<nama toko> - <model HP>`.
- Listener mDNS di HP hanya aktif saat layar "Hubungkan desktop" dibuka.
- Bila mDNS diblokir router, ada fallback: kolom `Alamat:port` manual.
- Setelah user memilih perangkat, desktop memanggil `/v1/pair` dengan nonce
  satu kali; HP menampilkan dialog konfirmasi dengan IP desktop.
- HP menampilkan dialog "Desktop di <ip> ingin membaca laporan" -> `Izinkan`
  / `Tolak`. Token berlaku sampai user memutuskan di HP atau sesi berakhir.
- **Dialog izin tetap wajib** untuk setiap sesi baru, termasuk saat desktop
  otomatis menyinkronkan salinan: sync otomatis hanya berjalan setelah sesi
  diizinkan, dan berhenti begitu user menekan `Putuskan` atau sesi berakhir.
- `Tolak` menutup koneksi tanpa membocorkan data; token yang ditolak
  kedaluwarsa.
- Nonce pairing kedaluwarsa 2 menit.
- **Ingat perangkat (seperti "paired devices" BT)**: setelah diizinkan,
  HP menyimpan `{desktop_id, nama desktop, token}` dan desktop menyimpan
  `{hp_id, nama toko, token}`. Kunjungan berikutnya langsung tersambung
  tanpa dialog, selama token masih berlaku.
- Daftar perangkat tersimpan bisa dilihat dan dihapus: di HP `Pengaturan ->
  Desktop terhubung -> Lupakan`, di desktop `Putuskan -> Lupakan perangkat`.
- `Lupakan` menghapus token di kedua sisi; sesi berikutnya harus pairing ulang.

## 5. Kontrak HTTP

| Method | Path | Isi |
| --- | --- | --- |
| GET | `/v1/hello` | nama toko, versi app, zona waktu, daftar kemampuan (tanpa token, hanya info publik) |
| POST | `/v1/pair` | tukar nonce -> token sesi, setelah user menekan `Izinkan` di HP |
| GET | `/v1/report?preset=month&start=&end=` | ringkasan kedua tab (JSON) |
| GET | `/v1/export?format=jsonl&preset=...` | stream JSONL (teks/plain) |
| GET | `/v1/report?since=<cursor>` | delta sejak cursor untuk sinkron realtime |
| WS | `/v1/live` | push event `{table, id, updated_at}` (fallback: SSE `/v1/events`) |

- Header `Authorization: Bearer <token>` wajib untuk semua endpoint data,
  kecuali `/v1/hello` (info publik) dan `/v1/pair` (nonce satu kali).
- Respons error terstruktur sama dengan `TransferError` di
  `docs/laporan-import-export.md` §9.
- Satu-satunya endpoint tulis ke state server adalah `/v1/pair`; tidak ada
  endpoint yang mengubah data warung.

## 6. UI Desktop (egui)

- Panel kiri: status koneksi (`Belum terhubung`, `Terhubung ke <ip>`,
  `Token kedaluwarsa`), **daftar perangkat ditemukan** (nama toko + model
  HP), tombol `Scan ulang`, `Hubungkan`, `Putuskan`, plus fallback
  `Alamat:port` manual.
- Indikator sumber data: `Langsung dari HP` atau `Salinan per <waktu>`
  (+ status kecil `Menyinkronkan...` / `Sinkron terakhir 08:15`).
- Atas: pilihan periode (Hari ini / Minggu ini / Bulan ini / Rentang tanggal)
  sama dengan HP.
- Tab: `Transaksi` dan `Per Produk`.
  - Ringkasan dua baris: item terjual + produk unik, lalu omzet.
  - Tabel bisa di-sort per kolom.
- Tombol `Ekspor CSV` / `Ekspor JSONL` ke file lokal desktop (memakai logika
  export Rust yang sama).
- Status: `Menghubungkan...`, `Terhubung`, `Gagal: <alasan>`, `Scan ulang`.

## 7. Keamanan

- Hanya LAN; tanpa akses internet.
- Token acak 256-bit setelah konfirmasi manual di HP; nonce penemuan
  kedaluwarsa 2 menit dan hanya bisa dipakai sekali.
- Konfirmasi di HP untuk setiap sesi baru.
- TLS self-signed opsional dengan fingerprint yang diketik bersama token;
  default HTTP LAN dengan peringatan bahwa data hanya di jaringan lokal.
- Data berisi nama/telepon pelanggan: indikator "hanya baca", tanpa
  auto-upload, tanpa log token.

## 8. Pustaka Rust

- UI: `eframe`/`egui`.
- HTTP: `ureq` (client) dan `tiny_http` atau `axum` ringan (server di HP).
- Realtime: `tungstenite` (WebSocket) di desktop; `axum`/`tungstenite`
  di sisi Rust HP.
- QR: tidak dipakai sama sekali (`qrcode` pun tidak ditambahkan).
- Kamera: tidak dipakai di desktop (tanpa `nokhwa`).
- Discovery: `mdns-sd` (desktop) dan service mDNS di Rust HP.
- JSON: `serde`/`serde_json`.

## 9. Fase Pengerjaan

| Fase | Isi | Estimasi |
| --- | --- | --- |
| 1 | HTTP server read-only di HP + kontrak `/v1/hello`, `/v1/report` | 1 jam |
| 2 | Client `ureq` + mDNS discovery + `/v1/pair` + layar izin di HP | 1 jam |
| 3 | UI egui: koneksi, periode, dua tab, ringkasan | 1,5 jam |
| 4 | Export CSV/JSONL desktop | 30 menit |
| 5 | Error state, putuskan sesi, test terhadap mock server (tanpa Gradle) | 30 menit |
| 6 | Salinan lokal: SQLite desktop, sync otomatis saat terhubung, banner salinan | 1 jam |
| 7 | Realtime: WebSocket push HP -> desktop, cursor delta, reconnect backoff | 1 jam |

## 10. Risiko

- Router memblokir client-to-client -> pakai hotspot HP (pilihan resmi).
- IP HP berubah saat hotspot/WiFi berganti -> pairing ulang selalu membawa
  IP terbaru.
- Android membatasi service di background -> server hanya aktif saat layar
  pairing terbuka.
- mDNS diblokir router/firewall -> fallback `Alamat:port` manual.
- Hasil di host desktop perlu diverifikasi di perangkat nyata; tandai
  **belum diverifikasi** sampai dicoba.

## 11. Testing

- Mock HTTP server di Rust (tanpa Gradle): pairing token salah/kedaluwarsa,
  periode kosong, data besar.
- Discovery mDNS (service palsu di test) dan `pair` dengan nonce salah/
  kedaluwarsa/dipakai dua kali.
- Round-trip: `/v1/export` lalu parse dengan modul transfer yang sama.

## 12. Perencanaan Kerja dengan Git Worktree

Mengikuti `AGENTS.md` §4 butir 15: satu task besar = satu worktree di luar
folder utama. Untuk task ini cukup **satu branch fokus desktop**; pekerjaan
sisi HP dikerjakan langsung di `main`.

### 12.1 Struktur worktree

| Worktree | Path | Branch | Isi |
| --- | --- | --- | --- |
| Utama | `D:\projects\shop-yoo` | `main` | sisi HP (Rust + Kotlin), merge, gate akhir |
| Desktop | `D:\projects\shop-yoo-desktop` | `feat/desktop-report-reader` | crate Rust desktop |

Urutan pembuatan:

```powershell
git worktree add ..\shop-yoo-desktop -b feat/desktop-report-reader main
```

Sisi HP (server HTTP/WS, mDNS, modul transfer, Kotlin pairing) dikerjakan di
tree utama pada `main`, satu task satu commit lewat `gitpush`.

### 12.2 Pembagian pekerjaan per worktree

- **main (HP)**: modul transfer (`export/import`), server `/v1/hello`,
  `/v1/pair`, `/v1/report`, `/v1/live` (WebSocket), mDNS service, dialog
  `Izinkan`/`Tolak`, layar "Hubungkan desktop", daftar desktop tersimpan.
- **desktop**: `egui` UI, `ureq` client, `mdns-sd` discovery, `rusqlite`
  salinan lokal, sinkron otomatis dan realtime.

### 12.3 Urutan kerja dan ketergantungan

1. **main (HP)** (dasar): kontrak HTTP + export JSONL + test mock.
2. **desktop**: bisa maju paralel dengan mock server.
3. Setelah kontrak `/v1/pair` stabil: desktop diuji dengan server HP nyata.
4. Merge `feat/desktop-report-reader` -> `main` -> gate akhir.

### 12.4 Aturan kerja

- Satu worktree satu tujuan; jangan memindahkan file antar-worktree.
- `android/local.properties`, `jniLibs/`, dan `rust-core/target` tidak ikut;
  `target` bisa ~1,1 GB per worktree, sisakan >= 10 GB bebas.
- Untuk task Kotlin di worktree, jalankan
  `tools/android-build/build-rust.ps1` atau salin `jniLibs/` dan
  `local.properties` dari tree utama.
- Cache `cargo` dan `gradle` dibagi (`~/.cargo`, `~/.gradle`) sehingga
  dependensi tidak diunduh ulang.
- Commit per task lewat alur `gitpush`: HP ke `main`, desktop ke branch
  `feat/desktop-report-reader`; merge hanya sesuai instruksi pada giliran itu.
- Setelah merge bersih: `git worktree remove --force <path>` lalu hapus
  branch-nya.

### 12.5 Gate per worktree

| Worktree | Gate |
| --- | --- |
| main (HP) | `cargo fmt --check`, `cargo clippy -D warnings`, `cargo test -p report-engine`, `cargo ndk` tiga ABI, `:feature:order:testDebugUnitTest`, `:app:lintDebug` |
| desktop | `cargo fmt --check`, `cargo clippy -D warnings`, `cargo test`, `cargo build --release` |
| main (merge) | `tools/ci/verify.ps1` + build split ABI prod |

## 13. Struktur folder yang direkomendasikan

### 13.1 Rust HP (`main`)

```text
rust-core/
  report-engine/
    src/
      lib.rs
      aggregate.rs          # sudah ada
      db.rs                 # sudah ada (reader read-only)
      error.rs              # sudah ada
      model.rs              # sudah ada
      period.rs             # sudah ada
      transfer/
        mod.rs              # export_data / ImportSession
        jsonl.rs            # writer + parser JSONL
        csv.rs              # writer CSV (export saja)
        checksum.rs         # SHA-256
        plan.rs             # keputusan konflik upsert
      server/
        mod.rs              # router axum / hello / pair / report / live
        auth.rs             # token sesi, nonce pairing
        discovery.rs        # mDNS service _shopyoo._tcp
        live.rs             # WebSocket push event
    tests/
      transfer_roundtrip.rs
      transfer_malformed.rs
      server_pairing.rs
  core-ffi/
    src/
      report.rs             # sudah ada; tambah export/import + server control
```

### 13.2 Rust desktop (worktree `desktop`)

```text
desktop/
  Cargo.toml                # crate sendiri, workspace terpisah
  src/
    main.rs                 # eframe bootstrap
    app.rs                  # state aplikasi + routing layar
    ui/
      mod.rs
      connect.rs            # daftar perangkat + status
      report.rs             # periode, tab, tabel, ringkasan
      export.rs             # pilih format + simpan file
    net/
      mod.rs
      discovery.rs          # mdns-sd
      client.rs             # ureq REST
      live.rs               # tungstenite WebSocket + reconnect
    store/
      mod.rs
      schema.rs             # tabel salinan lokal (orders, order_items, meta)
      upsert.rs             # apply delta dari HP
    model.rs                # tipe bersama desktop
  tests/
    mock_server.rs
    store_upsert.rs
```

### 13.2a Status salinan lokal (2026-12-31)

- Skema salinan naik ke **v3**: `copy_orders.uid` menyimpan identitas order
  milik HP, dengan indeks unik parsial untuk `uid` tidak kosong. Kunci upsert
  adalah `uid`, bukan `id` lokal: nomor `id` HP bisa berubah setelah
  reinstall, sedangkan order yang sama tidak boleh menjadi dua baris.
  Migrasi v2 -> v3 menambah kolom lewat `ALTER TABLE` dan mempertahankan baris
  lama (lalu mengadopsi `uid` saat file berikutnya menyebutkannya).
- Baris `tombstone` dari file v3 sekarang **diterapkan**: order dengan `uid`
  tersebut dihapus beserta itemnya bila `deleted_at` lebih baru dari
  `updated_at` lokal. Tombstone yang lebih tua kalah, mengikuti kebijakan
  `newer`. Tabel lain (purchases, catalog, payment_methods, store) belum
  disalin desktop, jadi tombstone-nya diabaikan tanpa dilaporkan sebagai
  penghapusan.
- `SyncOutcome.deleted` melaporkan jumlah order yang dihapus; layar
  menampilkan "x dihapus" hanya bila ada.
- Test: 13 unit `store` (termasuk migrasi v2, uid stabil, benturan id, tombstone
  basi/baru) dan 7 `sync` (tombstone menghapus, tombstone basi tidak, reinstall
  tidak menggandakan, item ikut terhapus). Gate 2026-12-31: `cargo test` 84
  lib + 2 integrasi hijau, `cargo clippy --all-targets -D warnings` bersih.
- Belum: desktop tetap pembaca satu arah; tidak ada unggahan balik ke HP.

### 13.3 Kotlin HP (tree utama, `main`)

```text
android/
  feature/order/src/main/kotlin/id/warung/monitor/feature/order/
    ui/
      PairingScreen.kt      # "Hubungkan desktop", daftar perangkat
      PairingDialog.kt      # Izinkan / Tolak
      PairedDevicesScreen.kt# daftar desktop tersimpan + Lupakan
    data/
      ReportTransferRepository.kt  # SAF + batch upsert Room
      DesktopSessionStore.kt       # token tersimpan
  core/database/
    .../DesktopSessionEntity.kt    # perangkat tepercaya (bila perlu Room)
```

### 13.4 Aturan

- Tipe kontrak (JSONL, event realtime) didefinisikan di `report-engine`
  lalu dipakai ulang desktop, bukan diduplikasi.
- Folder `transfer/` dan `server/` adalah modul Rust baru, bukan file
  raksasa di `db.rs`.
- `desktop/` adalah crate terpisah dengan workspace sendiri, sehingga
  `cargo test` HP tidak ikut membangun desktop.
- Test besar/fixture tetap di `temp_dir`, tidak masuk repo.
