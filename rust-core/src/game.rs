//! Race session logic: Time Trial, 5-lap Quick Race, AI rivals, ERS/DRS,
//! lap counting/checkpoints, standings and the flat float snapshot layout.

use crate::math::{clamp, forward_distance, wrap_angle, wrap_pos, Vec2};
use crate::track::{Surface, Track, NUM_CHECKPOINTS, NUM_SAMPLES};
use crate::vehicle::{
    DrsState, ErsMode, Inputs, TyreCompound, VehicleSim, DRS_DRAG_FACTOR, DOWNFORCE_K, FIXED_DT,
    G, MASS, MAX_FRAME_DT, MAX_SUBSTEPS,
};

pub const RIVAL_COUNT: usize = 5;
pub const RIVAL_STRIDE: usize = 8;
pub const SNAPSHOT_HEADER: usize = 48;
pub const SNAPSHOT_LEN: usize = SNAPSHOT_HEADER + RIVAL_COUNT * RIVAL_STRIDE;

// Snapshot float indices (mirrored in Kotlin GameView.kt).
pub const SNAP_PLAYER_X: usize = 0;
pub const SNAP_PLAYER_Y: usize = 1;
pub const SNAP_HEADING: usize = 2;
pub const SNAP_SPEED_KMH: usize = 3;
pub const SNAP_GEAR: usize = 4;
pub const SNAP_RPM: usize = 5;
pub const SNAP_ERS_PCT: usize = 6;
pub const SNAP_ERS_MODE: usize = 7;
pub const SNAP_DRS_STATE: usize = 8;
pub const SNAP_COMPOUND: usize = 9;
pub const SNAP_TYRE_WEAR: usize = 10;
pub const SNAP_TYRE_TEMP: usize = 11;
pub const SNAP_LAP: usize = 12;
pub const SNAP_TOTAL_LAPS: usize = 13;
pub const SNAP_LAP_TIME: usize = 14;
pub const SNAP_SECTOR1: usize = 15;
pub const SNAP_SECTOR2: usize = 16;
pub const SNAP_SECTOR3: usize = 17;
pub const SNAP_DELTA: usize = 18;
pub const SNAP_DELTA_FLAG: usize = 19;
pub const SNAP_POSITION: usize = 20;
pub const SNAP_TOTAL_CARS: usize = 21;
pub const SNAP_START_LIGHTS: usize = 22;
pub const SNAP_RACE_PHASE: usize = 23;
pub const SNAP_SURFACE: usize = 24;
pub const SNAP_VIBRATION: usize = 25;
pub const SNAP_WHEEL_LOCK: usize = 26;
pub const SNAP_THROTTLE: usize = 27;
pub const SNAP_BRAKE: usize = 28;
pub const SNAP_STEER: usize = 29;
pub const SNAP_GAP_AHEAD: usize = 30;
pub const SNAP_BEST_LAP: usize = 31;
pub const SNAP_LAST_LAP: usize = 32;
pub const SNAP_DRS_ELIGIBLE: usize = 33;
pub const SNAP_ERS_DEPLOYED_PCT: usize = 34;
pub const SNAP_SESSION_MODE: usize = 35;
pub const SNAP_RACE_TIME: usize = 36;
pub const SNAP_DRS_ARMED: usize = 37;
pub const SNAP_LAP_RUNNING: usize = 38;
pub const SNAP_RACE_FINISHED: usize = 39;
pub const SNAP_LAT_OFFSET: usize = 40;
pub const SNAP_DRS_ZONE: usize = 41;
pub const SNAP_LAP_VALID: usize = 42;
pub const SNAP_ERS_DEPLOYING: usize = 43;
pub const SNAP_TOTAL_DISTANCE: usize = 44;
pub const SNAP_PLAYER_LAPS: usize = 45;
pub const SNAP_AUTO_GEARBOX: usize = 46;
pub const SNAP_REV_LIMITER: usize = 47;

// Rival block indices relative to SNAPSHOT_HEADER + i * RIVAL_STRIDE
pub const RIVAL_ACTIVE: usize = 0;
pub const RIVAL_X: usize = 1;
pub const RIVAL_Y: usize = 2;
pub const RIVAL_HEADING: usize = 3;
pub const RIVAL_SPEED_KMH: usize = 4;
pub const RIVAL_LAP: usize = 5;
pub const RIVAL_POSITION: usize = 6;
pub const RIVAL_FINISHED: usize = 7;

pub const MODE_TIME_TRIAL: u8 = 0;
pub const MODE_QUICK_RACE: u8 = 1;

pub const PHASE_TIME_TRIAL: u8 = 0;
pub const PHASE_GRID: u8 = 1;
pub const PHASE_RACING: u8 = 2;
pub const PHASE_FINISHED: u8 = 3;

pub const QUICK_RACE_LAPS: u32 = 5;
pub const START_LIGHTS_OUT_TIME: f32 = 5.2;

#[derive(Clone, Copy, Debug)]
pub struct Rival {
    pub active: bool,
    pub pos: Vec2,
    pub heading: f32,
    pub speed: f32,
    pub s: f32,
    pub prev_s: f32,
    pub lat: f32,
    pub target_lat: f32,
    pub laps_completed: u32,
    pub lap_running: bool,
    pub total_distance: f32,
    pub finished: bool,
    pub finish_time: f32,
    pub skill: f32,
    pub reaction: f32,
    pub position: u32,
}

impl Rival {
    fn inactive() -> Self {
        Self {
            active: false,
            pos: Vec2::new(0.0, 0.0),
            heading: 0.0,
            speed: 0.0,
            s: 0.0,
            prev_s: 0.0,
            lat: 0.0,
            target_lat: 0.0,
            laps_completed: 0,
            lap_running: false,
            total_distance: 0.0,
            finished: false,
            finish_time: 0.0,
            skill: 0.98,
            reaction: 0.1,
            position: 0,
        }
    }
}

pub struct Game {
    pub track: Track,
    pub player: VehicleSim,
    pub rivals: [Rival; RIVAL_COUNT],
    pub inputs: Inputs,

    pub mode: u8,
    pub phase: u8,
    pub total_laps: u32,
    pub start_lights: u8,
    pub lights_timer: f32,
    pub race_time: f32,
    pub player_finished: bool,
    pub player_finish_time: f32,

    pub player_distance: f32,
    pub player_laps_completed: u32,
    pub current_lap: u32,
    pub lap_running: bool,
    pub lap_time: f32,
    pub lap_valid: bool,
    pub next_checkpoint: usize,
    pub sector_times: [f32; 3],
    pub sector_phase: u8,
    pub sector_purple_timer: f32,
    pub best_lap: [f32; 2],
    pub last_lap: [f32; 2],
    pub best_sectors: [[f32; 3]; 2],

