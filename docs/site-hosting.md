# Halaman legal ShopYoo (OAuth consent screen)

Status: **terpasang** 2026-12-29 di VPS Sumopod dan disetujui sebagai URL
kebijakan privasi OAuth Google.

Google mewajibkan **Application privacy policy link** dan
**Application terms of service link** yang bisa dibuka publik sebelum consent
screen bisa dipublikasikan (In production). Halaman ini juga yang dipakai
sebagai *Application home page*.

## URL publik

| Halaman | URL |
| --- | --- |
| Beranda ShopYoo | https://haidinata.my.id/shopyoo/ |
| Kebijakan Privasi | https://haidinata.my.id/shopyoo/privacy/ |
| Ketentuan Layanan | https://haidinata.my.id/shopyoo/terms/ |

Authorized domain di Google Cloud: `haidinata.my.id` (tanpa path, tanpa
`www`). Domain `www.haidinata.my.id` mengarah ke nginx yang sama.

## Isi halaman

Sumber versi repo ada di `web/shopyoo/` (HTML statis + satu `style.css` +
`favicon.svg`). Kebijakan privasi menyebut perilaku aplikasi yang sebenarnya:

- data warung disimpan lokal di perangkat; tidak ada server data warung;
- izin yang dipakai: internet/status jaringan, kontak (pilih pelanggan),
  notifikasi, biometrik;
- scope Google yang diminta: `drive.file` dan `email`;
- token Google disimpan terenkripsi di Android Keystore;
- folder `ShopYoo/` di Drive pengguna, bisa diputus/dicabut kapan saja;
- tanpa iklan, tanpa penjualan data.

Perbarui halaman ini bila perilaku aplikasi berubah (mis. menambah analytics),
karena Google menolak publikasi jika kebijakan privasi tidak cocok dengan
aplikasi.

## Deploy

### Otomatis (GitHub Actions)

`.github/workflows/deploy-site.yml` berjalan saat `web/**` berubah di `main`
atau lewat **Actions -> Deploy Site -> Run workflow**. Alurnya: `rsync` isi
`web/shopyoo/` ke `/tmp/shopyoo-web` di VPS, jalankan
`tools/deploy/install-shopyoo-site.sh`, lalu smoke test empat URL (harus 200).

### Manual dari mesin developer

```bash
rsync -az --delete web/shopyoo/ ubuntu@vps-jkt2.sumopod.my.id:/tmp/shopyoo-web/ -e "ssh -p 20680"
scp -P 20680 tools/deploy/install-shopyoo-site.sh ubuntu@vps-jkt2.sumopod.my.id:/tmp/
ssh -p 20680 ubuntu@vps-jkt2.sumopod.my.id 'bash /tmp/install-shopyoo-site.sh'
```

`install-shopyoo-site.sh` idempoten: menyalin ke `/var/www/shopyoo`,
memperbaiki owner/permission, dan hanya menambahkan blok
`location ^~ /shopyoo/` ke `/etc/nginx/sites-available/portfolio` bila belum
ada. Blok memakai `^~` supaya aset CSS/SVG tidak tertangkap regex cache aset
portofolio.

## Topologi VPS (jangan diubah tanpa alasan)

- nginx 1.24 di port 80 saja; TLS dihentikan edge Sumopod.
- `h aidinata.my.id` dilayani site `portfolio` (`/var/www/portfolio/fe/dist`).
- `/shopyoo/` dialias ke `/var/www/shopyoo` (owner `ubuntu`, group `www-data`).
- Situs lain yang berjalan: `inventory.haidinata.my.id` (PHP 8.3 + app di
  `:8080`), MySQL `127.0.0.1:3306`, Redis `127.0.0.1:6379`. Jangan menyentuh
  site `klinik-inventory` / `default` saat mengubah `portfolio`.

## Secret GitHub

| Nama | Isi |
| --- | --- |
| `VPS_SSH_KEY` | private key deploy (`~/.ssh/vps_haidinata`, ed25519) |
| `VPS_HOST` | `vps-jkt2.sumopod.my.id` |
| `VPS_PORT` | `20680` |
| `VPS_USER` | `ubuntu` |

Variable `SITE_ORIGIN` = `https://haidinata.my.id` dipakai smoke test.

Kunci deploy ini tidak memakai passphrase karena dipakai CI; cabut dengan
menghapus baris `shop-yoo-deploy` di `~/.ssh/authorized_keys` pada VPS bila
bocor. User `ubuntu` punya sudo NOPASSWD, jadi perlakukan kunci ini setara
kredensial root.

## Konfigurasi OAuth consent screen (Google Cloud)

Proyek yang dipakai `client_id` di APK: **`1031294725872`**. Proyek lain
(mis. `gen-lang-client-0336572403`) tidak berpengaruh.

Nilai yang sudah diisi di **APIs & Services -> OAuth consent screen / Branding**
(halaman `https://console.cloud.google.com/auth/branding?project=1031294725872`):

| Field | Nilai |
| --- | --- |
| App name | `ShopYoo` |
| User support email | `haidinurhadinata@gmail.com` |
| Application home page | `https://haidinata.my.id/shopyoo/` |
| Application privacy policy link | `https://haidinata.my.id/shopyoo/privacy/` |
| Application terms of service link | `https://haidinata.my.id/shopyoo/terms/` |
| Authorized domains | `haidinata.my.id` |
| Developer contact email | `haidinurhadinata@gmail.com` |

Bukti branding aktif: halaman login Google di Custom Tab menampilkan
"Sign in to continue to **ShopYoo**" dan tautan *Privacy Policy* / *Terms of
Service*; tautan Privacy Policy membuka
`https://haidinata.my.id/shopyoo/privacy/` di dalam Custom Tab.

Email pemilik warung sudah ditambahkan sebagai **Test user** di
`https://console.cloud.google.com/auth/audience?project=1031294725872`.
Selama status masih *Testing*, refresh token Google berlaku 7 hari; untuk
pemakaian jangka panjang pilih **Publish app** (In production) setelah
branding lengkap seperti tabel di atas.

Error `403: access_denied` terjadi di sisi Google sebelum aplikasi menerima
kode otorisasi, jadi penyebabnya selalu konfigurasi consent screen (status
Testing tanpa test user, atau pembatasan organisasi Workspace), bukan kode
AppAuth di aplikasi.
