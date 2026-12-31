# Perencanaan: Kirim Data ke HP Lain lewat Wi-Fi

Status: **Fase 1–2 selesai; Fase 3–7 belum**. Tanggal keputusan: 2026-12-30.
Dokumen ini lahir dari sesi tanya-jawab (`grilling`) dan mengunci keputusan
sebelum implementasi dimulai. Menemani
[`laporan-import-export.md`](laporan-import-export.md) (format file),
[`desktop-report-reader-plan.md`](desktop-report-reader-plan.md)
(kontrak HTTP yang sama) dan [`mvp-order-struk.md`](mvp-order-struk.md).

## 1. Tujuan

Kasir memindahkan data warung dari satu HP Android ke HP Android lain yang
berada di **satu jaringan Wi-Fi yang sama** (router yang sama, atau hotspot HP
pengirim), tanpa internet, tanpa cloud, dan tanpa kabel.

- Pengirim mengekspor backup JSONL kanonik (format v3) memakai mesin Rust yang
  sudah ada, lalu mengunggahnya ke HP penerima.
- Penerima memverifikasi checksum, menampilkan pratinjau, dan mengimpor dengan
  kebijakan konflik yang dipilih pengguna.
- Semua keputusan bisnis (format, validasi, konflik, ringkasan) tetap di Rust
  `report-engine`; Kotlin hanya UI, soket, dan eksekutor tulis Room.

## 2. Keputusan yang sudah dikunci

| # | Keputusan | Nilai |
| --- | --- | --- |
| 1 | Arti "range" | Jangkauan jarak Wi-Fi: satu jaringan lokal, bukan Bluetooth |
| 2 | Data yang dikirim | Backup JSONL penuh sebagai default, opsi "hanya periode ini" |
| 3 | Pola kirim | One-shot (tekan kirim, selesai), bukan mirror/live |
| 4 | Penerima | HP Android dengan aplikasi yang sama |
| 5 | Tanpa router | Wajib ada jalur hotspot HP; **tanpa** Wi-Fi Direct/P2P |
| 6 | Penemuan perangkat | NSD/mDNS otomatis + fallback manual `alamat:port` |
| 7 | Otorisasi | Penerima menampilkan kode 6 digit; pengirim mengetik kode itu |
| 8 | Transport | HTTP polos di LAN + token sesi 256-bit sekali pakai |
| 9 | Konflik default | `UpdateIfNewer`; `ReplaceAll` di balik konfirmasi eksplisit |
| 10 | Batas ukuran | 2 GiB, memakai ulang `MAX_IMPORT_BYTES` dan `copyImportTo` |
| 11 | Lokasi UI | Halaman baru di Pengaturan: "Pindahkan data" (tab Kirim/Terima) |
| 12 | Server | Penerima menjalankan server; model **push** dari pengirim |
| 13 | Implementasi server | Ktor server di Kotlin; parse/validasi/konflik tetap Rust |
| 14 | Bentuk unggahan | Satu `POST /v1/import`, body JSONL utuh, verifikasi footer dulu |
| 15 | Putus di tengah | File sementara dibuang, ulangi dari awal (tanpa resume) |
| 16 | Port & masa hidup | Port acak + NSD; listener hanya saat layar Terima terbuka |
| 17 | Riwayat sesi | Tidak disimpan; hasil hanya ditampilkan di layar |
| 18 | Kode & identitas | Kode sekali pakai -> token; NSD tanpa `device_id`/token |

Catatan revisi: keputusan 13 merevisi rekomendasi awal "server di Rust".
Alasannya faktual: sisi penerima tidak pernah mengekspor apa pun dari Rust
(`export_data` menulis ke file descriptor pengirim), sehingga server Rust di
penerima hanya menambah permukaan FFI yang harus diuji di tiga ABI tanpa
membeli apa pun. Aturan "logika bisnis di Rust" tetap utuh karena keputusan
impor tetap di `report-engine`.

## 3. Bukan cakupan versi ini

- iPhone/iOS sebagai penerima.
- Sinkron dua arah atau mirror realtime (cursor, reconnect, delta).
- Sinkron berkala otomatis.
- Wi-Fi Direct / Wi-Fi Aware (`NEARBY_WIFI_DEVICES`).
- Menyalakan hotspot dari dalam aplikasi (butuh izin sistem; pengguna
  menyalakan manual).