    pub delta: f32,
    pub delta_flag: u8,
    pub gap_ahead: f32,
    pub player_position: u32,

    pub drs_eligible: [bool; 2],
    pub drs_blocked: [bool; 2],
    pub drs_zone_active: i32,

    pub compound: TyreCompound,
    pub accumulator: f32,
}

impl Game {
    pub fn new() -> Self {
        let track = Track::new();
        let compound = TyreCompound::Medium;
        let player = VehicleSim::new(compound);
        let rivals = [Rival::inactive(); RIVAL_COUNT];
        let mut g = Self {
            track,
            player,
            rivals,
            inputs: Inputs::default(),
            mode: MODE_TIME_TRIAL,
            phase: PHASE_TIME_TRIAL,
            total_laps: 0,
            start_lights: 0,
            lights_timer: 0.0,
            race_time: 0.0,
            player_finished: false,
            player_finish_time: 0.0,
            player_distance: 0.0,
            player_laps_completed: 0,
            current_lap: 1,
            lap_running: false,
            lap_time: 0.0,
            lap_valid: true,
            next_checkpoint: 0,
            sector_times: [0.0; 3],
            sector_phase: 0,
            sector_purple_timer: 0.0,
            best_lap: [0.0; 2],
            last_lap: [0.0; 2],
            best_sectors: [[0.0; 3]; 2],
            delta: 0.0,
            delta_flag: 0,
            gap_ahead: 0.0,
            player_position: 1,
            drs_eligible: [false; 2],
            drs_blocked: [false; 2],
            drs_zone_active: -1,
            compound,
            accumulator: 0.0,
        };
        g.start_session(MODE_TIME_TRIAL as i32);
        g
    }

    // ------------------------------------------------------------------
    // Public control API
    // ------------------------------------------------------------------
    pub fn set_inputs(&mut self, throttle: f32, brake: f32, steer: f32) {
        self.inputs = Inputs {
            throttle: clamp(throttle, 0.0, 1.0),
            brake: clamp(brake, 0.0, 1.0),
            steer: clamp(steer, -1.0, 1.0),
        };
    }

    pub fn cycle_ers_mode(&mut self) -> ErsMode {
        self.player.ers_mode = self.player.ers_mode.cycle();
        self.player.ers_mode
    }

    pub fn toggle_drs(&mut self) {
        self.player.drs_armed = !self.player.drs_armed;
        self.update_drs_state();
    }

    pub fn select_compound(&mut self, compound_index: i32) {
        let c = TyreCompound::from_index(compound_index);
        self.compound = c;
        self.player.select_compound(c, self.mode == MODE_TIME_TRIAL);
    }

    pub fn shift_up(&mut self) {
        if self.player.auto_gearbox {
            self.player.auto_gearbox = false;
        }
        self.player.shift_up();
    }

    pub fn shift_down(&mut self) {
        if self.player.auto_gearbox {
            self.player.auto_gearbox = false;
        }
        self.player.shift_down();
    }

    pub fn set_auto_gearbox(&mut self, auto: bool) {
        self.player.auto_gearbox = auto;
    }

    pub fn start_session(&mut self, mode: i32) {
        self.mode = if mode == 1 {
            MODE_QUICK_RACE
        } else {
            MODE_TIME_TRIAL
        };
        self.accumulator = 0.0;
        self.player_finished = false;
        self.player_finish_time = 0.0;
        self.race_time = 0.0;
        self.lights_timer = 0.0;
        self.start_lights = 0;
        self.lap_running = false;
        self.lap_time = 0.0;
        self.lap_valid = true;
        self.next_checkpoint = 0;
        self.sector_times = [0.0; 3];
        self.sector_phase = 0;
        self.sector_purple_timer = 0.0;
        self.delta = 0.0;
        self.delta_flag = 0;
        self.gap_ahead = 0.0;
        self.player_laps_completed = 0;
        self.player_distance = 0.0;
        self.drs_blocked = [false; 2];
        self.drs_zone_active = -1;
        self.inputs = Inputs::default();
        self.player.auto_gearbox = true;
        self.player.reset_session_energy();
        self.player.drs_state = DrsState::Off;

        let compound = self.compound;
        if self.mode == MODE_TIME_TRIAL {
            self.phase = PHASE_TIME_TRIAL;
            self.total_laps = 0;
            self.current_lap = 1;
            self.player_position = 1;
            self.drs_eligible = [true, true];
            self.player.reset_tyres(compound, true);
            self.player.reset_at(&self.track, self.track.total_len - 14.0, 0.0);
            for r in self.rivals.iter_mut() {
                r.active = false;
                r.position = 0;
            }
        } else {
            self.phase = PHASE_GRID;
            self.total_laps = QUICK_RACE_LAPS;
            self.current_lap = 1;
            self.player_position = RIVAL_COUNT as u32 + 1;
            self.drs_eligible = [false, false];
            self.player.reset_tyres(compound, false);
            // Player starts P6 at the back of the grid.
            let player_s = self.track.total_len - (22.0 + 5.0 * 6.5);
            let player_lat = grid_lat(5);
            self.player.reset_at(&self.track, player_s, player_lat);
            self.player.gear = 1;
            self.player.rpm = 4000.0;

            let skills = [0.972, 0.992, 0.960, 0.982, 0.950];
            let reactions = [0.08, 0.16, 0.24, 0.31, 0.39];
            for (i, r) in self.rivals.iter_mut().enumerate() {
                let s = self.track.total_len - (22.0 + i as f32 * 6.5);
                let lat = grid_lat(i);
                let (_, tangent, _, _, _) = self.track.point_at(s);
                *r = Rival {
                    active: true,
                    pos: self.track.point_on_track(s, lat),
                    heading: tangent.y.atan2(tangent.x),
                    speed: 0.0,
                    s,
                    prev_s: s,
                    lat,
                    target_lat: lat,
                    laps_completed: 0,
                    lap_running: false,
                    total_distance: 0.0,
                    finished: false,
                    finish_time: 0.0,
                    skill: skills[i],
                    reaction: reactions[i],
                    position: i as u32 + 1,
                };
            }
        }
    }

    /// Put the player back on the track at the current progress point.
    pub fn reset_car(&mut self) {
        if self.phase == PHASE_FINISHED {
            return;
        }
        if self.phase == PHASE_GRID {
            let s = self.track.total_len - (22.0 + 5.0 * 6.5);
            self.player.reset_at(&self.track, s, grid_lat(5));
            self.player.rpm = 4000.0;
            return;
        }
        let s = self.player.s;
        self.player.reset_at(&self.track, s, 0.0);
        self.player.drs_state = DrsState::Off;
        self.drs_blocked = [false; 2];
        self.drs_zone_active = -1;
    }

