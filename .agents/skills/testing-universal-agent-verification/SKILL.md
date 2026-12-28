---
name: testing-universal-agent-verification
description: >-
  Verifikasi otomatis hasil kerja AI agent atau perubahan kode memakai tiga pilar: E2E test,
  property-based test, dan differential test. Gunakan setiap selesai menulis fitur, refactor,
  migrasi service, atau memverifikasi keluaran subagent sebelum menyatakan pekerjaan selesai.
  Trigger: "verifikasi hasil agent", "lanjutkan testing", "testing skill", "property-based test",
  "differential test", "pastikan tidak ada regression".
---

# Testing: Universal AI Agent Verification

Pakai instruksi ini setiap kali kamu selesai menulis fitur baru, refactor, migrasi service, atau
memverifikasi keluaran subagent sebelum menyatakan pekerjaan selesai.

## Langkah 0 - Deteksi ekosistem

Identifikasi bahasa, framework, dan test runner yang **sudah ada** sebelum menulis test:

| Ekosistem | Penanda | Test runner bawaan |
|---|---|---|
| Android/Kotlin | `build.gradle.kts`, `settings.gradle.kts` | JUnit4 + `./gradlew :modul:testDebugUnitTest` |
| Laravel/PHP | `composer.json`, `artisan` | PHPUnit/Pest (`php artisan test`) |
| Node/TS | `package.json` | Vitest/Jest |
| Rust | `Cargo.toml` | `cargo test` |
| Go | `go.mod` | `go test` |

Aturan: **jangan menambah framework baru** kalau runner yang ada sudah cukup. Tambah pustaka
property-based hanya bila memang belum ada dan tersedia di repositori paket yang dipakai.

## Pilar 1 - E2E: validasi alur nyata

Tujuan: memastikan satu user journey utuh berjalan dari input eksternal sampai output akhir,
memakai data yang benar-benar ada (bukan fixture karangan) bila memungkinkan.

Langkah:
1. Tulis alur yang diuji dalam komentar kelas: langkah, titik henti, dan bukti yang diperiksa.
2. Mulai dari pintu masuk nyata: UI (UiAutomator/Compose test), HTTP request, atau perintah CLI.
3. Setiap langkah harus punya **assertion berbasis bukti state**, bukan sekadar "tidak crash":
   tag elemen, teks ringkasan, baris keranjang, atau baris DB.
4. Sediakan bukti kegagalan otomatis: dump hierarki UI, log HTTP, stack trace, atau query DB.
5. Akhiri di titik aman: jangan menekan aksi destruktif (submit, bayar, hapus) bila user minta
   berhenti untuk review manual.

Anti-pola yang harus dihindari (semuanya pernah menjadi sumber flaky di repo ini):
- Klik elemen saat daftar masih `Loading -> Success`.
- Mengandalkan `pressBack` untuk menutup IME.
- Menganggap elemen tidak ada padahal hanya terpotong viewport (gulir dulu).
- State persisten antar run (DataStore, draf, session) yang tidak dibersihkan di `@Before`.

## Pilar 2 - Property-based: edge case dan invariant

Tujuan: menemukan bug pada ribuan kombinasi input tanpa menulis kasus satu per satu.

Langkah:
1. Tulis invariant yang **harus selalu benar**, contoh untuk repo ini:
   - `isValid(rows) == validate(rows).all { it.error == null }`
   - `validate(validate(rows)) == validate(rows)` (idempoten)
   - round-trip draf: `toRows(toDraft(rows))` mempertahankan loker, room, terapis, qty produk.
   - `productSummary` tidak pernah kehilangan produk yang qty > 0.
   - jumlah slip cetak == jumlah baris yang punya detail booking.
2. Pilih generator: `jqwik` untuk Kotlin/JVM (shrinking aktif), Hypothesis untuk Python,
`fast-check` untuk TS, `proptest` untuk Rust. Bila pustaka tidak bisa dipasang, tulis loop
deterministik dengan seed tetap dan laporkan sebagai "property test tanpa shrinking".
3. Jalankan minimal 200-1000 iterasi. Simpan seed yang gagal sebagai regression test permanen.
4. Saat invariant gagal, sederhanakan input (shrink), perbaiki kode sumber, ulangi.

## Pilar 3 - Differential: keamanan migrasi/refactor

Tujuan: mencegah regression saat logika yang sama ditulis di dua tempat atau saat versi lama dan
baru harus berperilaku sama.

Langkah:
1. Kumpulkan input bervariasi: normal, batas ekstrem, dan data kotor (null, blank, duplikat).
2. Jalankan input identik ke baseline dan candidate.
3. Bandingkan output secara otomatis (struktur, tipe, nilai).
4. Selisih yang tidak termasuk spesifikasi perubahan = bug. Perbaiki candidate.

Contoh nyata di repo ini: `GroupOrderValidation.validate()` dan
`GroupOrderValidation.blockedReason()` adalah dua implementasi aturan "batas simpan" yang sama.
Differential test memastikan keduanya selalu sepakat; kalau tidak, GRO bisa melihat tombol simpan
mati tanpa alasan atau tombol aktif padahal submit pasti ditolak.

## Siklus perbaikan mandiri

1. Jalankan pilar yang relevan dengan perubahan.
2. Gagal -> baca dump/log/input minimal, perbaiki **kode sumber**, bukan test.
3. Ulangi sampai PASS. Jangan melemahkan assertion untuk membuat test hijau.
4. Perbaiki juga test yang menemukan bug lama: simpan sebagai regression test.

## Standar pelaporan

Laporkan konkret, tanpa klaim umum:

- Jenis test, bahasa, framework, dan perintah yang dijalankan.
- Jumlah skenario/iterasi lulus, dan jumlah yang di-skip beserta alasannya.
- Edge case/diff yang ditemukan dan perbaikannya (file + baris).
- Test yang **tidak** dijalankan dan alasannya.

## Batasan

- Jangan pernah menembak production. Untuk repo ini pakai `TestEnvironmentGuard` / build LOCAL.
- Jangan mengubah data master user hanya untuk membuat test lulus.
- Jangan commit/push kecuali user meminta (`$gitpush`).
