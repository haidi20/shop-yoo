#requires -Version 5.1
<#
  Membangun file desain FigCraft untuk fitur Pembelian (belanja ke pemasok).

  Sumber kebenaran: docs/pembelian-ux-plan.md
  Token warna     : android/feature/order/.../ui/OrderColors.kt (DarkOrderColors)

  Jalankan:
    powershell -ExecutionPolicy Bypass -File docs/design/build-pembelian-design.ps1

  Hasil:
    docs/design/pembelian-ux.figcraft  (buka dengan D:\app\FigCraft\figcraft.exe)

  Semua layar disusun absolut (tanpa auto layout) supaya posisi di mockup
  deterministik dan tidak bergeser saat font berbeda.
#>
param(
    [string]$FigcraftCli = 'D:\app\FigCraft\figcraft-cli.exe',
    [string]$Out = (Join-Path $PSScriptRoot 'pembelian-ux.figcraft'),
    [string]$PrototypeHtml = (Join-Path $PSScriptRoot 'build/pembelian-ux-prototype.html'),
    [switch]$NoPrototypeHtml
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path $FigcraftCli)) {
    throw "figcraft-cli tidak ditemukan di $FigcraftCli. Jalankan dengan -FigcraftCli <path>."
}

# ---------------------------------------------------------------- token warna
$bg       = '#0B0B0B'  # background
$card     = '#171717'  # card
$elev     = '#232323'  # surfaceElevated
$input    = '#262626'  # inputBox
$div      = '#282828'  # divider
$pri      = '#F5F5F5'  # textPrimary
$sec      = '#8E8E93'  # textSecondary
$acc      = '#25D366'  # accent
$onacc    = '#0B0B0B'  # onAccent
$border   = '#333333'
$accSoft  = '#16281D'
$warnBg   = '#3A2E12'
$warn     = '#FFC53D'
$dangerBg = '#3A1C1B'
$danger   = '#FF7A6E'

$script:cmds = New-Object System.Collections.Generic.List[object]

function Cmd([string]$label, [string]$name, [hashtable]$params) {
    $script:cmds.Add([pscustomobject]@{ label = $label; command = $name; params = $params })
}

function Txt([string]$text, [double]$x, [double]$y, [double]$w, [double]$size,
           [string]$color, [int]$weight = 400, [string]$align = 'left',
           [string]$name = '', [hashtable]$extra = @{}) {
    $p = @{
        fontFamily = 'Inter'
        fontSize   = $size
        fontWeight = $weight
        fills      = @($color)
        textAlign  = $align
    }
    foreach ($k in $extra.Keys) { $p[$k] = $extra[$k] }
    $n = @{ type = 'text'; x = $x; y = $y; width = $w; text = $text; props = $p; select = $false }
    if ([string]::IsNullOrWhiteSpace($name)) {
        $n['name'] = ($text -replace '\s+', ' ').Trim()
    } else {
        $n['name'] = $name
    }
    return $n
}

function Rect([string]$name, [double]$x, [double]$y, [double]$w, [double]$h,
           [string]$fill, [double]$radius = 0, [hashtable]$extra = @{}) {
    $p = @{}
    if ([string]::IsNullOrWhiteSpace($fill)) { $p['fills'] = @() } else { $p['fills'] = @($fill) }
    if ($radius -gt 0) { $p['cornerRadius'] = $radius }
    foreach ($k in $extra.Keys) { $p[$k] = $extra[$k] }
    return @{ type = 'rectangle'; x = $x; y = $y; width = $w; height = $h; name = $name; props = $p; select = $false }
}

function Ell([string]$name, [double]$x, [double]$y, [double]$w, [double]$h,
           [string]$fill, [hashtable]$extra = @{}) {
    $p = @{}
    if ([string]::IsNullOrWhiteSpace($fill)) { $p['fills'] = @() } else { $p['fills'] = @($fill) }
    foreach ($k in $extra.Keys) { $p[$k] = $extra[$k] }
    return @{ type = 'ellipse'; x = $x; y = $y; width = $w; height = $h; name = $name; props = $p; select = $false }
}

function Vec([string]$name, [double]$x, [double]$y, [string]$path,
           [string]$stroke, [double]$weight = 1.8, [hashtable]$extra = @{}) {
    $p = @{ stroke = $stroke; strokeWeight = $weight; strokeCap = 'round'; strokeJoin = 'round' }
    foreach ($k in $extra.Keys) { $p[$k] = $extra[$k] }
    return @{ type = 'vector'; x = $x; y = $y; path = $path; name = $name; props = $p; select = $false }
}

function Badge([string]$text, [double]$x, [double]$y, [double]$w, [double]$h,
               [string]$bgColor, [string]$fgColor, [double]$size = 10) {
    $ty = $y + (($h - $size * 1.35) / 2)
    return @(
        (Rect "badge-$text" $x $y $w $h $bgColor 999),
        (Txt $text $x $ty $w $size $fgColor 600 'center' "badge-text-$text")
    )
}

function Marker([int]$n, [double]$x, [double]$y) {
    return @(
        (Ell "marker-$n" $x $y 15 15 $acc),
        (Txt "$n" $x ($y + 2) 15 9 $onacc 700 'center' "marker-text-$n")
    )
}

function Card([string]$name, [double]$x, [double]$y, [double]$w, [double]$h,
              [object[]]$children, [hashtable]$extra = @{}) {
    $p = @{ fills = @($card); cornerRadius = 14; clip = $true }
    foreach ($k in $extra.Keys) { $p[$k] = $extra[$k] }
    return @{ type = 'frame'; x = $x; y = $y; width = $w; height = $h; name = $name;
              props = $p; select = $false; children = $children }
}

function Screen([string]$name, [double]$x, [double]$y, [double]$w, [double]$h,
                [object[]]$children, [string]$caption = '') {
    Cmd $name 'node.create' @{
        type = 'frame'; x = $x; y = $y; width = $w; height = $h; name = $name
        props = @{ fills = @($bg); clip = $true }; select = $false; children = $children
    }
    $label = if ($caption) { $caption } else { $name }
    Cmd ($name + '/label') 'node.create' @{
        type = 'text'; x = $x; y = $y - 30; width = [math]::Max($w, 360); text = $label
        name = ('lbl-' + $name)
        props = @{ fontFamily = 'Inter'; fontSize = 13; fontWeight = 600; fills = @($sec) }
        select = $false
    }
}

# ------------------------------------------------------------ komponen kecil
function TopBar([string]$title, [string]$right = '') {
    $c = @()
    $c += Rect 'bar-bg' 0 0 360 56 $bg
    $c += Rect 'bar-back' 8 8 40 40 $card 12
    $c += Vec 'back-icon' 22 22 'M 8 0 L 0 8 L 8 16' $pri 2
    if ($right) {
        $c += Txt $title 56 19 160 17 $pri 700 'left' 'bar-title'
        $c += Txt $right 224 21 120 12 $acc 600 'right' 'bar-right'
    } else {
        $c += Txt $title 56 19 220 17 $pri 700 'left' 'bar-title'
    }
    $c += Rect 'bar-divider' 0 56 360 1 $div
    return $c
}

function Field([string]$name, [double]$x, [double]$y, [double]$w, [double]$h,
               [string]$text, [string]$color, [double]$size = 14, [int]$weight = 600,
               [string]$hint = '') {
    $c = @()
    $c += Rect ($name + '-box') $x $y $w $h $input 10
    if ($hint) {
        $c += Txt $hint ($x + 14) ($y + ($h - $size * 1.35) / 2) ($w - 28) $size $sec 400
    } else {
        $c += Txt $text ($x + 14) ($y + ($h - $size * 1.35) / 2) ($w - 28) $size $color $weight
    }
    return $c
}

function Label([string]$text, [double]$x, [double]$y, [double]$w = 200) {
    return Txt $text $x $y $w 11 $sec 600 'left' ('lbl-' + $text)
}

function Divider([double]$x, [double]$y, [double]$w) {
    return Rect 'divider' $x $y $w 1 $div
}

function Pill([string]$text, [double]$x, [double]$y, [double]$w, [double]$h,
              [string]$fg, [string]$fillColor, [string]$strokeColor = '') {
    $extra = @{}
    if ($strokeColor) { $extra['stroke'] = $strokeColor; $extra['strokeWeight'] = 1 }
    $c = @(Rect ('pill-' + $text) $x $y $w $h $fillColor 999 $extra)
    $c += Txt $text $x ($y + ($h - 12 * 1.35) / 2) $w 12 $fg 600 'center' ('pill-txt-' + $text)
    return $c
}

# Hotspot prototipe: persegi tanpa isi, ditaruh paling atas di dalam layar.
# Namanya dipakai sebagai aria-label di prototype HTML dan sebagai kunci
# penghubung interaksi pada tahap 2 (§ Prototipe interaktif di bawah).
function Hotspot([string]$name, [double]$x, [double]$y, [double]$w, [double]$h) {
    return Rect $name $x $y $w $h ''
}

