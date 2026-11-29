#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")"
CLANG="${CLANG:-clang}"
"$CLANG" -target bpfel -O2 -g -mcpu=v2 -c bpf/tls.c -o tls_bpf.o
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags='-s -w' -o ../../app/src/main/jniLibs/arm64-v8a/libapkprobes.so .
