#!/bin/bash
# Starts Android 13 in a virtual computer, without Google's emulator and without /dev/kvm. See README.md.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
work=${1:?Usage: run.sh FOLDER, which gets a disk of 10 GB}
mkdir -p "$work"
work=$(cd "$work" && pwd)
if [ ! -f "$work/disk.img" ]; then
    docker build -t newexplorer-phone "$here"
    docker run --rm --privileged -v "$work:/out" newexplorer-phone sh -euc '
        mkdir -p /mnt/r && mount --bind / /mnt/r
        truncate -s 10G /out/new.img && mkfs.ext4 -q -F -d /mnt/r /out/new.img
        cp "$(ls /boot/vmlinuz-* | tail -1)" /out/vmlinuz && mv /out/new.img /out/disk.img'
fi
exec qemu-system-x86_64 -accel tcg,thread=multi,tb-size=1024 -cpu max -smp 4 -m 6G \
    -kernel "$work/vmlinuz" -append "root=/dev/vda rw console=ttyS0 init=/start.sh mitigations=off net.ifnames=0 panic=-1 psi=1" \
    -drive "file=$work/disk.img,if=virtio,format=raw,cache=unsafe" \
    -netdev user,id=n,hostfwd=tcp:127.0.0.1:5555-:5555 -device virtio-net-pci,netdev=n \
    -display none -monitor none -chardev "socket,id=s,path=$work/console,server=on,wait=off,logfile=$work/serial.log" -serial chardev:s
