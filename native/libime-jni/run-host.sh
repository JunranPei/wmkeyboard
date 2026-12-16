#!/usr/bin/env bash
set -euo pipefail
root=/mnt/d/.gradle/smileboard-libime-benchmark/linux-root
mountpoint -q "$root" || mount -o loop /mnt/d/.gradle/smileboard-libime-benchmark/rootfs.ext4 "$root"
mkdir -p "$root/drive"
mount --bind /mnt/d "$root/drive"
mount -t proc proc "$root/proc"
mount --bind /dev "$root/dev"
trap 'umount "$root/drive"; umount "$root/proc"; umount "$root/dev"' EXIT
classpath=$(cat /mnt/d/.gradle/smileboard-libime-host/classpath.txt)
model=${LIBIME_MODEL_PATH:-/drive/workplace/SmileBoard/build/diagnostics/optional-pinyin/zh_CN.lm}
chroot "$root" /usr/bin/env LD_LIBRARY_PATH=/usr/lib/jvm/java-21-openjdk-amd64/lib /usr/lib/jvm/java-21-openjdk-amd64/bin/java -Dfile.encoding=UTF-8 \
    -Dwmkeyboard.libime.lib=/work/libwm_libime.so -cp "$classpath" HostIntegrationProbe \
    /drive/workplace/SmileBoard/app/src/main/assets/dictionaries/pinyin_syllables.txt \
    "$model" \
    /drive/workplace/SmileBoard/core/input/src/main/assets/libime/sc.dict
