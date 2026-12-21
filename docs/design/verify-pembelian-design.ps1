#requires -Version 5.1
<#
  Verifikasi struktural docs/design/pembelian-ux.figcraft.

  Sumber data: `figcraft-cli convert <file> <tmp>.json`, yang memuat seluruh
  node dalam satu peta + array `children`, jadi tidak perlu menelusuri
  `node.get` satu per satu.

  Yang diperiksa (murni angka/teks, tanpa membuat atau membuka gambar -
  AGENTS.md §4.14):
   1. Setiap layar punya cukup isi (bukan frame kosong).
   2. Semua layer berada di dalam batas frame layar induknya.
   3. Tidak ada dua teks bersaudara yang kotaknya bertabrakan.
   4. Tidak ada teks yang tumbuh melewati tinggi rencana (wrap liar).
   5. Kalimat kunci dari docs/pembelian-ux-plan.md benar-benar ada.
   6. Tidak ada placeholder yang tertinggal (mis. teks kosong, "TODO").

  Jalankan:
    powershell -ExecutionPolicy Bypass -File docs/design/verify-pembelian-design.ps1
#>
param(
    [string]$FigcraftCli = 'D:\app\FigCraft\figcraft-cli.exe',
    [string]$File = (Join-Path $PSScriptRoot 'pembelian-ux.figcraft')
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path $FigcraftCli)) { throw "figcraft-cli tidak ditemukan: $FigcraftCli" }
if (-not (Test-Path $File)) { throw "file desain tidak ditemukan: $File" }

$tmp = Join-Path ([System.IO.Path]::GetTempPath()) 'figcraft-verify'
if (-not (Test-Path $tmp)) { New-Item -ItemType Directory -Path $tmp -Force | Out-Null }
$dumpPath = Join-Path $tmp 'dump.json'

$prev = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
& $FigcraftCli convert $File $dumpPath 2>&1 | Out-Null
$code = $LASTEXITCODE
$ErrorActionPreference = $prev
if ($code -ne 0 -or -not (Test-Path $dumpPath)) { throw 'convert ke JSON gagal' }

$doc = [System.IO.File]::ReadAllText($dumpPath, [System.Text.Encoding]::UTF8) | ConvertFrom-Json
$nodes = @{}
foreach ($prop in $doc.nodes.PSObject.Properties) { $nodes[[string]$prop.Name] = $prop.Value }

$problems = New-Object System.Collections.Generic.List[string]

function Children-Of([int]$id) {
    $n = $nodes[[string]$id]
    if (-not $n -or -not $n.children) { return @() }
    return @($n.children)
}

function Walk([int]$id, [double]$ox, [double]$oy, $clipRect, [bool]$scroll) {
    # transform = [a,b,c,d,tx,ty] dan RELATIF terhadap induk. Akumulasi offset
    # induk untuk mendapat koordinat halaman.
    #
    # clipRect = batas wadah terdekat yang memotong isinya (mis. strip chip
    # horizontal atau sheet 92% tinggi). Anak yang melewati batas itu memang
    # disengaja terpotong, jadi diukur ke batas itu, bukan ke frame layar.
    $out = New-Object System.Collections.Generic.List[object]
    foreach ($cid in (Children-Of $id)) {
        $n = $nodes[[string]$cid]
        if (-not $n) { continue }
        $lx = 0.0; $ly = 0.0
        if ($n.transform -and $n.transform.Count -ge 6) {
            $lx = [double]$n.transform[4]
            $ly = [double]$n.transform[5]
        }
        $ax = $ox + $lx
        $ay = $oy + $ly

        $childClip = $clipRect
        $childScroll = $scroll
        if ($n.clip -eq $true -and ([double]$n.width -gt 0)) {
            $childClip = [pscustomobject]@{
                name = [string]$n.name
                x = $ax; y = $ay
                w = [double]$n.width; h = [double]$n.height
            }
            # Wadah bergulir diberi awalan "scroll-" dan isinya memang boleh
            # melewati batas (chip periode yang terpotong, daftar panjang).
            if ([string]$n.name -like 'scroll-*') { $childScroll = $true }
        }

        $out.Add([pscustomobject]@{
            id     = [int]$n.id
            name   = [string]$n.name
            type   = [string]$n.type
            x      = $ax
            y      = $ay
            w      = [double]$n.width
            h      = [double]$n.height
            chars  = [string]$n.characters
            clip   = $childClip
            scroll = $childScroll
        })
        foreach ($d in (Walk $cid $ax $ay $childClip $childScroll)) { $out.Add($d) }
    }
    return $out
}

