# Non-root low-token diagnostic bundler for XXMI-Droid (Windows PowerShell)
param(
    [string]$DeviceSerial = "",
    [string]$RemoteLogDir = "/sdcard/XXMI-Droid/logs",
    [string]$OutDir = ".\diag_bundles",
    [switch]$IncludeClip
)

$ErrorActionPreference = "Stop"
$ts = Get-Date -Format "yyyyMMdd_HHmmss"
$tmpDir = Join-Path $OutDir "_bundle_tmp_$ts"
New-Item -ItemType Directory -Force -Path $tmpDir | Out-Null

$adb = "adb"
$adbArgs = @()
if ($DeviceSerial -ne "") { $adbArgs += @("-s", $DeviceSerial) }

Write-Host "[1/5] Writing meta.txt..."
$gitSha = (git rev-parse --short HEAD 2>$null)
if (-not $gitSha) { $gitSha = "nogit" }
$meta = @(
    "timestamp=$ts",
    "git_sha=$gitSha",
    "device=$(& $adb @adbArgs shell getprop ro.product.model 2>$null)",
    "android_sdk=$(& $adb @adbArgs shell getprop ro.build.version.sdk 2>$null)"
) -join "`n"
[IO.File]::WriteAllText((Join-Path (Resolve-Path $tmpDir).Path "meta.txt"), $meta, [Text.UTF8Encoding]::new($false))

Write-Host "[2/5] Capturing filtered logcat slices (head 120 / tail 200 / summary)..."
$fullLog = Join-Path $tmpDir "_raw_logcat.txt"
& $adb @adbArgs logcat -d -v time > $fullLog
Get-Content $fullLog -TotalCount 120 | Set-Content (Join-Path $tmpDir "logcat_head.txt")
Get-Content $fullLog -Tail 200       | Set-Content (Join-Path $tmpDir "logcat_tail.txt")
Select-String -Path $fullLog -Pattern "XXMI_VK|ShadowHook|libvulkan|FATAL|SecurityException|dlopen|SIGSEGV" |
    Select-Object -First 150 | ForEach-Object { $_.Line } |
    Set-Content (Join-Path $tmpDir "summary.txt")
Remove-Item $fullLog -Force

Write-Host "[3/5] Capturing binary-safe screenshot via cmd /c..."
$screenPath = Join-Path (Resolve-Path $tmpDir).Path "screen.png"
$serialFlag = if ($DeviceSerial -ne "") { "-s $DeviceSerial" } else { "" }
cmd /c "adb $serialFlag exec-out screencap -p > `"$screenPath`""

if ($IncludeClip) {
    Write-Host "[4/5] Recording 10s low-bitrate 720p clip..."
    & $adb @adbArgs shell "screenrecord --bit-rate 1500000 --size 720x1600 --time-limit 10 /sdcard/Download/xxmi_clip.mp4"
    & $adb @adbArgs pull /sdcard/Download/xxmi_clip.mp4 (Join-Path $tmpDir "clip.mp4") | Out-Null
    & $adb @adbArgs shell "rm -f /sdcard/Download/xxmi_clip.mp4"
}

Write-Host "[5/5] Packaging low-token diagnostic zip and cleaning temp..."
$zipPath = Join-Path $OutDir "xxmi_diag_$ts.zip"
Compress-Archive -Path "$tmpDir\*" -DestinationPath $zipPath -Force
Remove-Item $tmpDir -Recurse -Force
Write-Host "Ready (< 5 MB target): $zipPath"
