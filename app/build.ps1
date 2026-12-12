$ErrorActionPreference = "Continue"
$root = "C:\Users\chulingshang\Documents\deepseek-harness\default-workspace\uuremote\remouse_work"
$sdk  = "$root\sdk"
$bt   = "$sdk\build-tools\33.0.2"
$jar  = "$sdk\platforms\android-33\android.jar"
$jdk  = if (Test-Path "$root\jdk17tmp\jdk-17.0.21.1+2\bin\javac.exe") { "$root\jdk17tmp\jdk-17.0.21.1+2" } else { "C:\Program Files\Java\jdk-21" }

Set-Location $root
foreach ($d in @("build", "gen")) { if (Test-Path $d) { Remove-Item $d -Recurse -Force } }
New-Item -ItemType Directory -Force -Path build, build\classes, build\dex, gen | Out-Null

Write-Host "== aapt2 compile =="
& "$bt\aapt2.exe" compile --dir res -o build\res.zip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "== aapt2 link =="
& "$bt\aapt2.exe" link -o build\base.apk --manifest AndroidManifest.xml -I $jar --java gen --min-sdk-version 21 --target-sdk-version 22 build\res.zip
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "== javac (jdk17) =="
$sources = @()
Get-ChildItem -Path src, gen -Recurse -Filter *.java | ForEach-Object { $sources += $_.FullName }
& "$jdk\bin\javac.exe" -source 8 -target 8 -nowarn -encoding UTF-8 -classpath $jar -d build\classes @sources
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "== d8 (jdk17, jar direct) =="
$d8jar = if (Test-Path "$root\r8.jar") { "$root\r8.jar" } else { "$bt\lib\d8.jar" }
$classes = @()
Get-ChildItem -Path build\classes -Recurse -Filter *.class | ForEach-Object { $classes += $_.FullName }
& "$jdk\bin\java.exe" -cp $d8jar com.android.tools.r8.D8 --min-api 21 --lib $jar --output build\dex @classes
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "== package =="
python -c @"
import zipfile, shutil, os
root = r'C:\Users\chulingshang\Documents\deepseek-harness\default-workspace\uuremote\remouse_work'
shutil.copyfile(os.path.join(root,'build','base.apk'), os.path.join(root,'build','unsigned.apk'))
z = zipfile.ZipFile(os.path.join(root,'build','unsigned.apk'), 'a', zipfile.ZIP_DEFLATED)
z.write(os.path.join(root,'build','dex','classes.dex'), 'classes.dex')
adir = os.path.join(root, 'assets')
if os.path.isdir(adir):
    for name in os.listdir(adir):
        p = os.path.join(adir, name)
        if os.path.isfile(p):
            z.write(p, 'assets/' + name)
z.close()
print('classes.dex + assets added')
"@
if ($LASTEXITCODE -ne 0) { throw "packaging failed" }

Write-Host "== zipalign =="
& "$bt\zipalign.exe" -p -f 4 build\unsigned.apk build\aligned.apk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "== keystore =="
if (-not (Test-Path mouse.keystore)) {
  & "$jdk\bin\keytool.exe" -genkeypair -keystore mouse.keystore -alias mouse -keyalg RSA -keysize 2048 -validity 10000 -storepass mousepass -keypass mousepass -dname "CN=TV Mouse, O=Local, C=CN" 2>&1 | Out-Null
}
if (-not (Test-Path mouse.keystore)) { throw "keystore failed" }

Write-Host "== sign (apksigner jar direct) =="
& "$jdk\bin\java.exe" -jar "$bt\lib\apksigner.jar" sign --ks mouse.keystore --ks-key-alias mouse --ks-pass pass:mousepass --key-pass pass:mousepass --out tv-mouse.apk build\aligned.apk
if ($LASTEXITCODE -ne 0) { throw "sign failed" }

Write-Host "== verify =="
& "$jdk\bin\java.exe" -jar "$bt\lib\apksigner.jar" verify --print-certs tv-mouse.apk
Get-Item tv-mouse.apk | ForEach-Object { Write-Host ("APK: " + $_.FullName + "  " + $_.Length + " bytes") }