# =============================================================== 01 HOME
$c = @()
$c += Rect 'home-bg' 0 0 360 800 $bg
$c += Rect 'hdr-left' 12 16 40 40 $card 12
$c += Vec 'cart-body' 24 27 'M 1 1 H 4.2 L 6.6 10.6 H 15.4 L 17.2 4.4 H 4.8' $pri 1.6
$c += Ell 'cart-wheel-1' 26 37 3.4 3.4 $pri
$c += Ell 'cart-wheel-2' 34 37 3.4 3.4 $pri
$c += Rect 'hdr-right' 308 16 40 40 $card 12
$c += Rect 'chart-1' 319 28 3 8 $acc 1
$c += Rect 'chart-2' 325 24 3 12 $acc 1
$c += Rect 'chart-3' 331 31 3 5 $acc 1
$c += Ell 'logo' 158 14 44 44 $card
$c += Txt 'C' 158 24 44 18 $acc 700 'center' 'logo-letter'
$c += Txt 'Halo, Cemilin' 0 68 360 16 $pri 700 'center' 'greeting'
$c += Txt 'Ringkasan warung hari ini' 0 92 360 12 $sec 400 'center' 'greeting-sub'
$c += Marker 1 44 6

$stat1 = @(
    (Txt 'Pesanan hari ini' 14 12 140 11 $sec 400 'left' 'stat1-label'),
    (Txt '12' 14 28 100 24 $pri 700 'left' 'stat1-value'),
    (Txt '3 belum dibayar' 14 58 140 10 $warn 600 'left' 'stat1-sub')
)
$c += Card 'stat-card-1' 16 124 158 82 $stat1
$stat2 = @(
    (Txt 'Omset hari ini' 14 12 140 11 $sec 400 'left' 'stat2-label'),
    (Txt 'Rp 845.000' 14 30 140 18 $acc 700 'left' 'stat2-value'),
    (Txt '12 transaksi' 14 56 140 10 $sec 400 'left' 'stat2-sub')
)
$c += Card 'stat-card-2' 186 124 158 82 $stat2

$c += Txt 'Pesanan terakhir' 16 226 200 13 $pri 600 'left' 'sec-orders'
$c += Txt 'Lihat semua' 244 227 100 11 $acc 600 'right' 'see-all'

function OrderRow([string]$time, [string]$name, [string]$pay, [string]$total, [double]$y) {
    $inner = @(
        (Txt $time 14 14 44 11 $sec 400 'left' "or-time-$time"),
        (Txt $name 62 10 118 14 $pri 600 'left' "or-name-$name"),
        (Txt $pay 62 32 118 11 $sec 400 'left' "or-pay-$pay"),
        (Txt $total 186 12 128 14 $pri 700 'right' "or-total-$total"),
        (Rect 'row-divider' 14 55 300 1 $div)
    )
    return Card ('order-row-' + $time) 16 $y 328 66 $inner
}

$c += OrderRow '14:32' 'Pempek bulat x 3' 'Tunai' 'Rp 45.000' 252
$c += OrderRow '13:10' 'Telur dadar x 2' 'QRIS' 'Rp 24.000' 326
$c += OrderRow '11:47' 'Pempek selam' 'Tunai' 'Rp 80.000' 400

$c += Rect 'bottom-bar' 0 736 360 64 $card
$c += Rect 'bottom-div' 0 736 360 1 $div
$c += Ell 'fab' 156 724 48 48 $acc
$c += Vec 'fab-plus' 173 748 'M 0 -7 V 7 M -7 0 H 7' $onacc 2.2
$c += Txt 'Beranda' 16 764 110 10 $acc 600 'center' 'nav-home'
$c += Txt 'Pengaturan' 234 764 110 10 $sec 600 'center' 'nav-settings'
$c += Hotspot 'hot-home-purchases' 8 12 48 48
Screen '01 Home - ikon Pembelian di header kiri' 0 48 360 800 $c

# =============================================================== 02 PEMBELIAN (daftar)
$c = @()
$c += TopBar 'Pembelian'

# chip periode: LazyRow yang digulir horizontal. Ditaruh di frame clip supaya
# chip terakhir benar-benar terpotong seperti di aplikasi.
$strip = @(
    (Pill 'Hari ini' 0 0 76 32 $sec $elev $border),
    (Pill 'Minggu ini' 84 0 92 32 $sec $elev $border),
    (Pill 'Bulan ini' 184 0 84 32 $onacc $acc),
    (Pill 'Semua' 276 0 66 32 $sec $elev $border),
    (Pill 'Pilih tanggal' 350 0 108 32 $sec $elev $border)
)
$flatStrip = @()
foreach ($item in $strip) { if ($item -is [array]) { $flatStrip += $item } else { $flatStrip += $item } }
$c += @{ type = 'frame'; x = 0; y = 68; width = 360; height = 32; name = 'scroll-period-strip'
         props = @{ fills = @(); clip = $true }; select = $false; children = $flatStrip }
$c += Marker 2 188 50

$s1 = @(
    (Txt 'Total belanja' 16 14 200 11 $sec 400 'left' 'sum1-label'),
    (Txt 'Rp 1.245.000' 16 30 240 26 $pri 700 'left' 'sum1-value'),
    (Txt '12 pembelian' 16 66 200 11 $sec 400 'left' 'sum1-sub')
)
$c += Card 'summary-total' 16 112 328 92 $s1

$s2 = @(
        (Txt 'Sudah dibayar' 16 12 138 10 $sec 400 'left' 'sum2-label'),
        (Txt 'Rp 1.100.000' 16 30 138 14 $pri 600 'left' 'sum2-value'),
        (Txt 'Sisa bayar (semua)' 180 12 132 10 $warn 400 'left' 'sum3-label'),
        (Txt 'Rp 145.000' 180 30 132 14 $warn 700 'left' 'sum3-value'),
        (Rect 'sum-div' 168 14 1 36 $div)
)
$c += Card 'summary-paid' 16 214 328 62 $s2
$c += Marker 3 306 202

function PurchaseRow([string]$date, [string]$supplier, [string]$items, [string]$total,
                     [string]$status, [string]$statusBg, [string]$statusFg, [string]$note,
                     [double]$y) {
    $inner = @(
        (Txt $date 14 14 40 10 $sec 400 'left' "pr-date-$date"),
        (Txt $supplier 52 10 126 14 $pri 600 'left' "pr-sup-$supplier"),
        (Txt $total 186 12 112 14 $pri 700 'right' "pr-total-$date"),
        (Txt $items 52 34 170 11 $sec 400 'left' "pr-items-$date"),
        (Vec 'chevron' 300 34 'M 0 0 L 6 6 L 0 12' $sec 1.6)
    )
    $inner += Badge $status 14 56 70 18 $statusBg $statusFg 10
    if ($note) { $inner += Txt $note 92 60 200 10 $warn 600 'left' "pr-note-$date" }
    return Card ('purchase-row-' + $date) 16 $y 328 82 $inner
}

$c += PurchaseRow '20/12' 'Toko Sinar' '2,5 kg gula + 1 dus telur' 'Rp 95.500' 'Sebagian' $warnBg $warn 'sisa Rp 45.500' 290
$c += PurchaseRow '18/12' 'Pasar Pagi' '3 item' 'Rp 210.000' 'Lunas' $accSoft $acc '' 382
$c += PurchaseRow '15/12' '(Tanpa pemasok)' '1 item' 'Rp 62.000' 'Belum bayar' $dangerBg $danger '' 474

$c += Rect 'fab-btn' 16 720 328 52 $acc 14
$c += Txt '+  Pembelian' 16 736 328 15 $onacc 700 'center' 'fab-btn-text'
$c += Hotspot 'hot-purchases-back' 4 4 48 48
$c += Hotspot 'hot-purchases-row' 16 290 328 82
$c += Hotspot 'hot-purchases-new' 16 716 328 60
Screen '02 Pembelian - daftar dan ringkasan' 420 48 360 800 $c

# =============================================================== 03 FORM PEMBELIAN
$c = @()
$c += TopBar 'Pembelian baru'

$c += Label 'Tanggal' 16 70
$c += Rect 'date-box' 16 86 328 48 $input 10
$c += Rect 'cal-rect' 30 103 16 14 '' 3 @{ stroke = $sec; strokeWeight = 1.4 }
$c += Rect 'cal-line' 30 107 16 1 $sec
$c += Txt '21/12/2026' 58 100 150 14 $pri 600 'left' 'date-value'
$c += Txt 'hari ini' 274 103 54 11 $sec 400 'right' 'date-hint'

$c += Label 'Pemasok *' 16 146
$c += Rect 'supplier-box' 16 162 328 48 $input 10
$c += Txt 'Toko Sinar' 30 176 220 14 $pri 600 'left' 'supplier-value'
$c += Vec 'supplier-chev' 316 180 'M 0 0 L 5 5 L 10 0' $sec 1.6

$c += Txt 'Barang' 16 226 120 13 $pri 600 'left' 'items-title'
$c += Txt '2 barang' 244 228 100 11 $sec 400 'right' 'items-count'