- TLS/HTTPS dengan sertifikat self-signed (lihat §9 risiko).
- Transfer ke desktop lewat jalur ini; desktop memakai rencananya sendiri
  dengan kontrak HTTP yang sama.

## 4. Asumsi jaringan

```text
[HP pengirim]  --Wi-Fi router yang sama ATAU hotspot HP pengirim-->  [HP penerima]
     |                                                                     |
     | 1. NSD menemukan "_shopyoo._tcp" (atau ketik alamat:port manual)    |
     | 2. POST /v1/pair  (kode 6 digit) -> token sesi                      |
     | 3. POST /v1/import (JSONL, streaming) -> hasil impor                |
```

- Kedua HP harus di subnet yang sama. Hotspot HP pengirim dianggap sah:
  penerima tersambung ke hotspot itu lalu memakai alamat gateway
  (umumnya `192.168.43.1`) atau hasil NSD.
- Router dengan **AP isolation** (client-to-client diblokir) membuat NSD dan
  HTTP gagal. Pesan galat harus menyebut kemungkinan ini, bukan "perangkat
  tidak ditemukan" generik.
- Alamat IPv4 lokal dibaca dari `ConnectivityManager.getLinkProperties()`
  (`linkAddresses`), seperti `AndroidLocalNetwork`/`AndroidConnectionTestSource`.
  Tidak perlu `WifiManager`, jadi tidak perlu izin `NEARBY_WIFI_DEVICES`.

## 5. Arsitektur

```text
HP PENGIRIM (Kirim)                        HP PENERIMA (Terima)
-------------------                        -------------------
UI: pilih tujuan / ketik kode              UI: tampilkan kode 6 digit
        |                                          |
NSD discovery (NsdManager)  <--- mDNS --->  NSD register "_shopyoo._tcp"
        |                                          |
Rust export_data -> file cache             Ktor server (port acak)
        |                                          |
        +--- POST /v1/pair (kode) ---------------->|  verifikasi kode
        |<-- token 256-bit ------------------------|
        |                                          |
        +--- POST /v1/import (JSONL) ------------->|  tulis file sementara
        |                                          |  verifikasi footer sha256
        |                                          |  ImportSession::open_file
        |                                          |  preview(db, policy)
        |<-- ringkasan pratinjau -------------------|
        |                                          |  pengguna tekan Impor
        |                                          |  next_batch -> Room
        |<-- hasil akhir --------------------------|
```

- **Pengirim**: `ReportTransferRepository` mengekspor ke file cache
  (`export_data`/`export_changes` Rust, sudah ada), lalu mengunggah file itu.
- **Penerima**: menyimpan body ke file sementara di `cacheDir`, memverifikasi
  footer, membuka `ImportSession`, menampilkan pratinjau, lalu menjalankan
  batch ke Room dengan `@Upsert` yang sudah ada.
- Tidak ada endpoint tulis lain. Satu-satunya state yang berubah di penerima
  adalah file sementara dan hasil impor yang disetujui pengguna.

### 5.1 Pustaka baru yang dibutuhkan

| Kebutuhan | Pustaka | Catatan |
| --- | --- | --- |
| Server HTTP penerima | `io.ktor:ktor-server-core` + `ktor-server-cio` | Belum ada di `libs.versions.toml`; versi mengikuti `ktor = 3.5.2` yang sudah dipakai sisi klien |
| Klien HTTP pengirim | `ktor-client-okhttp` | Sudah ada |
| NSD | `android.net.nsd.NsdManager` | API platform, tanpa pustaka tambahan |
| Verifikasi checksum | `report-engine` lewat `ImportSession` | Sudah ada |

`ktor-server-cio` dipilih karena tidak butuh Netty/`sun.nio` internal dan
cukup untuk satu koneksi aktif; ukuran APK bertambah sekitar 1-2 MB.

## 6. Kontrak HTTP

Nama dan bentuk mengikuti kontrak di `desktop-report-reader-plan.md` §5 agar
server yang sama bisa melayani desktop kelak.

| Method | Path | Auth | Isi |
| --- | --- | --- | --- |
| GET | `/v1/hello` | tidak | `{name, model, appVersion, protocol}` — info publik, tanpa data warung |
| POST | `/v1/pair` | kode 6 digit | `{code}` -> `{token, expiresAt}`; kode sekali pakai |
| POST | `/v1/import` | `Bearer <token>` | Body JSONL; header `X-Shopyoo-Policy` dan `X-Shopyoo-Source` |
| GET | `/v1/import/preview` | `Bearer <token>` | Pratinjau untuk unggahan terakhir yang belum diimpor |

