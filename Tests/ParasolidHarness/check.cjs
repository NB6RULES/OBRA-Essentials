// Opens the sample files with the bundled reader, then with the viewer's STEP engine.
const fs = require('fs');
const path = require('path');
const viewer = path.join(__dirname, '../../OBRAEssentials/Resources/Viewer');
const occtInit = require(path.join(viewer, 'libs/occt/occt-import-js.js'));
const module_ = new WebAssembly.Module(fs.readFileSync(path.join(viewer, 'libs/parasolid/parasolid_viewer.wasm')));
if (WebAssembly.Module.imports(module_).length) { throw new Error('the reader must have no imports'); }

const expected = { 'box.x_t': [20, 10, 5], 'plate_with_hole.x_b': [40, 40, 10], 'cylinder.x_b': [20, 20, 20], 'assembly_two_parts.x_b': [50, 10, 10] };

(async () => {
    const occt = await occtInit();
    for (const [file, size] of Object.entries(expected)) {
        const wasm = new WebAssembly.Instance(module_, {}).exports;
        const input = fs.readFileSync(path.join(__dirname, file));
        const ptr = wasm.alloc(input.length);
        new Uint8Array(wasm.memory.buffer, ptr, input.length).set(input);
        const out = wasm.convert(ptr, input.length);
        const header = new DataView(wasm.memory.buffer, out, 12);
        if (header.getUint32(0, true) !== 0) { throw new Error(file + ': not read'); }
        const step = new Uint8Array(wasm.memory.buffer, out + 12, header.getUint32(4, true)).slice();
        const result = occt.ReadStepFile(step, null);
        const min = [Infinity, Infinity, Infinity], max = [-Infinity, -Infinity, -Infinity];
        for (const mesh of result.meshes) {
            mesh.attributes.position.array.forEach((v, i) => { min[i % 3] = Math.min(min[i % 3], v); max[i % 3] = Math.max(max[i % 3], v); });
        }
        const got = max.map((v, i) => v - min[i]);
        if (!result.success || got.some((v, i) => Math.abs(v - size[i]) > 0.05)) { throw new Error(file + ': wrong size ' + got); }
        console.log('ok', file, got.map((v) => v.toFixed(2)).join(' x '));
    }
})().catch((e) => { console.error(e.message); process.exit(1); });
