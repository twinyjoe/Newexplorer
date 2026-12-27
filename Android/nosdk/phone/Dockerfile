# A Linux whose kernel has Android's binder, and in it Android 13 as a container.
FROM ubuntu:24.04
RUN apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends linux-image-generic podman kmod iproute2 iptables udev
COPY --from=redroid/redroid:13.0.0_64only-latest / /redroid/
COPY start.sh /start.sh
RUN chmod +x /start.sh