Aturan:

- `Content-Length` wajib; body lebih dari `MAX_IMPORT_BYTES` (2 GiB) ditolak
  `413` **sebelum** ditulis penuh.
- Token hanya boleh dipakai untuk **satu** unggahan; setelah impor selesai
  atau gagal, token dicabut (`401` pada percobaan berikutnya).
- Respons galat memakai bentuk terstruktur seperti `TransferError`
  (`laporan-import-export.md` §9) dan tidak memuat path, IP, atau isi file.
- `X-Shopyoo-Policy`: `skip` | `newer` | `replace`. Default `newer`.
- Tidak ada CORS, tidak ada akses dari browser.

## 7. Alur pairing dan kode

1. Penerima membuka **Pengaturan -> Pindahkan data -> Terima**. Layar
   menampilkan kode 6 digit besar, nama toko, dan `alamat:port` sebagai
   fallback manual.
2. Server mendengarkan di port acak (`bind` ke alamat Wi-Fi, bukan
   `0.0.0.0` bila memungkinkan) dan mendaftarkan NSD
   `_shopyoo._tcp` dengan nama `<nama toko> - <model HP>`.
3. Pengirim membuka tab **Kirim**; daftar perangkat muncul dari NSD. Bila
   kosong dalam 8 detik, tampil kolom manual `alamat:port`.
4. Pengirim memilih perangkat, mengetik kode 6 digit, lalu menekan
   "Hubungkan". `POST /v1/pair` menukar kode menjadi token.
5. Token disimpan **hanya di memori** kedua sisi; tidak pernah ke disk, tidak
   pernah ke log.
6. Kode berlaku 2 menit sejak ditampilkan. Tiga percobaan salah menutup
   listener dan layar menampilkan "Terlalu banyak percobaan, buka ulang layar
   Terima".
7. Layar Terima memakai `KEEP_SCREEN_ON`; meninggalkan layar mematikan
   listener, mencabut token, dan menghapus file sementara.

Aturan NSD:

- Instance name memakai id acak per sesi, bukan `device_id` stabil.
- TXT record hanya `{v:1, proto:"import"}`; tanpa token, tanpa nama pemilik,
  tanpa nomor telepon.
- Bila registrasi NSD gagal (multicast diblokir), layar tetap menampilkan
  `alamat:port`; pengirim memakai input manual.

## 8. Format data, integritas, dan batas

- Body adalah file JSONL format v3 apa adanya, termasuk header meta dan footer
  `{"type":"footer","lines":N,"sha256":"..."}` yang sudah ditulis
  `report-engine`.
- Penerima **wajib** memverifikasi footer sebelum memanggil
  `ImportSession::preview`. Checksum salah = `422` dan file sementara dihapus.
- Ukuran dibatasi 2 GiB lewat `MAX_IMPORT_BYTES` + `copyImportTo` yang sudah
  dipakai jalur impor file, sehingga satu batas berlaku untuk dua jalur.
- Opsi "hanya periode ini" mengekspor periode yang sedang tampil di Laporan
  (`export_data` dengan `TransferExportRequest.period`), bukan seluruh DB.
  Berkas periode hanya membawa tombstone yang **dihapus di dalam jendela
  periode itu** (sejak fitur ini ada). Tombstone hanya menyebut kunci yang
  dihapus tanpa tanggal baris, jadi meneruskan semua penghapusan lama akan
  membuat kiriman "hari ini" menghapus data bulan lalu di penerima. Snapshot
  penuh (`export_changes(since = 0)`) tetap membawa semua tombstone.
  Catatan kompatibilitas: berkas periode yang sudah terlanjur dibuat build
  lama bisa masih memuat tombstone luar jendela; penerima tidak bisa
  membedakannya, jadi perbaikan ini menghentikan sumbernya, bukan
  menyaringnya di sisi penerima.
- Versi skema DB penerima harus >= `dbSchema` di header; bila penerima lebih
  lama, impor ditolak dengan pesan "Perbarui aplikasi penerima dulu".
  `MAX_SCHEMA` di `report-engine` saat ini 19 dan tidak berubah oleh fitur ini.
