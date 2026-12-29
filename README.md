# RustCore GP — Android + Rust F1-style Racing Game

A lightweight 2.5D top-down open-wheel racing game for ARM64 Android. The Rust
core owns the full simulation (fixed-timestep vehicle physics, circuit, AI, race
logic and timing) behind a plain JNI `float[]` snapshot API with zero external
crates. The Kotlin frontend renders the track, vector cars and an F1-style HUD
using hardware-accelerated Canvas + `Choreographer` at up to 60 FPS.

## Game modes & features

- **Time Trial** — solo on optimal tyres, live lap timer, sector splits and a
  delta against your personal best (kept across restarts).
- **Quick Race** — 6-car, 5-lap standing start with a five-light sequence,
  five AI rivals (racing line, braking zones, overtaking offsets), live
  position/gap timing tower and a results screen.
- **Handling** — longitudinal drive/braking, speed-sensitive aero drag and
  downforce, slip-angle lateral grip, no-ABS wheel lockup under hard braking,
  and surface modifiers (asphalt / kerb vibration / gravel runoff / barrier
  bounce with speed loss).
- **Powertrain** — 8-speed sequential gearbox (automatic by default, manual
  shifters available in the pit menu), RPM curve and rev limiter, ERS with a
  4.0 MJ per-lap deploy limit, brake harvesting and None/Medium/Hotlap/Overtake
  modes.
- **DRS** — two zones on the main and back straights, qualifying/time-trial and
  within-1-second race eligibility at the detection lines, auto-close on braking.
- **Tyres** — Soft / Medium / Hard compounds with distinct peak grip, thermal
  windows, warm-up and progressive wear.
- **Circuit** — closed Catmull-Rom spline resampled to 512 points, 1943 m long,
  with kerbs, runoff, sector boundaries, DRS detection/activation markers, pit
  entry/exit, a checkered start line and ordered anti-shortcut checkpoints.

## Controls (landscape, immersive fullscreen)

- **Steer:** on-screen left/right buttons, or optional tilt steering.
- **Throttle / Brake:** lower-right pedals (multitouch; hold throttle during the
  start-light sequence to rev).
- **ERS:** tap the ERS panel to cycle None → Medium → Hotlap → Overtake.
- **DRS:** tap the DRS panel to arm/disarm; indicator turns cyan when open.
- **Gearbox:** manual shift `-` / `+` buttons appear when Manual is selected.
- **Pause / Pit Menu:** top-right pause button or system Back. Select session
  mode, tyre compound, automatic/manual gearbox, touch/tilt steering, reset the
  car on track, restart, or resume.

## Project layout

```
rust-core/
  src/math.rs      vector/math helpers
  src/track.rs     spline circuit, surfaces, racing line, checkpoints, geometry export
  src/vehicle.rs   physics, gearbox, ERS, DRS aero, tyres
  src/game.rs      sessions, start lights, AI, standings, snapshots, tests
  src/lib.rs       panic-safe plain JNI exports (kept starter greeting API + game API)
android-app/
  app/src/main/java/com/example/rusthello/
    MainActivity.kt   fullscreen landscape host + JNI declarations
    GameView.kt       Choreographer loop, input, camera, HUD, pit/finish menus
    TrackData.kt      parses nativeTrackGeometry() primitives
    TrackArt.kt       cached offscreen vector track bitmap
    CarArt.kt         vector open-wheel car silhouettes and liveries
.github/workflows/build-apk.yml  cargo test, NDK build, Gradle debug APK
```

## Native API (JNI)

`MainActivity` loads `librust_core.so` and declares the original `helloFromRust`,
`greetFromRust`, `addFromRust` plus:

- `nativeStep(dt: Float)` — clamps frame delta to 50 ms and runs fixed 1/60 s
  physics substeps (max 4).
- `nativeSetInputs(throttle, brake, steer)` — normalised driver inputs.
- `nativeSnapshot(): FloatArray` — 88-float flat state: 48 player/session header
  fields (pose, speed, gear, RPM, ERS, DRS, tyres, lap/sectors/delta, position,
  lights, phase, surface, inputs, flags) + 5 rivals × 8 fields.
- `nativeTrackGeometry(): FloatArray` — header, centerline points, racing-line
  offsets and kerb flags for the Canvas renderer.
- `nativeStartSession(mode)` (`0` Time Trial / `1` Quick Race),
  `nativeCycleErsMode()`, `nativeToggleDrs()`, `nativeSelectCompound(0|1|2)`,
  `nativeShiftUp()`, `nativeShiftDown()`, `nativeSetManualGearbox(manual)`,
  `nativeResetCar()`.

## Build

CI (`.github/workflows/build-apk.yml`) runs the host test suite, detects the
installed Android NDK dynamically, builds `librust_core.so` for
`aarch64-linux-android`, copies it into `jniLibs/arm64-v8a/`, builds the debug
APK and uploads it as `app-debug`.

For a local build (Rust with `rustup target add aarch64-linux-android`, Android
SDK + NDK, JDK 17):

```bash
export NDK_DIR=$(ls -d "${ANDROID_SDK_ROOT:-$ANDROID_HOME}"/ndk/* | sort -V | tail -n 1)
export CLANG_BIN=$(ls "$NDK_DIR"/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android*-clang | head -n 1)
mkdir -p .cargo
cat > .cargo/config.toml <<EOF
[target.aarch64-linux-android]
linker = "$CLANG_BIN"
EOF

(cd rust-core && cargo test && cargo build --release --target aarch64-linux-android)
mkdir -p android-app/app/src/main/jniLibs/arm64-v8a
cp rust-core/target/aarch64-linux-android/release/librust_core.so \
   android-app/app/src/main/jniLibs/arm64-v8a/
(cd android-app && ./gradlew assembleDebug)
```

The APK is written to `android-app/app/build/outputs/apk/debug/app-debug.apk`.
Install with `adb install -r <apk>`.

## Tests

`cd rust-core && cargo test` covers the preserved starter helpers plus game
systems: finite snapshot/state over 10,000 random-input ticks, synthetic lap and
anti-shortcut checkpoints, a real physics autopilot lap, ERS deployment/harvest
clamping, DRS activation and brake cancellation, tyre wear/grip degradation,
surface modifiers/projection/geometry export, start-light sequence and AI launch,
and a complete 5-lap Quick Race to the flag.
