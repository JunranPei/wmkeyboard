#!/usr/bin/env bash
# Optional host verification in the Debian image created by tools/libime-benchmark.
set -euo pipefail
base=/mnt/d/.gradle/smileboard-libime-benchmark
root=$base/linux-root
mountpoint -q "$root" || mount -o loop "$base/rootfs.ext4" "$root"
cp -L /etc/resolv.conf "$root/etc/resolv.conf"
mountpoint -q "$root/dev" || mount --bind /dev "$root/dev"
mountpoint -q "$root/proc" || mount -t proc proc "$root/proc"
trap 'umount "$root/proc"; umount "$root/dev"' EXIT
chroot "$root" /usr/bin/env DEBIAN_FRONTEND=noninteractive apt-get -o APT::Sandbox::User=root install -y --no-install-recommends openjdk-21-jdk-headless
cp /mnt/d/workplace/SmileBoard/native/libime-jni/libime_jni.cpp "$root/work/libime_jni.cpp"
chroot "$root" g++ -std=c++20 -O2 -shared -fPIC -I/usr/include/LibIME -I/usr/include/Fcitx5/Utils \
    -I/usr/lib/jvm/java-21-openjdk-amd64/include -I/usr/lib/jvm/java-21-openjdk-amd64/include/linux \
    /work/libime_jni.cpp -o /work/libwm_libime.so -lIMEPinyin -lIMECore -lFcitx5Utils
df -h "$root"
