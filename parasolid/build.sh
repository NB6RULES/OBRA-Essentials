#!/bin/sh
# Needs a Rust toolchain with the wasm32-unknown-unknown target.
set -e
cd "$(dirname "$0")/wasm"
cargo build --release --locked --target wasm32-unknown-unknown
cp target/wasm32-unknown-unknown/release/parasolid_viewer.wasm ../../OBRAEssentials/Resources/Viewer/libs/parasolid/