function ItemCard([string]$name, [string]$unit, [string]$qty, [string]$price,
                  [string]$help, [string]$subtotal, [double]$y, [string]$helpColor = $sec) {
    $inner = @(
        (Txt $name 14 12 180 14 $pri 600 'left' "item-name-$name"),
        (Txt 'Hapus' 262 12 52 11 $danger 600 'right' "item-del-$name"),
        (Rect 'unit-chip' 14 38 36 24 $elev 6),
        (Txt $unit 14 43 36 11 $sec 600 'center' "item-unit-$name"),
        (Txt 'qty' 60 36 30 9 $sec 400 'left' "item-qtylabel-$name"),
        (Txt $qty 60 48 60 14 $pri 600 'left' "item-qty-$name"),
        (Txt '@' 118 46 14 11 $sec 400 'left' "item-at-$name"),
        (Txt $price 134 46 90 14 $pri 600 'left' "item-price-$name"),
        $null
    )
    $inner[-1] = Ell 'help-dot' 14 78 11 11 '' @{ stroke = $helpColor; strokeWeight = 1.2 }
    $inner += Txt 'i' 14 80 11 7 $helpColor 700 'center' "item-i-$name"
    $inner += Txt $help 31 79 150 10 $helpColor 400 'left' "item-help-$name"
    $inner += Txt $subtotal 186 74 128 13 $pri 700 'right' "item-sub-$name"
    return Card ('item-card-' + $name) 16 $y 328 108 $inner
}

$c += ItemCard 'Gula pasir' 'kg' '2,5' '16.000' 'terakhir 10/12 di Pasar Pagi' 'Rp 40.000' 248
$c += ItemCard 'Telur' 'dus' '1' '52.000' 'pemasok lain 11/12 Toko Sinar' 'Rp 52.000' 364 $warn

$c += Rect 'add-items' 16 484 328 48 $bg 12 @{ stroke = $border; strokeWeight = 1; dashes = @(6, 4) }
$c += Txt '+  Pilih dari katalog' 16 500 328 13 $acc 600 'center' 'add-items-text'
$c += Marker 4 320 470

$biaya = @(
    (Txt 'Biaya lain & diskon' 14 18 168 13 $pri 600 'left' 'biaya-title'),
    (Txt 'Rp 5.000' 190 20 84 12 $sec 400 'right' 'biaya-value'),
    (Vec 'biaya-chev' 300 21 'M 0 0 L 5 5 L 10 0' $sec 1.6)
)
$c += Card 'biaya-row' 16 548 328 52 $biaya

$tot = @(
    (Txt 'Total pembelian' 16 14 160 11 $sec 400 'left' 'total-label'),
    (Txt 'Rp 97.000' 180 8 132 18 $pri 700 'right' 'total-value'),
    (Rect 'total-div' 16 40 296 1 $div),
    (Txt 'Dibayar' 16 52 80 11 $sec 400 'left' 'paid-label'),
    (Rect 'paid-box' 174 46 138 32 $input 8),
    (Txt '97.000' 184 53 118 13 $pri 600 'right' 'paid-value'),
    $null,
    (Txt 'Lunas' 16 88 78 10 $acc 600 'center' 'status-text')
)
$tot[-2] = Rect 'status-bd' 16 84 78 18 $accSoft 999
$c += Card 'total-card' 16 612 328 112 $tot
$c += Marker 8 300 600

$c += Label 'Catatan (opsional)' 16 740
$c += Rect 'note-box' 16 756 328 48 $input 10
$c += Txt 'Ongkir motor dari pasar' 30 770 280 13 $sec 400 'left' 'note-value'

$c += Rect 'save-btn' 16 824 328 52 $acc 14
$c += Txt 'Simpan pembelian' 16 840 328 15 $onacc 700 'center' 'save-btn-text'
$c += Hotspot 'hot-form-back' 4 4 48 48
$c += Hotspot 'hot-form-picker' 16 480 328 56
$c += Hotspot 'hot-form-costs' 16 544 328 60
$c += Hotspot 'hot-form-history' 16 310 168 32
$c += Hotspot 'hot-form-save' 16 820 328 60
Screen '03 Form Pembelian - baru' 840 48 360 900 $c

# =============================================================== 04 SHEET PILIH DARI KATALOG
$c = @()
$c += Rect 'dim' 0 0 360 800 '#000000' 0 @{ opacity = 0.55 }
$sheet = @()
$sheet += Txt 'Batal' 16 18 64 13 $acc 600 'left' 'picker-cancel'
$sheet += Txt 'Pilih dari katalog' 80 17 200 15 $pri 700 'center' 'picker-title'
$sheet += Divider 0 52 360
$sheet += Rect 'search-box' 16 68 328 44 $input 10
$sheet += Ell 'search-lens' 30 82 12 12 '' @{ stroke = $sec; strokeWeight = 1.6 }
$sheet += Vec 'search-handle' 40 92 'M 0 0 L 4 4' $sec 1.6
$sheet += Txt 'Cari barang...' 52 82 240 13 $sec 400 'left' 'search-hint'
$sheet += Txt 'KATALOG' 16 126 200 10 $sec 700 'left' 'picker-section' @{ letterSpacing = '6%' }

function PickerRow([string]$name, [string]$sub, [string]$date, [double]$y,
                   [string]$state = 'on') {
    $inner = @()
    switch ($state) {
        'on' {
            $inner += Rect 'cb' 16 21 20 20 $acc 5
            $inner += Vec 'tick' 21 27 'M 0 3 L 2.6 6 L 7 0' $onacc 1.8
        }
        'off' {
            $inner += Rect 'cb' 16 21 20 20 '' 5 @{ stroke = '#4A4A4A'; strokeWeight = 1.5 }
        }
        'disabled' {
            $inner += Rect 'cb' 16 21 20 20 '' 5 @{ stroke = '#3A3A3A'; strokeWeight = 1.5 }
        }
    }
    $nameColor = if ($state -eq 'disabled') { $sec } else { $pri }
    $nameWeight = if ($state -eq 'on') { 700 } else { 500 }
    $inner += Txt $name 50 8 190 14 $nameColor $nameWeight 'left' "picker-name-$name"
    $inner += Txt $date 284 9 44 10 $sec 400 'right' "picker-date-$name"
    $inner += Txt $sub 50 30 188 11 $sec 400 'left' "picker-sub-$name"
    if ($state -eq 'disabled') {
        $inner += Badge 'sudah di daftar' 244 30 80 16 $elev $sec 9
    }
    return Card ('picker-row-' + $name) 16 $y 328 60 $inner @{ cornerRadius = 10 }
}

$sheet += PickerRow 'Gula pasir' 'kg   16.000   Pasar Pagi' '10/12' 148 'on'
$sheet += PickerRow 'Telur' 'dus   52.000   Toko Sinar' '11/12' 214 'on'
$sheet += PickerRow 'Tepung beras' 'kg   belum ada harga' '-' 280 'off'
$sheet += PickerRow 'Pempek bulat' 'porsi   80.000' '-' 346 'disabled'

$sheet += Divider 0 596 360
$sheet += Txt '2 dipilih' 16 620 100 12 $sec 600 'left' 'picker-count'
$sheet += Rect 'picker-confirm' 168 608 176 44 $acc 12
$sheet += Txt 'Tambahkan 2 barang' 168 620 176 12 $onacc 700 'center' 'picker-confirm-text'
$sheet += Marker 7 60 600

$c += @{ type = 'frame'; x = 0; y = 112; width = 360; height = 688; name = 'picker-sheet'
         props = @{ fills = @($card); cornerRadius = @(20, 20, 0, 0); clip = $true }
         select = $false; children = $sheet }
$c += Hotspot 'hot-picker-cancel' 8 124 80 36
$c += Hotspot 'hot-picker-confirm' 168 716 176 52
Screen '04 Sheet Pilih dari katalog' 1260 48 360 800 $c

# =============================================================== 05 SHEET BIAYA LAIN & DISKON
$c = @()
$c += Rect 'dim' 0 0 360 800 '#000000' 0 @{ opacity = 0.55 }
$sheet = @()
$sheet += Txt 'Biaya lain & diskon' 16 18 220 15 $pri 700 'left' 'biaya-sheet-title'
$sheet += Vec 'close-x' 322 22 'M 0 0 L 10 10 M 10 0 L 0 10' $sec 1.8
$sheet += Divider 0 52 360
$sheet += Label 'Ongkir' 16 68
$sheet += Rect 'ongkir-box' 16 84 328 44 $input 10
$sheet += Txt '5.000' 30 97 250 14 $pri 600 'right' 'ongkir-value'
$sheet += Label 'Diskon' 16 142
$sheet += Rect 'diskon-box' 16 158 328 44 $input 10
$sheet += Txt '0' 30 171 250 14 $pri 600 'right' 'diskon-value'
$sheet += Txt 'Diskon maksimal Rp 97.000' 16 208 300 10 $sec 400 'left' 'diskon-hint'
$sheet += Label 'Catatan' 16 228
$sheet += Rect 'catatan-box' 16 244 328 56 $input 10
$sheet += Txt 'Ongkir motor dari pasar' 30 256 290 13 $sec 400 'left' 'catatan-value'

$sum = @(
    (Txt 'Subtotal' 14 10 160 11 $sec 400 'left' 'biaya-sum1'),
    (Txt 'Rp 92.000' 180 10 148 11 $pri 600 'right' 'biaya-sum1v'),
    (Txt 'Total' 14 30 160 11 $sec 400 'left' 'biaya-sum2'),
    (Txt 'Rp 97.000' 180 28 148 13 $pri 700 'right' 'biaya-sum2v')
)
$sheet += Card 'biaya-summary' 16 312 328 56 $sum @{ cornerRadius = 10; fills = @($elev) }
$sheet += Rect 'biaya-apply' 16 384 328 48 $acc 12
$sheet += Txt 'Terapkan' 16 398 328 14 $onacc 700 'center' 'biaya-apply-text'
$c += @{ type = 'frame'; x = 0; y = 336; width = 360; height = 464; name = 'biaya-sheet'
         props = @{ fills = @($card); cornerRadius = @(20, 20, 0, 0); clip = $true }
         select = $false; children = $sheet }
