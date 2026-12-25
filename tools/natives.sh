#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# The JNI libraries the jar of dli/oliviadb-dli carries, from the core's GitHub Release of the
# same version: usage tools/natives.sh X.Y.Z (gh with GH_TOKEN). Each platform's archive is
# checked against the release's SHA256SUMS; liboliviadb_dli_jni goes to
# dli/oliviadb-dli/natives/<os>-<arch>/; liboliviadb_embedded_jni to oliviadb-embedded/natives/<os>-<arch>/. Stops when any platform is missing.
set -eu
cd "$(dirname "$0")/.."
v=${1:?usage: tools/natives.sh X.Y.Z}
tag=v$v
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
rm -rf dli/oliviadb-dli/natives oliviadb-embedded/natives
gh release download "$tag" --repo OliviaDB/oliviadb --dir "$work" --pattern SHA256SUMS
for pair in x86_64-unknown-linux-gnu:linux-x86_64 aarch64-unknown-linux-gnu:linux-aarch64 \
            aarch64-apple-darwin:macos-aarch64 x86_64-apple-darwin:macos-x86_64; do
  target=${pair%%:*}
  plat=${pair#*:}
  archive=oliviadb-$tag-$target.tar.gz
  gh release download "$tag" --repo OliviaDB/oliviadb --dir "$work" --pattern "$archive"
  (cd "$work" && grep " \./$archive\$" SHA256SUMS | sha256sum -c -)
  # What the core's release workflow built on that tag (GitHub artifact attestation), not only
  # what SHA256SUMS of the same release says.
  gh attestation verify "$work/$archive" --repo OliviaDB/oliviadb \
    --signer-workflow OliviaDB/oliviadb/.github/workflows/release.yml --source-ref "refs/tags/$tag"
  tar -xzf "$work/$archive" -C "$work"
  case $plat in macos-*) ext=dylib ;; *) ext=so ;; esac
  lib=$work/oliviadb-$tag-$target/liboliviadb_dli_jni.$ext
  [ -f "$lib" ] || { echo "natives: $archive has no liboliviadb_dli_jni.$ext" >&2; exit 1; }
  # The core strips debug info from its release (OliviaDB/oliviadb#274); a Linux library that
  # still has it would put 80 MB into the jar.
  case $plat in linux-*) if file -b "$lib" | grep -q 'with debug_info'; then echo "natives: $lib carries debug info" >&2; exit 1; fi ;; esac
  mkdir -p "dli/oliviadb-dli/natives/$plat"
  cp "$lib" "dli/oliviadb-dli/natives/$plat/"
  # The licence texts and notices of what is linked into each library go into its jar
  # (OliviaDB/oliviadb#953, #1010): the core's list for that library, the same in every archive.
  for pair_ in dli-jni:dli/oliviadb-dli embedded-jni:oliviadb-embedded; do
    cp "$work/oliviadb-$tag-$target/THIRD_PARTY_LICENSES-${pair_%%:*}.txt" "${pair_#*:}/THIRD_PARTY-NATIVE.md"
    cp "$work/oliviadb-$tag-$target/COPYRIGHT-rust-std.html" "${pair_#*:}/COPYRIGHT-rust-std.html"
  done
  # The embedded aggregates' JNI library (OliviaDB/oliviadb#212) goes into the oliviadb-embedded jar.
  elib=$work/oliviadb-$tag-$target/liboliviadb_embedded_jni.$ext
  [ -f "$elib" ] || { echo "natives: $archive has no liboliviadb_embedded_jni.$ext" >&2; exit 1; }
  mkdir -p "oliviadb-embedded/natives/$plat"
  cp "$elib" "oliviadb-embedded/natives/$plat/"
done
find dli/oliviadb-dli/natives oliviadb-embedded/natives -type f
