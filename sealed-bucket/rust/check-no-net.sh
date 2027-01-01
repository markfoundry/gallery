#!/bin/bash
# Fails when the format crate (gcb-core) or the engine (gcb-engine) could reach a network: an HTTP, socket, DNS or TLS crate anywhere
# in its dependency tree (on any target, test dependencies included), a file-system crate in what it ships, or a network, file or
# process call in its own sources (engine/tests may use files: they are never shipped). The app's docs/CLOUD_BACKUP.md section 10:
# the network is only in the host's net/ code, which the engine reaches through its ports (the app's docs/RUST_CORE.md).
set -euo pipefail
cd "$(dirname "$0")"

net='reqwest|hyper|hyper-util|hyper-rustls|hyper-tls|h2|h3|http|http-body|http-body-util|httparse|ureq|curl|curl-sys|isahc|attohttpc|surf|tiny_http|actix-web|axum|warp|tokio|tokio-util|async-std|async-io|async-net|smol|mio|socket2|tungstenite|tokio-tungstenite|websocket|quinn|libp2p|trust-dns-resolver|hickory-resolver|rustls|rustls-pki-types|tokio-rustls|native-tls|tokio-native-tls|openssl|openssl-sys|boring|boring-sys|schannel|security-framework|webpki|webpki-roots|rustls-webpki'
files='tempfile|walkdir|memmap2|fs-err|fs_extra|notify|dirs|directories'

crates() { cargo tree --offline -q -p "$1" --target all --prefix none --format '{p}' "${@:2}" | awk '{print $1}' | sort -u; }

fail=0
summary=""
for pkg in gcb-core gcb-engine; do
  shipped=$(crates "$pkg" -e normal,build)
  everything=$(crates "$pkg" -e normal,build,dev)
  if bad=$(printf '%s\n' "$everything" | grep -E -x "$net"); then
    echo "network, socket or TLS crates in $pkg's tree:"; printf '  %s\n' $bad; fail=1
  fi
  if bad=$(printf '%s\n' "$shipped" | grep -E -x "$files"); then
    echo "file-system crates in what $pkg ships:"; printf '  %s\n' $bad; fail=1
  fi
  summary="$summary $pkg $(printf '%s\n' "$shipped" | wc -l | tr -d ' ') shipped, $(printf '%s\n' "$everything" | wc -l | tr -d ' ') with tests;"
done
if grep -rn -E 'std::(net|fs|process)|TcpStream|UdpSocket|TcpListener|File::(open|create)' core/src engine/src; then
  echo "gcb-core's or gcb-engine's sources reach for the network, files or processes (above)"; fail=1
fi
[ "$fail" = 0 ] && echo "no network, socket, TLS or file crate:$summary"
exit "$fail"