$c += Hotspot 'hot-cost-close' 314 348 36 36
$c += Hotspot 'hot-cost-apply' 16 716 328 56
Screen '05 Sheet biaya lain dan diskon' 0 1040 360 800 $c

# =============================================================== 06 PENGATURAN
$c = @()
$c += TopBar 'Pengaturan'

function SettingsRow([string]$title, [string]$sub, [double]$y, [bool]$highlight = $false,
                     [bool]$chevron = $true, [string]$badgeText = '') {
    $inner = @(
        (Txt $title 16 12 200 13 $pri 600 'left' "set-title-$title"),
        (Txt $sub 16 32 260 11 $sec 400 'left' "set-sub-$title")
    )
    if ($chevron) { $inner += Vec 'chev' 292 20 'M 0 0 L 6 6 L 0 12' $sec 1.6 }
    if ($badgeText) {
        $inner += Badge $badgeText 236 12 48 16 $accSoft $acc 9
    }
    $extra = @{ cornerRadius = 12 }
    if ($highlight) {
        $extra['stroke'] = $acc
        $extra['strokeWeight'] = 1.4
        $extra['fills'] = @($accSoft)
    }
    return Card ('settings-row-' + $title) 16 $y 328 62 $inner $extra
}

$c += SettingsRow 'Nama warung' 'Cemilin Pempek Samarinda' 72
$c += SettingsRow 'Logo warung' 'Sudah diatur' 142
$c += SettingsRow 'Metode pembayaran' 'Tunai, QRIS' 212
$c += SettingsRow 'Pembelian' 'Catat belanja bahan dan utang ke pemasok' 282 $true $true 'BARU'
$c += SettingsRow 'Zona waktu' 'Asia/Makassar' 352
$c += SettingsRow 'Tema' 'Gelap' 422
$c += SettingsRow 'Versi aplikasi' '1.6.0 (28)' 492 $false $false

$c += Rect 'note-card' 16 576 328 72 $card 12
$c += Txt 'Jalur kedua' 30 590 200 11 $acc 700 'left' 'note-title'
$c += Txt 'Pintu utama tetap ikon Pembelian di header Home. Baris ini untuk yang mencari lewat Pengaturan.' 30 608 300 11 $sec 400 'left' 'note-body'
$c += Hotspot 'hot-settings-back' 4 4 48 48
$c += Hotspot 'hot-settings-purchases' 16 282 328 62
Screen '06 Pengaturan - baris Pembelian' 420 1040 360 800 $c

# =============================================================== 07 KATALOG - PRODUK JUALAN
$c = @()
$c += Rect 'dim' 0 0 360 800 '#000000' 0 @{ opacity = 0.55 }
$sheet = @()
$sheet += Txt 'Batal' 16 18 64 13 $acc 600 'left' 'cat-cancel'
$sheet += Txt 'Produk baru' 80 17 200 15 $pri 700 'center' 'cat-title'
$sheet += Divider 0 52 360

$sheet += Label 'Nama produk' 16 66
$sheet += Rect 'cat-name' 16 82 328 44 $input 10
$sheet += Txt 'Pempek bulat' 30 95 260 14 $pri 600 'left' 'cat-name-val'
$sheet += Label 'Keterangan (opsional)' 16 136
$sheet += Rect 'cat-desc' 16 152 328 44 $input 10
$sheet += Txt 'kira-kira 900 gram' 30 165 260 13 $sec 400 'left' 'cat-desc-val'
$sheet += Label 'Harga jual (Rp)' 16 206
$sheet += Rect 'cat-price' 16 222 328 44 $input 10
$sheet += Txt '80.000' 30 235 250 14 $pri 600 'right' 'cat-price-val'
$sheet += Txt 'Rp 80.000' 16 274 200 18 $acc 700 'left' 'cat-price-preview'

$sheet += Label 'Satuan beli' 16 306
$unitChips = @(
    @('pcs', 16, 50, $true),
    @('kg', 74, 44, $false),
    @('gram', 126, 54, $false),
    @('liter', 188, 54, $false),
    @('dus', 250, 46, $false),
    @('pack', 304, 52, $false)
)
foreach ($u in $unitChips) {
    $t = [string]$u[0]; $x = [double]$u[1]; $w = [double]$u[2]; $sel = [bool]$u[3]
    if ($sel) { $sheet += Pill $t $x 322 $w 28 $onacc $acc }
    else { $sheet += Pill $t $x 322 $w 28 $sec $elev $border }
}
$sheet += Vec 'unit-next' 344 330 'M 0 0 L 5 5 L 0 10' $sec 1.6

$switchInner = @(
    (Txt 'Tampilkan di form order' 14 16 220 13 $pri 600 'left' 'sw-label'),
    (Txt 'Bisa dipilih saat membuat pesanan.' 14 36 230 10 $sec 400 'left' 'sw-sub'),
    (Rect 'track' 268 20 44 26 $acc 999),
    (Ell 'knob' 290 23 20 20 $onacc)
)
$sheet += Card 'cat-switch' 16 368 328 66 $switchInner

$sheet += Rect 'cat-save' 16 452 328 48 $acc 12
$sheet += Txt 'Simpan' 16 466 328 14 $onacc 700 'center' 'cat-save-text'
$sheet += Rect 'cat-cancel-btn' 16 512 328 44 '' 12 @{ stroke = $border; strokeWeight = 1 }
$sheet += Txt 'Batal' 16 525 328 13 $sec 600 'center' 'cat-cancel-text'
$sheet += Marker 6 336 356
$sheet += Txt 'Default ON: perilaku lama tidak berubah. Bahan yang tidak dijual dimatikan.' 16 574 328 10 $sec 400 'left' 'cat-note'

$c += @{ type = 'frame'; x = 0; y = 56; width = 360; height = 744; name = 'catalog-sheet-sale'
         props = @{ fills = @($card); cornerRadius = @(20, 20, 0, 0); clip = $true }
         select = $false; children = $sheet }
$c += Hotspot 'hot-cat-sale-cancel' 8 64 80 36
$c += Hotspot 'hot-cat-sale-save' 16 504 328 56
Screen '07 Katalog - produk jualan' 840 1040 360 800 $c

# =============================================================== 08 KATALOG - BAHAN
$c = @()
$c += Rect 'dim' 0 0 360 800 '#000000' 0 @{ opacity = 0.55 }
$sheet = @()
$sheet += Txt 'Batal' 16 18 64 13 $acc 600 'left' 'cat-cancel'
$sheet += Txt 'Produk baru' 80 17 200 15 $pri 700 'center' 'cat-title'
$sheet += Divider 0 52 360

$sheet += Label 'Nama produk' 16 66
$sheet += Rect 'cat-name' 16 82 328 44 $input 10
$sheet += Txt 'Gula pasir' 30 95 260 14 $pri 600 'left' 'cat-name-val'
$sheet += Label 'Keterangan (opsional)' 16 136
$sheet += Rect 'cat-desc' 16 152 328 44 $input 10
$sheet += Txt '1 kg' 30 165 260 13 $sec 400 'left' 'cat-desc-val'
$sheet += Label 'Harga jual (opsional)' 16 206
$sheet += Rect 'cat-price' 16 222 328 44 $input 10
$sheet += Txt 'Tidak dipakai bila barang tidak dijual' 30 236 290 11 $sec 400 'left' 'cat-price-hint'
$sheet += Txt 'Boleh kosong untuk bahan.' 16 272 280 10 $acc 400 'left' 'cat-price-note'

$sheet += Label 'Satuan beli' 16 300
$unitChips = @(
    @('pcs', 16, 50, $false),
    @('kg', 74, 44, $true),
    @('gram', 126, 54, $false),
    @('liter', 188, 54, $false),
    @('dus', 250, 46, $false),
    @('pack', 304, 52, $false)
)
foreach ($u in $unitChips) {
    $t = [string]$u[0]; $x = [double]$u[1]; $w = [double]$u[2]; $sel = [bool]$u[3]
    if ($sel) { $sheet += Pill $t $x 316 $w 28 $onacc $acc }
    else { $sheet += Pill $t $x 316 $w 28 $sec $elev $border }
}
$sheet += Vec 'unit-next' 344 324 'M 0 0 L 5 5 L 0 10' $sec 1.6

$switchInner = @(
    (Txt 'Tampilkan di form order' 14 16 220 13 $pri 600 'left' 'sw-label'),
    (Txt 'Hanya dipakai saat mencatat pembelian.' 14 36 230 10 $sec 400 'left' 'sw-sub'),
    (Rect 'track' 268 20 44 26 $elev 999),
    (Ell 'knob' 272 23 20 20 $sec)
)
$sheet += Card 'cat-switch' 16 362 328 66 $switchInner

$preview = @(
    (Txt 'Gula pasir' 14 10 140 13 $pri 600 'left' 'prev-name'),
    (Txt 'kg' 14 28 60 10 $sec 400 'left' 'prev-unit'),
    (Txt 'bahan' 220 12 60 10 $sec 600 'right' 'prev-bahan'),
    (Txt '-' 296 8 18 16 $sec 700 'right' 'prev-price')
)
$sheet += Txt 'Pratinjau baris katalog' 16 442 240 10 $sec 400 'left' 'prev-caption'
$sheet += Card 'cat-preview' 16 458 328 52 $preview @{ cornerRadius = 10; fills = @($elev) }