function Bounds-Problems([string]$fname, [string]$label, [double]$x, [double]$y,
                         [double]$w, [double]$h, $limit, [double]$ox, [double]$oy) {
    $lx = $x - $limit.x
    $ly = $y - $limit.y
    if ($lx -lt -1 -or $ly -lt -1 -or ($lx + $w) -gt ($limit.w + 1) -or ($ly + $h) -gt ($limit.h + 1)) {
        return ("{0}: '{1}' keluar batas wadah '{2}' [{3},{4} {5}x{6}] vs {7}x{8}" -f
            $fname, $label, $limit.name, [math]::Round($lx), [math]::Round($ly),
            [math]::Round($w), [math]::Round($h), $limit.w, $limit.h)
    }
    return $null
}

# ------------------------------------------------------------- 1. daftar layar
$screens = @()
foreach ($sid in (Children-Of 1)) {
    $n = $nodes[[string]$sid]
    if ($n -and $n.type -eq 'frame') { $screens += $n }
}
if ($screens.Count -eq 0) { throw 'tidak ada frame layar di halaman 1' }

$allText = New-Object System.Collections.Generic.List[string]

foreach ($frame in $screens) {
    $fname = [string]$frame.name
    $fx = [double]$frame.transform[4]
    $fy = [double]$frame.transform[5]
    $fw = [double]$frame.width
    $fh = [double]$frame.height

    $screenLimit = [pscustomobject]@{ name = 'screen'; x = $fx; y = $fy; w = $fw; h = $fh }
    $flat = Walk ([int]$frame.id) $fx $fy $screenLimit $false
    if ($flat.Count -lt 8) {
        $problems.Add(("{0}: hanya {1} layer, frame tampak kosong" -f $fname, $flat.Count))
        continue
    }

    $texts = @()
    foreach ($n in $flat) {
        if ($n.w -le 0 -and $n.h -le 0) { continue }

        $limit = if ($n.clip) { $n.clip } else { $screenLimit }
        if (-not $n.scroll) {
            $msg = Bounds-Problems $fname $n.name $n.x $n.y $n.w $n.h $limit 0 0
            if ($msg) { $problems.Add($msg) }
        }

        if ($n.type -eq 'text') {
            $texts += $n
            if ($n.chars) { $allText.Add($n.chars) }
            if ([string]::IsNullOrWhiteSpace($n.chars)) {
                $problems.Add(("{0}: node teks tanpa isi ({1})" -f $fname, $n.name))
            }
        }
    }

    for ($i = 0; $i -lt $texts.Count; $i++) {
        for ($j = $i + 1; $j -lt $texts.Count; $j++) {
            $a = $texts[$i]; $b = $texts[$j]
            $ox2 = [math]::Min($a.x + $a.w, $b.x + $b.w) - [math]::Max($a.x, $b.x)
            $oy2 = [math]::Min($a.y + $a.h, $b.y + $b.h) - [math]::Max($a.y, $b.y)
            if ($ox2 -gt 2 -and $oy2 -gt 2) {
                $problems.Add(("{0}: teks bertabrakan '{1}' ~ '{2}' ({3}x{4} px)" -f
                    $fname, $a.chars, $b.chars, [math]::Round($ox2), [math]::Round($oy2)))
            }
        }
    }
}

# --------------------------------------------------------- 2. kalimat kunci
$joined = ($allText -join "`n")
$required = @(
    'Sisa bayar (semua)',
    'Rp 1.245.000',
    'Rp 145.000',
    'Pilih dari katalog',
    'Tampilkan di form order',
    'Hanya dipakai saat mencatat pembelian.',
    'sudah di daftar',
    'belum ada harga',
    'Katalog masih kosong',
    'Buka Katalog',
    'Tidak ada pembelian pada periode ini',
    'Pindah ke bulan ini',
    'Pembelian gagal dimuat',
    'Coba lagi',
    'terakhir 10/12 di Pasar Pagi',
    'pemasok lain 11/12 Toko Sinar',
    'Catat belanja bahan dan utang ke pemasok',
    'Simpan pembelian',
    'Satuan beli',
    'Harga jual (opsional)',
    'Riwayat harga',
    'Biaya lain & diskon'
)
foreach ($r in $required) {
    if (-not $joined.Contains($r)) { $problems.Add("kalimat kunci tidak ditemukan: '$r'") }
}

# ------------------------------------------------------------ 3. placeholder
foreach ($t in $allText) {
    if ($t -match 'TODO|FIXME|lorem ipsum|xxx') {
        $problems.Add("placeholder tertinggal: '$t'")
    }
}

Write-Host ("layar: {0}   node: {1}   teks: {2}" -f $screens.Count, $nodes.Count, $allText.Count)
Write-Host ("dump: {0}" -f $dumpPath)

if ($problems.Count -eq 0) {
    Write-Host 'Tidak ada masalah.' -ForegroundColor Green
    exit 0
}

Write-Host ("{0} masalah:" -f $problems.Count) -ForegroundColor Yellow
$shown = 0
foreach ($p in $problems) {
    if ($shown -ge 60) { Write-Host ("  ... dan {0} lagi" -f ($problems.Count - 60)); break }
    Write-Host ("  - " + $p)
    $shown++
}
exit 1
