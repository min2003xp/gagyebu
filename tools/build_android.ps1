# 안드로이드 앱 빌드: powershell -File tools\build_android.ps1
# Gradle 없이 안드로이드 기본 도구만 쓴다 (외부 라이브러리 0개).
# 결과물: android\out\gagyebu.apk
param([string]$Sdk = "$env:USERPROFILE\worldline-tools\android-sdk")
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$bt = "$Sdk\build-tools\36.0.0"; $jar = "$Sdk\platforms\android-36\android.jar"
$jdk = Split-Path (Split-Path (Get-Command javac).Source)
# 안드로이드 도구가 한글 경로를 못 읽어서 영문 임시 폴더에서 빌드한다
$w = Join-Path $env:TEMP ("gagyebu-build-" + [Guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory "$w\gen", "$w\cls", "$w\dex" | Out-Null
function Invoke-Tool { $exe = $args[0]; $rest = $args[1..($args.Count - 1)]; & $exe @rest; if ($LASTEXITCODE) { throw "$exe 실패 ($LASTEXITCODE)" } }
try {
  Copy-Item "$root\android\src", "$root\android\res", "$root\android\AndroidManifest.xml" $w -Recurse
  Invoke-Tool "$bt\aapt2.exe" compile --dir "$w\res" -o "$w\res.zip"
  Invoke-Tool "$bt\aapt2.exe" link -I $jar --manifest "$w\AndroidManifest.xml" --java "$w\gen" -o "$w\base.apk" "$w\res.zip"
  $src = Get-ChildItem "$w\src", "$w\gen" -Recurse -Filter *.java | ForEach-Object FullName
  Invoke-Tool "$jdk\bin\javac.exe" -encoding UTF-8 -source 17 -target 17 '-Xlint:-options' -classpath $jar -d "$w\cls" @src
  $cls = Get-ChildItem "$w\cls" -Recurse -Filter *.class | ForEach-Object FullName
  Invoke-Tool "$bt\d8.bat" --release --min-api 33 --lib $jar --output "$w\dex" @cls
  Push-Location "$w\dex"; try { Invoke-Tool "$jdk\bin\jar.exe" uf "$w\base.apk" classes.dex } finally { Pop-Location }
  Invoke-Tool "$bt\zipalign.exe" -f -P 16 4 "$w\base.apk" "$w\aligned.apk"

  # 서명 열쇠: 처음 한 번 만들고 이 PC에만 둔다. 잃어버리면 앱을 지우고 다시 깔아야 한다.
  $ks = "$root\android\gagyebu.keystore"; $pw = "$root\android\keystore-password.local.txt"
  if (-not (Test-Path $ks)) {
    $b = New-Object byte[] 24; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
    [IO.File]::WriteAllText($pw, ([BitConverter]::ToString($b) -replace '-', ''))
    Copy-Item $pw "$w\pw.txt"
    $ErrorActionPreference = 'Continue'
    & "$jdk\bin\keytool.exe" -genkeypair -keystore "$w\k.keystore" -storetype PKCS12 -storepass:file "$w\pw.txt" -alias gagyebu -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=gagyebu' 2>$null
    $ErrorActionPreference = 'Stop'
    if (-not (Test-Path "$w\k.keystore")) { throw '서명 열쇠를 못 만들었어요' }
    Copy-Item "$w\k.keystore" $ks
  }
  Copy-Item $ks "$w\k.keystore" -Force; Copy-Item $pw "$w\pw.txt" -Force
  Invoke-Tool "$bt\apksigner.bat" sign --ks "$w\k.keystore" --ks-key-alias gagyebu --ks-pass "file:$w\pw.txt" --out "$w\gagyebu.apk" "$w\aligned.apk"
  New-Item -ItemType Directory -Force "$root\android\out" | Out-Null
  Copy-Item "$w\gagyebu.apk" "$root\android\out\gagyebu.apk" -Force
  & "$bt\apksigner.bat" verify --print-certs "$w\gagyebu.apk" | Select-String 'SHA-256 digest' | Select-Object -First 1 | ForEach-Object { $_.Line }
  "완료: android\out\gagyebu.apk ($([Math]::Round((Get-Item "$w\gagyebu.apk").Length / 1KB)) KB)"
} finally {
  Remove-Item $w -Recurse -Force
}