$sheet += Rect 'cat-save' 16 526 328 48 $acc 12
$sheet += Txt 'Simpan' 16 540 328 14 $onacc 700 'center' 'cat-save-text'
$sheet += Marker 6 336 350
$sheet += Txt 'Harga 0 ditampilkan - supaya tidak terlihat seperti produk gratis.' 16 588 328 10 $sec 400 'left' 'cat-note'
$c += @{ type = 'frame'; x = 0; y = 56; width = 360; height = 744; name = 'catalog-sheet-material'
         props = @{ fills = @($card); cornerRadius = @(20, 20, 0, 0); clip = $true }
         select = $false; children = $sheet }
$c += Hotspot 'hot-cat-mat-cancel' 8 64 80 36
$c += Hotspot 'hot-cat-mat-save' 16 578 328 56
Screen '08 Katalog - bahan (tanpa harga jual)' 1260 1040 360 800 $c

# =============================================================== 09 SHEET RIWAYAT HARGA
$c = @()
$c += Rect 'dim' 0 0 360 800 '#000000' 0 @{ opacity = 0.55 }
$sheet = @()
$sheet += Txt 'Riwayat harga' 16 18 220 15 $pri 700 'left' 'hist-title'
$sheet += Txt 'Gula pasir  -  per kg' 16 42 240 11 $sec 400 'left' 'hist-sub'
$sheet += Vec 'close-x' 322 22 'M 0 0 L 10 10 M 10 0 L 0 10' $sec 1.8
$sheet += Divider 0 66 360

function HistRow([string]$supplier, [string]$price, [string]$date, [double]$y, [bool]$last = $false) {
    $inner = @(
        (Txt $supplier 14 12 124 13 $pri 600 'left' "hist-sup-$supplier-$date"),
        (Txt $price 190 12 90 13 $pri 700 'right' "hist-price-$supplier-$date"),
        (Txt $date 282 14 36 10 $sec 400 'right' "hist-date-$supplier-$date")
    )
    if ($last) { $inner += Badge 'terakhir' 142 12 48 16 $accSoft $acc 9 }
    return Card ('hist-row-' + $supplier + $date) 16 $y 328 42 $inner @{ cornerRadius = 9 }
}

$sheet += HistRow 'Pasar Pagi' 'Rp 16.000' '10/12' 78 $true
$sheet += HistRow 'Toko Sinar' 'Rp 17.000' '04/12' 126
$sheet += HistRow 'Toko Sinar' 'Rp 17.500' '27/11' 174
$sheet += HistRow 'Tanpa pemasok' 'Rp 16.500' '19/11' 222

$sheet += Txt 'Harga boleh berbeda per pemasok. Yang disimpan adalah harga yang benar-benar dibayar.' 16 272 328 10 $sec 400 'left' 'hist-note'
$sheet += Rect 'hist-close' 16 330 328 44 $elev 12
$sheet += Txt 'Tutup' 16 343 328 13 $pri 600 'center' 'hist-close-text'
$sheet += Marker 5 336 66
$c += @{ type = 'frame'; x = 0; y = 380; width = 360; height = 420; name = 'history-sheet'
         props = @{ fills = @($card); cornerRadius = @(20, 20, 0, 0); clip = $true }
         select = $false; children = $sheet }
$c += Hotspot 'hot-hist-x' 310 392 40 40
$c += Hotspot 'hot-hist-close' 16 706 328 56
Screen '09 Sheet riwayat harga per pemasok' 0 1904 360 800 $c

# =============================================================== 10 STATES
$c = @()
$c += Txt '1 - Belum ada pembelian' 16 12 300 11 $sec 700 'left' 'st-cap-1'
$p1 = @(
    (Ell 'empty-icon' 152 22 24 24 '' @{ stroke = $sec; strokeWeight = 1.6 }),
    (Txt 'Belum ada pembelian' 0 56 328 14 $pri 600 'center' 'st-1-title'),
    (Txt 'Catat belanja pertama ke pemasok.' 0 76 328 11 $sec 400 'center' 'st-1-sub'),
    (Rect 'st-1-btn' 96 96 136 24 $acc 999),
    (Txt 'Catat belanja' 96 102 136 10 $onacc 700 'center' 'st-1-btn-txt')
)
$c += Card 'state-empty' 16 30 328 130 $p1

$c += Txt '2 - Ada data, periode kosong' 16 176 300 11 $sec 700 'left' 'st-cap-2'
$p2 = @(
    (Txt 'Tidak ada pembelian pada periode ini' 0 24 328 14 $pri 600 'center' 'st-2-title'),
    (Txt 'Data lain tetap ada, hanya belum masuk periode aktif.' 0 46 328 11 $sec 400 'center' 'st-2-sub'),
    (Rect 'st-2-btn' 76 74 176 34 '' 999 @{ stroke = $acc; strokeWeight = 1.2 }),
    (Txt 'Pindah ke bulan ini' 76 84 176 12 $acc 600 'center' 'st-2-btn-txt')
)
$c += Card 'state-period-empty' 16 194 328 124 $p2

$c += Txt '3 - Memuat (skeleton, bukan spinner layar penuh)' 16 332 320 11 $sec 700 'left' 'st-cap-3'
$sk = @(
    (Rect 'sk-1' 14 14 200 12 $elev 6),
    (Rect 'sk-2' 14 34 140 10 $elev 6),
    (Rect 'sk-3' 246 14 68 12 $elev 6),
    (Rect 'sk-4' 14 62 200 12 $elev 6),
    (Rect 'sk-5' 14 82 160 10 $elev 6),
    (Rect 'sk-6' 246 62 68 12 $elev 6),
    (Rect 'sk-7' 14 110 200 12 $elev 6),
    (Rect 'sk-8' 14 130 120 10 $elev 6),
    (Rect 'sk-9' 246 110 68 12 $elev 6)
)
$c += Card 'state-loading' 16 350 328 152 $sk

$c += Txt '4 - Gagal baca DB' 16 516 300 11 $sec 700 'left' 'st-cap-4'
$p4 = @(
    (Txt 'Pembelian gagal dimuat' 14 18 200 13 $danger 600 'left' 'st-4-title'),
    (Txt 'Data tidak hilang. Coba muat ulang.' 14 38 220 10 $sec 400 'left' 'st-4-sub'),
    (Rect 'st-4-btn' 250 22 64 30 '' 999 @{ stroke = $danger; strokeWeight = 1.2 }),
    (Txt 'Coba lagi' 250 30 64 11 $danger 600 'center' 'st-4-btn-txt')
)
$c += Card 'state-error' 16 534 328 72 $p4 @{ fills = @($dangerBg); cornerRadius = 12 }

$c += Txt '5 - Sheet katalog kosong' 16 620 300 11 $sec 700 'left' 'st-cap-5'
$p5 = @(
    (Txt 'Katalog masih kosong' 0 16 328 14 $pri 600 'center' 'st-5-title'),
    (Txt 'Tambahkan bahan atau produk dulu di layar' 0 38 328 11 $sec 400 'center' 'st-5-sub'),
    (Txt 'Katalog, lalu kembali ke sini.' 0 54 328 11 $sec 400 'center' 'st-5-sub2'),
    (Rect 'st-5-btn' 88 78 152 34 $acc 999),
    (Txt 'Buka Katalog' 88 88 152 12 $onacc 700 'center' 'st-5-btn-txt')
)
$c += Card 'state-empty-catalog' 16 638 328 140 $p5
$c += Hotspot 'hot-state-empty-cta' 108 122 144 32
$c += Hotspot 'hot-state-period-cta' 88 264 184 42
$c += Hotspot 'hot-state-retry' 262 552 72 38
$c += Hotspot 'hot-state-catalog-cta' 100 712 160 42
Screen '10 Keadaan kosong, memuat, dan gagal' 420 1904 360 800 $c

# =============================================================== 11 KATALOG - DAFTAR
$c = @()
$c += TopBar 'Katalog' '+ Produk'

function CatalogRow([string]$name, [string]$unit, [string]$price, [bool]$material,
                    [double]$y) {
    $inner = @(
        (Txt $name 16 10 170 13 $pri 600 'left' "cat-row-name-$name"),
        (Txt $unit 16 30 120 10 $sec 400 'left' "cat-row-unit-$name"),
        (Txt $price 208 12 92 13 $pri 700 'right' "cat-row-price-$name")
    )
    if ($material) { $inner += Badge 'bahan' 206 31 46 15 $elev $sec 9 }
    $inner += Rect 'row-div' 16 54 296 1 $div
    return Card ('catalog-row-' + $name) 16 $y 328 56 $inner @{ cornerRadius = 10 }
}

$c += CatalogRow 'Gula pasir' 'kg' '-' $true 72
$c += CatalogRow 'Pempek bulat' 'porsi' '80.000' $false 136
$c += CatalogRow 'Telur' 'dus' '62.000' $true 200
$c += CatalogRow 'Es teh' 'gelas' '5.000' $false 264
$c += CatalogRow 'Tepung beras' 'kg' '12.000' $false 328

