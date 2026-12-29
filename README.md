# rust-app-android

Minimal Android + Rust starter project. Rust exposes plain JNI functions from a zero-dependency `cdylib`, and the Kotlin app displays results on a single screen.

## What's included

- `rust-core/` — Rust `cdylib` with zero external dependencies:
  - `helloFromRust(): String` → `"Hello from Rust"`
  - `greetFromRust(name: String): String` → `"Hello, <name>!"` (or the default greeting for blank input)
  - `addFromRust(a: Int, b: Int): Int` → saturating addition
  - Pure Rust helpers + unit tests (`cargo test`)
  - Panic-safe JNI wrappers using `catch_unwind`
- `android-app/` — Single-screen Kotlin app (package `com.example.rusthello`) that loads `librust_core.so`, shows the greeting, and demos the string and number bridges.
- `.github/workflows/build-apk.yml` — CI that installs JDK 17, adds Rust target `aarch64-linux-android`, detects the Android NDK dynamically, builds the Rust library, builds the debug APK with Gradle, and uploads the `app-debug` artifact.

## Project layout

```
rust-core/
  Cargo.toml
  src/lib.rs
android-app/
  gradlew, gradle/wrapper/, settings.gradle, build.gradle, gradle.properties
  app/build.gradle, app/proguard-rules.pro
  app/src/main/AndroidManifest.xml
  app/src/main/java/com/example/rusthello/MainActivity.kt
  app/src/main/res/...
.github/workflows/build-apk.yml
```

## Build locally

Prerequisites: Rust (with `rustup target add aarch64-linux-android`), Android SDK + NDK, JDK 17, and the Android platform/build tools used by `compileSdk 34`.

```bash
# 1. Build the Rust library for Android arm64
export NDK_DIR=$(ls -d "${ANDROID_SDK_ROOT:-$ANDROID_HOME}"/ndk/* | sort -V | tail -n 1)
export CLANG_BIN=$(ls "$NDK_DIR"/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android*-clang | head -n 1)
mkdir -p .cargo
cat > .cargo/config.toml <<EOF
[target.aarch64-linux-android]
linker = "$CLANG_BIN"
EOF

cd rust-core
cargo test
cargo build --release --target aarch64-linux-android
cd ..

# 2. Copy the native library into the Android project
mkdir -p android-app/app/src/main/jniLibs/arm64-v8a
cp rust-core/target/aarch64-linux-android/release/librust_core.so \
   android-app/app/src/main/jniLibs/arm64-v8a/

# 3. Build the debug APK
cd android-app
./gradlew assembleDebug
```

The APK is at `android-app/app/build/outputs/apk/debug/app-debug.apk`.

## Install and debug

```bash
adb install -r android-app/app/build/outputs/apk/debug/app-debug.apk
adb logcat | grep -E "AndroidRuntime|rusthello|rust_core"
```

You can also download the `app-debug` artifact from the latest successful GitHub Actions run.

## Adding new Rust functions

1. Add a `#[no_mangle] pub unsafe extern "C" fn Java_com_example_rusthello_MainActivity_<methodName>(...)` in `rust-core/src/lib.rs`.
2. Add `external fun <methodName>(...): ...` in `MainActivity.kt`.
3. Rebuild the Rust library, copy the `.so`, and run `./gradlew assembleDebug`.

Keep pure logic in normal Rust functions with `#[cfg(test)]` unit tests, and keep JNI wrapper functions thin. For large APIs with many objects/callbacks, consider the `jni` crate instead of hand-written table access.

## Important implementation notes

- `NewStringUTF` is at JNI function-table index `167` (confirmed against AOSP `jni.h`); using the wrong index crashes the app at startup.
- `android.useAndroidX=true` must be in `android-app/gradle.properties`.
- The project uses AGP `8.1.1` with Gradle `8.4`. A committed Gradle wrapper (`./gradlew`) pins the Gradle version.
- The current APK only includes the `arm64-v8a` Rust library.
