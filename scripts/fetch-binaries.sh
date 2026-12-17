#!/usr/bin/env bash
# Servis ikililerini resmi sürümlerden indirir ve APK'ya girecek şekilde jniLibs içine koyar.
# İkili -> lib<ad>.so adıyla: Android kurulumda bunu nativeLibraryDir'e çıkarır ve oradan çalıştırılabilir.
# Sürümleri sabitlemek için: FB_VERSION, CADDY_VERSION, SYNCTHING_VERSION (örn. v1.29.7). Boşsa son sürüm.
set -euo pipefail
cd "$(dirname "$0")/.."

AUTH=()
[ -n "${GITHUB_TOKEN:-}" ] && AUTH=(-H "Authorization: Bearer $GITHUB_TOKEN")

latest() {  # latest <owner/repo> -> etiket adı
  # Önce çıktıyı yakala: "curl | grep -m1" boruyu erken kapatıp pipefail altında curl 23 hatası verir.
  local json tag
  json="$(curl -fsSL --retry 3 "${AUTH[@]}" "https://api.github.com/repos/$1/releases/latest")"
  tag="$(printf '%s' "$json" | sed -nE '/"tag_name"/{s/.*"tag_name": *"([^"]+)".*/\1/p;q}')"
  [ -n "$tag" ] || { echo "HATA: $1 için son sürüm bulunamadı" >&2; exit 1; }
  printf '%s' "$tag"
}

tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
: > app/binaries.version

# Sürüm ve SHA-256 kilidi: scripts/binaries.lock varsa sürümler oradan gelir ve indirilen her arşiv
# kilitteki özetle karşılaştırılır (uyuşmazlık = derleme durur). Kilit yoksa ya da UPDATE_LOCK=1 ise
# son sürümler alınır ve yeni kilit üretilip günlüğe yazdırılır (gözden geçirip depoya eklenir).
LOCK=scripts/binaries.lock
MODE=verify
{ [ "${UPDATE_LOCK:-}" = 1 ] || [ ! -f "$LOCK" ]; } && MODE=update
NEWLOCK="$tmp/new.lock"; : > "$NEWLOCK"
echo ">> kilit modu: $MODE"
pin() { awk -v n="$1" '$1=="version"&&$2==n{print $3}' "$LOCK"; }   # kilitten sürüm

put() {  # put <abi> <kaynak-dosya> <lib-adı>
  mkdir -p "app/src/main/jniLibs/$1"
  install -m 0755 "$2" "app/src/main/jniLibs/$1/$3"
  echo "  $1/$3  $(sha256sum "$2" | cut -c1-16)…"
}

fetch() {  # fetch <url> <çıktı>: indirir, SHA-256'yı kilitle doğrular
  curl -fsSL --retry 5 --retry-all-errors -o "$2" "$1"
  local key sum want
  key="$(basename "$1")"; sum="$(sha256sum "$2" | cut -d' ' -f1)"
  echo "sha $key $sum" >> "$NEWLOCK"
  if [ "$MODE" = verify ]; then
    want="$(awk -v k="$key" '$1=="sha"&&$2==k{print $3}' "$LOCK")"
    [ -n "$want" ] || { echo "HATA: $key kilit dosyasında yok" >&2; exit 1; }
    [ "$want" = "$sum" ] || { echo "HATA: SHA-256 uyuşmuyor: $key" >&2; exit 1; }
  fi
}

# --- File Browser ---
FB="${FB_VERSION:-}"
if [ -z "$FB" ] && [ "$MODE" = verify ]; then FB="$(pin filebrowser)"; fi
if [ -z "$FB" ]; then FB="$(latest filebrowser/filebrowser)"; fi
echo "version filebrowser $FB" >> "$NEWLOCK"
echo ">> File Browser $FB"
for pair in arm64:arm64-v8a armv7:armeabi-v7a; do
  arch="${pair%%:*}"; abi="${pair##*:}"; d="$tmp/fb-$arch"; mkdir -p "$d"
  fetch "https://github.com/filebrowser/filebrowser/releases/download/$FB/linux-$arch-filebrowser.tar.gz" "$d.tgz"
  tar -xzf "$d.tgz" -C "$d" filebrowser
  put "$abi" "$d/filebrowser" libfilebrowser.so
done
echo "filebrowser $FB" >> app/binaries.version

# --- Caddy ---
CD="${CADDY_VERSION:-}"
if [ -z "$CD" ] && [ "$MODE" = verify ]; then CD="$(pin caddy)"; fi
if [ -z "$CD" ]; then CD="$(latest caddyserver/caddy)"; fi
echo "version caddy $CD" >> "$NEWLOCK"
echo ">> Caddy $CD"
for pair in arm64:arm64-v8a armv7:armeabi-v7a; do
  arch="${pair%%:*}"; abi="${pair##*:}"; d="$tmp/caddy-$arch"; mkdir -p "$d"
  fetch "https://github.com/caddyserver/caddy/releases/download/$CD/caddy_${CD#v}_linux_$arch.tar.gz" "$d.tgz"
  tar -xzf "$d.tgz" -C "$d" caddy
  put "$abi" "$d/caddy" libcaddy.so
done
echo "caddy $CD" >> app/binaries.version

# --- Syncthing (arm64 -> linux-arm64, armv7 -> linux-arm) ---
ST="${SYNCTHING_VERSION:-}"
if [ -z "$ST" ] && [ "$MODE" = verify ]; then ST="$(pin syncthing)"; fi
if [ -z "$ST" ]; then ST="$(latest syncthing/syncthing)"; fi
echo "version syncthing $ST" >> "$NEWLOCK"
echo ">> Syncthing $ST"
for pair in arm64:arm64-v8a arm:armeabi-v7a; do
  arch="${pair%%:*}"; abi="${pair##*:}"; d="$tmp/st-$arch"; mkdir -p "$d"
  fetch "https://github.com/syncthing/syncthing/releases/download/$ST/syncthing-linux-$arch-$ST.tar.gz" "$d.tgz"
  tar -xzf "$d.tgz" -C "$d" --strip-components=1 --wildcards '*/syncthing'
  put "$abi" "$d/syncthing" libsyncthing.so
done
echo "syncthing $ST" >> app/binaries.version

echo "--- app/binaries.version ---"; cat app/binaries.version

if [ "$MODE" = update ]; then
  cp "$NEWLOCK" "$LOCK"
  echo "--- YENI scripts/binaries.lock (depoya ekle) ---"; cat "$LOCK"; echo "--- /binaries.lock ---"
fi
