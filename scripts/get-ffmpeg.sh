#!/usr/bin/env bash
# Downloads the FFmpeg program that goes into the installers, for the computer this runs on, into bin/<platform>/ (not in Git).
#
#   scripts/get-ffmpeg.sh
#
# Always the same builds: a file that doesn't match its checksum is refused. For a newer FFmpeg change VERSION, the addresses and
# the checksums together. Linux needs nothing here: the .deb asks for the distribution's own ffmpeg package.
#
#   macOS    https://ffmpeg.martin-riedl.de (checksum: the address + ".sha256")
#   Windows  https://github.com/GyanD/codexffmpeg/releases (checksum: shown next to the file)
set -euo pipefail

VERSION=8.1.2
MAC=https://ffmpeg.martin-riedl.de/download/macos

case "$(uname -s)-$(uname -m)" in
  Darwin-arm64)
    url=$MAC/arm64/1783011502_$VERSION/ffmpeg.zip
    sha=ef1aa60006c7b77ce170c1608c08d8e4ba1c30c5746f2ac986ded932d0ac2c3c
    inside=ffmpeg; target=bin/macos-arm64/ffmpeg ;;
  Darwin-x86_64)
    url=$MAC/amd64/1783018342_$VERSION/ffmpeg.zip
    sha=a52ef43883f44c219766d4b3bdde4e635b35465d0b704c01c3a0566b59775df9
    inside=ffmpeg; target=bin/macos-x86_64/ffmpeg ;;
  MINGW*-x86_64|MSYS*-x86_64)
    url=https://github.com/GyanD/codexffmpeg/releases/download/$VERSION/ffmpeg-$VERSION-essentials_build.zip
    sha=db580001caa24ac104c8cb856cd113a87b0a443f7bdf47d8c12b1d740584a2ec
    inside=ffmpeg-$VERSION-essentials_build/bin/ffmpeg.exe; target=bin/windows/bin/ffmpeg.exe ;;
  Linux-*)
    echo "Linux uses the ffmpeg of the system: install the package \"ffmpeg\"."; exit 0 ;;
  *)
    echo "No FFmpeg build is known for $(uname -s) $(uname -m)." >&2; exit 1 ;;
esac

# Only for testing this script without the network
url=${FFMPEG_URL:-$url}; sha=${FFMPEG_SHA256:-$sha}

cd "${FFMPEG_OUT:-$(dirname "$0")/..}"
work=$(mktemp -d)
trap 'rm -rf "${work:?}"' EXIT

echo "Getting FFmpeg $VERSION: $url"
curl -fsSL --retry 4 --retry-delay 3 -o "$work/ffmpeg.zip" "$url"
if command -v sha256sum >/dev/null; then got=$(sha256sum "$work/ffmpeg.zip"); else got=$(shasum -a 256 "$work/ffmpeg.zip"); fi
got=${got%% *}
[ "$got" = "$sha" ] || { echo "Wrong checksum, not used. Expected $sha, got $got" >&2; exit 1; }

unzip -q "$work/ffmpeg.zip" "$inside" -d "$work"
chmod 755 "$work/$inside"

# What the app asks of it. A build without one of these would only fail later, in somebody's export.
"$work/$inside" -hide_banner -version | sed -n 1p
"$work/$inside" -hide_banner -encoders > "$work/has.txt"
"$work/$inside" -hide_banner -filters >> "$work/has.txt"
needed="libx264 aac libmp3lame pcm_s16le gif drawtext minterpolate overlay"
case "$target" in bin/macos*) needed="$needed h264_videotoolbox" ;; esac
for what in $needed; do
  grep -qE "^ *[A-Z.|]+ +$what " "$work/has.txt" || { echo "This FFmpeg has no $what." >&2; exit 1; }
done

mkdir -p "$(dirname "$target")"
mv -f "$work/$inside" "$target"
echo "Ready: $target"
