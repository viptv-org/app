FROM debian:bullseye@sha256:6f519a81440354a85eb592c5f32109ab80605f6b892455983a6f618bf87fabe9

ENV DEBIAN_FRONTEND=noninteractive

RUN rm -f /etc/apt/sources.list /etc/apt/sources.list.d/* \
 && printf 'deb http://archive.debian.org/debian bullseye main\ndeb http://archive.debian.org/debian-security bullseye-security main\n' > /etc/apt/sources.list \
 && apt-get -o Acquire::Check-Valid-Until=false -o Acquire::Retries=3 update \
 && apt-get -o Acquire::Check-Valid-Until=false install -y --no-install-recommends \
    autoconf automake binutils build-essential ca-certificates curl file \
    libasound2-dev libbz2-dev libdrm-dev libegl1-mesa-dev libfontconfig1-dev libfreetype-dev \
    libfribidi-dev libgl1-mesa-dev libgnutls28-dev libgraphite2-dev libjack-jackd2-dev liblzma-dev \
    libpulse-dev libsndio-dev libtool libuchardet-dev libva-dev \
    libvdpau-dev libx11-dev libxext-dev libxv-dev libzvbi-dev nasm patch patchelf pkg-config python3 python3-pip python3-setuptools \
    xz-utils zlib1g-dev \
 && rm -rf /var/lib/apt/lists/* \
 && pip3 install --no-cache-dir meson==1.3.2 ninja==1.11.1.4

RUN mkdir -p /opt/viptv && chmod 1777 /opt/viptv

COPY pins.env build.sh probe.c host_libraries.py host-libraries.txt ffmpeg.patch mpv.patch /opt/viptv-linux-mpv/
