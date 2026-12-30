FROM ubuntu:22.04@sha256:f8094bc50f643efc04935a4bc01e4050c7e117cfaefc6653c8215aa876f7762f

RUN apt-get -o Acquire::Retries=3 update \
 && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
    gcc libc6-dev zlib1g-dev libfontconfig1 libx11-6 libxi6 libxrender1 libxtst6 \
 && rm -rf /var/lib/apt/lists/*
