#!/bin/sh
set -eu

directory=${1:-models}
detector=${2:-28m}
case "$detector" in
    2m|28m) ;;
    *) echo "Detector must be 2m or 28m" >&2; exit 2 ;;
esac
base=https://huggingface.co/pauldubois98/musicocr-models/resolve/049d45cf85545b169392bc4376b7cf0570408f44
mkdir -p "$directory"

download() {
    name=$1
    expected=$2
    target="$directory/$name"
    if [ -f "$target" ] && [ "$(shasum -a 256 "$target" | cut -d ' ' -f 1)" = "$expected" ]; then
        return
    fi
    pending=$(mktemp "$directory/.download.XXXXXX")
    trap 'rm -f "$pending"' EXIT HUP INT TERM
    curl --fail --silent --show-error --location "$base/$name" --output "$pending"
    if [ "$(shasum -a 256 "$pending" | cut -d ' ' -f 1)" != "$expected" ]; then
        echo "Checksum mismatch for $name" >&2
        exit 1
    fi
    mv "$pending" "$target"
    trap - EXIT HUP INT TERM
}

download copista-meta.json ae34e810a43c7d0833fcb94e8a8cfc2be7d1e82ec4e0bca68a810a659134876b
download copista-evidence.onnx 37257aacbfab45243fe47fd24d22cee4d0e24e69c78e06e2736fb9e55fcac847
if [ "$detector" = 2m ]; then
    download copista-2m-trunk.onnx 48963688a5bc542ae2f45e5a3f92a67395980dbf4fe10523aefb2e8ea734489d
    download copista-2m-verifier.onnx 2a3ace8af11b134d270fef6f2af902d692ff656db22d6f0c19e40e6fd9b48d2a
else
    download copista-28m-trunk.onnx 28a60e3d85b15679ebc2cbd854db289a5525887ad2e843ed52f1cd624f238f92
    download copista-28m-verifier.onnx e980b83b972d20f6ec7118b5232ea2b362a62a9d8782b447ecedbd7fb37aa23d
fi
