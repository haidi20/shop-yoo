# Ikon launcher Invois

## Keputusan (2026-12-19)

- Masalah: ikon terpasang di perangkat menampilkan pinggiran hitam kecil di sisi dalam lingkaran ikon.
- Akar masalah: `ic_launcher_foreground.png` hanya berisi logo 264px di kanvas adaptif 432px (108dp), dan tepi kanan/bawah artwork transparan. Launcher memotong kanvas menjadi lingkaran 72dp, sehingga background `#0B0B0B` dari `ic_launcher_background.xml` terlihat sebagai cincin hitam.
- Perbaikan: kanvas foreground 432px diisi kelanjutan blur dari logo, logo tajam 288px ditaruh di tengah, lalu sisa transparan diisi warna tepi artwork. Tidak ada lagi piksel transparan atau hitam di dalam lingkaran tampil.
- Skrip: `tools/icon/make_icons.py` memakai aturan yang sama untuk build ikon berikutnya.

## Keputusan (2026-12-23)

- Masalah: logo tajam 288px (72dp) tepat menyentuh diameter tampil 72dp, sehingga tepi dan sudutnya terpotong masker launcher dan terlihat terlalu zoom.
- Perbaikan: ukuran logo tajam dihitung dari piksel opak agar seluruhnya masuk lingkaran safe zone 66dp (radius 132px) dengan margin 4px; untuk logo ini menjadi 206px (51,5dp). Latar blur tetap mengisi penuh kanvas 432px, jadi ruang di luar logo berwarna kelanjutan logo, bukan hitam.
- Mipmap legacy 48..192 juga dibuat opaque dari latar blur + logo tajam, bukan `convert("RGB")` yang mengubah sudut transparan menjadi hitam.
- Background adaptive diubah ke `#1A97D0` (warna tepi logo) agar fallback apa pun tidak lagi memunculkan `#0B0B0B`.
- Skrip `tools/icon/make_icons.py` menerapkan aturan yang sama untuk build ikon berikutnya.