- Produk katalog dan metode bayar tidak punya `uid`: id-nya `cat_<millis>` /
  `pay_<millis>` yang dibuat tiap HP. Karena itu impor mencocokkan produk dan
  metode bayar dengan **nama ternormalisasi** (`normalize_catalog_name`: trim,
  huruf kecil, spasi dirapatkan) ke baris lokal. Bila cocok, id file ditulis ulang ke id
  lokal sebelum baris dibandingkan LWW, dan `product_id` pada baris pesanan
  serta barang pembelian ikut diarahkan ke id lokal itu. Hasilnya satu rak
  untuk "Es teh" walau kedua HP menambahkannya sendiri, dan tidak ada struk
  yang kehilangan produknya. Konsekuensi yang diterima: dua produk dengan nama
  sama tetapi harga/satuan berbeda dianggap satu produk, dan harga yang
  `updated_at`-nya lebih baru yang menang. Batas yang diketahui: bila
  pengirim **menghapus** produk, yang terkirim hanya tombstone ber-id milik
  pengirim, jadi produk bernama sama dengan id lokal tidak ikut terhapus di
  penerima; kasir perlu menghapusnya manual. Menghapus berdasarkan nama saja
  ditolak karena rawan menghapus produk lain yang bernama sama.

## 9. Keamanan dan risiko

| Risiko | Mitigasi / keputusan |
| --- | --- |
| Sniffing di Wi-Fi publik | Diterima untuk v1: HTTP polos, tetapi hanya satu jaringan lokal, kode 6 digit, token sekali pakai, listener hanya saat layar terbuka. Risiko ditulis, bukan disembunyikan. |
| Pengiriman ke perangkat salah | Kode 6 digit harus diketik di pengirim dan cocok dengan yang tampil di penerima |
| Kode ditebak | 2 menit, 3 percobaan, listener ditutup; kode dibuat `SecureRandom` |
| Token bocor di log | Token hanya di memori; log memakai redaksi terpusat (`Redaction.message`) |
| Identitas warung bocor ke jaringan | TXT record minimal, nama instance acak per sesi |
| AP isolation / mDNS diblokir | Fallback `alamat:port`; pesan galat menyebut kemungkinan isolasi |
| Data sensitif (nama/telepon pelanggan) | Hanya dikirim saat pengguna menekan Kirim; tidak pernah otomatis |
| Listener ditinggal hidup | Hidup terikat composition layar Terima + `onDispose` |

TLS self-signed ditunda: menambah manajemen sertifikat, verifikasi fingerprint,
dan dua sisi yang harus sepakat. Bila nanti dibutuhkan, bentuknya
`https://` dengan pinning fingerprint yang ditampilkan di kedua layar.

## 10. Rekayasa UI

Layar baru: `feature/order/ui/LanTransferScreen.kt` (atau modul `feature:settings`
bila lebih cocok setelah melihat navigasi), dua tab:

- **Kirim**: daftar perangkat NSD, kolom kode 6 digit, opsi "hanya periode ini",
  tombol "Kirim", progress unggahan, tombol batal, hasil akhir.
- **Terima**: kode 6 digit besar, `alamat:port`, status menunggu, pratinjau
  (baru/diubah/dilewati/konflik), pilihan kebijakan, tombol "Impor", hasil.

Bentuk pratinjau memakai tipe yang sudah ada, bukan tipe baru:

- `TransferPreview.counts` (`insert`/`update`/`skip`/`error`) untuk angka baris.
- `TransferPreview.orders`, `items`, `catalog`, `paymentMethods`, `purchases`,
  `purchaseItems`, `hasStore` untuk isi paket.
- `TransferPreview.conflicts` untuk daftar baris yang bersaing.
- `TransferPreview.errors` untuk baris ditolak (maksimum yang sudah dibatasi
  `MAX_REPORTED_ERRORS`).
- `TransferSummary` (`insert`/`update`/`skip`/`error`) untuk hasil akhir.

Teks tampilan Bahasa Indonesia; komentar dan identifier Bahasa Inggris.
Tag uji yang direncanakan: `lan-send-tab`, `lan-receive-tab`, `lan-code`,
`lan-manual-address`, `lan-send-button`, `lan-progress`, `lan-preview-counts`,
`lan-import-button`, `lan-result`.

## 11. Izin dan manifest

