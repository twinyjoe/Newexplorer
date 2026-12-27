#!/bin/bash
export PATH=/usr/sbin:/usr/bin:/sbin:/bin HOME=/root
mount -t proc proc /proc; mount -t sysfs sys /sys; mount -t cgroup2 cg /sys/fs/cgroup; mkdir -p /dev/pts /dev/shm; mount -t devpts devpts /dev/pts; mount -t tmpfs tmpfs /run; mount -t tmpfs tmpfs /tmp
modprobe binder_linux devices=binder,hwbinder,vndbinder
for m in ip_tables ip6_tables iptable_filter iptable_nat iptable_mangle iptable_raw iptable_security ip6table_filter ip6table_nat ip6table_mangle ip6table_raw ip6table_security nf_conntrack xt_conntrack xt_state xt_MASQUERADE xt_mark xt_MARK xt_connmark xt_CONNMARK xt_owner xt_bpf xt_LOG xt_NFLOG xt_limit xt_TCPMSS xt_tcpudp xt_multiport xt_quota xt_quota2 xt_comment xt_helper xt_mac xt_pkttype xt_policy xt_socket xt_TPROXY xt_u32 xt_length xt_iprange xt_hashlimit xt_ecn xt_dscp xt_CLASSIFY xt_CT xt_NFQUEUE xt_IDLETIMER ipt_REJECT ip6t_REJECT ip6t_rpfilter ipt_rpfilter nf_nat act_bpf cls_bpf sch_ingress sch_clsact cls_u32 act_police act_mirred tun dummy ifb; do modprobe $m 2>/dev/null || echo "no $m"; done
ip link set lo up; ip link set eth0 up; ip addr add 10.0.2.15/24 dev eth0; ip route add default via 10.0.2.2
(podman run --name a --replace --privileged --systemd=false --network host --cgroupns=host --cgroups=disabled -v /sys/fs/cgroup:/sys/fs/cgroup:rw --security-opt label=disable --rootfs /redroid /init qemu=1 androidboot.hardware=redroid androidboot.redroid_width=720 androidboot.redroid_height=1650 androidboot.redroid_dpi=320 androidboot.redroid_fps=30 androidboot.redroid_gpu_mode=guest; echo "== ended $?") &
exec bash
