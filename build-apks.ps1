param(
    [string]$ToolchainDir = "",
    [string]$KeystorePath = $env:OPENLYRICS_KEYSTORE,
    [string]$KeyAlias = $env:OPENLYRICS_KEY_ALIAS,
    [string]$StorePass = $env:OPENLYRICS_STORE_PASS,
    [string]$KeyPass = $env:OPENLYRICS_KEY_PASS
)

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $MyInvocation.MyCommand.Path

function Resolve-Toolchain {
    param([string]$OverrideDir)

    $candidates = @()
    if ($OverrideDir) { $candidates += $OverrideDir }
    if ($env:ANDROID_TOOLCHAIN_DIR) { $candidates += $env:ANDROID_TOOLCHAIN_DIR }
    $candidates += (Join-Path $root "android-toolchain")

    foreach ($cand in $candidates) {
        if ($cand -and (Test-Path (Join-Path $cand "build-tools\aapt2.exe")) -and (Test-Path (Join-Path $cand "platform\android.jar"))) {
            $jdkHome = Join-Path $cand "jdk"
            $jdkBin = Join-Path $jdkHome "bin"
            if (Test-Path (Join-Path $jdkBin "javac.exe")) {
                return @{
                    JdkHome = $jdkHome
                    JdkBin = $jdkBin
                    BuildTools = Join-Path $cand "build-tools"
                    AndroidJar = Join-Path $cand "platform\android.jar"
                }
            }
        }
    }

    $sdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
    if (-not $sdkRoot -or -not (Test-Path $sdkRoot)) {
        throw "Toolchain Android não encontrado. Passe -ToolchainDir ou configure ANDROID_HOME / ANDROID_SDK_ROOT."
    }

    $btDirs = Get-ChildItem (Join-Path $sdkRoot "build-tools") -Directory | Sort-Object Name -Descending
    if (-not $btDirs) { throw "Nenhum build-tools encontrado em $sdkRoot\build-tools" }
    $btDir = $btDirs[0].FullName

    $jarPath = Join-Path $sdkRoot "platforms\android-34\android.jar"
    if (-not (Test-Path $jarPath)) {
        $platDirs = Get-ChildItem (Join-Path $sdkRoot "platforms") -Directory | Sort-Object Name -Descending
        foreach ($pd in $platDirs) {
            $candJar = Join-Path $pd.FullName "android.jar"
            if (Test-Path $candJar) { $jarPath = $candJar; break }
        }
    }
    if (-not (Test-Path $jarPath)) { throw "android.jar não encontrado em $sdkRoot\platforms" }

    $jdkHome = $env:JAVA_HOME
    $jdkBin = if ($jdkHome) { Join-Path $jdkHome "bin" } else { Split-Path -Parent (Get-Command javac.exe).Source }
    if (-not $jdkBin -or -not (Test-Path (Join-Path $jdkBin "javac.exe"))) {
        throw "JDK não encontrado. Configure JAVA_HOME ou adicione javac ao PATH."
    }
    if (-not $jdkHome) { $jdkHome = Split-Path -Parent $jdkBin }

    return @{
        JdkHome = $jdkHome
        JdkBin = $jdkBin
        BuildTools = $btDir
        AndroidJar = $jarPath
    }
}

$tc = Resolve-Toolchain -OverrideDir $ToolchainDir
$jdkBin = $tc.JdkBin
$buildTools = $tc.BuildTools
$androidJar = $tc.AndroidJar

$env:JAVA_HOME = $tc.JdkHome
$env:PATH = "$jdkBin;$buildTools;$env:PATH"

$buildDir = Join-Path $root "build"
$distDir = Join-Path $root "dist"
if (Test-Path $buildDir) { Remove-Item $buildDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$buildDir\test-classes", $distDir | Out-Null

Write-Host "1. Gerando ícones e banner Android TV..." -ForegroundColor Cyan
python (Join-Path $root "tools\generate_assets.py")
if ($LASTEXITCODE -ne 0) { throw "Falha ao gerar assets PNG" }

Write-Host "2. Compilando e executando testes automatizados (OpenLyricsTestRunner)..." -ForegroundColor Cyan
$coreFiles = @(Get-ChildItem (Join-Path $root "shared-core\src") -Filter "*.java" -Recurse | ForEach-Object { $_.FullName })
$testFiles = $coreFiles + @((Join-Path $root "tools\OpenLyricsTestRunner.java"))
& "$jdkBin\javac.exe" --release 11 -encoding UTF-8 -d "$buildDir\test-classes" $testFiles
if ($LASTEXITCODE -ne 0) { throw "Falha ao compilar shared-core + testes" }

& "$jdkBin\java.exe" -cp "$buildDir\test-classes" OpenLyricsTestRunner
if ($LASTEXITCODE -ne 0) { throw "OpenLyricsTestRunner falhou!" }

Write-Host "3. Sincronizando interfaces web (tv.html / remote.html) nos assets..." -ForegroundColor Cyan
New-Item -ItemType Directory -Force -Path (Join-Path $root "tv-app\assets") | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $root "mobile-app\assets") | Out-Null
Copy-Item (Join-Path $root "web-ui\tv.html") (Join-Path $root "tv-app\assets\tv.html") -Force
Copy-Item (Join-Path $root "web-ui\remote.html") (Join-Path $root "tv-app\assets\remote.html") -Force
Copy-Item (Join-Path $root "web-ui\remote.html") (Join-Path $root "mobile-app\assets\remote.html") -Force

