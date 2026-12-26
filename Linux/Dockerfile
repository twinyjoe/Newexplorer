# Ubuntu 22.04, the oldest base that the package supports (Linux Lite 6). What is built here runs on newer ones too.
FROM ubuntu:22.04
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
    build-essential pkg-config dpkg-dev desktop-file-utils ca-certificates \
    libwebkit2gtk-4.1-dev libgtk-3-dev
