# Build without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner
# ASCII-only file: Windows PowerShell 5.1 reads .ps1 as ANSI.
# aapt2 cannot handle non-ASCII paths, so sources are staged into an ASCII dir first.
# Screenshot OCR uses Google ML Kit (bundled Chinese model) - see tools\fetch_mlkit.ps1.
param(
    [string]$Sdk = 'E:\AndroidBuild\sdk',
    [string]$Jdk = 'E:\AndroidBuild\jdk-17',
    [string]$Stage = 'E:\AndroidBuild\stage\auto-ledger',
    [string]$Mlkit = 'E:\AndroidBuild\mlkit',
    [string]$Abis = 'arm64-v8a,armeabi-v7a'
)

# NOTE: native tools (keytool/apksigner) write progress to stderr; with
# ErrorActionPreference=Stop PowerShell turns that into a terminating error.
# So keep 'Continue' and rely on explicit $LASTEXITCODE checks.
$ErrorActionPreference = 'Continue'
$proj     = Split-Path -Parent $MyInvocation.MyCommand.Path
$bt       = Join-Path $Sdk 'build-tools\34.0.0'
$androidJar = Join-Path $Sdk 'platforms\android-34\android.jar'

if (-not (Test-Path $androidJar)) { throw "android.jar missing: $androidJar" }
$mlExt = Join-Path $Mlkit 'ext'
if (-not (Test-Path "$mlExt\merged.jar")) {
    throw "ML Kit bundle missing: $mlExt  (run: powershell -File tools\fetch_mlkit.ps1)"
}
$env:JAVA_HOME = $Jdk
$env:PATH = "$Jdk\bin;$bt;" + $env:PATH

function Step($name) { Write-Host "`n== $name" -ForegroundColor Cyan }

Step 'stage sources (ascii path)'
if (Test-Path $Stage) { Remove-Item $Stage -Recurse -Force }
New-Item -ItemType Directory -Force -Path $Stage | Out-Null
Copy-Item (Join-Path $proj 'src') $Stage -Recurse -Force
Copy-Item (Join-Path $proj 'res') $Stage -Recurse -Force
Copy-Item (Join-Path $proj 'AndroidManifest.xml') $Stage -Force
$src = Join-Path $Stage 'src'
$res = Join-Path $Stage 'res'
$manifest = Join-Path $Stage 'AndroidManifest.xml'
$build = Join-Path $Stage 'build'
New-Item -ItemType Directory -Force -Path "$build\gen", "$build\classes", "$build\dex", "$build\res", "$build\res_ml" | Out-Null

Step 'aapt2 compile (app + mlkit res)'
& "$bt\aapt2.exe" compile --dir $res -o "$build\res"
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }
$mlFlats = @()
foreach ($d in Get-ChildItem "$mlExt\res" -Directory) {
    $zip = "$build\res_ml\$($d.Name).zip"
    & "$bt\aapt2.exe" compile --dir $d.FullName -o $zip 2>&1 | Out-Null
    if (Test-Path $zip) { $mlFlats += $zip }
}
Write-Host ("   mlkit res packages={0}" -f $mlFlats.Count)

Step 'aapt2 link'
$flats = @(Get-ChildItem "$build\res" -Recurse -Filter *.flat | ForEach-Object { $_.FullName })
$linkArgs = @('link', '-o', "$build\base.apk", '-I', $androidJar, '--manifest', $manifest,
    '--java', "$build\gen", '--min-sdk-version', '26', '--target-sdk-version', '34',
    '--version-code', '23', '--version-name', '1.6.0', '--auto-add-overlay')
foreach ($f in $flats) { $linkArgs += $f }
foreach ($f in $mlFlats) { $linkArgs += @('-R', $f) }
& "$bt\aapt2.exe" @linkArgs
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Step 'javac'
$sources = @(Get-ChildItem $src -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$rjava   = @(Get-ChildItem "$build\gen" -Recurse -Filter R.java | ForEach-Object { $_.FullName })
Write-Host ("   java sources={0} rjava={1}" -f $sources.Count, $rjava.Count)
& "$Jdk\bin\javac.exe" -encoding UTF-8 -nowarn -source 8 -target 8 -bootclasspath $androidJar -cp "$mlExt\merged.jar" -d "$build\classes" @sources @rjava
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

Step 'd8'
& "$Jdk\bin\jar.exe" cf "$build\classes.jar" -C "$build\classes" .
& "$Jdk\bin\java.exe" -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib $androidJar --output "$build\dex" "$build\classes.jar" "$mlExt\merged.jar"
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }
$dexFiles = @(Get-ChildItem "$build\dex" -Filter *.dex)
if ($dexFiles.Count -eq 0) { throw 'classes.dex not generated' }
Write-Host ("   dex files={0}  size={1:n1} MB" -f $dexFiles.Count, (($dexFiles | Measure-Object Length -Sum).Sum / 1MB))

Step 'pack apk (dex + mlkit assets + native libs)'
Copy-Item "$build\base.apk" "$build\unsigned.apk"
$pack = "$build\pack"
New-Item -ItemType Directory -Force -Path $pack, "$pack\assets", "$pack\lib" | Out-Null
foreach ($d in $dexFiles) { Copy-Item $d.FullName $pack -Force }
Copy-Item "$mlExt\assets\mlkit-google-ocr-models" "$pack\assets\mlkit-google-ocr-models" -Recurse -Force
foreach ($abi in $Abis.Split(',')) {
    $so = Join-Path "$mlExt\jni\$abi" 'libmlkit_google_ocr_pipeline.so'
    if (Test-Path $so) {
        New-Item -ItemType Directory -Force -Path "$pack\lib\$abi" | Out-Null
        Copy-Item $so "$pack\lib\$abi\" -Force
        Write-Host "   abi=$abi"
    } else {
        Write-Host "   WARN abi not found: $abi"
    }
}
& "$Jdk\bin\jar.exe" uf "$build\unsigned.apk" -C $pack .
if ($LASTEXITCODE -ne 0) { throw 'pack failed' }

Step 'zipalign'
& "$bt\zipalign.exe" -f -p 4 "$build\unsigned.apk" "$build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

Step 'sign'
$ks = Join-Path $proj 'debug.keystore'
if (-not (Test-Path $ks)) {
    & "$Jdk\bin\keytool.exe" -genkeypair -keystore $ks -alias debug -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=AutoLedger Debug,O=DSH,C=CN" 2>&1 | Out-Null
    if (-not (Test-Path $ks)) { throw 'keystore generation failed' }
}
$apk = Join-Path $proj 'app-release.apk'
if (Test-Path $apk) { Remove-Item $apk -Force }
& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android --out $apk "$build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }

Step 'verify'
& "$bt\apksigner.bat" verify --print-certs $apk
if ($LASTEXITCODE -ne 0) { throw 'apksigner verify failed' }
& "$bt\zipalign.exe" -c -p 4 $apk
if ($LASTEXITCODE -ne 0) { throw 'zipalign check failed' }

$kb = [math]::Round((Get-Item $apk).Length / 1KB, 1)
Write-Host "`nBUILD OK: $apk  ($kb KB)" -ForegroundColor Green
exit 0