    /// Clamp frame delta, accumulate and run fixed 1/60 physics ticks.
    pub fn step_frame(&mut self, frame_dt: f32) {
        let dt = if frame_dt.is_finite() {
            clamp(frame_dt, 0.0, MAX_FRAME_DT)
        } else {
            0.0
        };
        self.accumulator += dt;
        let mut steps = 0u32;
        while self.accumulator >= FIXED_DT && steps < MAX_SUBSTEPS {
            self.step_fixed();
            self.accumulator -= FIXED_DT;
            steps += 1;
        }
        if steps >= MAX_SUBSTEPS {
            // Drop unresolved time to avoid a spiral of death.
            self.accumulator = self.accumulator.min(FIXED_DT * 0.5);
        }
    }

    /// One fixed 1/60s simulation tick (also used directly by tests).
    pub fn step_fixed(&mut self) {
        match self.phase {
            PHASE_GRID => self.tick_grid(),
            PHASE_RACING => self.tick_race(),
            PHASE_TIME_TRIAL => self.tick_time_trial(),
            PHASE_FINISHED => {
                // Freeze the scene behind the results menu.
                self.inputs.throttle = 0.0;
                self.inputs.brake = 0.0;
            }
            _ => {}
        }
    }

    fn tick_grid(&mut self) {
        self.lights_timer += FIXED_DT;
        let t = self.lights_timer;
        self.start_lights = if t < 0.65 {
            0
        } else {
            let idx = ((t - 0.65) / 0.65).floor() as i32 + 1;
            idx.clamp(0, 5) as u8
        };
        // Hold cars on the grid; rev engine according to throttle.
        let threshold = self.inputs.throttle.clamp(0.0, 1.0);
        self.player.rpm = self.player.rpm_for(0.0, self.player.gear, threshold);
        self.player.vx = 0.0;
        self.player.vy = 0.0;
        self.player.omega = 0.0;
        self.player.throttle_applied = threshold;
        self.player.brake_applied = self.inputs.brake;
        self.player.steer_applied = self.inputs.steer;
        for r in self.rivals.iter_mut() {
            r.speed = 0.0;
        }
        if t >= START_LIGHTS_OUT_TIME {
            self.phase = PHASE_RACING;
            self.start_lights = 0;
            self.race_time = 0.0;
        }
    }

    fn tick_time_trial(&mut self) {
        if self.lap_running {
            self.lap_time += FIXED_DT;
        }
        self.sector_purple_timer = (self.sector_purple_timer - FIXED_DT).max(0.0);
        self.update_drs_state();
        let drs_active = self.player.drs_state == DrsState::Active;
        let inputs = self.inputs.clamped();
        self.player
            .step(&self.track, inputs, FIXED_DT, drs_active, true, None);
        self.handle_player_progress();
        self.update_drs_state();
        self.player_position = 1;
        self.gap_ahead = 0.0;
        self.update_delta();
    }

    fn tick_race(&mut self) {
        self.race_time += FIXED_DT;
        if self.lap_running {
            self.lap_time += FIXED_DT;
        }
        self.sector_purple_timer = (self.sector_purple_timer - FIXED_DT).max(0.0);

        self.update_drs_state();
        let drs_active = self.player.drs_state == DrsState::Active;
        let inputs = self.inputs.clamped();

        self.update_rivals(FIXED_DT);
        self.player
            .step(&self.track, inputs, FIXED_DT, drs_active, false, None);
        self.handle_player_progress();
        self.update_drs_state();
        self.update_standings();
        self.update_delta();
    }

    // ------------------------------------------------------------------
    // DRS
    // ------------------------------------------------------------------
    fn update_drs_state(&mut self) {
        if self.phase == PHASE_GRID || self.phase == PHASE_FINISHED {
            self.player.drs_state = DrsState::Off;
            self.drs_zone_active = -1;
            return;
        }
        let s = self.player.s;
        let len = self.track.total_len;
        let mut in_zone: Option<usize> = None;
        for z in 0..2 {
            let zc = self.track.drs_zones[z];
            if s >= zc.start_s && s <= zc.end_s {
                in_zone = Some(z);
                break;
            }
        }
        if let Some(z) = in_zone {
            self.drs_zone_active = z as i32;
            let braking = self.inputs.brake > 0.08;
            if braking {
                self.drs_blocked[z] = true;
                self.player.drs_state = DrsState::Off;
                return;
            }
            if self.drs_blocked[z] || !self.player.drs_armed || !self.drs_eligible[z] {
                self.player.drs_state = DrsState::Off;
                return;
            }
            if self.player.speed() > 8.0 {
                self.player.drs_state = DrsState::Active;
            } else {
                self.player.drs_state = DrsState::Available;
            }
        } else {
            self.drs_zone_active = -1;
            self.drs_blocked = [false, false];
            let mut approaching = false;
            for z in 0..2 {
                let zc = self.track.drs_zones[z];
                if !self.drs_eligible[z] || !self.player.drs_armed {
                    continue;
                }
                let d_from_detect = wrap_pos(s - zc.detect_s, len);
                let span = wrap_pos(zc.start_s - zc.detect_s, len);
                if d_from_detect <= span {
                    approaching = true;
                    self.drs_zone_active = z as i32;
                }
            }
            self.player.drs_state = if approaching {
                DrsState::Available
            } else {
                DrsState::Off
            };
        }
    }

    fn drs_detection_eligible(&self) -> bool {
        if self.mode == MODE_TIME_TRIAL {
            return true;
        }
        self.player_position > 1 && self.gap_ahead <= 1.0
    }

