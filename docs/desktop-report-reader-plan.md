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

## 3. Arsitektur

```text
HP (Android)                          Desktop (Rust)
Room SQLite
  |  Rust report-engine (read-only)
  v
HTTP server lokal read-only  <--WiFi/hotspot-->  desktop-reader
  (report-engine + core-ffi)                    (egui + ureq + rxing)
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
- Salinan berlabel jelas: "Salinan per 2026-12-19 08:15", dengan tombol
  `Sinkronkan` dan `Hapus salinan`, agar user tidak mengira data basi adalah
  data terkini.
- Default: buka salinan bila offline, dengan banner `Menampilkan salinan,
  bukan data terbaru`.

## 4. Pairing (QR / barcode / kode manual)

- Isi QR yang ditampilkan HP:

```text
shopyoo://connect?ip=192.168.1.10&port=8765&token=<32 hex>&fp=<sha256 tls>
```

- Desktop memindai QR dengan webcam (`nokhwa` + `rxing`) atau user mengetik
  `ip:port` + kode 6 digit yang ditampilkan HP.
- Barcode 1D (Code 128) memuat versi ringkas `ip + port + kode`, lalu
  token dikonfirmasi manual. QR tetap format utama.
- HP menampilkan dialog "Desktop di <ip> ingin membaca laporan" -> `Izinkan`
  / `Tolak`. Token berlaku sampai user memutuskan di HP atau sesi berakhir.
- QR kedaluwarsa 2 menit.

## 5. Kontrak HTTP

| Method | Path | Isi |
| --- | --- | --- |
| GET | `/v1/hello` | nama toko, versi app, zona waktu, daftar kemampuan |
| GET | `/v1/report?preset=month&start=&end=` | ringkasan kedua tab (JSON) |
| GET | `/v1/export?format=jsonl&preset=...` | stream JSONL (teks/plain) |

- Header `Authorization: Bearer <token>` wajib, kecuali `/v1/hello` yang
  hanya mengembalikan info non-sensitif setelah token valid.
- Respons error terstruktur sama dengan `TransferError` di
  `docs/laporan-import-export.md` §9.
- Tidak ada method selain `GET`.

## 6. UI Desktop (egui)

- Panel kiri: status koneksi (`Belum terhubung`, `Terhubung ke <ip>`,
  `Token kedaluwarsa`), tombol `Scan QR`, `Ketik kode`, `Putuskan`.
- Indikator sumber data: `Langsung dari HP` atau `Salinan per <waktu>`.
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
- Token acak 256-bit, batas percobaan, kedaluwarsa 2 menit untuk QR.
- Konfirmasi di HP untuk setiap sesi baru.
- TLS self-signed opsional dengan fingerprint di QR; default HTTP LAN dengan
  peringatan bahwa data hanya di jaringan lokal.
- Data berisi nama/telepon pelanggan: indikator "hanya baca", tanpa
  auto-upload, tanpa log token.

## 8. Pustaka Rust

- UI: `eframe`/`egui`.
- HTTP: `ureq` (client) dan `tiny_http` atau `axum` ringan (server di HP).
- QR/barcode: `qrcode` (render), `rxing` (decode QR + Code 128).
- Kamera: `nokhwa`.
- Discovery opsional: `mdns-sd` (jaringan yang sama).
- JSON: `serde`/`serde_json`.

## 9. Fase Pengerjaan

| Fase | Isi | Estimasi |
| --- | --- | --- |
| 1 | HTTP server read-only di HP + kontrak `/v1/hello`, `/v1/report` | 1 jam |
| 2 | Client `ureq` + pairing QR/token + layar izin di HP | 1 jam |
| 3 | UI egui: koneksi, periode, dua tab, ringkasan | 1,5 jam |
| 4 | Export CSV/JSONL desktop | 30 menit |
| 5 | Error state, putuskan sesi, test terhadap mock server (tanpa Gradle) | 30 menit |
| 6 | Salinan lokal: SQLite desktop, upsert dari JSONL, banner salinan | 1 jam |

## 10. Risiko

- Router memblokir client-to-client -> pakai hotspot HP (pilihan resmi).
- IP HP berubah saat hotspot/WiFi berganti -> pairing ulang selalu membawa
  IP terbaru.
- Android membatasi service di background -> server hanya aktif saat layar
  pairing terbuka.
- Webcam bervariasi per OS -> kode manual selalu tersedia.
- Hasil di host desktop perlu diverifikasi di perangkat nyata; tandai
  **belum diverifikasi** sampai dicoba.

## 11. Testing

- Mock HTTP server di Rust (tanpa Gradle): pairing token salah/kedaluwarsa,
  periode kosong, data besar.
- Parser QR dari gambar fixture (bukan gambar di repo; dibuat di temp_dir
  oleh test).
- Round-trip: `/v1/export` lalu parse dengan modul transfer yang sama.