$c += Rect 'cat-note-card' 16 404 328 84 $card 12
$c += Txt 'Label bahan' 30 418 200 11 $acc 700 'left' 'cat-note-t'
$c += Txt 'Baris dengan visible_in_order = 0 diberi label bahan dan tidak muncul di form order.' 30 436 300 10 $sec 400 'left' 'cat-note-b'
$c += Txt 'Harga 0 untuk bahan tampil sebagai - bukan Rp 0.' 30 458 300 10 $sec 400 'left' 'cat-note-b2'
$c += Hotspot 'hot-catalog-back' 4 4 48 48
$c += Hotspot 'hot-catalog-newproduct' 212 10 144 40
Screen '11 Katalog - label bahan di daftar' 840 1904 360 800 $c

# =============================================================== 12 TABLET
$c = @()
$c += Rect 'tab-bg' 0 0 840 620 $bg
$c += Rect 'tab-bar' 0 0 840 56 $bg
$c += Rect 'tab-back' 16 8 40 40 $card 12
$c += Vec 'tab-back-icon' 30 22 'M 8 0 L 0 8 L 8 16' $pri 2
$c += Txt 'Pembelian baru' 68 19 300 17 $pri 700 'left' 'tab-title'
$c += Rect 'tab-div' 0 56 840 1 $div

# kolom kiri: barang
$c += Txt 'Barang' 24 76 200 13 $pri 600 'left' 'tab-items-title'
$c += Txt '2 barang' 300 78 148 11 $sec 400 'right' 'tab-items-count'

function WideItem([string]$name, [string]$unit, [string]$qty, [string]$price,
                  [string]$help, [string]$subtotal, [double]$y) {
    $inner = @(
        (Txt $name 14 12 200 14 $pri 600 'left' "w-name-$name"),
        (Txt 'Hapus' 396 12 52 11 $danger 600 'right' "w-del-$name"),
        (Rect 'w-unit-chip' 14 38 36 24 $elev 6),
        (Txt $unit 14 43 36 11 $sec 600 'center' "w-unit-$name"),
        (Txt 'qty' 62 36 30 9 $sec 400 'left' "w-ql-$name"),
        (Txt $qty 62 48 70 14 $pri 600 'left' "w-qty-$name"),
        (Txt '@' 130 46 14 11 $sec 400 'left' "w-at-$name"),
        (Txt $price 148 46 100 14 $pri 600 'left' "w-price-$name"),
        (Ell 'w-i' 14 78 11 11 '' @{ stroke = $sec; strokeWeight = 1.2 }),
        (Txt 'i' 14 80 11 7 $sec 700 'center' "w-i-txt-$name"),
        (Txt $help 31 79 260 10 $sec 400 'left' "w-help-$name"),
        (Txt $subtotal 320 74 128 13 $pri 700 'right' "w-sub-$name")
    )
    return Card ('wide-item-' + $name) 24 $y 464 108 $inner
}

$c += WideItem 'Gula pasir' 'kg' '2,5' '16.000' 'terakhir 10/12 di Pasar Pagi' 'Rp 40.000' 100
$c += WideItem 'Telur' 'dus' '1' '52.000' 'pemasok lain 11/12 Toko Sinar' 'Rp 52.000' 216
$c += Rect 'tab-add-items' 24 336 464 48 $bg 12 @{ stroke = $border; strokeWeight = 1; dashes = @(6, 4) }
$c += Txt '+  Pilih dari katalog' 24 352 464 13 $acc 600 'center' 'tab-add-txt'
$c += Rect 'tab-biaya' 24 400 464 52 $card 12
$c += Txt 'Biaya lain & diskon' 38 418 220 13 $pri 600 'left' 'tab-biaya-t'
$c += Txt 'Rp 5.000' 400 420 60 12 $sec 400 'right' 'tab-biaya-v'

# kolom kanan: total & simpan
$c += Rect 'tab-right' 520 76 296 420 $card 14
$c += Txt 'Total pembelian' 538 96 160 11 $sec 400 'left' 'tab-t-label'
$c += Txt 'Rp 97.000' 538 114 260 20 $pri 700 'left' 'tab-t-value'
$c += Rect 'tab-t-div' 538 152 260 1 $div
$c += Txt 'Dibayar' 538 168 120 11 $sec 400 'left' 'tab-p-label'
$c += Rect 'tab-p-box' 538 186 260 44 $input 10
$c += Txt '97.000' 550 199 236 14 $pri 600 'right' 'tab-p-value'
$c += Txt 'Status: Lunas' 538 244 160 11 $acc 600 'left' 'tab-status'
$c += Rect 'tab-save' 538 300 260 48 $acc 12
$c += Txt 'Simpan pembelian' 538 314 260 14 $onacc 700 'center' 'tab-save-t'
$c += Divider 520 40 296
$c += Txt 'Lebar >= 840 dp: form dua kolom, bukan satu kolom melebar.' 24 470 464 10 $sec 400 'left' 'tab-note'
$c += Hotspot 'hot-tablet-back' 8 4 56 48
$c += Hotspot 'hot-tablet-save' 534 296 268 56
Screen '12 Form Pembelian - tablet 840 dp' 1260 1904 840 620 $c

# =============================================================== 13 ALUR NAVIGASI
$c = @()
$c += Txt 'Alur dan pintu masuk' 24 20 500 16 $pri 700 'left' 'flow-title'

function FlowBox([string]$name, [double]$x, [double]$y, [double]$w, [bool]$primary = $false) {
    $fillColor = if ($primary) { $accSoft } else { $card }
    $strokeColor = if ($primary) { $acc } else { $border }
    $inner = @(
        (Txt $name 0 16 $w 12 $pri 600 'center' "flow-$name")
    )
    return Card ('flow-box-' + $name) $x $y $w 48 $inner @{ cornerRadius = 12; fills = @($fillColor); stroke = $strokeColor; strokeWeight = 1 }
}

$c += FlowBox 'Home' 24 56 150 $true
$c += FlowBox 'Laporan' 250 56 150
$c += Txt '->' 186 70 56 14 $acc 700 'center' 'flow-arrow-1'
$c += Vec 'flow-down-1' 99 118 'M 0 0 V 20' $sec 1.6
$c += FlowBox 'Pembelian' 24 148 150 $true
$c += Txt '->' 186 162 56 14 $acc 700 'center' 'flow-arrow-2'
$c += FlowBox 'Form Pembelian' 250 148 150
$c += Txt '->' 412 162 56 14 $acc 700 'center' 'flow-arrow-3'
$c += FlowBox 'Sheet katalog' 476 148 150
$c += Vec 'flow-down-2' 325 210 'M 0 0 V 20' $sec 1.6
$c += FlowBox 'Sheet biaya' 250 240 150
$c += Txt '->' 412 254 56 14 $acc 700 'center' 'flow-arrow-4'
$c += FlowBox 'Riwayat harga' 476 240 150

$c += Txt 'Pintu masuk' 24 320 200 11 $acc 700 'left' 'flow-legend-1'
$c += Txt '1  Ikon Pembelian di header kiri Home (TopStart)' 24 340 520 11 $sec 400 'left' 'flow-l1'
$c += Txt '2  Baris Pembelian di Pengaturan (jalur kedua)' 24 360 520 11 $sec 400 'left' 'flow-l2'
$c += Txt 'Back' 24 392 200 11 $acc 700 'left' 'flow-legend-2'
$c += Txt 'Form -> Pembelian (konfirmasi bila ada isian), Pembelian -> Home atau Pengaturan sesuai asal.' 24 412 700 11 $sec 400 'left' 'flow-l3'
$c += Txt 'Sheet katalog / biaya -> kembali ke form tanpa kehilangan isian.' 24 432 700 11 $sec 400 'left' 'flow-l4'
$c += Hotspot 'hot-flow-home' 24 56 150 48
$c += Hotspot 'hot-flow-purchases' 24 148 150 48
$c += Hotspot 'hot-flow-form' 250 148 150 48
$c += Hotspot 'hot-flow-picker' 476 148 150 48
$c += Hotspot 'hot-flow-costs' 250 240 150 48
$c += Hotspot 'hot-flow-history' 476 240 150 48
Screen '13 Alur navigasi' 420 2768 760 520 $c

# =============================================================== 14 TOKEN & TIPOGRAFI
$c = @()
$c += Txt 'Token warna' 16 16 240 15 $pri 700 'left' 'tok-title'
$c += Txt 'DarkOrderColors - default gelap' 16 38 300 10 $sec 400 'left' 'tok-sub'

$swatches = @(
    @('background', $bg, '#0B0B0B'),
    @('card', $card, '#171717'),
    @('elevated', $elev, '#232323'),
    @('input', $input, '#262626'),
    @('divider', $div, '#282828'),
    @('textPrimary', $pri, '#F5F5F5'),
    @('textSecondary', $sec, '#8E8E93'),
    @('accent', $acc, '#25D366'),
    @('warn', $warn, '#FFC53D'),
    @('danger', $danger, '#FF7A6E')
)
$sy = 60
foreach ($sw in $swatches) {
    $nm = [string]$sw[0]; $col = [string]$sw[1]; $hex = [string]$sw[2]
    $c += Rect ('sw-' + $nm) 16 $sy 36 28 $col 6 @{ stroke = $border; strokeWeight = 1 }
    $c += Txt $nm 62 ($sy + 2) 150 11 $pri 600 'left' ('sw-t-' + $nm)
    $c += Txt $hex 62 ($sy + 16) 120 10 $sec 400 'left' ('sw-h-' + $nm)
    $sy += 38
}