    // ------------------------------------------------------------------
    // Progress, checkpoints, lap timing
    // ------------------------------------------------------------------
    fn handle_player_progress(&mut self) {
        let total_len = self.track.total_len;
        let prev_s = self.player.prev_s;
        let new_s = self.player.s;
        let ds = self.track.signed_ds(prev_s, new_s);
        if ds > 0.0 && ds < 30.0 {
            self.player_distance += ds;

            // DRS detection lines.
            for z in 0..2 {
                let det = self.track.drs_zones[z].detect_s;
                if self.track.crossed(prev_s, ds, det) {
                    let eligible = self.drs_detection_eligible();
                    self.drs_eligible[z] = eligible;
                    if !eligible {
                        self.drs_blocked[z] = false;
                    }
                }
            }

            // Sector splits.
            if self.lap_running {
                let s1 = self.track.sector1_s;
                let s2 = self.track.sector2_s;
                if self.sector_phase == 0 && self.track.crossed(prev_s, ds, s1) {
                    let t = self.lap_time;
                    self.sector_times[0] = t;
                    self.sector_times[1] = 0.0;
                    self.sector_times[2] = 0.0;
                    self.record_sector_best(0, t);
                    self.sector_phase = 1;
                }
                if self.sector_phase == 1 && self.track.crossed(prev_s, ds, s2) {
                    let t = self.lap_time;
                    self.sector_times[1] = t;
                    self.sector_times[2] = 0.0;
                    self.record_sector_best(1, t);
                    self.sector_phase = 2;
                }
            }

            // Ordered anti-shortcut checkpoints.
            if self.lap_running && self.next_checkpoint < NUM_CHECKPOINTS {
                let cp_s = self.track.checkpoints[self.next_checkpoint];
                if self.track.crossed(prev_s, ds, cp_s) {
                    self.next_checkpoint += 1;
                }
            }

            // Start/finish line (s == 0 / L).
            let line_crossed = forward_distance(prev_s, 0.0, total_len) <= ds + 1e-4
                && forward_distance(prev_s, 0.0, total_len) < total_len * 0.5;
            if line_crossed {
                if !self.lap_running {
                    self.lap_running = true;
                    self.lap_time = 0.0;
                    self.sector_phase = 0;
                    self.sector_times = [0.0; 3];
                    self.next_checkpoint = 0;
                    self.lap_valid = true;
                    if self.mode == MODE_QUICK_RACE {
                        self.current_lap = 1;
                    }
                } else if self.next_checkpoint >= NUM_CHECKPOINTS {
                    self.complete_lap();
                } else {
                    // Missed a checkpoint: do not count the lap.
                    self.lap_valid = false;
                    self.lap_time = 0.0;
                    self.sector_phase = 0;
                    self.sector_times = [0.0; 3];
                    self.next_checkpoint = 0;
                }
            }
        } else if ds >= 30.0 {
            // Teleport / shortcut: invalidate the current lap without counting it.
            self.lap_valid = false;
            self.next_checkpoint = 0;
        }

        // Update current lap display.
        if self.mode == MODE_QUICK_RACE {
            self.current_lap = (self.player_laps_completed + 1).min(self.total_laps);
        } else {
            self.current_lap = self.player_laps_completed + 1;
        }
    }

    fn record_sector_best(&mut self, sector: usize, time: f32) {
        let m = self.mode as usize;
        let best = &mut self.best_sectors[m][sector];
        if *best <= 0.0 || time < *best {
            *best = time;
            self.sector_purple_timer = 1.8;
        }
    }

    fn complete_lap(&mut self) {
        let lap_time = self.lap_time.max(0.0);
        let s1 = self.sector_times[0];
        let s2 = self.sector_times[1];
        let s3 = (lap_time - s1 - s2).max(0.0);
        self.sector_times[2] = s3;
        self.record_sector_best(2, s3);

        let m = self.mode as usize;
        self.last_lap[m] = lap_time;
        if self.best_lap[m] <= 0.0 || lap_time < self.best_lap[m] {
            self.best_lap[m] = lap_time;
            self.sector_purple_timer = 2.0;
        }

        self.player_laps_completed += 1;
        self.lap_time = 0.0;
        self.sector_phase = 0;
        self.next_checkpoint = 0;
        self.lap_valid = true;
        self.player.ers_deployed_mj = 0.0;

        if self.mode == MODE_QUICK_RACE && self.player_laps_completed >= self.total_laps {
            self.player_finished = true;
            self.player_finish_time = self.race_time;
            self.phase = PHASE_FINISHED;
            self.lap_running = false;
            self.current_lap = self.total_laps;
        } else {
            self.lap_running = true;
        }
    }

    fn update_delta(&mut self) {
        let m = self.mode as usize;
        let best = self.best_lap[m];
        if best > 0.0 && self.lap_running {
            let progress = self.player.s / self.track.total_len;
            self.delta = self.lap_time - best * progress;
            if self.sector_purple_timer > 0.0 {
                self.delta_flag = 2;
            } else if self.delta <= 0.0 {
                self.delta_flag = 1;
            } else {
                self.delta_flag = 3;
            }
        } else {
            self.delta = 0.0;
            self.delta_flag = if self.sector_purple_timer > 0.0 && best > 0.0 {
                2
            } else {
                0
            };
        }
    }

    // ------------------------------------------------------------------
    // AI rivals
    // ------------------------------------------------------------------
    fn update_rivals(&mut self, dt: f32) {
        let total_len = self.track.total_len;
        let race_time = self.race_time;
        let total_laps = self.total_laps;
        let max_lat = self.track.half_width - 1.9;
        // Snapshot opponent poses (stack only).
        let mut opp = [(0.0f32, 0.0f32, 0.0f32, false); RIVAL_COUNT + 1];
        for i in 0..RIVAL_COUNT {
            let r = &self.rivals[i];
            opp[i] = (r.s, r.lat, r.speed, r.active);
        }
        opp[RIVAL_COUNT] = (self.player.s, self.player.lat, self.player.speed(), true);

        for i in 0..RIVAL_COUNT {
            let (r_s, r_lat) = (self.rivals[i].s, self.rivals[i].lat);
            // Precompute overtake target before borrowing mutably.
            let mut desired = self.track.racing_offset_at(self.rivals[i].s);
            let mut speed_cap = f32::INFINITY;
            for j in 0..RIVAL_COUNT + 1 {
                if j == i || !opp[j].3 {
                    continue;
                }
                let gap = wrap_pos(opp[j].0 - r_s, total_len);
                if gap > 0.0 && gap < 24.0 {
                    let opp_lat = opp[j].1;
                    if (opp_lat - desired).abs() < 3.0 {
                        desired = opp_lat + if opp_lat <= 0.0 { 3.8 } else { -3.8 };
                    }
                    if gap < 7.0 && (opp_lat - r_lat).abs() < 2.3 {
                        speed_cap = speed_cap.min(opp[j].2 + 0.5);
                    }
                }
            }
            let desired_lat = clamp(desired, -max_lat, max_lat);

            let r = &mut self.rivals[i];
            if !r.active {
                continue;
            }
            if race_time < r.reaction && r.speed <= 0.01 {
                continue;
            }
            if r.finished {
                // Slow down after the flag.
                r.speed = (r.speed - 10.0 * dt).max(24.0);
            }
            if !r.finished {
                let mut target = ai_target_speed(&self.track, r.s, r.speed, r.skill);
                if speed_cap.is_finite() {
                    target = target.min(speed_cap);
                }
                let vmax = 86.0 * r.skill;
                if r.speed < target {
                    let ratio = (r.speed / vmax).clamp(0.0, 1.0);
                    let accel = 10.8 * r.skill * (1.0 - ratio * ratio).max(0.16) + 1.3;
                    r.speed = (r.speed + accel * dt).min(target);
                } else if r.speed > target {
                    let decel = 22.0 * r.skill;
                    r.speed = (r.speed - decel * dt).max(target);
                }
            }
            r.target_lat = desired_lat;
            let rate = (2.4 + r.speed * 0.035).min(5.0);
            let dlat = clamp(desired_lat - r.lat, -rate * dt, rate * dt);
            r.lat += dlat;
            let lat_rate = if dt > 0.0 { dlat / dt } else { 0.0 };

            if r.speed > 0.01 {
                let ds = r.speed * dt;
                r.prev_s = r.s;
                r.s = wrap_pos(r.s + ds, total_len);
                r.total_distance += ds;
                if self.track.crossed(r.prev_s, ds, 0.0) {
                    if !r.lap_running {
                        r.lap_running = true;
                    } else if !r.finished {
                        r.laps_completed += 1;
                        if self.mode == MODE_QUICK_RACE && r.laps_completed >= total_laps {
                            r.finished = true;
                            r.finish_time = race_time;
                        }
                    }
                }
            }
            let (_, tangent, _, _, _) = self.track.point_at(r.s);
            r.pos = self.track.point_on_track(r.s, r.lat);
            let tangent_heading = tangent.y.atan2(tangent.x);
            let drift = (lat_rate / r.speed.max(6.0)).atan();
            r.heading = wrap_angle(tangent_heading + drift);
        }
    }