- Tidak ada izin baru. Yang dipakai: `INTERNET`,
  `ACCESS_NETWORK_STATE`, `CHANGE_WIFI_MULTICAST_STATE` (multicast lock saat
  NSD aktif).
- `NEARBY_WIFI_DEVICES` **tidak** diperlukan karena tidak memakai `WifiManager`
  atau P2P; alamat lokal dibaca dari `LinkProperties`.
- `android:usesCleartextTraffic="true"` di `<application>`: transfer LAN
  memakai HTTP polos ke sembarang alamat privat di Wi-Fi yang sama, sehingga
  daftar domain tidak bisa dipakai. Ini konsekuensi langsung dari keputusan
  "TLS ditunda" (§9) dan harus dicabut saat TLS + pinning dikerjakan.
- Server tidak diekspos lewat `exported=true` komponen mana pun; ia socket
  dalam proses aplikasi, bukan `Service` yang bisa di-bind aplikasi lain.
- Bila kelak listener perlu hidup saat layar mati, itu keputusan baru
  (foreground service + notifikasi), bukan bagian v1.

## 12. Fase pengerjaan

| Fase | Isi | Perkiraan |
| --- | --- | --- |
| 1 | Dokumen ini + kontrak tipe domain (`LanTransferProtocol.kt`) + test kontrak | 30 menit |
| 2 | Ekspor ke cache dari layar Kirim (memakai `ReportTransferRepository`) | 45 menit |
| 3 | Server Ktor penerima + `/v1/hello`, `/v1/pair`, `/v1/import` + file sementara + verifikasi checksum | 2 jam |
| 4 | NSD register/discover + fallback manual + multicast lock | 1,5 jam |
| 5 | UI Kirim/Terima + pratinjau + kebijakan konflik + eksekusi batch ke Room | 2 jam |
| 6 | Test host: kode salah/kedaluwarsa/dipakai dua kali, checksum salah, body > 2 GiB, putus di tengah | 1 jam |
| 7 | Uji dua perangkat nyata (router + hotspot), dokumentasi hasil | 1 jam |

Status: Fase 1–6 selesai dan teruji di host; Fase 7 (dua perangkat) **belum
dijalankan**. Lihat §14.

## 13. Testing

- Unit test host (Robolectric/JVM) untuk: verifikasi kode, TTL kode, batas
  percobaan, pencabutan token, penolakan `Content-Length` > 2 GiB, checksum
  salah, dan policy mapping.
- Test server dengan `Ktor` test engine + `MockEngine` di sisi klien: round-trip
  `/v1/import` memakai file JSONL fixture yang sudah ada di
  `report-engine/tests`.
- Test kebijakan konflik cukup di Rust (sudah ada); Kotlin hanya memetakan enum.
- Uji dua HP nyata **wajib** sebelum fitur disebut selesai: satu router, satu
  hotspot, satu kasus AP isolation. Tanpa itu status tetap
  **belum diverifikasi**.

## 14. Status verifikasi

- Fase 1: `LanTransferProtocol.kt` (path, header, kode 6 digit, TTL 2 menit,
  batas 3 percobaan, pemetaan policy, parser `alamat:port`) + 10 test kontrak.
- Fase 2: `LanExportCache.kt` (ekspor JSONL ke cache lewat `ReportTransferRepository`,
  tulis ke `.part` lalu rename, buang file bila gagal/batal/lebih dari 2 GiB)
  + 6 test host.
- Fase 3: `LanPairingState.kt`, `LanWire.kt`, `LanReceiveServer.kt` (Ktor CIO di
  port acak, `/v1/hello` publik, `/v1/pair` 6 digit/2 menit/3 percobaan,
  `/v1/import` Bearer sekali pakai + `Content-Length` wajib + batas 2 GiB,
  `409 busy` saat ada berkas menunggu, preview via `report-engine`).
  `LanPairingStateTest` + `LanReceiveServerTest`.
- Fase 4: `LanDiscovery.kt` domain + `AndroidLanDiscovery` (NSD register/discover,
  multicast lock hanya saat scan, fallback `alamat:port` dari `LinkProperties`)
  + 7 test domain.
