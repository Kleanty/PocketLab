#!/usr/bin/env bash
# File Browser'ın resmi Linux ikililerini indirir ve APK'ya girecek şekilde jniLibs içine koyar.
# ikili -> lib<ad>.so adıyla: Android kurulumda bunu nativeLibraryDir'e çıkarır ve oradan çalıştırılabilir.
set -euo pipefail

cd "$(dirname "$0")/.."
VERSION="${FB_VERSION:-latest}"   # örn. FB_VERSION=v2.31.2 ile sabitlenebilir
if [ "$VERSION" = "latest" ]; then
  BASE="https://github.com/filebrowser/filebrowser/releases/latest/download"
else
  BASE="https://github.com/filebrowser/filebrowser/releases/download/$VERSION"
fi

declare -A MAP=( [arm64]=arm64-v8a [armv7]=armeabi-v7a )
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT

for arch in "${!MAP[@]}"; do
  abi="${MAP[$arch]}"
  echo ">> $arch -> $abi"
  curl -fsSL --retry 3 -o "$tmp/$arch.tgz" "$BASE/linux-$arch-filebrowser.tar.gz"
  mkdir -p "$tmp/$arch"
  tar -xzf "$tmp/$arch.tgz" -C "$tmp/$arch" filebrowser
  out="app/src/main/jniLibs/$abi"
  mkdir -p "$out"
  install -m 0755 "$tmp/$arch/filebrowser" "$out/libfilebrowser.so"
  sha256sum "$out/libfilebrowser.so"
done
echo "$VERSION $(date -u +%FT%TZ)" > app/binaries.version
echo "Tamam."
