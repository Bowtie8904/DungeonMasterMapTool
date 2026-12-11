param(
    [string] $AppImage = (Join-Path $PSScriptRoot '..\dist\DungeonMasterMapTool')
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$root = Split-Path $PSScriptRoot -Parent
$AppImage = (Resolve-Path -LiteralPath $AppImage).Path

function Assert-File([string] $Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "Package is missing required file: $Path"
    }
}

foreach ($file in @(
    'DungeonMasterMapTool.exe',
    'DungeonMasterMapTool-Compatibility.exe',
    'README.md',
    'runtime\bin\server\jvm.dll',
    'runtime\lib\modules',
    'app\DungeonMasterMapTool.cfg',
    'app\DungeonMasterMapTool-Compatibility.cfg',
    'app\DungeonMasterMapTool.jar'
)) {
    Assert-File (Join-Path $AppImage $file)
}

$categories = @('ancestries', 'armor', 'classes', 'communities', 'consumables',
    'domain-cards', 'items', 'transformations', 'weapons')
# Each catalog is a folder with _category.json and one JSON file per entry; every file must ship unchanged.
# They ship as app\dmmap-daggerheart-shipped. The app copies them into its own app\dmmap-daggerheart, which the
# package must not contain: extracting an update over an installation then never replaces entries the DM saved.
if (Test-Path -LiteralPath (Join-Path $AppImage 'app\dmmap-daggerheart')) {
    throw "Package must not contain app\dmmap-daggerheart (the DM's working catalog folder); ship app\dmmap-daggerheart-shipped"
}
$catalogFiles = 0
# The shared texts file at the catalog root ships unchanged too (hosting does not start without it).
$texts = Join-Path $root 'dmmap-daggerheart\texts.json'
$packagedTexts = Join-Path $AppImage 'app\dmmap-daggerheart-shipped\texts.json'
Assert-File $texts
Assert-File $packagedTexts
if ((Get-FileHash -LiteralPath $texts -Algorithm SHA256).Hash -ne (Get-FileHash -LiteralPath $packagedTexts -Algorithm SHA256).Hash) {
    throw "Packaged texts file differs from source: dmmap-daggerheart-shipped\texts.json"
}
$textsHeader = Get-Content -LiteralPath $packagedTexts -Raw -Encoding UTF8 | ConvertFrom-Json
if ($textsHeader.format -ne 'dmmap-daggerheart-texts') {
    throw "Packaged texts file is invalid: dmmap-daggerheart-shipped\texts.json"
}
$catalogFiles += 1
foreach ($category in $categories) {
    $folder = Join-Path $root "dmmap-daggerheart\$category"
    $packagedFolder = Join-Path $AppImage "app\dmmap-daggerheart-shipped\$category"
    Assert-File (Join-Path $folder '_category.json')
    Assert-File (Join-Path $packagedFolder '_category.json')
    $sources = @(Get-ChildItem -LiteralPath $folder -File -Filter '*.json')
    $packagedFiles = @(Get-ChildItem -LiteralPath $packagedFolder -File -Filter '*.json')
    if ($sources.Count -ne $packagedFiles.Count) {
        throw "Packaged catalog dmmap-daggerheart-shipped\$category has $($packagedFiles.Count) files, the source $($sources.Count)"
    }
    foreach ($file in $sources) {
        $relative = "$category\$($file.Name)"
        $packaged = Join-Path $packagedFolder $file.Name
        Assert-File $packaged
        if ((Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash -ne
            (Get-FileHash -LiteralPath $packaged -Algorithm SHA256).Hash) {
            throw "Packaged catalog file differs from source: dmmap-daggerheart-shipped\$relative"
        }
    }
    $header = Get-Content -LiteralPath (Join-Path $packagedFolder '_category.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($header.format -ne 'dmmap-daggerheart' -or $header.category -ne $category -or $sources.Count -lt 2) {
        throw "Packaged catalog is invalid or empty: dmmap-daggerheart-shipped\$category"
    }
    $catalogFiles += $sources.Count
}

$archive = [System.IO.Compression.ZipFile]::OpenRead((Join-Path $AppImage 'app\DungeonMasterMapTool.jar'))
$sha = [System.Security.Cryptography.SHA256]::Create()
try {
    $resources = (Resolve-Path -LiteralPath (Join-Path $root 'src\main\resources')).Path
    $files = @(Get-ChildItem -LiteralPath $resources -Recurse -File)
    foreach ($file in $files) {
        $relative = $file.FullName.Substring($resources.Length + 1).Replace('\', '/')
        $entry = $archive.GetEntry($relative)
        if ($null -eq $entry) {
            throw "Packaged JAR is missing application resource: $relative"
        }
        $stream = $entry.Open()
        try {
            $actual = [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-', '')
        } finally {
            $stream.Dispose()
        }
        if ($actual -ne (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash) {
            throw "Packaged resource differs from source: $relative"
        }
    }
    foreach ($required in @('web/index.html', 'dmmt/icon.png', 'dmmt/ui/dark.css',
        'condition-icons/cond_invisible_round.png', 'condition-icons/cond_restrained_round.png',
        'condition-icons/cond_concentrating_round.png', 'web/condition-icons/cond_bleeding_round.png')) {
        if ($null -eq $archive.GetEntry($required)) {
            throw "Packaged JAR is missing required UI resource: $required"
        }
    }
    # The native dice physics (Wasmtime, downloaded by the Maven profile wasmtime-windows-x64); without it the DM app
    # falls back to the much slower pure-Java engine.
    $dll = $archive.GetEntry('dice/native/windows-x64/wasmtime.dll')
    if ($null -eq $dll -or $dll.Length -lt 1000000) {
        throw 'Packaged JAR is missing the native dice physics: dice/native/windows-x64/wasmtime.dll'
    }
    $reader = [System.IO.StreamReader]::new($archive.GetEntry('web/index.html').Open())
    try {
        $html = $reader.ReadToEnd()
    } finally {
        $reader.Dispose()
    }
    $references = [regex]::Matches($html, '(?:src|href)=["''](/[^"'']+)["'']')
    if ($references.Count -eq 0) {
        throw 'Packaged browser HTML has no asset references.'
    }
    foreach ($reference in $references) {
        $asset = 'web' + $reference.Groups[1].Value
        if ($null -eq $archive.GetEntry($asset)) {
            throw "Packaged HTML references a missing asset: $asset"
        }
    }
    Write-Output "Package resources verified: $($categories.Count) catalogs ($catalogFiles files), $($files.Count) classpath resources, $($references.Count) HTML asset references, both EXEs and bundled runtime."
} finally {
    $sha.Dispose()
    $archive.Dispose()
}
