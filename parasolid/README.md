# Parasolid reader

Turns `.x_t` / `.x_b` into STEP for the 3D viewer.

- `xtopen-core/` — from [solidcraft-parasolid](https://github.com/41Opty41/solidcraft-parasolid) (commit `aff3d78`), MIT OR Apache-2.0. Tests removed.
- `wasm/` — small wrapper. The built module has no imports.

Run `./build.sh` after changing either; the built `.wasm` is committed, so the app build needs no Rust.