- Fase 5: `LanTransferScreen.kt` (stateless, tab Kirim/Terima) + `LanTransferRoute`
  (memiliki pengirim & penerima selama layar terbuka) + `LanSendController`
  (ekspor ke cache lalu stream `LocalFileContent` dari disk) + `LanSendState`.
  Kebijakan konflik dengan pratinjau ulang, konfirmasi kedua untuk kebijakan
  timpa (`ReplaceAll`),
  tombol kirim/batal/ulang. `LanTransferScreenTest` + `LanSendStateTest` +
  round-trip `LanSendControllerTest` di loopback.
- Fase 6: test host tertutup di sisi penerima: kode salah/kedaluwarsa/token
  sekali pakai, checksum ditolak Rust → `bad_file`, `Content-Length` > 2 GiB,
  body berhenti sebelum `Content-Length`. Kebijakan konflik diuji di Rust.
- Fase 7: **belum diverifikasi**. Uji dua perangkat nyata (router + hotspot +
  AP isolation) belum dijalankan karena sesi ini hanya punya satu emulator
  yang dipakai bersama thread lain. Yang belum dijaga: perilaku di jaringan
  nyata (mDNS bisa diblokir sebagian router; fallback manual sudah ada),
  latensi/throughput pada berkas besar, dan pengalaman dua HP sungguhan.
- Perbaikan siklus hidup (2026-12-31): `pause()` non-suspending + hitungan
  generasi pada penerima (pindah tab cepat tidak menyisakan kode dengan
  listener mati), `start()` menolak setelah `shutdown()`, preview ulang
  diserialkan agar kebijakan lama tidak menimpa yang baru, pilihan kebijakan
  dikunci saat impor, dan kode baru mereset kebijakan ke `UpdateIfNewer`.
- Perbaikan keamanan data (2026-12-31): kegagalan tulis Room saat impor tidak
  lagi memanggil `markFailed` (yang membuang pratinjau dan berkas tunggu).
  `markImportFailed` mempertahankan keduanya dan menampilkan pesan, sehingga
  "Impor lagi" melanjutkan dari prefix yang sudah di-ack (upsert idempoten)
  tanpa pengirim harus mentransfer ulang. `newCode(dropPending)` hanya
  membuang berkas tunggu saat tombol "Kode baru"/"Terima lagi" ditekan;
  `start()` saat tab dimasuki kembali mempertahankan berkas, jadi tidak ada
  `409 busy` hantu. `CancellationException` saat impor diteruskan, bukan
  dilaporkan sebagai gagal simpan.
- Gate `:feature:order:testDebugUnitTest` 2026-12-31: 500 test, 0 gagal (1
  di-skip, milik test lama); `:app:testDebugUnitTest` 425 test hijau;
  `:app:lintDebug` 0 error (45 warning versi dependensi yang sengaja dipin).
- Uji perangkat: **belum ada**. Status fitur tetap "belum diverifikasi" sampai
  Fase 7 dijalankan.
- Semua angka/estimasi di §12 adalah perkiraan perencanaan, bukan hasil ukur.

## 15. Ditunda (keputusan berikutnya)

- Mirror live / sinkron berkala (§3).
- Resume unggahan dengan HTTP Range (§2 keputusan 15).
- Riwayat sesi di Room (§2 keputusan 17).
- Kriptografi transport (TLS self-signed + pinning).
- Penggunaan server yang sama oleh desktop (`desktop-report-reader-plan.md`).
- Pemetaan `X-Shopyoo-Policy` masih hanya di header; kebijakan yang benar-benar
  dipakai penerima tetap dipilih di layarnya (pratinjau ulang saat berubah).

## 16. Kesiapan iOS (2026-12-31)

Tujuan: iOS harus bisa jadi **penerima dan pengirim**, bukan hanya Android.

Sudah selesai:

- **Penerima**: `LanReceiveEnvelope` (pairing, token sekali pakai, berkas
  tunggu, pratinjau, kebijakan konflik) dan `LanReceiveServer` (Ktor CIO, bind
  nyata di simulator) berada di `commonMain`. `LanReceiveServerIosTest`
  membuktikan `/v1/hello`, `/v1/pair`, `/v1/import`, dan pratinjau berjalan di
  Kotlin/Native lewat socket loopback sungguhan.
- **Ekspor**: `report-ffi` mengekspor `export_changes(options, out_path)`
  dengan `ExportSummary` dan `ChangeExportOptions`. iOS tidak punya
  `ParcelFileDescriptor`, jadi path diserahkan ke Rust; database tetap dibuka
  read-only dan kegagalan tulis dilaporkan sebagai `OutputUnavailable`.
  `ReportFfiExportTests` menutup snapshot penuh, jendela `sinceMillis`, target
  tak bisa ditulis, dan database hilang.