    // ------------------------------------------------------------------
    // Standings and gaps
    // ------------------------------------------------------------------
    fn update_standings(&mut self) {
        if self.mode == MODE_TIME_TRIAL {
            self.player_position = 1;
            self.gap_ahead = 0.0;
            for r in self.rivals.iter_mut() {
                r.position = 0;
            }
            return;
        }
        #[derive(Clone, Copy)]
        struct Entry {
            dist: f32,
            finished: bool,
            finish_time: f32,
            is_player: bool,
            idx: usize,
        }
        let mut entries = [Entry {
            dist: 0.0,
            finished: false,
            finish_time: 0.0,
            is_player: false,
            idx: 99,
        }; RIVAL_COUNT + 1];
        let mut count = 0usize;
        entries[count] = Entry {
            dist: self.player_distance,
            finished: self.player_finished,
            finish_time: self.player_finish_time,
            is_player: true,
            idx: 0,
        };
        count += 1;
        for i in 0..RIVAL_COUNT {
            let r = &self.rivals[i];
            if !r.active {
                continue;
            }
            entries[count] = Entry {
                dist: r.total_distance,
                finished: r.finished,
                finish_time: r.finish_time,
                is_player: false,
                idx: i,
            };
            count += 1;
        }
        entries[..count].sort_unstable_by(|a, b| {
            if a.finished && b.finished {
                a.finish_time.total_cmp(&b.finish_time)
            } else if a.finished != b.finished {
                if a.finished {
                    std::cmp::Ordering::Less
                } else {
                    std::cmp::Ordering::Greater
                }
            } else {
                b.dist.total_cmp(&a.dist)
            }
        });
        let mut player_pos = 1u32;
        let mut player_dist = self.player_distance;
        let mut ahead_dist: Option<f32> = None;
        for (rank, e) in entries[..count].iter().enumerate() {
            let pos = rank as u32 + 1;
            if e.is_player {
                player_pos = pos;
                player_dist = e.dist;
                if rank > 0 {
                    ahead_dist = Some(entries[rank - 1].dist);
                }
            } else {
                self.rivals[e.idx].position = pos;
            }
        }
        self.player_position = player_pos;
        self.gap_ahead = match ahead_dist {
            Some(d) => {
                let gap_m = (d - player_dist).max(0.0);
                gap_m / self.player.speed().max(15.0)
            }
            None => 0.0,
        };
    }

    // ------------------------------------------------------------------
    // Snapshot
    // ------------------------------------------------------------------
    pub fn fill_snapshot(&self, out: &mut [f32; SNAPSHOT_LEN]) {
        for v in out.iter_mut() {
            *v = 0.0;
        }
        let p = &self.player;
        let mode_idx = self.mode as usize;
        out[SNAP_PLAYER_X] = p.pos.x;
        out[SNAP_PLAYER_Y] = p.pos.y;
        out[SNAP_HEADING] = p.heading;
        out[SNAP_SPEED_KMH] = p.speed_kmh();
        out[SNAP_GEAR] = p.gear as f32;
        out[SNAP_RPM] = p.rpm;
        out[SNAP_ERS_PCT] = (p.ers_store_mj / 4.0 * 100.0).clamp(0.0, 100.0);
        out[SNAP_ERS_MODE] = p.ers_mode as u8 as f32;
        out[SNAP_DRS_STATE] = p.drs_state as u8 as f32;
        out[SNAP_COMPOUND] = p.tyre.compound as u8 as f32;
        out[SNAP_TYRE_WEAR] = p.tyre.wear;
        out[SNAP_TYRE_TEMP] = p.tyre.temp;
        out[SNAP_LAP] = self.current_lap as f32;
        out[SNAP_TOTAL_LAPS] = if self.mode == MODE_QUICK_RACE {
            self.total_laps as f32
        } else {
            0.0
        };
        out[SNAP_LAP_TIME] = self.lap_time;
        out[SNAP_SECTOR1] = self.sector_times[0];
        out[SNAP_SECTOR2] = self.sector_times[1];
        out[SNAP_SECTOR3] = self.sector_times[2];
        out[SNAP_DELTA] = self.delta;
        out[SNAP_DELTA_FLAG] = self.delta_flag as f32;
        out[SNAP_POSITION] = self.player_position as f32;
        out[SNAP_TOTAL_CARS] = if self.mode == MODE_QUICK_RACE {
            (RIVAL_COUNT + 1) as f32
        } else {
            1.0
        };
        out[SNAP_START_LIGHTS] = self.start_lights as f32;
        out[SNAP_RACE_PHASE] = self.phase as f32;
        out[SNAP_SURFACE] = p.surface as u8 as f32;
        out[SNAP_VIBRATION] = if p.vibration { 1.0 } else { 0.0 };
        out[SNAP_WHEEL_LOCK] = p.wheel_lock;
        out[SNAP_THROTTLE] = p.throttle_applied;
        out[SNAP_BRAKE] = p.brake_applied;
        out[SNAP_STEER] = p.steer_applied;
        out[SNAP_GAP_AHEAD] = self.gap_ahead;
        out[SNAP_BEST_LAP] = self.best_lap[mode_idx];
        out[SNAP_LAST_LAP] = self.last_lap[mode_idx];
        let eligible = if self.drs_zone_active >= 0 {
            self.drs_eligible[self.drs_zone_active as usize]
        } else {
            self.drs_eligible[0] || self.drs_eligible[1]
        };
        out[SNAP_DRS_ELIGIBLE] = if eligible { 1.0 } else { 0.0 };
        out[SNAP_ERS_DEPLOYED_PCT] =
            (p.ers_deployed_mj / 4.0 * 100.0).clamp(0.0, 100.0);
        out[SNAP_SESSION_MODE] = self.mode as f32;
        out[SNAP_RACE_TIME] = self.race_time;
        out[SNAP_DRS_ARMED] = if p.drs_armed { 1.0 } else { 0.0 };
        out[SNAP_LAP_RUNNING] = if self.lap_running { 1.0 } else { 0.0 };
        out[SNAP_RACE_FINISHED] = if self.phase == PHASE_FINISHED { 1.0 } else { 0.0 };
        out[SNAP_LAT_OFFSET] = p.lat;
        out[SNAP_DRS_ZONE] = self.drs_zone_active as f32;
        out[SNAP_LAP_VALID] = if self.lap_valid { 1.0 } else { 0.0 };
        out[SNAP_ERS_DEPLOYING] = if p.ers_deploying { 1.0 } else { 0.0 };
        out[SNAP_TOTAL_DISTANCE] = self.player_distance;
        out[SNAP_PLAYER_LAPS] = self.player_laps_completed as f32;
        out[SNAP_AUTO_GEARBOX] = if p.auto_gearbox { 1.0 } else { 0.0 };
        out[SNAP_REV_LIMITER] = if p.rev_limiter { 1.0 } else { 0.0 };

        for i in 0..RIVAL_COUNT {
            let base = SNAPSHOT_HEADER + i * RIVAL_STRIDE;
            let r = &self.rivals[i];
            out[base + RIVAL_ACTIVE] = if r.active { 1.0 } else { 0.0 };
            out[base + RIVAL_X] = r.pos.x;
            out[base + RIVAL_Y] = r.pos.y;
            out[base + RIVAL_HEADING] = r.heading;
            out[base + RIVAL_SPEED_KMH] = r.speed * 3.6;
            out[base + RIVAL_LAP] = if r.active {
                (r.laps_completed + 1).min(self.total_laps.max(1)) as f32
            } else {
                0.0
            };
            out[base + RIVAL_POSITION] = r.position as f32;
            out[base + RIVAL_FINISHED] = if r.finished { 1.0 } else { 0.0 };
        }
    }
}