$c += Txt 'Tipografi' 16 460 240 15 $pri 700 'left' 'type-title'
$c += Txt 'Display 26 / 700' 16 486 300 26 $pri 700 'left' 'type-1'
$c += Txt 'Title 17 / 700' 16 522 300 17 $pri 700 'left' 'type-2'
$c += Txt 'Body 14 / 400  -  teks isi' 16 550 300 14 $pri 400 'left' 'type-3'
$c += Txt 'Label 11 / 600  -  label field' 16 574 300 11 $sec 600 'left' 'type-4'
$c += Txt 'Caption 10 / 400  -  bantuan' 16 594 300 10 $sec 400 'left' 'type-5'
$c += Txt 'Angka uang: Inter tnum bila tersedia' 16 614 300 10 $sec 400 'left' 'type-6'

$c += Txt 'Bentuk dan jarak' 16 648 240 15 $pri 700 'left' 'shape-title'
$c += Txt 'Kartu 14 dp - tombol 12-14 dp - chip 999 dp' 16 672 320 10 $sec 400 'left' 'shape-1'
$c += Txt 'Padding layar 16 dp - jarak antar kartu 8-14 dp' 16 690 320 10 $sec 400 'left' 'shape-2'
$c += Txt 'Tap target minimum 48 dp' 16 708 320 10 $sec 400 'left' 'shape-3'

$c += Txt 'Penanda' 16 744 240 15 $pri 700 'left' 'mark-title'
$legend = @(
    '1  Ikon Pembelian di header Home (TopStart)',
    '2  Chip periode milik layar Pembelian, default Bulan ini',
    '3  Sisa bayar selalu semua waktu, tidak ikut periode',
    '4  Barang hanya dari katalog, tanpa input nama bebas',
    '5  Label sumber harga: terakhir / pemasok lain / manual',
    '6  Switch Tampilkan di form order, default ON',
    '7  Tombol footer aktif walau 0 terpilih',
    '8  Total dan status dihitung Rust, bukan Compose'
)
$ly = 768
foreach ($l in $legend) {
    $c += Txt $l 16 $ly 328 9 $sec 400 'left' ('legend-' + $ly)
    $ly += 16
}
Screen '14 Token, tipografi, dan penanda' 0 2768 360 1000 $c

# =============================================================== 15 CATATAN KEPUTUSAN
$c = @()
$c += Txt 'Keputusan yang terlihat di desain ini' 24 20 460 16 $pri 700 'left' 'dec-title'

$decisions = @(
    'Pintu masuk: ikon Pembelian di TopStart Home; Laporan tetap di TopEnd.',
    'Bottom bar tidak ditambah tab: Beranda / + / Pengaturan.',
    'Layar Pembelian punya chip periode sendiri, default Bulan ini.',
    'Kartu Sisa bayar (semua) sengaja tidak difilter periode.',
    'Barang pembelian hanya produk katalog: tidak ada input nama bebas.',
    'Sheet pemilih: multi-pilih, pencarian, urutan position katalog.',
    'Baris yang sudah masuk daftar diberi label sudah di daftar.',
    'Pemasok wajib diisi; isi otomatis harga tetap 3 lapis (lapis tanpa pemasok hanya data lama).',
    'Harga jual katalog tidak pernah dipakai sebagai harga kulakan.',
    'Form katalog: Satuan beli + switch Tampilkan di form order (default ON).',
    'Bahan boleh tanpa harga jual; daftar menampilkan - bukan Rp 0.',
    'Qty desimal maks 3 angka (qty_milli), tanpa float.',
    'Total, subtotal, dan status bayar dihitung di Rust.',
    'Tidak ada copywriting laba/untung di v1.',
    'Import/export ikut membawa purchases + purchase_items (FORMAT_VERSION 2).'
)
$dy = 56
foreach ($d in $decisions) {
    $c += Ell ('bullet-' + $dy) 24 $dy 4 4 $acc
    $c += Txt $d 38 $dy 440 11 $sec 400 'left' ('dec-' + $dy)
    $dy += 30
}

$c += Rect 'dec-note' 24 528 460 1 $div
$c += Txt 'Sumber: docs/pembelian-ux-plan.md' 24 542 460 11 $acc 600 'left' 'dec-src'
$c += Txt 'Belum termasuk di v1: stok, jatuh tempo utang, foto nota, tab Laporan.' 24 562 460 10 $sec 400 'left' 'dec-later'
Screen '15 Catatan keputusan' 1260 2768 520 620 $c

# ------------------------------------------------------------------- eksekusi
function Write-ScriptFile([object[]]$items, [string]$name) {
    $lines = New-Object System.Collections.Generic.List[string]
    $labels = New-Object System.Collections.Generic.List[string]
    foreach ($cmd in $items) {
        $obj = [ordered]@{ command = $cmd.command; params = $cmd.params }
        $lines.Add(($obj | ConvertTo-Json -Depth 40 -Compress))
        $labels.Add($cmd.label)
    }
    $path = Join-Path ([System.IO.Path]::GetTempPath()) $name
    [System.IO.File]::WriteAllLines($path, $lines, (New-Object System.Text.UTF8Encoding($false)))
    return [pscustomobject]@{ path = $path; labels = $labels }
}

function Invoke-Figcraft([string]$scriptPath, $labels, [string[]]$extraArgs) {
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $runOutput = & $FigcraftCli run $scriptPath @extraArgs 2>&1
    $code = $LASTEXITCODE
    $ErrorActionPreference = $prevEap

    if ($code -ne 0) {
        $err = ($runOutput | Out-String)
        if ($err -match 'step (\d+)') {
            $i = [int]$Matches[1]
            if ($i -lt $labels.Count) {
                Write-Host ("GAGAL di step {0} - {1}" -f $i, $labels[$i]) -ForegroundColor Red
            }
        }
        Write-Host $err
        exit $code
    }
}

$outDir = Split-Path -Parent $Out
if (-not (Test-Path $outDir)) { New-Item -ItemType Directory -Path $outDir -Force | Out-Null }

$tmpDir = Join-Path ([System.IO.Path]::GetTempPath()) 'figcraft-pembelian'
if (-not (Test-Path $tmpDir)) { New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null }

# ---------------------------------------------------------------- tahap 1: layar
$stage1 = Write-ScriptFile $script:cmds 'figcraft-pembelian-1.jsonl'
$stage1File = Join-Path $tmpDir 'stage1.figcraft'

Write-Host ("layar: {0} perintah  ->  {1}" -f $script:cmds.Count, $Out)
Invoke-Figcraft $stage1.path $stage1.labels @('--out', $stage1File)

# ------------------------------------------------------------ tahap 2: prototipe
# Id node baru diketahui setelah tahap 1, jadi peta nama -> id dibaca dari
# hasil konversi JSON. Dengan begitu interaksi tidak bergantung pada urutan id.
$dump = Join-Path $tmpDir 'stage1.json'
$prevEap = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
& $FigcraftCli convert $stage1File $dump 2>&1 | Out-Null
$code = $LASTEXITCODE
$ErrorActionPreference = $prevEap
if ($code -ne 0 -or -not (Test-Path $dump)) { throw 'konversi tahap 1 ke JSON gagal' }

$doc = [System.IO.File]::ReadAllText($dump, [System.Text.Encoding]::UTF8) | ConvertFrom-Json
$idByName = @{}
foreach ($prop in $doc.nodes.PSObject.Properties) {
    $n = $prop.Value
    if ($n.name) { $idByName[[string]$n.name] = [int]$n.id }
}

function Id-Of([string]$name) {
    if (-not $idByName.ContainsKey($name)) {
        throw "node '$name' tidak ditemukan; periksa tabel \$proto"
    }
    return $idByName[$name]
}