- **Ekspor versi Kotlin/Native**: UniFFI hanya menghasilkan binding Swift dan
  Kotlin JVM, jadi `report-ffi` juga memasang ABI C polos
  (`shim.rs` + `include/shopyoo_export.h`): satu struct permintaan, satu struct
  ringkasan, satu kode status. `IosLanExportWriter` memanggilnya lewat cinterop
  (`src/nativeInterop/cinterop/shopyoo_export.def`), memakai path database
  Room yang sama, dan mengembalikan `TransferExportResult` yang dipakai
  `LanExportCache`. Kode status dipetakan ke kalimat Indonesia yang sama
  dengan `TransferError` Android, jadi pengguna tidak pernah melihat nama
  error Rust. `shop_yoo_export` menangkap panic dan mengembalikan
  `SHOPYOO_INTERNAL`, bukan membiarkan unwind menembus Kotlin/Native.
  Library Rust dibangun per-triple lewat task Gradle
  `buildReportFfi<Name>` dan hanya di-link ke binary test; aplikasi iOS tetap
  memakai satu salinan `report-ffi` dari Swift, supaya simbol tidak ganda.
  `IosLanExportWriterTest` (simulator) menulis snapshot nyata dari Room ke
  JSONL dan memastikan periode di atas 366 hari menghasilkan pesan
  "Rentang terlalu panjang, perkecil rentangnya" plus pembersihan `.part`.
- **Pengirim**: `LanSendController` dan `LanExportCache` pindah ke
  `commonMain`. Perbedaan platform hanya tiga seam:
  `LanPeerDiscovery` (NsdManager vs Bonjour `NSNetService`), `LanExportWriter`
  (ParcelFileDescriptor vs path `report-ffi`), dan `lanSendHttpClient()`
  (OkHttp vs CIO). `LanSendControllerIosTest` menjalankan pengirim iOS penuh
  di loopback: pairing, unggah 64 KiB per potong, progres, dan pratinjau
  diterima kembali.

- **Discovery**: `IosLanDiscovery` (`iosMain/.../net/LanDiscovery.ios.kt`)
  memakai Bonjour `NSNetService`: `advertise()` menerbitkan
  `_shopyoo._tcp` beserta TXT `v`/`proto`, `discover()` browse lalu resolve
  tiap hasil untuk mendapat IPv4 + port. Publish dan browse masing-masing
  punya thread dengan run loop sendiri karena `NSNetService` hanya bekerja di
  run loop yang berjalan. TXT di-encode/di-decode di `commonMain`
  (`LanDiscovery.encodeTxt`/`decodeTxt`, format `len`+`key=value`) sehingga
  format yang sama dipakai Android (`NsdManager`) dan iOS.
  `LanDiscoveryIosTest` membuktikan publish -> browse -> resolve di simulator:
  peer ditemukan dengan port yang diterbitkan dan host IPv4 nyata.
  `iosApp/ShopYoo/Info.plist` memuat `NSBonjourServices`
  (`_shopyoo._tcp`) dan `NSLocalNetworkUsageDescription`; tanpa keduanya
  browse iOS mengembalikan kosong tanpa error.
- Catatan jebakan yang sudah tertutup test: di Kotlin/Native instance
  `NSNetService` yang diterima delegate resolve **bukan** objek yang sama
  dengan hasil browse (`===` selalu false), jadi pencocokan memakai nama
  layanan, bukan identitas objek.

- **Impor versi Kotlin/Native**: `report-ffi` menambah ABI C
  (`shim_import.rs` + `include/shopyoo_import.h`). Sesi disimpan di registry
  `i64`, baris dikirim sebagai JSON bertag (`action` + `row.type`) karena satu
  struct C per tabel akan menyimpang tiap kolom berubah. `IosImportJson`
  men-dekode DTO eksplisit, `IosImportSession` memanggil ABI dan membebaskan
  string di `finally`, dan `IosTransferEngine` menjadi `TransferEngine` iOS
  (`export`/`exportChanges` sengaja tidak didukung karena tidak ada
  `ParcelFileDescriptor`; jalur kirim memakai `IosLanExportWriter`).
