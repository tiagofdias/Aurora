<#
.SYNOPSIS
  Downloads the three video engines (MDK, libmpv and libVLC) and puts them
  next to the Aurora executable, optionally building the app first.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\setup-windows.ps1 -Build
  .\target\release\aurora-iptv.exe
#>
param(
    # Folder that receives the engine DLLs. Aurora looks in an "engines"
    # folder beside its .exe, then beside the .exe itself.
    [string]$Dest = (Join-Path $PSScriptRoot "..\target\release\engines"),
    # Run "cargo build --release" before fetching the engines.
    [switch]$Build,
    # Download again even if the DLLs are already there.
    [switch]$Force
)

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"

$MdkUrl = "https://sourceforge.net/projects/mdk-sdk/files/nightly/mdk-sdk-windows-desktop-vs2022.7z/download"
$MpvRss = "https://sourceforge.net/projects/mpv-player-windows/rss?path=/libmpv"
$VlcVersion = "3.0.24"
$VlcUrl = "https://api.nuget.org/v3-flatcontainer/videolan.libvlc.windows/$VlcVersion/videolan.libvlc.windows.$VlcVersion.nupkg"
# VLC plugin folders Aurora never uses: streaming out, visualisations, Lua.
$VlcSkip = @("access_output", "stream_out", "mux", "visualization", "video_splitter", "services_discovery", "lua", "gui", "control")

function Step($text) { Write-Host "==> $text" -ForegroundColor Yellow }

function Download($url, $out) {
    # curl.exe ships with Windows 10 1803+ and follows SourceForge's redirects.
    & curl.exe -fL --retry 3 -o $out $url
    if ($LASTEXITCODE -ne 0) { throw "Download failed: $url" }
}

function Find-SevenZip($work) {
    foreach ($p in @("$env:ProgramFiles\7-Zip\7z.exe", "${env:ProgramFiles(x86)}\7-Zip\7z.exe")) {
        if ($p -and (Test-Path $p)) { return $p }
    }
    $cmd = Get-Command 7z.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    # The official stand-alone 7z extractor, about 600 KB.
    $seven = Join-Path $work "7zr.exe"
    Step "Fetching the 7-Zip extractor"
    Download "https://www.7-zip.org/a/7zr.exe" $seven
    return $seven
}

$root = Resolve-Path (Join-Path $PSScriptRoot "..")
if ($Build) {
    Step "Building Aurora (release)"
    Push-Location $root
    try {
        & cargo build --release
        if ($LASTEXITCODE -ne 0) { throw "cargo build failed" }
    } finally { Pop-Location }
}

New-Item -ItemType Directory -Force -Path $Dest | Out-Null
$Dest = (Resolve-Path $Dest).Path
$work = Join-Path ([IO.Path]::GetTempPath()) ("aurora-engines-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $work | Out-Null

try {
    $seven = $null

    # --- MDK (default engine) -------------------------------------------------
    if ($Force -or -not (Test-Path (Join-Path $Dest "mdk.dll"))) {
        Step "Downloading MDK"
        $mdk7z = Join-Path $work "mdk.7z"
        Download $MdkUrl $mdk7z
        if (-not $seven) { $seven = Find-SevenZip $work }
        & $seven x -y "-o$work\mdk" $mdk7z | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "Could not extract MDK" }
        $bin = Join-Path $work "mdk\mdk-sdk\bin\x64"
        foreach ($dll in @("mdk.dll", "ffmpeg-8.dll", "libass.dll")) {
            Copy-Item (Join-Path $bin $dll) $Dest -Force
        }
        Write-Host "    MDK installed"
    } else { Write-Host "    MDK already present" }

    # --- libmpv (second engine) -----------------------------------------------
    if ($Force -or -not (Test-Path (Join-Path $Dest "libmpv-2.dll"))) {
        Step "Finding the latest libmpv build"
        $rss = Join-Path $work "mpv.rss"
        Download $MpvRss $rss
        $m = Select-String -Path $rss -Pattern "https://sourceforge\.net/projects/mpv-player-windows/files/libmpv/(mpv-dev-x86_64-\d{8}-git-[0-9a-f]+\.7z)/download" |
             Select-Object -First 1
        if (-not $m) { throw "No libmpv build found in the SourceForge feed" }
        $name = $m.Matches[0].Groups[1].Value
        Step "Downloading $name"
        $mpv7z = Join-Path $work "mpv.7z"
        Download $m.Matches[0].Value $mpv7z
        if (-not $seven) { $seven = Find-SevenZip $work }
        & $seven x -y "-o$work\mpv" $mpv7z libmpv-2.dll | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "Could not extract libmpv" }
        Copy-Item (Join-Path $work "mpv\libmpv-2.dll") $Dest -Force
        Write-Host "    libmpv installed"
    } else { Write-Host "    libmpv already present" }

    # --- libVLC (third engine) ------------------------------------------------
    $vlcDir = Join-Path $Dest "vlc"
    if ($Force -or -not (Test-Path (Join-Path $vlcDir "libvlc.dll"))) {
        Step "Downloading libVLC $VlcVersion"
        $pkg = Join-Path $work "vlc.zip"
        Download $VlcUrl $pkg
        Expand-Archive -Path $pkg -DestinationPath (Join-Path $work "vlc") -Force
        $src = Join-Path $work "vlc\build\x64"
        New-Item -ItemType Directory -Force -Path $vlcDir | Out-Null
        Copy-Item (Join-Path $src "libvlc.dll"), (Join-Path $src "libvlccore.dll") $vlcDir -Force
        if (Test-Path (Join-Path $vlcDir "plugins")) { Remove-Item -Recurse -Force (Join-Path $vlcDir "plugins") }
        Copy-Item -Recurse (Join-Path $src "plugins") $vlcDir -Force
        foreach ($d in $VlcSkip) {
            $p = Join-Path $vlcDir "plugins\$d"
            if (Test-Path $p) { Remove-Item -Recurse -Force $p }
        }
        Write-Host "    libVLC installed"
    } else { Write-Host "    libVLC already present" }
}
finally {
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}

Step "Done. Engines are in $Dest"