fn grid_lat(slot: usize) -> f32 {
    if slot % 2 == 0 {
        -2.1
    } else {
        2.1
    }
}

fn ai_corner_speed(curv_abs: f32, skill: f32, vmax: f32) -> f32 {
    let mu = 1.30 * skill;
    let k = DOWNFORCE_K / MASS * 0.92;
    let denom = curv_abs - mu * k;
    if denom <= 1e-4 {
        vmax
    } else {
        ((mu * G) / denom).sqrt().min(vmax)
    }
}

fn ai_target_speed(track: &Track, s: f32, current_speed: f32, skill: f32) -> f32 {
    let vmax = 86.0 * skill;
    let brake_decel = 21.0 * skill + 0.5;
    let horizon = (current_speed * current_speed / (2.0 * brake_decel) + 18.0).min(180.0);
    let mut target = vmax;
    let (_, _, _, c0, _) = track.point_at(s);
    target = target.min(ai_corner_speed(c0.abs(), skill, vmax));
    let mut d = 8.0;
    while d <= horizon {
        let (_, _, _, c, _) = track.point_at(s + d);
        let v_corner = ai_corner_speed(c.abs(), skill, vmax);
        let v_allow = (v_corner * v_corner + 2.0 * brake_decel * d).sqrt();
        if v_allow < target {
            target = v_allow;
        }
        d += 8.0;
    }
    target.max(6.0)
}

// Keep constants used only in tests / exported metadata referenced.
#[allow(dead_code)]
const _SNAP_SAMPLES: usize = NUM_SAMPLES;
#[allow(dead_code)]
const _DRS_DRAG_FACTOR: f32 = DRS_DRAG_FACTOR;
#[allow(dead_code)]
const _SURFACE_RUNOFF: Surface = Surface::Runoff;

#[cfg(test)]
mod tests {
    use super::*;
    use crate::math::angle_delta;

    /// Simple test-only driver that follows the racing line using the real physics.
    fn autopilot_inputs(g: &Game, skill: f32) -> Inputs {
        let track = &g.track;
        let p = &g.player;
        let speed = p.speed();
        let look = 8.0 + speed * 0.26;
        let target_s = p.s + look;
        let offset = track.racing_offset_at(target_s);
        let target = track.point_on_track(target_s, offset);
        let dx = target.x - p.pos.x;
        let dy = target.y - p.pos.y;
        let desired_heading = dy.atan2(dx);
        let steer = clamp(angle_delta(desired_heading, p.heading) * 2.6, -1.0, 1.0);
        let target_speed = ai_target_speed(track, p.s, speed, skill);
        let (throttle, brake) = if speed < target_speed - 0.8 {
            (1.0, 0.0)
        } else if speed > target_speed + 0.8 {
            let b = clamp((speed - target_speed) * 0.09, 0.05, 0.80);
            (0.0, b)
        } else {
            (0.35, 0.0)
        };
        Inputs {
            throttle,
            brake,
            steer,
        }
    }

    #[test]
    fn snapshot_stays_finite_over_10000_ticks() {
        let mut g = Game::new();
        let mut lcg: u32 = 0x1234_5678;
        let mut out = [0.0f32; SNAPSHOT_LEN];
        for tick in 0..10_000 {
            lcg = lcg.wrapping_mul(1664525).wrapping_add(1013904223);
            let r = ((lcg >> 8) & 0xFFFF) as f32 / 65535.0;
            let steer = (r - 0.5) * 2.4;
            let throttle = if (tick / 180) % 3 == 0 { 1.0 } else { 0.45 + 0.5 * r };
            let brake = if (tick / 120) % 4 == 3 { 0.9 } else { 0.05 * r };
            g.set_inputs(throttle, brake, steer);
            if tick % 1500 == 1499 {
                g.reset_car();
            }
            g.step_fixed();
            g.fill_snapshot(&mut out);
            for (i, v) in out.iter().enumerate() {
                assert!(
                    v.is_finite(),
                    "non-finite snapshot field {i} at tick {tick}: {v}"
                );
            }
            assert!(g.player.pos.x.is_finite() && g.player.pos.y.is_finite());
            assert!(g.player.vx.is_finite() && g.player.vy.is_finite());
            assert!(g.player.omega.is_finite());
            assert!(g.player.tyre.wear >= 0.0 && g.player.tyre.wear <= 100.0);
            assert!(g.player.ers_store_mj >= 0.0 && g.player.ers_store_mj <= 4.0001);
            assert!(g.player.ers_deployed_mj >= 0.0 && g.player.ers_deployed_mj <= 4.0001);
            assert!(g.player.tyre.temp.is_finite());
            assert!(g.player.rpm.is_finite());
        }
    }