- **Bukti dua arah tanpa stub**: `LanTransferTwoWayIosTest` menjalankan
  pengirim iOS penuh (`IosLanExportWriter` -> Rust menulis JSONL) ke penerima
  iOS penuh (`LanReceiveServer` + `IosTransferEngine` -> C ABI impor) lewat
  socket loopback, lalu `TransferWriter` menulis batch ke DB kedua. Skenario:
  penerima punya hari 1 dan hari 2 lama, pengirim membawa hari 2 baru + hari 3
  -> satu update, satu insert, hari 1 tetap. Ini juga membuktikan opsi
  "Semua data" (`onlyCurrentPeriod = false`) memakai snapshot
  `export_changes(0)`, bukan `ReportPreset.All`, sehingga tidak lagi kena
  `RangeTooLong`.
- **Bukti upsert lintas tanggal**: `IosTransferRoundTripTest` mengekspor
  snapshot Room nyata, mengimpornya ke database kedua lewat C ABI, lalu
  membandingkan hasilnya. Skenario pemilik: penerima punya hari 1/2/3,
  pengirim hanya membawa hari 2 yang lebih baru dan hari 3 -> hari 1 tetap,
  hari 2 diganti, hari 3 disisipkan, total tiga order. Test ini juga
  memastikan salinan `openImportBytes` dihapus saat sesi ditutup.

- **Layar iOS sudah terpasang**: `LanTransferRoute.ios.kt` memakai layout
  `LanTransferScreen` yang sama, `IosLanDiscovery` untuk Bonjour + alamat
  manual (`getifaddrs`), `IosDeviceId` di `NSUserDefaults`, dan
  `NSTemporaryDirectory()` untuk kedua cache. Shell iOS
  (`Phase0SpikeScreen` -> `IosAppRoot` -> `TransferShell`) membuka DB Room
  produksi dan menyusun repository/engine/writer; `android/shared` sekarang
  bergantung pada `:feature:order`. Dialog konfirmasi "Timpa" dipindah ke
  `commonMain` supaya kalimatnya sama di kedua platform.

Belum selesai:

- Transfer dua perangkat nyata (Android↔Android, Android↔iOS, iOS↔iOS) tetap
  **belum diverifikasi**; yang terbukti baru loopback satu proses per platform.
- Desktop tetap pembaca read-only, tetapi sudah menerima `FORMAT_VERSION = 3`
  (`desktop/src/transfer/mod.rs`), sama dengan JSONL HP; belum peer upsert
  dan belum ada unggahan dari desktop.
- Celah LWW mesh 3 perangkat yang masih terbuka:
  - **Skew jam** diterima sebagai risiko: LWW memakai jam dinding perangkat,
    jadi HP yang jamnya lebih maju selalu menang. Belum ada koreksi offset;
    risiko ini perlu bukti lapangan sebelum aturan LWW diubah.
  - `export_changes(since > 0)` menyaring `updated_by = device_id`. Ini
    **bukan bug**: sinkronisasi Drive memakai log per-perangkat
    (`ShopYoo/Sync/<device_id>/<seq>.jsonl`), jadi setiap perangkat hanya
    mengunggah baris yang ia tulis sendiri dan baris hasil impor tetap
    diunggah oleh perangkat asalnya. Konsekuensinya relai berantai A→B→C
    lewat jalur inkremental tidak didukung; konvergensi bergantung pada
    snapshot (`since = 0`) yang membawa semua perangkat.
  - Id katalog `cat_<millis>` dan metode bayar `pay_<millis>` tetap dipakai
    sebagai kunci baris, tetapi duplikat lintas perangkat sudah dicegah lewat
    pencocokan nama ternormalisasi (`NameRemap`) dan terbukti oleh
    `a_product_added_on_both_phones_does_not_duplicate` serta
    `a_payment_method_added_on_both_phones_does_not_duplicate`. Mengganti id
    menjadi UUID justru tidak menyelesaikan kasus "produk sama dibuat di dua
    HP", karena UUID tidak deterministik. Batas yang tersisa hanya
    penghapusan produk berdasarkan nama (lihat §9).

Layar order/katalog/laporan sudah pindah ke `commonMain` sejak Tahap 3
(2026-12-31), jadi iOS kini menjalankan alur order penuh, bukan hanya
"Pindahkan data"; catatan lama di butir ini sudah tidak berlaku.
