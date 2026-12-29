# edition = "2024" and let_chains require Rust >= 1.88.
FROM rust:1-slim-bookworm AS builder

WORKDIR /src
COPY Cargo.toml Cargo.lock ./
COPY crates/dsh-link-proto ./crates/dsh-link-proto
COPY crates/dsh-relayd ./crates/dsh-relayd
COPY crates/dsh-hostd ./crates/dsh-hostd
COPY crates/dsh-core ./crates/dsh-core
COPY crates/dsh-ffi ./crates/dsh-ffi
COPY crates/dsh-cli ./crates/dsh-cli

RUN cargo build --release --bin dsh-relayd

FROM debian:bookworm-slim

RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --create-home --shell /usr/sbin/nologin relay \
    && mkdir -p /data \
    && chown -R relay:relay /data

COPY --from=builder /src/target/release/dsh-relayd /usr/local/bin/dsh-relayd

USER relay
WORKDIR /data

ENV RELAY_BIND_ADDR=0.0.0.0:8080
ENV RELAY_DATA_DIR=/data

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8080/health || exit 1

ENTRYPOINT ["/usr/local/bin/dsh-relayd"]