if (-not $KeystorePath) {
    $KeystorePath = Join-Path $buildDir "debug.keystore"
    $KeyAlias = "androiddebugkey"
    $StorePass = "android"
    $KeyPass = "android"
    if (-not (Test-Path $KeystorePath)) {
        Write-Host "4. Gerando keystore temporária de debug..." -ForegroundColor Cyan
        & "$jdkBin\keytool.exe" -genkeypair -v `
            -keystore $KeystorePath `
            -alias $KeyAlias `
            -keyalg RSA `
            -keysize 2048 `
            -validity 10000 `
            -storepass $StorePass `
            -keypass $KeyPass `
            -dname "CN=Android Debug,O=Android,C=US"
        if ($LASTEXITCODE -ne 0) { throw "Falha no keytool" }
    }
} else {
    if (-not (Test-Path $KeystorePath)) { throw "Keystore não encontrada: $KeystorePath" }
    if (-not $KeyAlias) { throw "Informe -KeyAlias ou OPENLYRICS_KEY_ALIAS." }
    if (-not $StorePass) { throw "Informe -StorePass ou OPENLYRICS_STORE_PASS." }
    if (-not $KeyPass) { $KeyPass = $StorePass }
}

function Build-AppApk {
    param(
        [string]$AppName,
        [string]$AppDir,
        [string]$PkgSubPath,
        [string]$OutputApk
    )

    Write-Host "`n--- Empacotando $AppName ---" -ForegroundColor Yellow
    $work = Join-Path $buildDir $AppName
    New-Item -ItemType Directory -Force -Path "$work\compiled_res", "$work\gen", "$work\classes", "$work\dex" | Out-Null

    & "$buildTools\aapt2.exe" compile --dir (Join-Path $AppDir "res") -o "$work\compiled_res\res.zip"
    if ($LASTEXITCODE -ne 0) { throw "Falha no aapt2 compile ($AppName)" }

    & "$buildTools\aapt2.exe" link `
        -o "$work\unsigned.unaligned.apk" `
        -I $androidJar `
        --manifest (Join-Path $AppDir "AndroidManifest.xml") `
        -A (Join-Path $AppDir "assets") `
        --java "$work\gen" `
        --min-sdk-version 26 `
        --target-sdk-version 34 `
        --auto-add-overlay `
        "$work\compiled_res\res.zip"
    if ($LASTEXITCODE -ne 0) { throw "Falha no aapt2 link ($AppName)" }

    $appJava = @(Get-ChildItem (Join-Path $AppDir "src") -Filter "*.java" -Recurse | ForEach-Object { $_.FullName })
    $rJava = Join-Path "$work\gen" "$PkgSubPath\R.java"
    $allJava = $coreFiles + $appJava + @($rJava)

    & "$jdkBin\javac.exe" --release 11 -encoding UTF-8 -cp $androidJar -d "$work\classes" $allJava
    if ($LASTEXITCODE -ne 0) { throw "Falha no javac ($AppName)" }

    $classFiles = @(Get-ChildItem "$work\classes" -Filter "*.class" -Recurse | ForEach-Object { $_.FullName })
    & "$jdkBin\java.exe" -cp "$buildTools\lib\d8.jar" com.android.tools.r8.D8 --min-api 26 --lib $androidJar --output "$work\dex" $classFiles
    if ($LASTEXITCODE -ne 0) { throw "Falha no d8 ($AppName)" }

    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $apkZip = [System.IO.Compression.ZipFile]::Open("$work\unsigned.unaligned.apk", [System.IO.Compression.ZipArchiveMode]::Update)
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apkZip, "$work\dex\classes.dex", "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    $apkZip.Dispose()

    & "$buildTools\zipalign.exe" -f -p 4 "$work\unsigned.unaligned.apk" "$work\unsigned.aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "Falha no zipalign ($AppName)" }

    & "$jdkBin\java.exe" -jar "$buildTools\lib\apksigner.jar" sign `
        --ks $KeystorePath `
        --ks-key-alias $KeyAlias `
        --ks-pass "pass:$StorePass" `
        --key-pass "pass:$KeyPass" `
        --v1-signing-enabled true `
        --v2-signing-enabled true `
        --v3-signing-enabled true `
        --out $OutputApk `
        "$work\unsigned.aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "Falha no apksigner sign ($AppName)" }

    & "$jdkBin\java.exe" -jar "$buildTools\lib\apksigner.jar" verify --verbose $OutputApk
    if ($LASTEXITCODE -ne 0) { throw "Falha no apksigner verify ($AppName)" }
}

$tvApk = Join-Path $distDir "OpenLyricsCast-TV.apk"
$mobileApk = Join-Path $distDir "OpenLyricsCast-Mobile.apk"

Build-AppApk -AppName "tv-app" -AppDir (Join-Path $root "tv-app") -PkgSubPath "com\openlyricscast\tv" -OutputApk $tvApk
Build-AppApk -AppName "mobile-app" -AppDir (Join-Path $root "mobile-app") -PkgSubPath "com\openlyricscast\mobile" -OutputApk $mobileApk

Write-Host "`n5. Validando manifestos (aapt2 dump badging)..." -ForegroundColor Cyan
& "$buildTools\aapt2.exe" dump badging $tvApk | Select-String -Pattern "package:|application-label:|launchable-activity:|leanback"
& "$buildTools\aapt2.exe" dump badging $mobileApk | Select-String -Pattern "package:|application-label:|launchable-activity:|provider"

Write-Host "`nBUILD CONCLUÍDO COM SUCESSO!" -ForegroundColor Green
Write-Host " -> TV APK    : $tvApk ($((Get-Item $tvApk).Length) bytes)" -ForegroundColor Green
Write-Host " -> Mobile APK: $mobileApk ($((Get-Item $mobileApk).Length) bytes)" -ForegroundColor Green
