# The toolchain the server tests compile with, at the versions systems/Dockerfile uses.
FROM golang:1.27.5-trixie AS go
FROM node:24-trixie-slim AS node

FROM hexpm/elixir:1.20.1-erlang-29.0.2-debian-trixie-20260610-slim
RUN apt-get update -y && apt-get install -y --no-install-recommends \
      build-essential git ca-certificates curl pkg-config libssl-dev \
      libsodium-dev libopus-dev libsrtp2-dev ffmpeg \
    && rm -rf /var/lib/apt/lists/*
COPY --from=go /usr/local/go /usr/local/go
COPY --from=node /usr/local/bin/node /usr/local/bin/node
ENV LANG=C.UTF-8 RUSTUP_HOME=/opt/rustup CARGO_HOME=/opt/cargo
ENV PATH="/usr/local/go/bin:/opt/cargo/bin:${PATH}"
RUN curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs -o /tmp/rustup-init.sh \
    && sh /tmp/rustup-init.sh -y --no-modify-path --profile minimal --default-toolchain 1.96.0 \
    && rm /tmp/rustup-init.sh
RUN mix local.hex --force && mix local.rebar --force
