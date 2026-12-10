# Build without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner
# ASCII-only file: Windows PowerShell 5.1 reads .ps1 as ANSI.
# aapt2 cannot handle non-ASCII paths, so sources are staged into an ASCII dir first.
param(
    [string]$Sdk = 'E:\AndroidBuild\sdk',
    [string]$Jdk = 'E:\AndroidBuild\jdk-17',
    [string]$Stage = 'E:\AndroidBuild\stage\auto-ledger'
)

# NOTE: native tools (keytool/apksigner) write progress to stderr; with
# ErrorActionPreference=Stop PowerShell turns that into a terminating error.
# So keep 'Continue' and rely on explicit $LASTEXITCODE checks.
$ErrorActionPreference = 'Continue'
$proj     = Split-Path -Parent $MyInvocation.MyCommand.Path
$bt       = Join-Path $Sdk 'build-tools\34.0.0'
$androidJar = Join-Path $Sdk 'platforms\android-34\android.jar'

if (-not (Test-Path $androidJar)) { throw "android.jar missing: $androidJar" }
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
New-Item -ItemType Directory -Force -Path "$build\gen", "$build\classes", "$build\dex", "$build\res" | Out-Null

Step 'aapt2 compile'
& "$bt\aapt2.exe" compile --dir $res -o "$build\res"
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

Step 'aapt2 link'
$flats = @(Get-ChildItem "$build\res" -Recurse -Filter *.flat | ForEach-Object { $_.FullName })
& "$bt\aapt2.exe" link -o "$build\base.apk" -I $androidJar --manifest $manifest --java "$build\gen" --min-sdk-version 26 --target-sdk-version 34 --version-code 11 --version-name 1.1.3 --auto-add-overlay @flats
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Step 'javac'
$sources = @(Get-ChildItem $src -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$rjava   = @(Get-ChildItem "$build\gen" -Recurse -Filter R.java | ForEach-Object { $_.FullName })
Write-Host ("   java sources={0} rjava={1}" -f $sources.Count, $rjava.Count)
& "$Jdk\bin\javac.exe" -encoding UTF-8 -nowarn -source 8 -target 8 -bootclasspath $androidJar -d "$build\classes" @sources @rjava
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

Step 'd8'
& "$Jdk\bin\jar.exe" cf "$build\classes.jar" -C "$build\classes" .
& "$Jdk\bin\java.exe" -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib $androidJar --output "$build\dex" "$build\classes.jar"
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }
if (-not (Test-Path "$build\dex\classes.dex")) { throw 'classes.dex not generated' }

Step 'pack dex'
Copy-Item "$build\base.apk" "$build\unsigned.apk"
& "$Jdk\bin\jar.exe" uf "$build\unsigned.apk" -C "$build\dex" classes.dex
if ($LASTEXITCODE -ne 0) { throw 'pack dex failed' }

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

