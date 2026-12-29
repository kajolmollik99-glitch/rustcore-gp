use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_void};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Mutex, OnceLock};

pub mod game;
pub mod math;
pub mod track;
pub mod vehicle;

use game::{Game, SNAPSHOT_LEN};

// Indices into the JNIEnv function table (JNINativeInterface).
const NEW_STRING_UTF: usize = 167;
const GET_STRING_UTF_CHARS: usize = 169;
const RELEASE_STRING_UTF_CHARS: usize = 170;
const NEW_FLOAT_ARRAY: usize = 181;
const GET_FLOAT_ARRAY_REGION: usize = 205;
const SET_FLOAT_ARRAY_REGION: usize = 213;

type NewStringUtfFn = unsafe extern "system" fn(*mut c_void, *const c_char) -> *mut c_void;
type GetStringUtfCharsFn =
    unsafe extern "system" fn(*mut c_void, *mut c_void, *mut u8) -> *const c_char;
type ReleaseStringUtfCharsFn =
    unsafe extern "system" fn(*mut c_void, *mut c_void, *const c_char);
type NewFloatArrayFn = unsafe extern "system" fn(*mut c_void, i32) -> *mut c_void;
type SetFloatArrayRegionFn =
    unsafe extern "system" fn(*mut c_void, *mut c_void, i32, i32, *const f32);
type GetFloatArrayRegionFn =
    unsafe extern "system" fn(*mut c_void, *mut c_void, i32, i32, *mut f32);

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

unsafe fn new_float_array(env: *mut *const *const c_void, len: usize) -> *mut c_void {
    let table = *env;
    let new_array: NewFloatArrayFn = std::mem::transmute(*table.add(NEW_FLOAT_ARRAY));
    new_array(env as *mut c_void, len as i32)
}

unsafe fn set_float_array_region(
    env: *mut *const *const c_void,
    array: *mut c_void,
    start: usize,
    data: &[f32],
) -> bool {
    if array.is_null() {
        return false;
    }
    let table = *env;
    let set_region: SetFloatArrayRegionFn =
        std::mem::transmute(*table.add(SET_FLOAT_ARRAY_REGION));
    set_region(
        env as *mut c_void,
        array,
        start as i32,
        data.len() as i32,
        data.as_ptr(),
    );
    true
}

static GAME: OnceLock<Mutex<Game>> = OnceLock::new();

fn game() -> &'static Mutex<Game> {
    GAME.get_or_init(|| Mutex::new(Game::new()))
}

// ----------------------------------------------------------------------
// Existing starter JNI functions (kept intact)
// ----------------------------------------------------------------------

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

// ----------------------------------------------------------------------
// Racing JNI API: thin, panic-safe wrappers over the pure Rust Game.
// ----------------------------------------------------------------------

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeStep(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
    dt_seconds: f32,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.step_frame(dt_seconds);
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeSetInputs(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
    throttle: f32,
    brake: f32,
    steer: f32,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.set_inputs(throttle, brake, steer);
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeCycleErsMode(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.cycle_ers_mode();
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeToggleDrs(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.toggle_drs();
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeSelectCompound(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
    compound: i32,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.select_compound(compound);
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeStartSession(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
    mode: i32,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.start_session(mode);
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeResetCar(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.reset_car();
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeShiftUp(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.shift_up();
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeShiftDown(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.shift_down();
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeSetManualGearbox(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
    manual: u8,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.set_auto_gearbox(manual == 0);
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeSnapshot(
    env: *mut *const *const c_void,
    _thiz: *mut c_void,
) -> *mut c_void {
    let snapshot = catch_unwind(AssertUnwindSafe(|| {
        let mut arr = [0.0f32; SNAPSHOT_LEN];
        if let Ok(g) = game().lock() {
            g.fill_snapshot(&mut arr);
        }
        arr
    }))
    .unwrap_or([0.0f32; SNAPSHOT_LEN]);

    let array = new_float_array(env, SNAPSHOT_LEN);
    if array.is_null() {
        return std::ptr::null_mut();
    }
    set_float_array_region(env, array, 0, &snapshot);
    array
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeTrackGeometry(
    env: *mut *const *const c_void,
    _thiz: *mut c_void,
) -> *mut c_void {
    let geometry = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(g) = game().lock() {
            g.track.geometry_flat()
        } else {
            Vec::new()
        }
    }))
    .unwrap_or_default();

    let array = new_float_array(env, geometry.len());
    if array.is_null() {
        return std::ptr::null_mut();
    }
    set_float_array_region(env, array, 0, &geometry);
    array
}



unsafe fn get_float_array_region(
    env: *mut *const *const c_void,
    array: *mut c_void,
    out: &mut [f32],
) -> bool {
    if array.is_null() {
        return false;
    }
    let table = *env;
    let get_region: GetFloatArrayRegionFn =
        std::mem::transmute(*table.add(GET_FLOAT_ARRAY_REGION));
    get_region(
        env as *mut c_void,
        array,
        0,
        out.len() as i32,
        out.as_mut_ptr(),
    );
    true
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeStartWeekend(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
    session: i32,
    circuit: i32,
    distance_mode: i32,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.start_weekend(
                session.clamp(0, 3) as u8,
                circuit.clamp(0, 5) as u8,
                distance_mode.clamp(0, 3) as u8,
            );
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeSetSetup(
    env: *mut *const *const c_void,
    _thiz: *mut c_void,
    array: *mut c_void,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let mut buf = [0.0f32; vehicle::SETUP_LEN];
        if get_float_array_region(env, array, &mut buf) {
            if let Ok(mut g) = game().lock() {
                g.set_setup_flat(&buf);
            }
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeSetWeatherRain(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
    rain: f32,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.set_weather_rain(rain);
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeTriggerFlag(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
    flag: i32,
    duration: f32,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.trigger_flag(flag.clamp(0, 3) as u8, duration);
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeSkipQualiSegment(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.skip_qualifying_segment();
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeFinishSessionNow(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.finish_session_now();
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeTogglePitRequest(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.toggle_pit_request();
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeTogglePitLimiter(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.toggle_pit_limiter();
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeToggleWingRepair(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.toggle_wing_repair();
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_nativeSelectNextCompound(
    _env: *mut *const *const c_void,
    _thiz: *mut c_void,
    compound: i32,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut g) = game().lock() {
            g.select_next_compound(compound);
        }
    }));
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
