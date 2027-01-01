FROM golang:1.26-alpine AS build
WORKDIR /src
COPY go.mod ./
COPY . .
ARG VERSION=
RUN CGO_ENABLED=0 GOOS=linux go build -trimpath \
    -ldflags="-s -w ${VERSION:+-X main.version=${VERSION}}" \
    -o /out/homedrop-server ./cmd/server
FROM debian:trixie-slim
RUN apt-get update && apt-get install -y --no-install-recommends apksigner aapt minisign default-jre-headless ca-certificates tzdata && rm -rf /var/lib/apt/lists/*
RUN groupadd -g 65532 homedrop && useradd -u 65532 -g homedrop -M homedrop && mkdir -p /app/data && chown -R homedrop:homedrop /app
WORKDIR /app
COPY --from=build /out/homedrop-server /app/homedrop-server
USER homedrop
ENV HOMEDROP_LISTEN=:8788 HOMEDROP_DATA_DIR=/app/data
VOLUME ["/app/data"]
EXPOSE 8788
ENTRYPOINT ["/app/homedrop-server"]
