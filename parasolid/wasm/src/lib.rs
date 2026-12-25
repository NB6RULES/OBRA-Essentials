//! Parasolid (.x_t / .x_b) → STEP, for the 3D viewer. Plain C ABI and no imports,
//! so the module cannot reach the network, the file system or the page.

use xtopen_core::{convert_bytes_to_step, StepOptions};

#[no_mangle]
pub extern "C" fn alloc(len: usize) -> *mut u8 {
    Box::into_raw(vec![0u8; len].into_boxed_slice()) as *mut u8
}

/// Returns [u32 status][u32 length][u32 warnings][payload]. Status 0: payload is STEP.
/// Status 1: payload is an error message.
/// The instance is thrown away after one conversion, so nothing is freed.
///
/// # Safety
/// `ptr` and `len` must describe a buffer obtained from `alloc`.
#[no_mangle]
pub unsafe extern "C" fn convert(ptr: *const u8, len: usize) -> *const u8 {
    let data = std::slice::from_raw_parts(ptr, len);
    let (status, warnings, payload) = match convert_bytes_to_step(data, &StepOptions::default()) {
        Ok(out) => (0u32, out.warnings.len() as u32, out.step.into_bytes()),
        Err(e) => (1u32, 0, e.to_string().into_bytes()),
    };
    let mut result = Vec::with_capacity(payload.len() + 12);
    result.extend_from_slice(&status.to_le_bytes());
    result.extend_from_slice(&(payload.len() as u32).to_le_bytes());
    result.extend_from_slice(&warnings.to_le_bytes());
    result.extend_from_slice(&payload);
    Box::into_raw(result.into_boxed_slice()) as *const u8
}
