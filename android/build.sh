#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
build_home="${XDG_DATA_HOME:-$HOME/.local/share}/luxbridge-build"
sdk="${ANDROID_HOME:-$build_home/sdk}"
tools="$sdk/build-tools/36.0.0"
platform="$sdk/platforms/android-36/android.jar"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

mkdir -p "$build_home" "$work"/{generated,classes,dex} ../dist
zxing="$build_home/zxing.jar"
if [[ ! -f "$zxing" ]]; then
  curl -fLSs --retry 2 https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar -o "$zxing"
fi
printf '8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82  %s\n' "$zxing" | sha256sum -c -

"$tools/aapt2" compile --dir res -o "$work/res.zip"
"$tools/aapt2" link -I "$platform" --manifest AndroidManifest.xml --java "$work/generated" -A assets \
  -o "$work/resources.apk" "$work/res.zip"
mapfile -d '' sources < <(find src "$work/generated" -name '*.java' -print0)
javac --release 11 -classpath "$platform:$zxing" -d "$work/classes" "${sources[@]}"
jar --create --file "$work/classes.jar" -C "$work/classes" .
"$tools/d8" --release --min-api 28 --lib "$platform" --output "$work/dex" "$work/classes.jar" "$zxing"
cp "$work/resources.apk" "$work/unsigned.apk"
python3 - "$work" <<'PYZIP'
from pathlib import Path
from sys import argv
from zipfile import ZipFile, ZIP_DEFLATED

work = Path(argv[1])
with ZipFile(work / "unsigned.apk", "a", compression=ZIP_DEFLATED) as archive:
    for dex in sorted((work / "dex").glob("classes*.dex")):
        archive.write(dex, dex.name)
PYZIP
"$tools/zipalign" -p -f 4 "$work/unsigned.apk" "$work/aligned.apk"

keydir="${XDG_DATA_HOME:-$HOME/.local/share}/luxbridge-signing"
(
  umask 077
  mkdir -p "$keydir"
  if [[ ! -f "$keydir/release.p12" ]]; then
    if [[ ! -f "$keydir/password" ]]; then
      openssl rand -hex 24 > "$keydir/password"
    fi
    keytool -genkeypair -storetype PKCS12 -keystore "$keydir/release.p12" -alias luxbridge \
      -keyalg RSA -keysize 3072 -validity 9125 -dname 'CN=LuxBridge' -storepass:file "$keydir/password"
  fi
)
"$tools/apksigner" sign --ks "$keydir/release.p12" --ks-key-alias luxbridge \
  --ks-pass "file:$keydir/password" --out "$work/LuxBridge.apk" "$work/aligned.apk"
"$tools/apksigner" verify --verbose "$work/LuxBridge.apk"
install -Dm644 "$work/LuxBridge.apk" "${LUXBRIDGE_APK_OUTPUT:-../dist/LuxBridge.apk}"