$proto = @(
    # Home -> Pembelian / Pengaturan
    @{ from = 'hot-home-purchases'; to = '02 Pembelian - daftar dan ringkasan'; fx = 'pushLeft' }
    # Pembelian
    @{ from = 'hot-purchases-back'; to = '01 Home - ikon Pembelian di header kiri'; fx = 'pushRight' }
    @{ from = 'hot-purchases-new'; to = '03 Form Pembelian - baru'; fx = 'pushLeft' }
    @{ from = 'hot-purchases-row'; to = '03 Form Pembelian - baru'; fx = 'pushLeft' }
    # Form Pembelian
    @{ from = 'hot-form-back'; to = '02 Pembelian - daftar dan ringkasan'; fx = 'pushRight' }
    @{ from = 'hot-form-picker'; to = '04 Sheet Pilih dari katalog'; fx = 'sheetUp' }
    @{ from = 'hot-form-costs'; to = '05 Sheet biaya lain dan diskon'; fx = 'sheetUp' }
    @{ from = 'hot-form-history'; to = '09 Sheet riwayat harga per pemasok'; fx = 'sheetUp' }
    @{ from = 'hot-form-save'; to = '02 Pembelian - daftar dan ringkasan'; fx = 'pushRight' }
    # Sheet
    @{ from = 'hot-picker-cancel'; to = '03 Form Pembelian - baru'; fx = 'sheetDown' }
    @{ from = 'hot-picker-confirm'; to = '03 Form Pembelian - baru'; fx = 'sheetDown' }
    @{ from = 'hot-cost-close'; to = '03 Form Pembelian - baru'; fx = 'sheetDown' }
    @{ from = 'hot-cost-apply'; to = '03 Form Pembelian - baru'; fx = 'sheetDown' }
    @{ from = 'hot-hist-x'; to = '03 Form Pembelian - baru'; fx = 'sheetDown' }
    @{ from = 'hot-hist-close'; to = '03 Form Pembelian - baru'; fx = 'sheetDown' }
    # Pengaturan
    @{ from = 'hot-settings-back'; to = '01 Home - ikon Pembelian di header kiri'; fx = 'pushRight' }
    @{ from = 'hot-settings-purchases'; to = '02 Pembelian - daftar dan ringkasan'; fx = 'pushLeft' }
    # Katalog. Urutan penting: layar 11 harus masuk prototipe lebih dulu lewat
    # hot-catalog-back, baru sheet 07/08 menyambung ke sana. Kalau dibalik,
    # FigCraft menganggap 07/08 belum punya kabel dan memulai flow kedua.
    @{ from = 'hot-catalog-back'; to = '02 Pembelian - daftar dan ringkasan'; fx = 'pushRight' }
    @{ from = 'hot-catalog-newproduct'; to = '07 Katalog - produk jualan'; fx = 'sheetUp' }
    @{ from = 'hot-cat-sale-save'; to = '11 Katalog - label bahan di daftar'; fx = 'sheetDown' }
    @{ from = 'hot-cat-sale-cancel'; to = '11 Katalog - label bahan di daftar'; fx = 'sheetDown' }
    @{ from = 'hot-cat-mat-save'; to = '11 Katalog - label bahan di daftar'; fx = 'sheetDown' }
    @{ from = 'hot-cat-mat-cancel'; to = '11 Katalog - label bahan di daftar'; fx = 'sheetDown' }
    # Keadaan kosong/gagal
    @{ from = 'hot-state-empty-cta'; to = '03 Form Pembelian - baru'; fx = 'pushLeft' }
    @{ from = 'hot-state-period-cta'; to = '02 Pembelian - daftar dan ringkasan'; fx = 'dissolve' }
    @{ from = 'hot-state-retry'; to = '02 Pembelian - daftar dan ringkasan'; fx = 'dissolve' }
    @{ from = 'hot-state-catalog-cta'; to = '11 Katalog - label bahan di daftar'; fx = 'pushLeft' }
    # Tablet
    @{ from = 'hot-tablet-back'; to = '02 Pembelian - daftar dan ringkasan'; fx = 'pushRight' }
    @{ from = 'hot-tablet-save'; to = '02 Pembelian - daftar dan ringkasan'; fx = 'pushRight' }
    # Peta alur -> layar sebenarnya
    @{ from = 'hot-flow-home'; to = '01 Home - ikon Pembelian di header kiri'; fx = 'dissolve' }
    @{ from = 'hot-flow-purchases'; to = '02 Pembelian - daftar dan ringkasan'; fx = 'dissolve' }
    @{ from = 'hot-flow-form'; to = '03 Form Pembelian - baru'; fx = 'dissolve' }
    @{ from = 'hot-flow-picker'; to = '04 Sheet Pilih dari katalog'; fx = 'dissolve' }
    @{ from = 'hot-flow-costs'; to = '05 Sheet biaya lain dan diskon'; fx = 'dissolve' }
    @{ from = 'hot-flow-history'; to = '09 Sheet riwayat harga per pemasok'; fx = 'dissolve' }
)

$motion = @{
    pushLeft   = @{ transition = @{ type = 'push'; direction = 'left' };  durationMs = 280 }
    pushRight  = @{ transition = @{ type = 'push'; direction = 'right' }; durationMs = 260 }
    sheetUp    = @{ transition = @{ type = 'moveIn'; direction = 'bottom' }; durationMs = 240 }
    sheetDown  = @{ transition = @{ type = 'moveOut'; direction = 'bottom' }; durationMs = 220 }
    dissolve   = @{ transition = @{ type = 'dissolve' }; durationMs = 200 }
}

$stage2cmds = New-Object System.Collections.Generic.List[object]
foreach ($p in $proto) {
    $src = Id-Of $p.from
    $dst = Id-Of $p.to
    $fx = $motion[$p.fx]
    $stage2cmds.Add([pscustomobject]@{
        label   = ('interaksi ' + $p.from)
        command = 'proto.interaction.add'
        params  = @{
            id         = $src
            trigger    = @{ type = 'onClick' }
            action     = @{ type = 'navigate'; dest = $dst }
            transition = $fx.transition
            durationMs = $fx.durationMs
            easing     = 'easeOut'
        }
    })
}

$homeId = Id-Of '01 Home - ikon Pembelian di header kiri'
$stage2cmds.Add([pscustomobject]@{
    label   = 'nama alur'
    command = 'proto.flow.rename'
    params  = @{
        start       = $homeId
        name        = 'Alur pembelian'
        description = 'Home -> Pembelian -> Form -> Sheet -> Simpan. Setiap kotak di frame 13 juga bisa diketuk.'
        formatted   = $false
    }
})

if (-not $NoPrototypeHtml) {
    $htmlDir = Split-Path -Parent $PrototypeHtml
    if (-not (Test-Path $htmlDir)) { New-Item -ItemType Directory -Path $htmlDir -Force | Out-Null }
    $stage2cmds.Add([pscustomobject]@{
        label   = 'ekspor prototype HTML'
        command = 'file.exportPrototypeHtml'
        params  = @{ path = $PrototypeHtml }
    })
}

$stage2 = Write-ScriptFile $stage2cmds 'figcraft-pembelian-2.jsonl'
Invoke-Figcraft $stage2.path $stage2.labels @('--in', $stage1File, '--out', $Out)

$file = Get-Item $Out
Write-Host ("OK  {0}  {1:N0} KB  ({2} interaksi)" -f $file.Name, ($file.Length / 1KB), $proto.Count)
Write-Host ("skrip: {0}" -f $stage2.path)
if (-not $NoPrototypeHtml -and (Test-Path $PrototypeHtml)) {
    $html = Get-Item $PrototypeHtml
    Write-Host ("prototipe HTML: {0}  {1:N0} KB" -f $html.Name, ($html.Length / 1KB))
}

# ------------------------------------------------------- tahap 3: cek prototipe
# FigCraft memulai flow baru setiap kali sebuah kabel pertama menghubungkan dua
# layar yang belum punya kabel. Urutan $proto disusun agar hanya ada satu flow;
# pemeriksaan ini menangkap kalau urutan itu berubah tanpa disadari.
$finalDump = Join-Path $tmpDir 'final.json'
$prevEap = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
& $FigcraftCli convert $Out $finalDump 2>&1 | Out-Null
$code = $LASTEXITCODE
$ErrorActionPreference = $prevEap
if ($code -ne 0 -or -not (Test-Path $finalDump)) { throw 'konversi hasil akhir ke JSON gagal' }

$final = [System.IO.File]::ReadAllText($finalDump, [System.Text.Encoding]::UTF8) | ConvertFrom-Json
$pageId = [int](@($final.pages)[0])
$page = $final.nodes.PSObject.Properties | Where-Object { [int]$_.Value.id -eq $pageId } | ForEach-Object { $_.Value }
if (-not $page) { throw ("halaman {0} tidak ada di dump" -f $pageId) }
$flows = @($page.flows)
$idToName = @{}
foreach ($prop in $final.nodes.PSObject.Properties) {
    if ($prop.Value.name) { $idToName[[string]$prop.Value.id] = [string]$prop.Value.name }
}

$problems = New-Object System.Collections.Generic.List[string]
if ($flows.Count -ne 1) {
    foreach ($f in $flows) {
        $startName = if ($idToName.ContainsKey([string]$f.start)) { $idToName[[string]$f.start] } else { $f.start }
        $problems.Add(("flow tambahan: '{0}' mulai di {1}" -f $f.name, $startName))
    }
}
$startName = if ($idToName.ContainsKey([string]$flows[0].start)) { $idToName[[string]$flows[0].start] } else { '' }
if ($startName -ne '01 Home - ikon Pembelian di header kiri') {
    $problems.Add(("flow harus mulai di Home, bukan di '{0}'" -f $startName))
}

$hotspots = @($final.nodes.PSObject.Properties | Where-Object { $_.Value.name -like 'hot-*' } | ForEach-Object { $_.Value })
foreach ($h in $hotspots) {
    if (-not $h.interactions -or @($h.interactions).Count -eq 0) {
        $problems.Add(("hotspot tanpa interaksi: {0}" -f $h.name))
        continue
    }
    foreach ($it in @($h.interactions)) {
        foreach ($a in @($it.actions)) {
            if ($a.type -ne 'navigate') { continue }
            $target = $final.nodes.PSObject.Properties | Where-Object { [int]$_.Value.id -eq [int]$a.dest }
            if (-not $target) {
                $problems.Add(("tujuan hilang: {0} -> {1}" -f $h.name, $a.dest))
            } elseif ($target.Value.type -ne 'frame') {
                $problems.Add(("tujuan bukan layar: {0} -> {1} ({2})" -f $h.name, $target.Value.name, $target.Value.type))
            }
        }
    }
}

if ($problems.Count -eq 0) {
    Write-Host ("prototipe: 1 flow '{0}', {1} hotspot aktif" -f $flows[0].name, $hotspots.Count)
} else {
    foreach ($p in $problems) { Write-Host ("  - " + $p) -ForegroundColor Yellow }
    Write-Host ("{0} masalah prototipe" -f $problems.Count) -ForegroundColor Yellow
    exit 1
}