    #[test]
    fn time_trial_lap_progression_and_antishortcut() {
        let mut g = Game::new();
        g.start_session(MODE_TIME_TRIAL as i32);
        // Place just before the line and advance smoothly at 2 m/tick.
        let len = g.track.total_len;
        let mut s = len - 6.0;
        g.player.prev_s = s;
        g.player.s = s;
        for _step in 0..((len / 2.0) as usize + 30) {
            g.player.prev_s = s;
            s = wrap_pos(s + 2.0, len);
            g.player.s = s;
            g.player.pos = g.track.point_on_track(s, 0.0);
            // Simulate a lap timer ticking so sector times are distinct.
            if g.lap_running {
                g.lap_time += 0.04;
            }
            g.handle_player_progress();
        }
        assert_eq!(g.player_laps_completed, 1, "one clean lap should count");
        assert!(g.best_lap[0] > 0.0);
        assert!(g.last_lap[0] > 0.0);
        assert_eq!(g.next_checkpoint, 0);
        // The car has now crossed the start line for lap 2.
        assert!(g.lap_running);

        // Now attempt a shortcut from s=150 to s=1700 then cross the line.
        let before = g.player_laps_completed;
        let mut s2 = 150.0;
        g.player.prev_s = s2;
        for jump in [1.0f32, 1.0, 1.0, 1.0] {
            g.player.prev_s = s2;
            s2 = wrap_pos(s2 + jump, len);
            g.player.s = s2;
            g.handle_player_progress();
        }
        g.player.prev_s = 1400.0;
        g.player.s = 1500.0;
        g.handle_player_progress();
        assert!(!g.lap_valid);
        g.player.prev_s = len - 1.0;
        g.player.s = 1.0;
        g.handle_player_progress();
        assert_eq!(
            g.player_laps_completed, before,
            "shortcut lap must not count"
        );
    }

    #[test]
    fn autopilot_drives_a_real_lap() {
        let mut g = Game::new();
        g.start_session(MODE_TIME_TRIAL as i32);
        let mut ticks = 0;
        while g.player_laps_completed == 0 && ticks < 60 * 90 {
            let inputs = autopilot_inputs(&g, 1.02);
            g.set_inputs(inputs.throttle, inputs.brake, inputs.steer);
            g.step_fixed();
            ticks += 1;
        }
        eprintln!(
            "autopilot lap ticks={ticks} time={:.3}s best={:.3} laps={} s={} lat={}",
            g.best_lap[0], g.best_lap[0], g.player_laps_completed, g.player.s, g.player.lat
        );
        assert!(
            g.player_laps_completed >= 1,
            "autopilot should complete a lap, got s={} lat={} pos=({},{})",
            g.player.s,
            g.player.lat,
            g.player.pos.x,
            g.player.pos.y
        );
        assert!(g.best_lap[0] > 10.0 && g.best_lap[0] < 120.0);
    }

    #[test]
    fn ers_deploy_and_harvest_clamp_correctly() {
        let mut g = Game::new();
        g.player.ers_store_mj = 4.0;
        g.player.ers_deployed_mj = 0.0;
        g.player.ers_mode = ErsMode::Overtake;
        // Full ERS is 4 MJ; at 230 kW that must stop at the 4 MJ lap limit.
        let mut last_force = 1.0;
        for _ in 0..5000 {
            last_force = g.player.deploy_ers_test(1.0, 50.0, FIXED_DT);
            assert!(g.player.ers_store_mj >= 0.0);
            assert!(g.player.ers_store_mj <= 4.0 + 1e-5);
            assert!(g.player.ers_deployed_mj <= 4.0 + 1e-4);
        }
        assert!((g.player.ers_deployed_mj - 4.0).abs() < 1e-3);
        assert!(g.player.ers_store_mj < 1e-3);
        assert_eq!(last_force, 0.0, "deploy must cut off at the 4 MJ limit");

        // Partial remaining budget is respected.
        g.player.ers_store_mj = 4.0;
        g.player.ers_deployed_mj = 3.999;
        let _ = g.player.deploy_ers_test(1.0, 50.0, FIXED_DT);
        assert!(g.player.ers_deployed_mj <= 4.0 + 1e-5);
        assert!((g.player.ers_deployed_mj - 4.0).abs() < 1e-4);

        // Harvest under braking clamps at 4.0 MJ.
        g.player.ers_store_mj = 3.99;
        g.player.harvest_ers(30_000.0, 80.0, 1.0);
        assert!(g.player.ers_store_mj <= 4.0 + 1e-6);
        assert!((g.player.ers_store_mj - 4.0).abs() < 1e-4);
        // Repeated harvest never overfills.
        for _ in 0..100 {
            g.player.harvest_ers(30_000.0, 80.0, 0.1);
            assert!(g.player.ers_store_mj <= 4.0 + 1e-6);
        }
    }

    #[test]
    fn drs_activates_and_cancels_on_brake() {
        let mut g = Game::new();
        g.start_session(MODE_TIME_TRIAL as i32);
        // Put the car inside the main DRS activation zone.
        let zone = g.track.drs_zones[0];
        let s = (zone.start_s + 40.0).min(zone.end_s - 10.0);
        g.player.reset_at(&g.track, s, 0.0);
        g.player.vx = 60.0;
        g.player.s = s;
        g.inputs = Inputs {
            throttle: 0.5,
            brake: 0.0,
            steer: 0.0,
        };
        g.drs_eligible = [true, true];
        g.drs_blocked = [false, false];
        g.update_drs_state();
        assert_eq!(g.player.drs_state, DrsState::Active);

        // Braking must close DRS and keep it closed for the rest of the zone.
        g.inputs.brake = 0.7;
        g.update_drs_state();
        assert_eq!(g.player.drs_state, DrsState::Off);
        assert!(g.drs_blocked[0]);
        g.inputs.brake = 0.0;
        g.update_drs_state();
        assert_eq!(g.player.drs_state, DrsState::Off);
        assert!(g.drs_blocked[0]);

        // Leaving the zone clears the block; a disabled DRS is Off.
        g.player.reset_at(&g.track, 500.0, 0.0);
        g.player.vx = 50.0;
        g.update_drs_state();
        assert_eq!(g.player.drs_state, DrsState::Off);
        assert!(!g.drs_blocked[0]);

        // Race DRS eligibility is only within 1.0 s of a car ahead.
        g.start_session(MODE_QUICK_RACE as i32);
        g.phase = PHASE_RACING;
        g.player_position = 2;
        g.gap_ahead = 0.8;
        assert!(g.drs_detection_eligible());
        g.gap_ahead = 1.0;
        assert!(g.drs_detection_eligible());
        g.gap_ahead = 1.01;
        assert!(!g.drs_detection_eligible());
        g.player_position = 1;
        g.gap_ahead = 0.2;
        assert!(!g.drs_detection_eligible());
    }

