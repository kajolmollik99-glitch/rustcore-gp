use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_void};
use std::panic::{catch_unwind, AssertUnwindSafe};

// Indices into the JNIEnv function table (JNINativeInterface).
const NEW_STRING_UTF: usize = 167;
const GET_STRING_UTF_CHARS: usize = 169;
const RELEASE_STRING_UTF_CHARS: usize = 170;

type NewStringUtfFn = unsafe extern "system" fn(*mut c_void, *const c_char) -> *mut c_void;
type GetStringUtfCharsFn =
    unsafe extern "system" fn(*mut c_void, *mut c_void, *mut u8) -> *const c_char;
type ReleaseStringUtfCharsFn =
    unsafe extern "system" fn(*mut c_void, *mut c_void, *const c_char);

/// Pure Rust greeting logic (unit-testable without Android/JNI).
pub fn greeting_for(name: &str) -> String {
    let name = name.trim();
    if name.is_empty() {
        "Hello from Rust".to_string()
    } else {
        format!("Hello, {name}!")
    }
}

/// Pure Rust addition helper used by the JNI example.
pub fn add_numbers(a: i32, b: i32) -> i32 {
    a.saturating_add(b)
}

unsafe fn new_string_utf(env: *mut *const *const c_void, value: &str) -> *mut c_void {
    // JNI modified UTF-8 cannot contain embedded NUL bytes; strip them defensively.
    let cleaned: String = value.chars().filter(|&c| c != '\0').collect();
    let c_value = match CString::new(cleaned) {
        Ok(v) => v,
        Err(_) => return std::ptr::null_mut(),
    };
    let table = *env;
    let new_string_utf_fn: NewStringUtfFn = std::mem::transmute(*table.add(NEW_STRING_UTF));
    new_string_utf_fn(env as *mut c_void, c_value.as_ptr())
}

unsafe fn get_string_utf(env: *mut *const *const c_void, jstring: *mut c_void) -> Option<String> {
    if jstring.is_null() {
        return Some(String::new());
    }
    let table = *env;
    let get_chars: GetStringUtfCharsFn = std::mem::transmute(*table.add(GET_STRING_UTF_CHARS));
    let release_chars: ReleaseStringUtfCharsFn =
        std::mem::transmute(*table.add(RELEASE_STRING_UTF_CHARS));

    let ptr = get_chars(env as *mut c_void, jstring, std::ptr::null_mut());
    if ptr.is_null() {
        return None;
    }
    let value = CStr::from_ptr(ptr).to_string_lossy().into_owned();
    release_chars(env as *mut c_void, jstring, ptr);
    Some(value)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_helloFromRust(
    env: *mut *const *const c_void,
    _thiz: *mut c_void,
) -> *mut c_void {
    catch_unwind(AssertUnwindSafe(|| new_string_utf(env, "Hello from Rust")))
        .unwrap_or_else(|_| new_string_utf(env, "Hello from Rust"))
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_greetFromRust(
    env: *mut *const *const c_void,
    _thiz: *mut c_void,
    name: *mut c_void,
) -> *mut c_void {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let name = get_string_utf(env, name).unwrap_or_default();
        greeting_for(&name)
    }));
    match result {
        Ok(message) => new_string_utf(env, &message),
        Err(_) => new_string_utf(env, "Hello from Rust"),
    }
}

#[no_mangle]
pub extern "C" fn Java_com_example_rusthello_MainActivity_addFromRust(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
    a: i32,
    b: i32,
) -> i32 {
    catch_unwind(|| add_numbers(a, b)).unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_name_returns_default_greeting() {
        assert_eq!(greeting_for(""), "Hello from Rust");
        assert_eq!(greeting_for("   "), "Hello from Rust");
    }

    #[test]
    fn named_greeting_trims_whitespace() {
        assert_eq!(greeting_for("  Ada  "), "Hello, Ada!");
    }

    #[test]
    fn addition_handles_basic_and_overflow_cases() {
        assert_eq!(add_numbers(2, 3), 5);
        assert_eq!(add_numbers(i32::MAX, 1), i32::MAX);
    }
}
