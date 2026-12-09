#!/bin/bash
set -euo pipefail
base=/mnt/d/.gradle/smileboard-libime-benchmark
root="$base/linux-root"
mounted_here=false
if ! mountpoint -q "$root"; then
    mount -o loop "$base/rootfs.ext4" "$root"
    mounted_here=true
fi
trap 'if $mounted_here; then umount "$root"; fi' EXIT
test -f "$root/.smileboard-benchmark-root"
source_dir=/mnt/d/workplace/SmileBoard/tools/libime-benchmark
cp "$source_dir/libime_probe.cpp" "$root/work/probe.cpp"
cp "$base/cases.tsv" "$root/work/cases.tsv"
chroot "$root" g++ -std=c++20 -O2 -I/usr/include/LibIME -I/usr/include/Fcitx5/Utils /work/probe.cpp -o /work/probe -lIMEPinyin -lIMECore -lFcitx5Utils
model=$(find "$root/usr" -name zh_CN.lm -print -quit)
dict=$(find "$root/usr" -name sc.dict -print -quit)
test -n "$model"; test -n "$dict"
sha256sum "$model" "$dict" > "$base/libime-data-sha256.txt"
ls -l "$model" "$dict"
for profile in off qwerty shared; do
    chroot "$root" /work/probe "${model#"$root"}" "${dict#"$root"}" /work/cases.tsv "$profile" 20 > "$base/libime-$profile.tsv"
    echo "Finished profile=$profile"
done
chroot "$root" /work/probe "${model#"$root"}" "${dict#"$root"}" /work/cases.tsv shared 20 incremental > "$base/libime-traces.tsv"
cp "$root/work/probe" "$base/libime-probe"
