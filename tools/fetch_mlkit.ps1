# Prepare the ML Kit text-recognition bundle for build.ps1 (no Gradle).
# Downloads the AARs from Google Maven, extracts jars / jni / assets / res / manifests,
# merges all classes into one merged.jar (so d8 can consume them).
# Output: E:\AndroidBuild\mlkit\ext\{merged.jar, jni, assets, res}
$ErrorActionPreference = 'Continue'
$out  = $PSScriptRoot
$dst  = Join-Path (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)) 'AndroidBuild\mlkit\ext'
if ($env:MLKIT_OUT) { $dst = $env:MLKIT_OUT }
$tmp  = Join-Path $env:TEMP 'mlkit-fetch'
$aar  = Join-Path $tmp 'aar'
$pom  = Join-Path $tmp 'pom'
New-Item -ItemType Directory -Force -Path $aar, $pom | Out-Null

$queue = New-Object System.Collections.Queue
$queue.Enqueue(@('com.google.mlkit', 'text-recognition-chinese', '16.0.1'))
$seen = @{}
$artifacts = @()
function Fetch($url, $file) {
    $code = & curl.exe -s -L --max-time 90 -o $file -w "%{http_code}" $url 2>$null
    return ($code -match '200$')
}
while ($queue.Count -gt 0 -and $artifacts.Count -lt 60) {
    $d = $queue.Dequeue()
    $key = "$($d[0]):$($d[1]):$($d[2])"
    if ($seen.ContainsKey($key)) { continue }
    $seen[$key] = $true
    $gp = $d[0].Replace('.', '/')
    $base = "https://dl.google.com/dl/android/maven2/$gp/$($d[1])/$($d[2])/$($d[1])-$($d[2])"
    $pfile = Join-Path $pom "$($d[1])-$($d[2]).pom"
    if (-not (Test-Path $pfile)) {
        if (-not (Fetch "$base.pom" $pfile)) {
            $base = "https://repo1.maven.org/maven2/$gp/$($d[1])/$($d[2])/$($d[1])-$($d[2])"
            if (-not (Fetch "$base.pom" $pfile)) { continue }
        }
    }
    $x = [xml](Get-Content $pfile -Raw)
    $pack = $x.project.packaging; if (-not $pack) { $pack = 'jar' }
    $artifacts += [pscustomobject]@{ g = $d[0]; a = $d[1]; v = $d[2]; base = $base; pack = $pack; pom = $pfile }
    foreach ($dep in $x.project.dependencies.dependency) {
        if ($dep.scope -eq 'test' -or $dep.scope -eq 'provided') { continue }
        if ($dep.optional -eq 'true') { continue }
        $queue.Enqueue(@($dep.groupId, $dep.artifactId, $dep.version))
    }
}
Write-Host ("resolved artifacts: " + $artifacts.Count)
foreach ($a in $artifacts) {
    $file = Join-Path $aar "$($a.a)-$($a.v).$($a.pack)"
    if (-not (Test-Path $file)) {
        if (-not (Fetch "$($a.base).$($a.pack)" $file)) {
            $gp = $a.g.Replace('.', '/')
            $alt = "https://repo1.maven.org/maven2/$gp/$($a.a)/$($a.v)/$($a.a)-$($a.v).$($a.pack)"
            Fetch $alt $file | Out-Null
        }
    }
}
# extra jars that the resolver misses (no POM / jar-only artifacts)
$extra = @(
  @('https://dl.google.com/dl/android/maven2/androidx/annotation/annotation/1.1.0/annotation-1.1.0.jar','annotation-1.1.0.jar'),
  @('https://dl.google.com/dl/android/maven2/androidx/collection/collection/1.1.0/collection-1.1.0.jar','collection-1.1.0.jar'),
  @('https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-common/2.0.0/lifecycle-common-2.0.0.jar','lifecycle-common-2.0.0.jar'),
  @('https://dl.google.com/dl/android/maven2/androidx/arch/core/core-common/2.0.0/core-common-2.0.0.jar','core-common-2.0.0.jar'),
  @('https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-annotations/16.0.0/firebase-annotations-16.0.0.jar','firebase-annotations-16.0.0.jar'),
  @('https://dl.google.com/dl/android/maven2/com/google/firebase/firebase-encoders/16.1.0/firebase-encoders-16.1.0.jar','firebase-encoders-16.1.0.jar'),
  @('https://repo1.maven.org/maven2/javax/inject/javax.inject/1/javax.inject-1.jar','javax.inject-1.jar')
)
foreach ($e in $extra) {
    $f = Join-Path $aar $e[1]
    if (-not (Test-Path $f)) { Fetch $e[0] $f | Out-Null }
}

