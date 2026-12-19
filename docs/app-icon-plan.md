# Ikon launcher Invois

## Keputusan (2026-12-19)

- Masalah: ikon terpasang di perangkat menampilkan pinggiran hitam kecil di sisi dalam lingkaran ikon.
- Akar masalah: `ic_launcher_foreground.png` hanya berisi logo 264px di kanvas adaptif 432px (108dp), dan tepi kanan/bawah artwork transparan. Launcher memotong kanvas menjadi lingkaran 72dp, sehingga background `#0B0B0B` dari `ic_launcher_background.xml` terlihat sebagai cincin hitam.
- Perbaikan: kanvas foreground 432px diisi kelanjutan blur dari logo, logo tajam 288px ditaruh di tengah, lalu sisa transparan diisi warna tepi artwork. Tidak ada lagi piksel transparan atau hitam di dalam lingkaran tampil.
- Skrip: `tools/icon/make_icons.py` memakai aturan yang sama untuk build ikon berikutnya.