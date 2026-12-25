fn main() {
    // Otherwise the exe asks for VCRUNTIME140.dll, which a fresh Windows does not have.
    // SAFETY: nothing else runs in this process yet.
    unsafe { std::env::set_var("STATIC_VCRUNTIME", "true") };
    tauri_build::build()
}
