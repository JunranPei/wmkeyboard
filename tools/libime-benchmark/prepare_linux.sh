#!/bin/bash
set -euo pipefail
base=/mnt/d/.gradle/smileboard-libime-benchmark
root="$base/linux-root"
mkdir -p "$root"
# Linux packages include case-distinct names; use an ext4 image, not DrvFS.
if [ ! -e "$base/rootfs.ext4" ]; then
    truncate -s 3G "$base/rootfs.ext4"
    mkfs.ext4 -q -F "$base/rootfs.ext4"
fi
mountpoint -q "$root" || mount -o loop "$base/rootfs.ext4" "$root"
if [ ! -f "$root/.smileboard-benchmark-root" ]; then
    test ! -e "$root/usr/bin/dpkg"
    tar --no-same-owner -xzf "$base/layer-0.tar.gz" -C "$root"
    touch "$root/.smileboard-benchmark-root"
fi
mkdir -p "$root/dev" "$root/proc" "$root/work"
cp -L /etc/resolv.conf "$root/etc/resolv.conf"
mountpoint -q "$root/dev" || mount --bind /dev "$root/dev"
mountpoint -q "$root/proc" || mount -t proc proc "$root/proc"
trap 'umount "$root/proc"; umount "$root/dev"' EXIT
chroot "$root" /usr/bin/env DEBIAN_FRONTEND=noninteractive apt-get -o APT::Sandbox::User=root update
chroot "$root" /usr/bin/env DEBIAN_FRONTEND=noninteractive apt-get -o APT::Sandbox::User=root install -y --no-install-recommends g++ pkg-config libimecore-dev libimepinyin-dev libfcitx5utils-dev libboost-dev libime-bin libime-data-language-model libime-data
chroot "$root" dpkg-query -W > "$base/packages.tsv"
chroot "$root" dpkg-query -W libimecore-dev libimepinyin-dev libime-data libime-data-language-model
