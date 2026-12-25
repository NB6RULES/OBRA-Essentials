// Runs the Parasolid reader (libs/parasolid, built from /parasolid) off the main thread.
// The WebAssembly module has no imports, so it can only see the bytes handed to it.
self.onmessage = async (ev) => {
    try {
        const response = await fetch('libs/parasolid/parasolid_viewer.wasm');
        const { instance } = await WebAssembly.instantiate(await response.arrayBuffer(), {});
        const wasm = instance.exports;
        const input = new Uint8Array(ev.data);
        const ptr = wasm.alloc(input.length);
        new Uint8Array(wasm.memory.buffer, ptr, input.length).set(input);
        const out = wasm.convert(ptr, input.length);
        const header = new DataView(wasm.memory.buffer, out, 12);
        const status = header.getUint32(0, true);
        const length = header.getUint32(4, true);
        const payload = new Uint8Array(wasm.memory.buffer, out + 12, length).slice();
        if (status !== 0) {
            self.postMessage({ error: new TextDecoder().decode(payload) });
            return;
        }
        self.postMessage({ step: payload.buffer, warnings: header.getUint32(8, true) }, [payload.buffer]);
    } catch (e) {
        self.postMessage({ error: 'the reader stopped' });
    }
};
