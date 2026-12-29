use std::os::raw::{c_char, c_void};

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_helloFromRust(
    env: *mut *const *const c_void,
    _thiz: *mut c_void,
) -> *mut c_void {
    type NewStringUtfFn = unsafe extern "system" fn(env: *mut c_void, utf: *const c_char) -> *mut c_void;
    let jni_interface = *env as *const *const c_void;
    // NewStringUTF is entry 167 in the JNINativeInterface function table.
    let new_string_utf_ptr = *jni_interface.add(167) as *const c_void;
    let new_string_utf: NewStringUtfFn = std::mem::transmute(new_string_utf_ptr);

    let s = c"Hello from Rust";
    new_string_utf(env as *mut c_void, s.as_ptr())
}
