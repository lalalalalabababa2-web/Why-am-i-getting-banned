#!/bin/bash
# Rust -> WebAssembly. Needs: rustup target wasm32-unknown-unknown, wasm-bindgen-cli 0.2.130; wasm-opt is optional.
set -e; cd "$(dirname "$0")"
(cd synth && cargo build --release --target wasm32-unknown-unknown) & SY=$!
cargo build --release --target wasm32-unknown-unknown
wasm-bindgen --target web --no-typescript --out-dir web/pkg target/wasm32-unknown-unknown/release/blackwater.wasm
O=${WASM_OPT:-$(command -v wasm-opt || true)}
if [ -n "$O" ] && [ -z "$FAST" ]; then "$O" -O3 --enable-simd --enable-bulk-memory --enable-nontrapping-float-to-int --enable-sign-ext --enable-mutable-globals --enable-reference-types --enable-multivalue web/pkg/blackwater_bg.wasm -o web/pkg/o.wasm && mv web/pkg/o.wasm web/pkg/blackwater_bg.wasm; fi
wait $SY; cp synth/target/wasm32-unknown-unknown/release/synth.wasm web/pkg/
ls -la web/pkg