# extract
if (Test-Path $dst) { Remove-Item $dst -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$dst\jni", "$dst\assets", "$dst\res", "$tmp\allclasses" | Out-Null
if (Test-Path "$tmp\allclasses") { Remove-Item "$tmp\allclasses" -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$tmp\allclasses" | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
$skip = @('core-1.0.0','core-1.1.0','fragment-1.0.0','play-services-base-18.1.0',
          'play-services-basement-18.1.0','transport-runtime-2.2.5')
foreach ($f in Get-ChildItem $aar) {
    $base = $f.BaseName
    if ($skip -contains $base) { continue }
    if ($f.Extension -eq '.jar') {
        try {
            $z = [System.IO.Compression.ZipFile]::OpenRead($f.FullName)
            foreach ($e in $z.Entries) {
                if ($e.FullName.EndsWith('/')) { continue }
                $t = Join-Path "$tmp\allclasses" $e.FullName
                New-Item -ItemType Directory -Force -Path (Split-Path $t) | Out-Null
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, $t, $true)
            }
            $z.Dispose()
        } catch {}
        continue
    }
    if ($f.Extension -ne '.aar') { continue }
    try {
        $z = [System.IO.Compression.ZipFile]::OpenRead($f.FullName)
        foreach ($e in $z.Entries) {
            if ($e.FullName -eq 'classes.jar') {
                $t = Join-Path $tmp "cls-$base.jar"
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, $t, $true)
            } elseif ($e.FullName -like 'jni/*') {
                $abi = $e.FullName.Split('/')[1]
                if ($abi -in @('arm64-v8a', 'armeabi-v7a', 'x86_64')) {
                    $t = Join-Path "$dst\jni\$abi" $e.FullName.Split('/')[-1]
                    New-Item -ItemType Directory -Force -Path (Split-Path $t) | Out-Null
                    if (-not (Test-Path $t)) { [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, $t, $true) }
                }
            } elseif ($e.FullName -like 'assets/*') {
                $t = Join-Path "$dst\assets" $e.FullName.Substring(7)
                New-Item -ItemType Directory -Force -Path (Split-Path $t) | Out-Null
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, $t, $true)
            } elseif ($e.FullName -like 'res/*' -and -not $e.FullName.EndsWith('/')) {
                $t = Join-Path "$dst\res\$base" $e.FullName.Substring(4)
                New-Item -ItemType Directory -Force -Path (Split-Path $t) | Out-Null
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, $t, $true)
            }
        }
        $z.Dispose()
    } catch {}
}
foreach ($cj in Get-ChildItem $tmp -Filter 'cls-*.jar') {
    try {
        $z = [System.IO.Compression.ZipFile]::OpenRead($cj.FullName)
        foreach ($e in $z.Entries) {
            if ($e.FullName.EndsWith('/')) { continue }
            $t = Join-Path "$tmp\allclasses" $e.FullName
            New-Item -ItemType Directory -Force -Path (Split-Path $t) | Out-Null
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, $t, $true)
        }
        $z.Dispose()
    } catch {}
}
$jdk = 'E:\AndroidBuild\jdk-17'
& "$jdk\bin\jar.exe" cf "$dst\merged.jar" -C "$tmp\allclasses" .
Write-Host ("ML Kit ready: " + $dst + "  merged.jar=" + [math]::Round((Get-Item "$dst\merged.jar").Length / 1MB, 1) + " MB")
exit 0