    #[test]
    fn tyre_wear_degrades_grip() {
        // Compound ordering.
        assert!(TyreCompound::Soft.peak_grip() > TyreCompound::Medium.peak_grip());
        assert!(TyreCompound::Medium.peak_grip() > TyreCompound::Hard.peak_grip());
        assert!(TyreCompound::Soft.wear_per_m() > TyreCompound::Medium.wear_per_m());
        assert!(TyreCompound::Medium.wear_per_m() > TyreCompound::Hard.wear_per_m());
        assert_ne!(
            TyreCompound::Soft.temp_window(),
            TyreCompound::Hard.temp_window()
        );

        let mut g = Game::new();
        g.start_session(MODE_TIME_TRIAL as i32);
        g.select_compound(0);
        g.inputs = Inputs {
            throttle: 1.0,
            brake: 0.0,
            steer: 0.0,
        };
        let grip_before = g.player.tyre.combined_grip();
        // Drive straight down the main straight for two seconds.
        let start_s = 20.0;
        g.player.reset_at(&g.track, start_s, 0.0);
        g.player.vx = 20.0;
        for _ in 0..180 {
            g.step_fixed();
        }
        let wear = g.player.tyre.wear;
        let grip_after = g.player.tyre.combined_grip();
        eprintln!(
            "tyre wear test: wear={wear:.3}% grip {grip_before:.4} -> {grip_after:.4} speed={:.1}",
            g.player.speed()
        );
        assert!(wear > 0.05, "driving must wear tyres, wear={wear}");
        assert!(grip_after < grip_before, "wear must reduce grip");
        assert!(g.player.tyre.wear_grip_factor() < 1.0);
    }

    #[test]
    fn track_surface_modifiers_and_projection() {
        let track = Track::new();
        assert!(track.total_len > 1500.0 && track.total_len < 2500.0);
        // Straight: asphalt, runoff outside, then barrier.
        assert_eq!(track.surface_at(100.0, 0.0), Surface::Asphalt);
        assert!((Surface::Asphalt.grip() - 1.0).abs() < 1e-6);
        let p = track.point_on_track(100.0, 0.0);
        let tp = track.project(p, None);
        assert!((tp.s - 100.0).abs() < 3.0);
        assert!(tp.lat.abs() < 0.2);
        // A corner with kerbs (curvature sample around s=720).
        let mut corner_s = 0.0;
        for i in 0..NUM_SAMPLES {
            if track.kerb[i] != 0 {
                corner_s = track.cum[i];
                break;
            }
        }
        assert!(corner_s > 0.0);
        assert_eq!(track.surface_at(corner_s, 0.0), Surface::Asphalt);
        assert_eq!(
            track.surface_at(corner_s, track.half_width + 0.5),
            Surface::Kerb
        );
        assert!((Surface::Kerb.grip() - 0.95).abs() < 1e-6);
        let runoff_lat = track.half_width + track.kerb_width + 4.0;
        assert_eq!(track.surface_at(corner_s, runoff_lat), Surface::Runoff);
        assert!((Surface::Runoff.grip() - 0.45).abs() < 1e-6);
        let barrier_lat = track.barrier_lat() + 1.0;
        assert_eq!(track.surface_at(corner_s, barrier_lat), Surface::Barrier);
        // All geometry export values are finite.
        let geom = track.geometry_flat();
        assert!(geom.iter().all(|v| v.is_finite()));
        assert_eq!(geom[0] as usize, NUM_SAMPLES);
    }

    #[test]
    fn race_start_lights_and_ai_move() {
        let mut g = Game::new();
        g.start_session(MODE_QUICK_RACE as i32);
        assert_eq!(g.phase, PHASE_GRID);
        assert_eq!(g.current_lap, 1);
        assert_eq!(g.total_laps, 5);
        let mut saw_lights = 0u8;
        for _ in 0..(60 * 4) {
            g.step_fixed();
            if g.start_lights > saw_lights {
                saw_lights = g.start_lights;
            }
            assert_eq!(g.player.speed(), 0.0);
        }
        assert_eq!(saw_lights, 5, "five red lights must illuminate");
        // Lights out after 5.2 s.
        for _ in 0..(60 * 2) {
            g.step_fixed();
        }
        assert_eq!(g.phase, PHASE_RACING);
        assert_eq!(g.start_lights, 0);
        // Hold throttle and let the player and AI launch.
        g.set_inputs(1.0, 0.0, 0.0);
        for _ in 0..(60 * 4) {
            g.step_fixed();
        }
        assert!(g.player.speed() > 10.0, "player should launch at lights out");
        assert!(
            g.rivals.iter().any(|r| r.speed > 5.0),
            "AI rivals should launch"
        );
        let mut out = [0.0f32; SNAPSHOT_LEN];
        g.fill_snapshot(&mut out);
        assert_eq!(out[SNAP_SESSION_MODE], 1.0);
        assert_eq!(out[SNAP_TOTAL_CARS], 6.0);
        assert_eq!(out[SNAP_TOTAL_LAPS], 5.0);
        assert_eq!(out[SNAPSHOT_HEADER + RIVAL_ACTIVE], 1.0);
    }

    #[test]
    fn quick_race_runs_to_completion_with_ai_and_autopilot() {
        let mut g = Game::new();
        g.start_session(MODE_QUICK_RACE as i32);
        // Skip the light sequence.
        g.phase = PHASE_RACING;
        let mut ticks = 0;
        while !g.player_finished && ticks < 60 * 330 {
            let inputs = autopilot_inputs(&g, 1.02);
            g.set_inputs(inputs.throttle, inputs.brake, inputs.steer);
            g.step_fixed();
            ticks += 1;
        }
        assert!(
            g.player_finished,
            "autopilot should finish 5-lap race (laps={}, t={:.1})",
            g.player_laps_completed, g.race_time
        );
        assert_eq!(g.phase, PHASE_FINISHED);
        assert!(g.rivals.iter().all(|r| r.laps_completed >= 3));
        let mut out = [0.0f32; SNAPSHOT_LEN];
        g.fill_snapshot(&mut out);
        for v in out.iter() {
            assert!(v.is_finite());
        }
        assert_eq!(out[SNAP_RACE_FINISHED], 1.0);
    }
}
