param(
    [string]$ToolchainDir = ""
)

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $MyInvocation.MyCommand.Path

$jdkBin = $null
$candidates = @()
if ($ToolchainDir) { $candidates += $ToolchainDir }
if ($env:ANDROID_TOOLCHAIN_DIR) { $candidates += $env:ANDROID_TOOLCHAIN_DIR }
$candidates += (Join-Path $root "android-toolchain")
foreach ($cand in $candidates) {
    $j = Join-Path $cand "jdk\bin"
    if (Test-Path (Join-Path $j "javac.exe")) { $jdkBin = $j; break }
}
if (-not $jdkBin) {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\javac.exe"))) {
        $jdkBin = Join-Path $env:JAVA_HOME "bin"
    } else {
        $jc = Get-Command javac.exe -ErrorAction SilentlyContinue
        if ($jc) { $jdkBin = Split-Path -Parent $jc.Source }
    }
}
if (-not $jdkBin) { throw "JDK não encontrado. Configure JAVA_HOME, adicione javac ao PATH ou informe -ToolchainDir." }

$previewClasses = Join-Path $root "build\preview-classes"
New-Item -ItemType Directory -Force -Path $previewClasses | Out-Null

$coreFiles = @(Get-ChildItem (Join-Path $root "shared-core\src") -Filter "*.java" -Recurse | ForEach-Object { $_.FullName })
$files = $coreFiles + @((Join-Path $root "tools\DesktopPreview.java"))

& "$jdkBin\javac.exe" --release 11 -encoding UTF-8 -d $previewClasses $files
if ($LASTEXITCODE -ne 0) { throw "Falha ao compilar preview" }

& "$jdkBin\java.exe" -cp $previewClasses DesktopPreview $root
