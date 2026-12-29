//! Full Formula 1 race-weekend simulation: 20-car 10-team grid, Practice,
//! knockout Qualifying (Q1/Q2/Q3), Grand Prix, Time Trial with ghost, pit stops,
//! five tyre compounds, setup, damage, dynamic weather, flags and snapshots.

use crate::math::{clamp, forward_distance, wrap_angle, wrap_pos, Vec2};
use crate::track::{
    circuit_info, Track, CIRCUIT_COUNT, CIRCUIT_DESERT, CIRCUIT_HARBOR, NUM_CHECKPOINTS, NUM_SAMPLES,
};
use crate::vehicle::{
    DrsState, ErsMode, Inputs, Setup, TyreCompound, TyreState, VehicleSim, DRS_DRAG_FACTOR,
    DOWNFORCE_K, FIXED_DT, G, MASS, MAX_FRAME_DT, MAX_SUBSTEPS, PIT_SPEED_LIMIT_MS, SETUP_LEN,
    TYRE_COMPOUND_COUNT,
};

pub const NUM_TEAMS: usize = 10;
pub const NUM_CARS: usize = 20;
pub const AI_CARS: usize = NUM_CARS - 1;
pub const CAR_STRIDE: usize = 24;
pub const SNAPSHOT_HEADER: usize = 128;
pub const EXTRA_LEN: usize = 10;
pub const SNAPSHOT_LEN: usize = SNAPSHOT_HEADER + NUM_CARS * CAR_STRIDE + EXTRA_LEN;
pub const EXTRA_BASE: usize = SNAPSHOT_HEADER + NUM_CARS * CAR_STRIDE;

// ---------------- Snapshot header indices (mirrored in Kotlin) ----------------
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
pub const SNAP_ELEVATION: usize = 48;
pub const SNAP_BANKING: usize = 49;
pub const SNAP_TYRE_CORE_TEMP: usize = 50;
pub const SNAP_TYRE_GRAINING: usize = 51;
pub const SNAP_TYRE_BLISTERING: usize = 52;
pub const SNAP_FLAT_SPOT: usize = 53;
pub const SNAP_WEATHER_RAIN: usize = 54;
pub const SNAP_TRACK_WETNESS: usize = 55;
pub const SNAP_STANDING_WATER: usize = 56;
pub const SNAP_RUBBER: usize = 57;
pub const SNAP_FLAG_STATE: usize = 58;
pub const SNAP_FLAG_TIMER: usize = 59;
pub const SNAP_VSC_TARGET: usize = 60;
pub const SNAP_SC_ACTIVE: usize = 61;
pub const SNAP_SC_S: usize = 62;
pub const SNAP_SC_LAT: usize = 63;
pub const SNAP_PIT_STATE: usize = 64;
pub const SNAP_PIT_TIMER: usize = 65;
pub const SNAP_PIT_LIMITER: usize = 66;
pub const SNAP_PIT_NEXT_COMPOUND: usize = 67;
pub const SNAP_PIT_WING_REPAIR: usize = 68;
pub const SNAP_PIT_SPEED: usize = 69;
pub const SNAP_WING_LEFT: usize = 70;
pub const SNAP_WING_RIGHT: usize = 71;
pub const SNAP_WING_MAIN: usize = 72;
pub const SNAP_FLOOR_DAMAGE: usize = 73;
pub const SNAP_SUSPENSION_KNOCK: usize = 74;
pub const SNAP_GEARBOX_WEAR: usize = 75;
pub const SNAP_PU_WEAR: usize = 76;
pub const SNAP_RETIRED: usize = 77;
pub const SNAP_PENALTY_TIME: usize = 78;
pub const SNAP_TRACK_LIMITS: usize = 79;
pub const SNAP_JUMP_START: usize = 80;
pub const SNAP_CALLOUT_ID: usize = 81;
pub const SNAP_CALLOUT_TIMER: usize = 82;
pub const SNAP_QUALI_SEGMENT: usize = 83;
pub const SNAP_QUALI_TIME: usize = 84;
pub const SNAP_QUALI_ACTIVE: usize = 85;
pub const SNAP_BEST_S1: usize = 86;
pub const SNAP_BEST_S2: usize = 87;
pub const SNAP_BEST_S3: usize = 88;
pub const SNAP_SECTOR_STATUS: usize = 89;
pub const SNAP_DISTANCE_MODE: usize = 90;
pub const SNAP_CIRCUIT_ID: usize = 91;
pub const SNAP_PIT_STOPS: usize = 92;
pub const SNAP_COMPOUND_MASK: usize = 93;
pub const SNAP_MANDATORY_OK: usize = 94;
pub const SNAP_SC_LAPS: usize = 95;
pub const SNAP_TYRE_OPTIMAL: usize = 96;
pub const SNAP_WEATHER_PHASE: usize = 97;
pub const SNAP_PIT_REQUESTED: usize = 98;
pub const SNAP_SESSION_TIME: usize = 99;
pub const SNAP_PLAYER_FINISH_TIME: usize = 100;

// ---------------- Car block indices relative to HEADER + car * CAR_STRIDE ----------------
pub const CAR_ACTIVE: usize = 0;
pub const CAR_X: usize = 1;
pub const CAR_Y: usize = 2;
pub const CAR_HEADING: usize = 3;
pub const CAR_SPEED_KMH: usize = 4;
pub const CAR_LAP: usize = 5;
pub const CAR_POSITION: usize = 6;
pub const CAR_FINISHED: usize = 7;
pub const CAR_TEAM: usize = 8;
pub const CAR_ENGINE_BANK: usize = 9;
pub const CAR_COMPOUND: usize = 10;
pub const CAR_TYRE_WEAR: usize = 11;
pub const CAR_TYRE_TEMP: usize = 12;
pub const CAR_GAP_LEADER: usize = 13;
pub const CAR_GAP_AHEAD: usize = 14;
pub const CAR_LAST_LAP: usize = 15;
pub const CAR_BEST_LAP: usize = 16;
pub const CAR_PIT_STATE: usize = 17;
pub const CAR_DAMAGE: usize = 18;
pub const CAR_DRS_STATE: usize = 19;
pub const CAR_RETIRED: usize = 20;
pub const CAR_ELEVATION: usize = 21;
pub const CAR_IS_PLAYER: usize = 22;
pub const CAR_FINISH_TIME: usize = 23;

// ---------------- Extra block ----------------
pub const EXTRA_SC_X: usize = 0;
pub const EXTRA_SC_Y: usize = 1;
pub const EXTRA_SC_HEADING: usize = 2;
pub const EXTRA_SC_SPEED: usize = 3;
pub const EXTRA_SC_ACTIVE: usize = 4;
pub const EXTRA_GHOST_X: usize = 5;
pub const EXTRA_GHOST_Y: usize = 6;
pub const EXTRA_GHOST_HEADING: usize = 7;
pub const EXTRA_GHOST_ACTIVE: usize = 8;
pub const EXTRA_GHOST_VALID: usize = 9;

// ---------------- Session / phase / flag / pit enums ----------------
pub const SESSION_TIME_TRIAL: u8 = 0;
pub const SESSION_PRACTICE: u8 = 1;
pub const SESSION_QUALIFYING: u8 = 2;
pub const SESSION_GRAND_PRIX: u8 = 3;

pub const MODE_TIME_TRIAL: u8 = SESSION_TIME_TRIAL;
pub const MODE_PRACTICE: u8 = SESSION_PRACTICE;
pub const MODE_QUALIFYING: u8 = SESSION_QUALIFYING;
pub const MODE_GRAND_PRIX: u8 = SESSION_GRAND_PRIX;
pub const MODE_QUICK_RACE: u8 = SESSION_GRAND_PRIX;

pub const PHASE_TIME_TRIAL: u8 = 0;
pub const PHASE_GRID: u8 = 1;
pub const PHASE_RACING: u8 = 2;
pub const PHASE_FINISHED: u8 = 3;

pub const FLAG_GREEN: u8 = 0;
pub const FLAG_YELLOW: u8 = 1;
pub const FLAG_VSC: u8 = 2;
pub const FLAG_SAFETY_CAR: u8 = 3;

pub const WEATHER_DRY: u8 = 0;
pub const WEATHER_DRIZZLE: u8 = 1;
pub const WEATHER_HEAVY_RAIN: u8 = 2;
pub const WEATHER_DRYING: u8 = 3;

pub const PIT_OUT: u8 = 0;
pub const PIT_IN_LANE: u8 = 1;
pub const PIT_IN_BOX: u8 = 2;

pub const DISTANCE_5_LAPS: u8 = 0;
pub const DISTANCE_25: u8 = 1;
pub const DISTANCE_50: u8 = 2;
pub const DISTANCE_100: u8 = 3;

pub const CALLOUT_NONE: u8 = 0;
pub const CALLOUT_LIGHTS_OUT: u8 = 1;
pub const CALLOUT_JUMP_START: u8 = 2;
pub const CALLOUT_YELLOW: u8 = 3;
pub const CALLOUT_VSC: u8 = 4;
pub const CALLOUT_SAFETY_CAR: u8 = 5;
pub const CALLOUT_GREEN: u8 = 6;
pub const CALLOUT_FASTEST_LAP: u8 = 7;
pub const CALLOUT_PERSONAL_BEST: u8 = 8;
pub const CALLOUT_PIT_WINDOW: u8 = 9;
pub const CALLOUT_PIT_COMPLETE: u8 = 10;
pub const CALLOUT_LAST_LAP: u8 = 11;
pub const CALLOUT_CHEQUERED: u8 = 12;
pub const CALLOUT_TRACK_LIMITS: u8 = 13;
pub const CALLOUT_PENALTY: u8 = 14;
pub const CALLOUT_DAMAGE: u8 = 15;
pub const CALLOUT_WEATHER: u8 = 16;
pub const CALLOUT_DRS: u8 = 17;
pub const CALLOUT_TYRE_WEAR: u8 = 18;
pub const CALLOUT_QUALI_END: u8 = 19;
pub const CALLOUT_PIT_LIMITER: u8 = 20;

pub const START_LIGHTS_OUT_TIME: f32 = 5.2;

#[derive(Clone, Copy, Debug)]
pub struct TeamInfo {
    pub name: &'static str,
    pub short: &'static str,
    pub color: [f32; 3],
    pub engine_bank: u8,
}

pub const TEAMS: [TeamInfo; NUM_TEAMS] = [
    TeamInfo { name: "Scuderia Rosso", short: "RSO", color: [0.86, 0.10, 0.08], engine_bank: 0 },
    TeamInfo { name: "Silberpfeil GP", short: "SIL", color: [0.78, 0.82, 0.86], engine_bank: 1 },
    TeamInfo { name: "Toro Volt", short: "TRV", color: [0.10, 0.18, 0.46], engine_bank: 0 },
    TeamInfo { name: "Papaya Aero", short: "PAP", color: [0.96, 0.45, 0.06], engine_bank: 2 },
    TeamInfo { name: "Alpine Bleu", short: "ALB", color: [0.10, 0.36, 0.78], engine_bank: 1 },
    TeamInfo { name: "Aston Verde", short: "AVD", color: [0.06, 0.42, 0.30], engine_bank: 3 },
    TeamInfo { name: "Williams Bleu", short: "WLB", color: [0.10, 0.30, 0.86], engine_bank: 2 },
    TeamInfo { name: "Haas Weiss", short: "HAW", color: [0.88, 0.88, 0.90], engine_bank: 3 },
    TeamInfo { name: "Sauber Quadrifoglio", short: "SAU", color: [0.72, 0.06, 0.08], engine_bank: 0 },
    TeamInfo { name: "Apex Racing", short: "APX", color: [0.02, 0.60, 0.62], engine_bank: 2 },
];

#[derive(Clone, Copy, Debug)]
pub struct DriverInfo {
    pub name: &'static str,
    pub short: &'static str,
    pub number: u8,
    pub team: u8,
    pub pace: f32,
    pub wet_skill: f32,
    pub tyre_management: f32,
    pub aggression: f32,
}

pub const DRIVERS: [DriverInfo; NUM_CARS] = [
    DriverInfo { name: "You", short: "YOU", number: 1, team: 0, pace: 0.995, wet_skill: 0.85, tyre_management: 0.85, aggression: 0.80 },
    DriverInfo { name: "L. Marchetti", short: "MAR", number: 2, team: 0, pace: 0.997, wet_skill: 0.82, tyre_management: 0.84, aggression: 0.72 },
    DriverInfo { name: "K. Vogel", short: "VOG", number: 3, team: 1, pace: 0.996, wet_skill: 0.86, tyre_management: 0.85, aggression: 0.68 },
    DriverInfo { name: "E. Hartmann", short: "HAR", number: 4, team: 1, pace: 0.990, wet_skill: 0.80, tyre_management: 0.82, aggression: 0.64 },
    DriverInfo { name: "M. Voss", short: "VOS", number: 5, team: 2, pace: 0.994, wet_skill: 0.78, tyre_management: 0.80, aggression: 0.86 },
    DriverInfo { name: "R. Sato", short: "SAT", number: 6, team: 2, pace: 0.987, wet_skill: 0.75, tyre_management: 0.78, aggression: 0.80 },
    DriverInfo { name: "C. Reed", short: "REE", number: 7, team: 3, pace: 0.992, wet_skill: 0.84, tyre_management: 0.83, aggression: 0.74 },
    DriverInfo { name: "O. Park", short: "PAR", number: 8, team: 3, pace: 0.985, wet_skill: 0.72, tyre_management: 0.79, aggression: 0.78 },
    DriverInfo { name: "P. Laurent", short: "LAU", number: 9, team: 4, pace: 0.987, wet_skill: 0.76, tyre_management: 0.80, aggression: 0.70 },
    DriverInfo { name: "J. Moreau", short: "MOR", number: 10, team: 4, pace: 0.981, wet_skill: 0.74, tyre_management: 0.77, aggression: 0.66 },
    DriverInfo { name: "A. Silva", short: "SIL", number: 11, team: 5, pace: 0.985, wet_skill: 0.79, tyre_management: 0.82, aggression: 0.64 },
    DriverInfo { name: "D. Brooks", short: "BRO", number: 12, team: 5, pace: 0.979, wet_skill: 0.74, tyre_management: 0.78, aggression: 0.62 },
    DriverInfo { name: "G. Hale", short: "HAL", number: 13, team: 6, pace: 0.981, wet_skill: 0.71, tyre_management: 0.76, aggression: 0.74 },
    DriverInfo { name: "N. Petrov", short: "PET", number: 14, team: 6, pace: 0.975, wet_skill: 0.70, tyre_management: 0.75, aggression: 0.72 },
    DriverInfo { name: "T. Klein", short: "KLE", number: 15, team: 7, pace: 0.979, wet_skill: 0.73, tyre_management: 0.77, aggression: 0.79 },
    DriverInfo { name: "S. Rossi", short: "ROS", number: 16, team: 7, pace: 0.973, wet_skill: 0.69, tyre_management: 0.74, aggression: 0.76 },
    DriverInfo { name: "V. Conti", short: "CON", number: 17, team: 8, pace: 0.983, wet_skill: 0.77, tyre_management: 0.80, aggression: 0.67 },
    DriverInfo { name: "H. Weber", short: "WEB", number: 18, team: 8, pace: 0.977, wet_skill: 0.72, tyre_management: 0.76, aggression: 0.65 },
    DriverInfo { name: "Z. Cole", short: "COL", number: 19, team: 9, pace: 0.978, wet_skill: 0.76, tyre_management: 0.79, aggression: 0.81 },
    DriverInfo { name: "C. Mendez", short: "MEN", number: 20, team: 9, pace: 0.974, wet_skill: 0.72, tyre_management: 0.75, aggression: 0.77 },
];

#[derive(Clone, Copy, Debug)]
pub struct QualiEntry {
    pub best_time: f32,
    pub eliminated: bool,
    pub active: bool,
}

#[derive(Clone, Copy, Debug)]
pub struct WeatherState {
    pub rain: f32,
    pub target_rain: f32,
    pub wetness: f32,
    pub standing_water: f32,
    pub rubber: f32,
    pub drying_line: f32,
    pub phase: u8,
    pub auto_script: bool,
    pub declared_dry: bool,
}

impl WeatherState {
    pub fn dry() -> Self {
        Self {
            rain: 0.0,
            target_rain: 0.0,
            wetness: 0.0,
            standing_water: 0.0,
            rubber: 0.0,
            drying_line: 0.0,
            phase: WEATHER_DRY,
            auto_script: true,
            declared_dry: true,
        }
    }

    pub fn grip_env(&self, circuit_id: u8) -> f32 {
        let base = circuit_info(circuit_id).grip_base;
        let dry_evo = 0.94 + 0.08 * clamp(self.rubber, 0.0, 1.0);
        let wet_loss = 1.0 - 0.07 * clamp(self.wetness, 0.0, 1.0) - 0.05 * clamp(self.standing_water, 0.0, 1.0);
        base * dry_evo * wet_loss
    }

    pub fn line_wetness(&self, lat: f32, racing_offset: f32) -> f32 {
        let d = (lat - racing_offset).abs();
        let on_line = (-(d * d) / (2.2 * 2.2)).exp();
        let reduction = 0.45 * clamp(self.drying_line, 0.0, 1.0) * on_line;
        clamp(self.wetness * (1.0 - reduction), 0.0, 1.0)
    }

    pub fn step(&mut self, dt: f32, cars_running: usize, circuit_id: u8, elapsed: f32) {
        if self.auto_script {
            self.target_rain = auto_rain_target(circuit_id, elapsed);
        }
        self.target_rain = clamp(self.target_rain, 0.0, 1.0);
        let target_wet = self.target_rain;
        if target_wet > self.wetness {
            let rate = 1.0 - (-dt * 0.095).exp();
            self.wetness += (target_wet - self.wetness) * rate;
            self.drying_line = (self.drying_line - dt * 0.08).max(0.0);
        } else {
            let rate = 1.0 - (-dt * 0.055).exp();
            self.wetness += (target_wet - self.wetness) * rate;
            if self.wetness > 0.10 && self.target_rain < 0.08 {
                self.drying_line = (self.drying_line + dt * 0.035).min(1.0);
            } else {
                self.drying_line = (self.drying_line - dt * 0.03).max(0.0);
            }
        }
        self.rain = self.target_rain;
        let target_water = clamp((self.wetness - 0.32) * 1.45, 0.0, 1.0);
        if target_water > self.standing_water {
            self.standing_water += (target_water - self.standing_water) * (1.0 - (-dt * 0.06).exp());
        } else {
            self.standing_water += (target_water - self.standing_water) * (1.0 - (-dt * 0.04).exp());
        }
        if self.wetness < 0.18 {
            let gain = dt * 0.00028 * cars_running as f32 * (1.0 - self.wetness * 2.0).max(0.0);
            self.rubber = (self.rubber + gain).min(1.0);
        } else if self.wetness > 0.35 {
            self.rubber = (self.rubber - dt * 0.018 * self.wetness).max(0.0);
        }
        self.phase = if self.rain > 0.35 {
            WEATHER_HEAVY_RAIN
        } else if self.rain > 0.06 {
            WEATHER_DRIZZLE
        } else if self.wetness > 0.12 {
            WEATHER_DRYING
        } else {
            WEATHER_DRY
        };
        self.wetness = clamp(self.wetness, 0.0, 1.0);
        self.standing_water = clamp(self.standing_water, 0.0, 1.0);
        self.rubber = clamp(self.rubber, 0.0, 1.0);
    }
}

fn auto_rain_target(circuit_id: u8, t: f32) -> f32 {
    match circuit_id {
        CIRCUIT_HARBOR => {
            if t < 45.0 {
                0.0
            } else if t < 85.0 {
                0.28
            } else if t < 130.0 {
                0.72
            } else if t < 190.0 {
                0.06
            } else {
                0.0
            }
        }
        0 => {
            // Parkland: mostly dry, chance of a brief shower mid-session.
            if t > 110.0 && t < 165.0 {
                0.32
            } else if t >= 165.0 && t < 195.0 {
                0.10
            } else {
                0.0
            }
        }
        2 => {
            if t < 30.0 {
                0.12
            } else if t < 105.0 {
                0.58
            } else if t < 170.0 {
                0.18
            } else {
                0.0
            }
        }
        CIRCUIT_DESERT => 0.0,
        _ => 0.0,
    }
}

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
    pub wet_skill: f32,
    pub tyre_management: f32,
    pub aggression: f32,
    pub reaction: f32,
    pub position: u32,
    pub team: u8,
    pub engine_bank: u8,
    pub compound: TyreCompound,
    pub tyre_wear: f32,
    pub tyre_temp: f32,
    pub pit_state: u8,
    pub pit_timer: f32,
    pub pit_stops: u32,
    pub dry_mask: u8,
    pub planned_pit_lap: u32,
    pub damage: f32,
    pub retired: bool,
    pub lap_time: f32,
    pub last_lap: f32,
    pub best_lap: f32,
    pub drs: u8,
    pub grid_slot: u8,
    pub pending_wing_repair: bool,
    pub pit_box_done: bool,
}

#[derive(Clone, Copy, Debug)]
pub struct SafetyCar {
    pub active: bool,
    pub s: f32,
    pub lat: f32,
    pub speed: f32,
    pub heading: f32,
    pub pos: Vec2,
    pub laps_remaining: u32,
    pub timer: f32,
}

impl SafetyCar {
    fn inactive() -> Self {
        Self {
            active: false,
            s: 0.0,
            lat: 0.0,
            speed: 0.0,
            heading: 0.0,
            pos: Vec2::new(0.0, 0.0),
            laps_remaining: 0,
            timer: 0.0,
        }
    }
}

#[derive(Clone, Copy, Debug, Default)]
pub struct GhostFrame {
    pub t: f32,
    pub s: f32,
    pub lat: f32,
}

pub struct GhostData {
    pub best_time: f32,
    pub best_frames: Vec<GhostFrame>,
    pub recording: Vec<GhostFrame>,
    pub cursor: usize,
    pub active: bool,
    pub x: f32,
    pub y: f32,
    pub heading: f32,
    pub record_tick: u32,
}

impl GhostData {
    fn new() -> Self {
        Self {
            best_time: 0.0,
            best_frames: Vec::new(),
            recording: Vec::new(),
            cursor: 0,
            active: false,
            x: 0.0,
            y: 0.0,
            heading: 0.0,
            record_tick: 0,
        }
    }

    pub fn clear_lap_record(&mut self) {
        self.recording.clear();
        self.record_tick = 0;
    }

    pub fn sample(&mut self, track: &Track, lap_time: f32) {
        if self.best_frames.is_empty() {
            self.active = false;
            return;
        }
        let frames = &self.best_frames;
        if lap_time < frames[0].t || lap_time > frames[frames.len() - 1].t {
            self.active = false;
            return;
        }
        if self.cursor >= frames.len() {
            self.cursor = frames.len() - 1;
        }
        while self.cursor + 1 < frames.len() && frames[self.cursor + 1].t <= lap_time {
            self.cursor += 1;
        }
        while self.cursor > 0 && frames[self.cursor].t > lap_time {
            self.cursor -= 1;
        }
        let a = frames[self.cursor];
        let b = if self.cursor + 1 < frames.len() {
            frames[self.cursor + 1]
        } else {
            a
        };
        let span = (b.t - a.t).max(1e-5);
        let f = clamp((lap_time - a.t) / span, 0.0, 1.0);
        let s = a.s + (b.s - a.s) * f;
        let lat = a.lat + (b.lat - a.lat) * f;
        let p = track.point_on_track(s, lat);
        self.x = p.x;
        self.y = p.y;
        let (_, tangent, _, _, _) = track.point_at(s);
        self.heading = tangent.y.atan2(tangent.x);
        self.active = true;
    }
}

pub struct Game {
    pub track: Track,
    pub player: VehicleSim,
    pub rivals: [Rival; AI_CARS],
    pub inputs: Inputs,
    pub setup: Setup,

    pub session: u8,
    pub circuit_id: u8,
    pub distance_mode: u8,
    pub phase: u8,
    pub total_laps: u32,
    pub start_lights: u8,
    pub lights_timer: f32,
    pub race_time: f32,
    pub session_time: f32,
    pub session_time_left: f32,
    pub session_finished: bool,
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
    pub sector_status: u8,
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
    pub pit_next_compound: TyreCompound,
    pub pit_requested: bool,
    pub pit_wing_repair: bool,
    pub player_pit_state: u8,
    pub pit_timer: f32,
    pub pit_stops: u32,
    pub pit_speeding_penalized: bool,
    pub pit_box_announced: bool,
    pub pit_box_done: bool,
    pub dry_compounds_used: u8,
    pub mandatory_rule_ok: bool,
    pub race_started_dry: bool,

    pub weather: WeatherState,
    pub flag_state: u8,
    pub flag_timer: f32,
    pub yellow_sector: u8,
    pub yellow_player_pos: u32,
    pub vsc_target_speed: f32,
    pub safety_car: SafetyCar,
    pub incident_done: bool,

    pub track_limit_warnings: u32,
    pub off_track_prev: bool,
    pub corner_cut_penalty: bool,
    pub penalty_time: f32,
    pub jump_start: bool,
    pub retired: bool,
    pub damage_warned: bool,
    pub tyre_warned: bool,

    pub callout_id: u8,
    pub callout_timer: f32,

    pub quali_segment: u8,
    pub quali_entries: [QualiEntry; NUM_CARS],
    pub grid_order: [u8; NUM_CARS],
    pub grid_from_quali: bool,
    pub grid_slot: [u8; NUM_CARS],

    pub positions: [u32; NUM_CARS],
    pub gap_leader: [f32; NUM_CARS],
    pub gap_ahead_car: [f32; NUM_CARS],
    pub last_lap_car: [f32; NUM_CARS],
    pub best_lap_car: [f32; NUM_CARS],
    pub compound_car: [TyreCompound; NUM_CARS],
    pub wear_car: [f32; NUM_CARS],
    pub temp_car: [f32; NUM_CARS],
    pub pit_state_car: [u8; NUM_CARS],
    pub damage_car: [f32; NUM_CARS],
    pub retired_car: [bool; NUM_CARS],
    pub total_distance_car: [f32; NUM_CARS],
    pub finish_time_car: [f32; NUM_CARS],
    pub drs_car: [u8; NUM_CARS],
    pub finished_car: [bool; NUM_CARS],
    pub fastest_lap_time: f32,
    pub fastest_lap_car: i32,

    pub ghost: GhostData,
    pub accumulator: f32,
}

impl Game {
    pub fn new() -> Self {
        let track = Track::with_circuit(0);
        let compound = TyreCompound::Medium;
        let player = VehicleSim::new(compound);
        let rivals = [Rival {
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
            wet_skill: 0.75,
            tyre_management: 0.78,
            aggression: 0.7,
            reaction: 0.15,
            position: 0,
            team: 0,
            engine_bank: 0,
            compound: TyreCompound::Medium,
            tyre_wear: 0.0,
            tyre_temp: 80.0,
            pit_state: 0,
            pit_timer: 0.0,
            pit_stops: 0,
            dry_mask: 0,
            planned_pit_lap: 0,
            damage: 0.0,
            retired: false,
            lap_time: 0.0,
            last_lap: 0.0,
            best_lap: 0.0,
            drs: 0,
            grid_slot: 0,
            pending_wing_repair: false,
            pit_box_done: false,
        }; AI_CARS];
        let mut grid_order = [0u8; NUM_CARS];
        for i in 0..NUM_CARS {
            grid_order[i] = i as u8;
        }
        let mut g = Self {
            track,
            player,
            rivals,
            inputs: Inputs::default(),
            setup: Setup::default(),
            session: SESSION_TIME_TRIAL,
            circuit_id: 0,
            distance_mode: DISTANCE_5_LAPS,
            phase: PHASE_TIME_TRIAL,
            total_laps: 0,
            start_lights: 0,
            lights_timer: 0.0,
            race_time: 0.0,
            session_time: 0.0,
            session_time_left: 0.0,
            session_finished: false,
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
            sector_status: 0,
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
            pit_next_compound: TyreCompound::Medium,
            pit_requested: false,
            pit_wing_repair: false,
            player_pit_state: PIT_OUT,
            pit_timer: 0.0,
            pit_stops: 0,
            pit_speeding_penalized: false,
            pit_box_announced: false,
            pit_box_done: false,
            dry_compounds_used: 0,
            mandatory_rule_ok: true,
            race_started_dry: true,
            weather: WeatherState::dry(),
            flag_state: FLAG_GREEN,
            flag_timer: 0.0,
            yellow_sector: 3,
            yellow_player_pos: 1,
            vsc_target_speed: 45.0,
            safety_car: SafetyCar::inactive(),
            incident_done: false,
            track_limit_warnings: 0,
            off_track_prev: false,
            corner_cut_penalty: false,
            penalty_time: 0.0,
            jump_start: false,
            retired: false,
            damage_warned: false,
            tyre_warned: false,
            callout_id: CALLOUT_NONE,
            callout_timer: 0.0,
            quali_segment: 0,
            quali_entries: [QualiEntry { best_time: -1.0, eliminated: false, active: true }; NUM_CARS],
            grid_order,
            grid_from_quali: false,
            grid_slot: [0u8; NUM_CARS],
            positions: core::array::from_fn(|i| i as u32 + 1),
            gap_leader: [0.0; NUM_CARS],
            gap_ahead_car: [0.0; NUM_CARS],
            last_lap_car: [0.0; NUM_CARS],
            best_lap_car: [0.0; NUM_CARS],
            compound_car: [compound; NUM_CARS],
            wear_car: [0.0; NUM_CARS],
            temp_car: [80.0; NUM_CARS],
            pit_state_car: [0; NUM_CARS],
            damage_car: [0.0; NUM_CARS],
            retired_car: [false; NUM_CARS],
            total_distance_car: [0.0; NUM_CARS],
            finish_time_car: [0.0; NUM_CARS],
            drs_car: [0; NUM_CARS],
            finished_car: [false; NUM_CARS],
            fastest_lap_time: 0.0,
            fastest_lap_car: -1,
            ghost: GhostData::new(),
            accumulator: 0.0,
        };
        g.start_weekend(SESSION_TIME_TRIAL, 0, DISTANCE_5_LAPS);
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
        self.pit_next_compound = c;
        if self.session == SESSION_GRAND_PRIX && self.phase == PHASE_GRID {
            self.player.select_compound(c, false);
        } else if self.session == SESSION_TIME_TRIAL || self.session == SESSION_PRACTICE {
            self.player.select_compound(c, self.session == SESSION_TIME_TRIAL);
        }
    }

    pub fn select_next_compound(&mut self, compound_index: i32) {
        self.pit_next_compound = TyreCompound::from_index(compound_index);
    }

    pub fn set_pit_next_compound(&mut self, c: TyreCompound) {
        self.pit_next_compound = c;
    }

    pub fn toggle_pit_request(&mut self) {
        self.pit_requested = !self.pit_requested;
    }

    pub fn toggle_pit_limiter(&mut self) {
        self.player.pit_limiter = !self.player.pit_limiter;
    }

    pub fn toggle_wing_repair(&mut self) {
        self.pit_wing_repair = !self.pit_wing_repair;
    }

    pub fn set_setup_flat(&mut self, flat: &[f32]) {
        self.setup = Setup::from_flat(flat);
        self.player.setup = self.setup;
    }

    pub fn setup_flat(&self) -> [f32; SETUP_LEN] {
        self.setup.to_flat()
    }

    pub fn set_weather_rain(&mut self, rain: f32) {
        self.weather.auto_script = false;
        self.weather.target_rain = clamp(rain, 0.0, 1.0);
        if rain > 0.35 {
            self.callout(CALLOUT_WEATHER, 2.6);
        }
    }

    pub fn trigger_flag(&mut self, flag: u8, duration: f32) {
        let d = if duration.is_finite() && duration > 0.0 {
            duration
        } else {
            match flag {
                FLAG_YELLOW => 12.0,
                FLAG_VSC => 9.0,
                FLAG_SAFETY_CAR => 20.0,
                _ => 1.0,
            }
        };
        self.flag_state = flag;
        self.flag_timer = d;
        match flag {
            FLAG_YELLOW => {
                self.yellow_sector = self.player_sector();
                self.yellow_player_pos = self.player_position;
                self.callout(CALLOUT_YELLOW, 3.0);
            }
            FLAG_VSC => {
                self.vsc_target_speed = self.base_lap_time() / 1.35;
                self.yellow_player_pos = self.player_position;
                self.callout(CALLOUT_VSC, 3.0);
            }
            FLAG_SAFETY_CAR => {
                let leader_s = self.leader_s();
                let sc_s = wrap_pos(leader_s + 45.0, self.track.total_len);
                let (_, tangent, _, _, _) = self.track.point_at(sc_s);
                let pos = self.track.point_on_track(sc_s, 0.0);
                self.safety_car = SafetyCar {
                    active: true,
                    s: sc_s,
                    lat: 0.0,
                    speed: 32.0,
                    heading: tangent.y.atan2(tangent.x),
                    pos,
                    laps_remaining: ((d / 22.0).ceil() as u32).max(1),
                    timer: d,
                };
                self.callout(CALLOUT_SAFETY_CAR, 3.0);
            }
            _ => {
                self.safety_car.active = false;
                self.callout(CALLOUT_GREEN, 1.6);
            }
        }
    }

    pub fn skip_qualifying_segment(&mut self) {
        if self.session == SESSION_QUALIFYING && self.phase == PHASE_RACING {
            self.end_qualifying_segment();
        }
    }

    pub fn finish_session_now(&mut self) {
        if self.phase == PHASE_RACING || self.phase == PHASE_TIME_TRIAL {
            self.finish_session();
        }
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

    pub fn callout(&mut self, id: u8, duration: f32) {
        if id == CALLOUT_NONE {
            return;
        }
        self.callout_id = id;
        self.callout_timer = duration;
    }

    pub fn base_lap_time(&self) -> f32 {
        (self.track.total_len / 62.0).max(18.0)
    }

    pub fn race_laps_for_mode(&self, mode: u8, circuit_id: u8) -> u32 {
        let base = circuit_info(circuit_id).base_laps;
        match mode {
            DISTANCE_5_LAPS => 5,
            DISTANCE_25 => ((base as f32 * 0.25).round() as u32).max(5),
            DISTANCE_50 => ((base as f32 * 0.5).round() as u32).max(5),
            DISTANCE_100 => base.max(5),
            _ => 5,
        }
    }

    fn player_sector(&self) -> u8 {
        if self.player.s < self.track.sector1_s {
            0
        } else if self.player.s < self.track.sector2_s {
            1
        } else {
            2
        }
    }

    fn leader_s(&self) -> f32 {
        let mut best_dist = self.player_distance;
        let mut best_s = self.player.s;
        for r in self.rivals.iter() {
            if r.active && r.total_distance > best_dist {
                best_dist = r.total_distance;
                best_s = r.s;
            }
        }
        best_s
    }

    // ------------------------------------------------------------------
    // Session setup
    // ------------------------------------------------------------------
    /// Legacy entry point: 0 Time Trial, 1 Grand Prix (5 laps), 2 Practice, 3 Qualifying.
    pub fn start_session(&mut self, mode: i32) {
        let session = match mode {
            0 => SESSION_TIME_TRIAL,
            1 => SESSION_GRAND_PRIX,
            2 => SESSION_PRACTICE,
            3 => SESSION_QUALIFYING,
            _ => SESSION_TIME_TRIAL,
        };
        self.start_weekend(session, self.circuit_id, self.distance_mode);
    }

    pub fn start_weekend(&mut self, session: u8, circuit_id: u8, distance_mode: u8) {
        let circuit_id = circuit_id.min(CIRCUIT_COUNT as u8 - 1);
        let new_track = circuit_id != self.circuit_id || self.track.circuit_id != circuit_id;
        self.circuit_id = circuit_id;
        if new_track {
            self.track = Track::with_circuit(circuit_id);
            // Different circuits have different personal best records.
            self.best_lap = [0.0; 2];
            self.best_sectors = [[0.0; 3]; 2];
            self.ghost = GhostData::new();
        }
        self.session = session.min(SESSION_GRAND_PRIX);
        self.distance_mode = distance_mode.min(DISTANCE_100);
        self.accumulator = 0.0;
        self.player_finished = false;
        self.player_finish_time = 0.0;
        self.session_finished = false;
        self.race_time = 0.0;
        self.session_time = 0.0;
        self.session_time_left = 0.0;
        self.lights_timer = 0.0;
        self.start_lights = 0;
        self.lap_running = false;
        self.lap_time = 0.0;
        self.lap_valid = true;
        self.next_checkpoint = 0;
        self.sector_times = [0.0; 3];
        self.sector_phase = 0;
        self.sector_purple_timer = 0.0;
        self.sector_status = 0;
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
        self.player.pit_limiter = false;
        self.player.repair_damage_full();
        self.player.setup = self.setup;
        self.player.track_wetness = 0.0;
        self.player.standing_water = 0.0;
        self.player.env_grip = 1.0;
        self.pit_requested = false;
        self.pit_wing_repair = false;
        self.player_pit_state = PIT_OUT;
        self.pit_timer = 0.0;
        self.pit_stops = 0;
        self.pit_speeding_penalized = false;
        self.pit_box_announced = false;
        self.pit_box_done = false;
        self.dry_compounds_used = 0;
        self.mandatory_rule_ok = true;
        self.flag_state = FLAG_GREEN;
        self.flag_timer = 0.0;
        self.yellow_sector = 3;
        self.safety_car = SafetyCar::inactive();
        self.incident_done = false;
        self.vsc_target_speed = self.base_lap_time() / 1.35;
        self.track_limit_warnings = 0;
        self.off_track_prev = false;
        self.corner_cut_penalty = false;
        self.penalty_time = 0.0;
        self.jump_start = false;
        self.retired = false;
        self.damage_warned = false;
        self.tyre_warned = false;
        self.callout_id = CALLOUT_NONE;
        self.callout_timer = 0.0;
        self.quali_segment = 0;
        self.fastest_lap_time = 0.0;
        self.fastest_lap_car = -1;
        for c in 0..NUM_CARS {
            self.last_lap_car[c] = 0.0;
            self.best_lap_car[c] = 0.0;
            self.finish_time_car[c] = 0.0;
            self.finished_car[c] = false;
            self.retired_car[c] = false;
        }
        for r in self.rivals.iter_mut() {
            *r = Rival {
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
                wet_skill: 0.75,
                tyre_management: 0.78,
                aggression: 0.7,
                reaction: 0.15,
                position: 0,
                team: 0,
                engine_bank: 0,
                compound: TyreCompound::Medium,
                tyre_wear: 0.0,
                tyre_temp: 80.0,
                pit_state: PIT_OUT,
                pit_timer: 0.0,
                pit_stops: 0,
                dry_mask: 0,
                planned_pit_lap: 0,
                damage: 0.0,
                retired: false,
                lap_time: 0.0,
                last_lap: 0.0,
                best_lap: 0.0,
                drs: 0,
                grid_slot: 0,
                pending_wing_repair: false,
                pit_box_done: false,
            };
        }

        // Initial weather from circuit default, then session script.
        let info = *circuit_info(circuit_id);
        self.weather = WeatherState::dry();
        self.weather.target_rain = info.default_rain;
        self.weather.rain = info.default_rain;
        self.weather.wetness = if info.default_rain > 0.02 {
            info.default_rain * 0.7
        } else {
            0.0
        };
        self.weather.standing_water = 0.0;
        self.weather.rubber = 0.0;
        self.weather.drying_line = 0.0;
        self.weather.auto_script = session != SESSION_TIME_TRIAL;
        self.weather.declared_dry = info.default_rain < 0.08;
        if session == SESSION_GRAND_PRIX {
            // Race starts dry unless circuit default is wet; scripts begin after start.
            self.weather.auto_script = true;
            self.weather.target_rain = 0.0;
            self.weather.rain = 0.0;
            self.weather.wetness = 0.0;
            self.weather.declared_dry = true;
            self.weather.auto_script = circuit_id == CIRCUIT_HARBOR || circuit_id == 2 || circuit_id == 0;
        }
        self.race_started_dry = self.weather.declared_dry;

        let compound = self.compound;
        match self.session {
            SESSION_TIME_TRIAL => self.setup_time_trial(compound),
            SESSION_PRACTICE => self.setup_practice(compound),
            SESSION_QUALIFYING => self.setup_qualifying(compound),
            SESSION_GRAND_PRIX => self.setup_race(compound),
            _ => {}
        }
        self.player.setup = self.setup;
        self.update_weather_vehicle();
    }

    fn setup_time_trial(&mut self, compound: TyreCompound) {
        self.phase = PHASE_TIME_TRIAL;
        self.total_laps = 0;
        self.current_lap = 1;
        self.player_position = 1;
        self.drs_eligible = [true, true];
        self.player.reset_tyres(compound, true);
        self.player.reset_at(&self.track, self.track.total_len - 14.0, 0.0);
        self.player.rpm = 4000.0;
        self.player.gear = 1;
        self.player.setup = self.setup;
        self.ghost.clear_lap_record();
        self.ghost.cursor = 0;
        for r in self.rivals.iter_mut() {
            r.active = false;
            r.position = 0;
        }
        for e in self.quali_entries.iter_mut() {
            e.best_time = -1.0;
            e.eliminated = false;
            e.active = false;
        }
        self.record_compound_usage(compound);
        self.grid_order = core::array::from_fn(|i| i as u8);
        self.grid_from_quali = false;
    }

    fn setup_practice(&mut self, compound: TyreCompound) {
        self.phase = PHASE_RACING;
        self.total_laps = 0;
        self.current_lap = 1;
        self.session_time_left = 180.0;
        self.player_position = 10;
        self.drs_eligible = [true, true];
        self.player.reset_tyres(compound, false);
        self.player.reset_at(&self.track, self.track.total_len - 14.0, 0.0);
        self.player.rpm = 4000.0;
        self.player.gear = 1;
        self.player.setup = self.setup;
        self.place_ai_circulating(4.0);
        for c in 0..NUM_CARS {
            self.compound_car[c] = compound;
        }
        self.record_compound_usage(compound);
        self.grid_order = core::array::from_fn(|i| i as u8);
        self.grid_from_quali = false;
        for e in self.quali_entries.iter_mut() {
            e.best_time = -1.0;
            e.eliminated = false;
            e.active = false;
        }
    }

    fn setup_qualifying(&mut self, compound: TyreCompound) {
        self.phase = PHASE_RACING;
        self.total_laps = 0;
        self.current_lap = 1;
        self.quali_segment = 1;
        self.session_time_left = 75.0;
        self.player_position = 10;
        self.drs_eligible = [true, true];
        self.player.reset_tyres(compound, false);
        self.player.reset_at(&self.track, self.track.total_len - 14.0, 0.0);
        self.player.rpm = 4000.0;
        self.player.gear = 1;
        self.player.setup = self.setup;
        self.place_ai_circulating(4.0);
        self.grid_from_quali = false;
        self.begin_quali_segment(1);
        self.record_compound_usage(compound);
    }

    fn setup_race(&mut self, compound: TyreCompound) {
        self.phase = PHASE_GRID;
        self.total_laps = self.race_laps_for_mode(self.distance_mode, self.circuit_id);
        self.current_lap = 1;
        self.drs_eligible = [false, false];
        self.player.reset_tyres(compound, false);
        self.player.pit_limiter = false;
        self.player.setup = self.setup;
        self.player.ers_mode = ErsMode::Medium;
        self.record_compound_usage(compound);
        if !self.grid_from_quali {
            // Default grid: championship order with player starting P10.
            let order = [1, 2, 3, 4, 5, 6, 7, 8, 9, 0, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19];
            self.grid_order = order;
        }
        self.apply_grid_placement();
        self.player.rpm = 4000.0;
        self.player.gear = 1;
        for r in self.rivals.iter_mut() {
            if r.active {
                r.dry_mask = 0;
                if r.compound.is_dry() {
                    r.dry_mask |= 1 << (r.compound as u8);
                }
            }
        }
    }

    fn record_compound_usage(&mut self, compound: TyreCompound) {
        if compound.is_dry() {
            self.dry_compounds_used |= 1 << (compound as u8);
        }
    }

    pub fn dry_compound_count(&self) -> u32 {
        (self.dry_compounds_used & 0b111).count_ones()
    }

    fn apply_grid_placement(&mut self) {
        for slot in 0..NUM_CARS {
            let car = self.grid_order[slot] as usize;
            self.grid_slot[car] = slot as u8;
        }
        let len = self.track.total_len;
        let grid_lat = |slot: usize| if slot % 2 == 0 { -2.0 } else { 2.0 };
        for slot in 0..NUM_CARS {
            let car = self.grid_order[slot] as usize;
            let s = wrap_pos(len - (18.0 + slot as f32 * 6.2), len);
            let lat = grid_lat(slot);
            if car == 0 {
                self.player.reset_at(&self.track, s, lat);
                self.player.gear = 1;
                self.player.rpm = 4000.0;
                self.player_distance = -(slot as f32) * 6.2;
                self.grid_slot[0] = slot as u8;
            } else {
                let ri = car - 1;
                let d = &DRIVERS[car];
                let team = d.team as usize;
                let (_, tangent, _, _, _) = self.track.point_at(s);
                let r = &mut self.rivals[ri];
                r.active = true;
                r.pos = self.track.point_on_track(s, lat);
                r.heading = tangent.y.atan2(tangent.x);
                r.speed = 0.0;
                r.s = s;
                r.prev_s = s;
                r.lat = lat;
                r.target_lat = lat;
                r.laps_completed = 0;
                r.lap_running = false;
                r.total_distance = -(slot as f32) * 6.2;
                r.finished = false;
                r.finish_time = 0.0;
                r.skill = d.pace;
                r.wet_skill = d.wet_skill;
                r.tyre_management = d.tyre_management;
                r.aggression = d.aggression;
                r.reaction = 0.10 + 0.012 * ri as f32 + 0.04 * (1.0 - d.pace / 0.997);
                r.position = (slot + 1) as u32;
                r.team = d.team;
                r.engine_bank = TEAMS[team].engine_bank;
                r.compound = self.compound;
                r.tyre_wear = 0.0;
                r.tyre_temp = self.compound.cold_temp();
                r.pit_state = PIT_OUT;
                r.pit_timer = 0.0;
                r.pit_stops = 0;
                r.planned_pit_lap = ((self.total_laps as f32 * 0.45).round() as u32 + (ri % 3) as u32)
                    .clamp(1, self.total_laps.saturating_sub(1).max(1));
                r.damage = 0.0;
                r.retired = false;
                r.lap_time = 0.0;
                r.last_lap = 0.0;
                r.best_lap = 0.0;
                r.drs = 0;
                r.grid_slot = slot as u8;
            }
        }
        // Player's compound starts from chosen selection for the race.
        self.compound_car[0] = self.compound;
        self.player_dry_mask_reset();
    }

    fn player_dry_mask_reset(&mut self) {
        // dry_compounds_used already recorded in setup_race.
    }

    fn place_ai_circulating(&mut self, spacing_s: f32) {
        let len = self.track.total_len;
        for ri in 0..AI_CARS {
            let car = ri + 1;
            let d = &DRIVERS[car];
            let team = d.team as usize;
            let s = wrap_pos(self.player.s + 60.0 + ri as f32 * spacing_s, len);
            let lat = self.track.racing_offset_at(s) * 0.5 + if ri % 2 == 0 { -1.0 } else { 1.0 };
            let (_, tangent, _, _, _) = self.track.point_at(s);
            let r = &mut self.rivals[ri];
            r.active = true;
            r.pos = self.track.point_on_track(s, lat);
            r.heading = tangent.y.atan2(tangent.x);
            r.speed = 38.0;
            r.s = s;
            r.prev_s = s;
            r.lat = lat;
            r.target_lat = lat;
            r.laps_completed = 0;
            r.lap_running = true;
            r.total_distance = 0.0;
            r.finished = false;
            r.finish_time = 0.0;
            r.skill = d.pace;
            r.wet_skill = d.wet_skill;
            r.tyre_management = d.tyre_management;
            r.aggression = d.aggression;
            r.reaction = 0.0;
            r.position = ri as u32 + 2;
            r.team = d.team;
            r.engine_bank = TEAMS[team].engine_bank;
            r.compound = self.compound;
            r.tyre_wear = 5.0;
            r.tyre_temp = self.compound.temp_mid();
            r.pit_state = PIT_OUT;
            r.pit_timer = 0.0;
            r.pit_stops = 0;
            r.dry_mask = if self.compound.is_dry() { 1 << (self.compound as u8) } else { 0 };
            r.planned_pit_lap = 99;
            r.damage = 0.0;
            r.retired = false;
            r.lap_time = 0.0;
            r.last_lap = 0.0;
            r.best_lap = 0.0;
            r.drs = 0;
            r.grid_slot = ri as u8 + 1;
        }
    }

    // ------------------------------------------------------------------
    // Qualifying
    // ------------------------------------------------------------------
    fn quali_duration(segment: u8) -> f32 {
        match segment {
            1 => 75.0,
            2 => 60.0,
            3 => 45.0,
            _ => 60.0,
        }
    }

    fn ai_quali_time(&self, car: usize, segment: u8) -> f32 {
        let d = &DRIVERS[car];
        let base = self.base_lap_time();
        let mut h: u32 = 0x9E37_79B9u32
            .wrapping_mul(car as u32 + 1)
            .wrapping_add(0x85EB_CA6Bu32.wrapping_mul(segment as u32 + 7));
        h ^= h >> 13;
        h = h.wrapping_mul(0x5BD1_E995);
        h ^= h >> 15;
        let jitter = (h as f32 / u32::MAX as f32 - 0.5) * 0.020;
        let seg_push = match segment {
            1 => 0.014,
            2 => 0.008,
            _ => 0.0,
        };
        let wet = self.weather.wetness;
        let wet_penalty = if wet > 0.15 {
            (1.0 - d.wet_skill) * 0.22 * wet
        } else {
            0.0
        };
        let pace_term = (0.997 - d.pace) * 2.4;
        base * (0.93 + pace_term + seg_push + wet_penalty + jitter)
    }

    fn begin_quali_segment(&mut self, segment: u8) {
        self.quali_segment = segment;
        self.session_time_left = Self::quali_duration(segment);
        if segment == 1 {
            for e in self.quali_entries.iter_mut() {
                e.best_time = -1.0;
                e.eliminated = false;
                e.active = true;
            }
        }
        for car in 1..NUM_CARS {
            let active = self.quali_entries[car].active && !self.quali_entries[car].eliminated;
            if active {
                let t = self.ai_quali_time(car, segment);
                let e = &mut self.quali_entries[car];
                if e.best_time <= 0.0 || t < e.best_time {
                    e.best_time = t;
                }
                self.best_lap_car[car] = e.best_time;
            }
            let r = &mut self.rivals[car - 1];
            if !active && segment > 1 {
                r.active = false;
                r.speed = 0.0;
            } else if !r.active && segment == 1 {
                r.active = true;
            }
        }
        self.callout(CALLOUT_QUALI_END, 2.4);
    }

    pub fn end_qualifying_segment(&mut self) {
        if self.session != SESSION_QUALIFYING || self.quali_segment == 0 {
            return;
        }
        let seg = self.quali_segment;
        let mut active_list: Vec<usize> = (0..NUM_CARS)
            .filter(|&c| self.quali_entries[c].active && !self.quali_entries[c].eliminated)
            .collect();
        if seg == 1 {
            // Ensure a missing player time is recorded as slowest.
            active_list.sort_by(|&a, &b| {
                let ta = if self.quali_entries[a].best_time > 0.0 {
                    self.quali_entries[a].best_time
                } else {
                    1.0e9
                };
                let tb = if self.quali_entries[b].best_time > 0.0 {
                    self.quali_entries[b].best_time
                } else {
                    1.0e9
                };
                ta.total_cmp(&tb).then(a.cmp(&b))
            });
            // Slowest 15 -> eliminate bottom 5 into grid slots 15..20.
            let keep = active_list.len().saturating_sub(5);
            let eliminated: Vec<usize> = active_list.drain(keep..).collect();
            for (k, car) in eliminated.iter().enumerate() {
                self.quali_entries[*car].eliminated = true;
                self.quali_entries[*car].active = false;
                self.grid_order[15 + k.min(4)] = *car as u8;
                if *car > 0 {
                    self.rivals[*car - 1].active = false;
                }
            }
            self.quali_segment = 2;
            self.begin_quali_segment(2);
        } else if seg == 2 {
            active_list.sort_by(|&a, &b| {
                let ta = if self.quali_entries[a].best_time > 0.0 {
                    self.quali_entries[a].best_time
                } else {
                    1.0e9
                };
                let tb = if self.quali_entries[b].best_time > 0.0 {
                    self.quali_entries[b].best_time
                } else {
                    1.0e9
                };
                ta.total_cmp(&tb).then(a.cmp(&b))
            });
            let keep = active_list.len().saturating_sub(5);
            let eliminated: Vec<usize> = active_list.drain(keep..).collect();
            for (k, car) in eliminated.iter().enumerate() {
                self.quali_entries[*car].eliminated = true;
                self.quali_entries[*car].active = false;
                self.grid_order[10 + k.min(4)] = *car as u8;
                if *car > 0 {
                    self.rivals[*car - 1].active = false;
                }
            }
            self.quali_segment = 3;
            self.begin_quali_segment(3);
        } else {
            active_list.sort_by(|&a, &b| {
                let ta = if self.quali_entries[a].best_time > 0.0 {
                    self.quali_entries[a].best_time
                } else {
                    1.0e9
                };
                let tb = if self.quali_entries[b].best_time > 0.0 {
                    self.quali_entries[b].best_time
                } else {
                    1.0e9
                };
                ta.total_cmp(&tb).then(a.cmp(&b))
            });
            for (k, car) in active_list.iter().enumerate() {
                if k < 10 {
                    self.grid_order[k] = *car as u8;
                }
            }
            self.grid_from_quali = true;
            self.quali_segment = 0;
            self.phase = PHASE_FINISHED;
            self.session_finished = true;
            self.callout(CALLOUT_CHEQUERED, 3.0);
        }
    }

    pub fn quali_active_count(&self) -> usize {
        self.quali_entries
            .iter()
            .filter(|e| e.active && !e.eliminated)
            .count()
    }

    // ------------------------------------------------------------------
    // Frame stepping & fixed tick
    // ------------------------------------------------------------------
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
            self.accumulator = self.accumulator.min(FIXED_DT * 0.5);
        }
    }

    pub fn step_fixed(&mut self) {
        if self.callout_timer > 0.0 {
            self.callout_timer = (self.callout_timer - FIXED_DT).max(0.0);
            if self.callout_timer == 0.0 {
                self.callout_id = CALLOUT_NONE;
            }
        }
        match self.phase {
            PHASE_GRID => self.tick_grid(),
            PHASE_RACING => self.tick_race(),
            PHASE_TIME_TRIAL => self.tick_time_trial(),
            PHASE_FINISHED => {
                self.inputs.throttle = 0.0;
                self.inputs.brake = 0.0;
                // Keep cars alive visually but frozen under results screen.
                self.player.vx *= 0.90;
                self.player.vy *= 0.90;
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
        let threshold = self.inputs.throttle.clamp(0.0, 1.0);
        // Jump-start detection: throttle held high while red lights are lit.
        if self.start_lights >= 2 && t < START_LIGHTS_OUT_TIME && threshold > 0.8 && !self.jump_start {
            self.jump_start = true;
            self.penalty_time += 5.0;
            self.callout(CALLOUT_JUMP_START, 3.0);
        }
        self.player.rpm = self.player.rpm_for(0.0, self.player.gear, threshold);
        self.player.vx = 0.0;
        self.player.vy = 0.0;
        self.player.omega = 0.0;
        self.player.throttle_applied = threshold;
        self.player.brake_applied = self.inputs.brake;
        self.player.steer_applied = self.inputs.steer;
        self.player.prev_s = self.player.s;
        for r in self.rivals.iter_mut() {
            r.speed = 0.0;
        }
        if t >= START_LIGHTS_OUT_TIME {
            self.phase = PHASE_RACING;
            self.start_lights = 0;
            self.race_time = 0.0;
            self.session_time = 0.0;
            self.callout(CALLOUT_LIGHTS_OUT, 2.0);
        }
    }

    fn tick_time_trial(&mut self) {
        self.session_time += FIXED_DT;
        if self.lap_running {
            self.lap_time += FIXED_DT;
            // Record ghost frames at 30 Hz.
            self.ghost.record_tick += 1;
            if self.ghost.record_tick % 2 == 0 {
                let f = GhostFrame {
                    t: self.lap_time,
                    s: self.player.s,
                    lat: self.player.lat,
                };
                self.ghost.recording.push(f);
            }
        }
        self.sector_purple_timer = (self.sector_purple_timer - FIXED_DT).max(0.0);
        self.update_weather_vehicle();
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
        self.ghost.sample(&self.track, self.lap_time);
        self.update_standings();
    }

    fn tick_race(&mut self) {
        self.race_time += FIXED_DT;
        self.session_time += FIXED_DT;
        if self.lap_running {
            self.lap_time += FIXED_DT;
        }
        self.sector_purple_timer = (self.sector_purple_timer - FIXED_DT).max(0.0);
        let prev_weather_phase = self.weather.phase;
        let cars_running = 1 + self.rivals.iter().filter(|r| r.active && !r.retired).count();
        self.weather.step(FIXED_DT, cars_running, self.circuit_id, self.session_time);
        if self.weather.phase != prev_weather_phase && self.session == SESSION_GRAND_PRIX {
            if self.weather.phase == WEATHER_DRIZZLE || self.weather.phase == WEATHER_HEAVY_RAIN {
                self.callout(CALLOUT_WEATHER, 2.6);
            }
        }
        self.update_weather_vehicle();
        self.update_flags(FIXED_DT);
        self.update_auto_incident();

        if self.session == SESSION_QUALIFYING || self.session == SESSION_PRACTICE {
            self.session_time_left = (self.session_time_left - FIXED_DT).max(0.0);
        }

        self.update_rivals(FIXED_DT);

        // Player step (frozen during a pit box stop or after retirement).
        self.update_drs_state();
        let drs_active = self.player.drs_state == DrsState::Active;
        let inputs = self.inputs.clamped();
        if self.player_pit_state == PIT_IN_BOX {
            self.player.vx = 0.0;
            self.player.vy = 0.0;
            self.player.omega = 0.0;
            self.player.throttle_applied = 0.0;
            self.player.brake_applied = 1.0;
            self.player.steer_applied = 0.0;
            self.player.prev_s = self.player.s;
        } else if !self.retired {
            self.player
                .step(&self.track, inputs, FIXED_DT, drs_active, false, None);
        }
        if self.session == SESSION_GRAND_PRIX || self.session == SESSION_PRACTICE || self.session == SESSION_QUALIFYING {
            self.handle_player_progress();
        }
        self.update_pit_stop(FIXED_DT);
        self.update_track_limits();
        self.update_flags_player_constraints();
        self.update_drs_state();
        self.update_standings();
        self.update_delta();
        self.ghost.sample(&self.track, self.lap_time);
        self.update_callout_triggers();

        if !self.retired && self.player.damage.retired {
            self.retired = true;
            self.player_finished = true;
            self.player_finish_time = self.race_time + self.penalty_time;
            self.lap_running = false;
            self.phase = PHASE_FINISHED;
            self.session_finished = true;
            self.callout(CALLOUT_DAMAGE, 3.0);
            self.apply_race_finish_penalties();
            return;
        }

        if self.session == SESSION_QUALIFYING {
            if self.session_time_left <= 0.0 {
                self.end_qualifying_segment();
            }
        } else if self.session == SESSION_PRACTICE {
            if self.session_time_left <= 0.0 {
                self.finish_session();
            }
        }
    }

    fn update_weather_vehicle(&mut self) {
        let env = self.weather.grip_env(self.circuit_id);
        let racing = self.track.racing_offset_at(self.player.s);
        let line_wet = self.weather.line_wetness(self.player.lat, racing);
        self.player.env_grip = env;
        self.player.track_wetness = line_wet;
        let on_line = (-(self.player.lat - racing).powi(2) / (2.2 * 2.2)).exp();
        self.player.standing_water =
            clamp(self.weather.standing_water * (1.0 - 0.35 * self.weather.drying_line * on_line), 0.0, 1.0);
    }

    fn update_callout_triggers(&mut self) {
        if self.player.damage.total_severity() > 0.75 && !self.damage_warned {
            self.damage_warned = true;
            self.callout(CALLOUT_DAMAGE, 2.6);
        }
        if self.player.tyre.wear > 82.0 && !self.tyre_warned && self.phase == PHASE_RACING {
            self.tyre_warned = true;
            self.callout(CALLOUT_TYRE_WEAR, 2.6);
        }
        if self.player.tyre.wear < 50.0 {
            self.tyre_warned = false;
        }
        if self.session == SESSION_GRAND_PRIX
            && self.total_laps > 0
            && self.current_lap + 1 == self.total_laps
            && self.lap_running
            && self.callout_id == CALLOUT_NONE
        {
            self.callout(CALLOUT_LAST_LAP, 2.4);
        }
    }

    // ------------------------------------------------------------------
    // Pit stops
    // ------------------------------------------------------------------
    fn update_pit_stop(&mut self, dt: f32) {
        let len = self.track.total_len;
        let prev = self.player.prev_s;
        let now = self.player.s;
        let ds = self.track.signed_ds(prev, now);

        // Pit request: cross pit entry to enter the lane.
        if self.player_pit_state == PIT_OUT
            && self.pit_requested
            && self.track.crossed(prev, ds, self.track.pit_entry_s)
        {
            self.player_pit_state = PIT_IN_LANE;
            self.pit_requested = false;
            self.pit_box_done = false;
            self.pit_speeding_penalized = false;
            self.callout(CALLOUT_PIT_LIMITER, 2.2);
        }

        if self.player_pit_state == PIT_IN_LANE {
            // Pit lane speed limit (80 km/h): penalty if limiter is off and speeding.
            if self.player.speed_kmh() > self.track.peak_pit_speed()
                && !self.pit_speeding_penalized
            {
                self.pit_speeding_penalized = true;
                self.penalty_time += 5.0;
                self.callout(CALLOUT_PENALTY, 2.8);
            }
            if !self.pit_box_done && self.track.crossed(prev, ds, self.track.pit_box_s) {
                self.player_pit_state = PIT_IN_BOX;
                self.pit_timer = 2.4 + if self.pit_wing_repair { 1.8 } else { 0.0 };
                self.pit_box_announced = true;
                self.player.vx = 0.0;
                self.player.vy = 0.0;
                self.player.omega = 0.0;
            } else if self.pit_box_done && self.track.crossed(prev, ds, self.track.pit_exit_s) {
                self.player_pit_state = PIT_OUT;
                self.pit_box_done = false;
            }
            let _ = len;
        } else if self.player_pit_state == PIT_IN_BOX {
            self.pit_timer = (self.pit_timer - dt).max(0.0);
            if self.pit_timer <= 0.0 {
                let next = self.pit_next_compound;
                self.player.select_compound(next, false);
                self.compound = next;
                if self.pit_wing_repair {
                    self.player.repair_front_wing();
                    self.pit_wing_repair = false;
                }
                self.pit_stops += 1;
                self.record_compound_usage(next);
                self.player_pit_state = PIT_IN_LANE;
                self.pit_box_done = true;
                self.callout(CALLOUT_PIT_COMPLETE, 2.6);
            }
        } else if self.player_pit_state == PIT_IN_LANE && self.pit_box_done {
            if self.track.crossed(prev, ds, self.track.pit_exit_s) {
                self.player_pit_state = PIT_OUT;
                self.pit_box_done = false;
            }
        }
    }

    fn update_track_limits(&mut self) {
        let half = self.track.half_width;
        let kerb = self.track.kerb_width;
        let abs_lat = self.player.lat.abs();
        let off_track = abs_lat > half + kerb - 0.1;
        if off_track && !self.off_track_prev && self.player.speed() > 8.0 {
            self.track_limit_warnings += 1;
            if self.track_limit_warnings >= 3 {
                self.track_limit_warnings = 0;
                self.penalty_time += 5.0;
                self.callout(CALLOUT_PENALTY, 2.8);
            } else {
                self.callout(CALLOUT_TRACK_LIMITS, 2.0);
            }
            if abs_lat > half + kerb + 1.0 {
                self.lap_valid = false;
                self.corner_cut_penalty = true;
            }
        }
        self.off_track_prev = off_track;
    }

    fn apply_race_finish_penalties(&mut self) {
        if self.session != SESSION_GRAND_PRIX {
            return;
        }
        if self.race_started_dry && self.dry_compound_count() < 2 {
            self.mandatory_rule_ok = false;
            self.penalty_time += 30.0;
        } else {
            self.mandatory_rule_ok = true;
        }
    }

    fn finish_session(&mut self) {
        if self.phase == PHASE_FINISHED {
            return;
        }
        self.lap_running = false;
        self.phase = PHASE_FINISHED;
        self.session_finished = true;
        self.player_finished = true;
        if self.session == SESSION_GRAND_PRIX {
            self.apply_race_finish_penalties();
            self.player_finish_time = self.race_time + self.penalty_time;
            self.callout(CALLOUT_CHEQUERED, 3.0);
        } else if self.session == SESSION_QUALIFYING {
            self.callout(CALLOUT_CHEQUERED, 3.0);
        } else {
            self.callout(CALLOUT_CHEQUERED, 3.0);
        }
    }

    pub fn reset_car(&mut self) {
        if self.phase == PHASE_FINISHED {
            return;
        }
        if self.phase == PHASE_GRID {
            let slot = self.grid_slot[0] as usize;
            let s = wrap_pos(self.track.total_len - (18.0 + slot as f32 * 6.2), self.track.total_len);
            let lat = if slot % 2 == 0 { -2.0 } else { 2.0 };
            self.player.reset_at(&self.track, s, lat);
            self.player.rpm = 4000.0;
            return;
        }
        if self.player.damage.retired {
            return;
        }
        let s = self.player.s;
        self.player.reset_at(&self.track, s, 0.0);
        self.player.drs_state = DrsState::Off;
        self.drs_blocked = [false; 2];
        self.drs_zone_active = -1;
        self.player.pit_limiter = false;
        self.player_pit_state = PIT_OUT;
        self.pit_timer = 0.0;
    }

    // ------------------------------------------------------------------
    // Race control flags & safety car
    // ------------------------------------------------------------------
    fn update_flags(&mut self, dt: f32) {
        if self.flag_state == FLAG_GREEN {
            return;
        }
        self.flag_timer = (self.flag_timer - dt).max(0.0);
        if self.flag_state == FLAG_SAFETY_CAR && self.safety_car.active {
            let sc = &mut self.safety_car;
            let prev_s = sc.s;
            let ds = sc.speed * dt;
            sc.s = wrap_pos(sc.s + ds, self.track.total_len);
            let p = self.track.point_on_track(sc.s, sc.lat);
            sc.pos = p;
            let (_, tangent, _, _, _) = self.track.point_at(sc.s);
            sc.heading = tangent.y.atan2(tangent.x);
            if self.track.crossed(prev_s, ds, 0.0) {
                sc.laps_remaining = sc.laps_remaining.saturating_sub(1);
            }
            if sc.laps_remaining == 0 && self.flag_timer > 1.5 {
                self.flag_timer = self.flag_timer.min(1.5);
            }
        }
        if self.flag_timer <= 0.0 {
            // Penalise gaining positions under yellow/VSC/SC.
            if self.player_position < self.yellow_player_pos {
                self.penalty_time += 5.0;
                self.callout(CALLOUT_PENALTY, 2.8);
            }
            self.flag_state = FLAG_GREEN;
            self.flag_timer = 0.0;
            self.safety_car.active = false;
            self.callout(CALLOUT_GREEN, 1.6);
        }
    }

    fn update_flags_player_constraints(&mut self) {
        if self.flag_state == FLAG_VSC {
            let target = self.vsc_target_speed;
            let spd = self.player.speed();
            if spd > target * 1.12 {
                let scale = (target * 1.12) / spd.max(1.0);
                self.player.vx *= scale;
                self.player.vy *= scale;
            }
        } else if self.flag_state == FLAG_SAFETY_CAR && self.safety_car.active {
            let target = self.safety_car.speed * 1.35;
            let spd = self.player.speed();
            if spd > target {
                let scale = target / spd.max(1.0);
                self.player.vx *= scale;
                self.player.vy *= scale;
            }
        }
    }

    fn update_auto_incident(&mut self) {
        if self.incident_done || self.session != SESSION_GRAND_PRIX || self.total_laps < 3 {
            return;
        }
        if self.flag_state != FLAG_GREEN {
            return;
        }
        let trigger = self.base_lap_time() * 2.1 + 22.0;
        if self.race_time > trigger {
            self.incident_done = true;
            // A backmarker stops on track; Race Control deploys the VSC.
            let car = 16usize.min(NUM_CARS - 1);
            let r = &mut self.rivals[car - 1];
            if r.active && !r.retired {
                r.retired = true;
                r.speed = 0.0;
                r.damage = 1.0;
            }
            self.trigger_flag(FLAG_VSC, 9.0);
            self.callout(CALLOUT_VSC, 3.0);
        }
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
        if self.session == SESSION_TIME_TRIAL
            || self.session == SESSION_PRACTICE
            || self.session == SESSION_QUALIFYING
        {
            return true;
        }
        if self.flag_state != FLAG_GREEN {
            return false;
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
                    self.sector_times[1] = t - self.sector_times[0];
                    self.sector_times[2] = 0.0;
                    self.record_sector_best(1, self.sector_times[1]);
                    self.sector_phase = 2;
                }
            }

            if self.lap_running && self.next_checkpoint < NUM_CHECKPOINTS {
                let cp_s = self.track.checkpoints[self.next_checkpoint];
                if self.track.crossed(prev_s, ds, cp_s) {
                    self.next_checkpoint += 1;
                }
            }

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
                    self.off_track_prev = false;
                    if self.session == SESSION_TIME_TRIAL || self.session == SESSION_QUALIFYING || self.session == SESSION_PRACTICE {
                        self.ghost.clear_lap_record();
                        self.ghost.cursor = 0;
                    }
                } else if self.next_checkpoint >= NUM_CHECKPOINTS {
                    self.complete_lap();
                } else {
                    self.lap_valid = false;
                    self.lap_time = 0.0;
                    self.sector_phase = 0;
                    self.sector_times = [0.0; 3];
                    self.next_checkpoint = 0;
                    self.ghost.clear_lap_record();
                }
            }
        } else if ds >= 30.0 {
            self.lap_valid = false;
            self.next_checkpoint = 0;
            self.ghost.clear_lap_record();
        }

        if self.session == SESSION_GRAND_PRIX {
            self.current_lap = (self.player_laps_completed + 1).min(self.total_laps.max(1));
        } else {
            self.current_lap = self.player_laps_completed + 1;
        }
    }

    fn record_sector_best(&mut self, sector: usize, time: f32) {
        let m = if self.session == SESSION_TIME_TRIAL { 0 } else { 1 };
        let best = &mut self.best_sectors[m][sector];
        if *best <= 0.0 || time < *best {
            if *best > 0.0 && time < *best {
                self.sector_status = 2;
            } else {
                self.sector_status = 1;
            }
            *best = time;
            self.sector_purple_timer = 1.8;
        } else {
            self.sector_status = 1;
        }
    }

    fn complete_lap(&mut self) {
        let lap_time = self.lap_time.max(0.0);
        let s1 = self.sector_times[0];
        let s2 = self.sector_times[1];
        let s3 = (lap_time - s1 - s2).max(0.0);
        if s1 > 0.0 && s2 > 0.0 {
            self.sector_times[2] = s3;
            self.record_sector_best(2, s3);
        }
        let valid = self.lap_valid;

        let m = if self.session == SESSION_TIME_TRIAL { 0 } else { 1 };
        if valid {
            self.last_lap[m] = lap_time;
            if self.best_lap[m] <= 0.0 || lap_time < self.best_lap[m] {
                self.best_lap[m] = lap_time;
                self.sector_purple_timer = 2.0;
            }
        } else {
            self.last_lap[m] = 0.0;
        }

        match self.session {
            SESSION_TIME_TRIAL => {
                if valid && lap_time > 0.0 {
                    if self.ghost.best_time <= 0.0 || lap_time < self.ghost.best_time {
                        self.ghost.best_time = lap_time;
                        self.ghost.best_frames = self.ghost.recording.clone();
                        self.ghost.cursor = 0;
                        self.callout(CALLOUT_PERSONAL_BEST, 2.4);
                    } else {
                        self.callout(CALLOUT_PERSONAL_BEST, 2.0);
                    }
                }
                self.ghost.clear_lap_record();
            }
            SESSION_PRACTICE => {
                if valid {
                    if lap_time >= 0.0 && (self.best_lap[m] <= 0.0 || (lap_time - self.best_lap[m]).abs() < 1e-6) {
                        self.callout(CALLOUT_PERSONAL_BEST, 2.2);
                    }
                }
            }
            SESSION_QUALIFYING => {
                if valid && lap_time > 0.0 && self.quali_entries[0].active && !self.quali_entries[0].eliminated {
                    let e = &mut self.quali_entries[0];
                    if e.best_time <= 0.0 || lap_time < e.best_time {
                        e.best_time = lap_time;
                        self.best_lap_car[0] = lap_time;
                        self.callout(CALLOUT_PERSONAL_BEST, 2.2);
                    }
                }
            }
            SESSION_GRAND_PRIX => {
                if valid && lap_time > 0.0 {
                    if self.fastest_lap_time <= 0.0 || lap_time < self.fastest_lap_time {
                        self.fastest_lap_time = lap_time;
                        self.fastest_lap_car = 0;
                        self.callout(CALLOUT_FASTEST_LAP, 2.4);
                    } else {
                        self.callout(CALLOUT_PERSONAL_BEST, 2.0);
                    }
                }
            }
            _ => {}
        }

        self.player_laps_completed += 1;
        self.lap_time = 0.0;
        self.sector_phase = 0;
        self.next_checkpoint = 0;
        self.lap_valid = true;
        self.off_track_prev = false;
        self.player.ers_deployed_mj = 0.0;

        if self.session == SESSION_GRAND_PRIX && self.player_laps_completed >= self.total_laps {
            self.finish_session();
        } else {
            self.lap_running = true;
        }
    }

    fn update_delta(&mut self) {
        let m = if self.session == SESSION_TIME_TRIAL { 0 } else { 1 };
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
    // AI rivals (19 cars)
    // ------------------------------------------------------------------
    fn choose_ai_compound(&self, r: &Rival) -> TyreCompound {
        let w = self.weather.wetness;
        if w > 0.52 {
            TyreCompound::FullWet
        } else if w > 0.18 {
            TyreCompound::Intermediate
        } else {
            if self.race_started_dry && r.compound.is_dry() && r.dry_mask.count_ones() < 2 {
                match r.compound {
                    TyreCompound::Soft => TyreCompound::Medium,
                    TyreCompound::Medium => TyreCompound::Hard,
                    _ => TyreCompound::Medium,
                }
            } else if r.compound == TyreCompound::Medium {
                TyreCompound::Hard
            } else {
                TyreCompound::Medium
            }
        }
    }

    fn update_rivals(&mut self, dt: f32) {
        let total_len = self.track.total_len;
        let race = self.session == SESSION_GRAND_PRIX;
        let wetness = self.weather.wetness;
        let standing = self.weather.standing_water;
        let env = self.weather.grip_env(self.circuit_id);
        let max_lat = (self.track.half_width - 1.7).max(1.0);
        let flag = self.flag_state;
        let sc_speed = self.safety_car.speed;
        let sc_s = self.safety_car.s;
        let sc_laps = self.safety_car.laps_remaining;
        let sc_active = self.safety_car.active;
        let vsc_target = self.vsc_target_speed;
        let total_laps = self.total_laps;

        let mut opp_s = [0.0f32; NUM_CARS];
        let mut opp_lat = [0.0f32; NUM_CARS];
        let mut opp_speed = [0.0f32; NUM_CARS];
        let mut opp_active = [false; NUM_CARS];
        opp_s[0] = self.player.s;
        opp_lat[0] = self.player.lat;
        opp_speed[0] = self.player.speed();
        opp_active[0] = true;
        for i in 0..AI_CARS {
            let r = &self.rivals[i];
            opp_s[i + 1] = r.s;
            opp_lat[i + 1] = r.lat;
            opp_speed[i + 1] = r.speed;
            opp_active[i + 1] = r.active && !r.retired;
        }

        for i in 0..AI_CARS {
            let car = i + 1;
            let prev_s = self.rivals[i].s;
            if !self.rivals[i].active || self.rivals[i].retired {
                if self.rivals[i].retired {
                    self.rivals[i].speed = 0.0;
                }
                continue;
            }
            if race && self.race_time < self.rivals[i].reaction && self.rivals[i].speed < 0.2 {
                continue;
            }
            let r_compound = self.rivals[i].compound;
            let r_wear = self.rivals[i].tyre_wear;
            let r_temp = self.rivals[i].tyre_temp;
            let r_damage = self.rivals[i].damage;
            let r_pit_state = self.rivals[i].pit_state;
            let r_laps = self.rivals[i].laps_completed;
            let r_finished = self.rivals[i].finished;
            let r_tyre_mgmt = self.rivals[i].tyre_management;
            let r_skill = self.rivals[i].skill;
            let r_wet_skill = self.rivals[i].wet_skill;
            let r_aggr = self.rivals[i].aggression;
            let r_lat = self.rivals[i].lat;
            let r_speed = self.rivals[i].speed;
            let r_s = self.rivals[i].s;
            let r_planned = self.rivals[i].planned_pit_lap;
            let r_pit_done = self.rivals[i].pit_box_done;

            // --- Pit decisions ---
            let dry_mask = self.rivals[i].dry_mask;
            let props_ok = if race {
                if r_pit_state == PIT_OUT && !r_finished {
                    let wear_limit = 76.0 + (r_tyre_mgmt - 0.75) * 60.0;
                    let mandatory_due = self.race_started_dry
                        && r_compound.is_dry()
                        && dry_mask.count_ones() < 2
                        && r_laps >= r_planned;
                    let wear_due = r_wear > wear_limit && r_laps + 1 < total_laps;
                    let weather_due = (wetness > 0.40 && r_compound.is_dry())
                        || (wetness < 0.12 && r_compound.is_wet());
                    mandatory_due || wear_due || weather_due
                } else {
                    false
                }
            } else {
                false
            };
            let mut new_pit_state = r_pit_state;
            let mut new_pit_timer = self.rivals[i].pit_timer;
            let mut new_pit_done = r_pit_done;
            let mut do_pit_stop = false;
            if race {
                if r_pit_state == PIT_OUT && props_ok
                    && self.track.crossed(prev_s, self.track.signed_ds(prev_s, r_s), self.track.pit_entry_s)
                {
                    new_pit_state = PIT_IN_LANE;
                    new_pit_done = false;
                } else if r_pit_state == PIT_IN_LANE {
                    let ds = self.track.signed_ds(prev_s, r_s);
                    if !r_pit_done && self.track.crossed(prev_s, ds, self.track.pit_box_s) {
                        new_pit_state = PIT_IN_BOX;
                        new_pit_timer = 2.4 + if r_damage > 0.25 { 1.5 } else { 0.0 };
                    } else if r_pit_done && self.track.crossed(prev_s, ds, self.track.pit_exit_s) {
                        new_pit_state = PIT_OUT;
                        new_pit_done = false;
                    }
                } else if r_pit_state == PIT_IN_BOX {
                    new_pit_timer = (new_pit_timer - dt).max(0.0);
                    if new_pit_timer <= 0.0 {
                        do_pit_stop = true;
                        new_pit_state = PIT_IN_LANE;
                        new_pit_done = true;
                    }
                }
            }

            // --- Target speed ---
            let tmp_tyre = TyreState {
                compound: r_compound,
                wear: r_wear,
                temp: r_temp,
                core_temp: r_temp,
                graining: 0.0,
                blistering: 0.0,
                flat_spot: 0.0,
            };
            let grip = tmp_tyre.effective_grip(wetness, standing, env);
            let grip_mul = (grip / 1.05).clamp(0.45, 1.10);
            let wet_adj = if wetness > 0.15 {
                1.0 + (r_wet_skill - 0.78) * 0.35 * wetness
            } else {
                1.0
            };
            let mut target = ai_target_speed(&self.track, r_s, r_speed, r_skill * wet_adj) * grip_mul;
            target *= 1.0 - 0.12 * r_damage;
            if r_finished {
                target *= 0.72;
            }
            if new_pit_state != PIT_OUT || (r_pit_state == PIT_IN_LANE && new_pit_done) {
                target = target.min(PIT_SPEED_LIMIT_MS);
            }
            if !self.weather.auto_script || wetness > 0.1 {
                // wet track AI caution on standing water
                target *= 1.0 - 0.10 * standing;
            }
            match flag {
                FLAG_YELLOW => target *= 0.82,
                FLAG_VSC => target = target.min(vsc_target * 0.98),
                FLAG_SAFETY_CAR if sc_active && sc_laps > 0 => {
                    let gap_to_sc = wrap_pos(sc_s - r_s, total_len);
                    let bunch = sc_speed + ((gap_to_sc - 10.0) * 0.45).clamp(0.0, 11.0);
                    target = target.min(bunch.max(sc_speed * 0.8));
                }
                _ => {}
            }

            // --- Overtaking / traffic awareness ---
            let mut desired = self.track.racing_offset_at(r_s);
            if new_pit_state != PIT_OUT {
                desired = -(self.track.half_width - 1.5);
            }
            let mut speed_cap = f32::INFINITY;
            for j in 0..NUM_CARS {
                if j == car || !opp_active[j] {
                    continue;
                }
                let gap = wrap_pos(opp_s[j] - r_s, total_len);
                if gap > 0.0 && gap < 22.0 {
                    let opp_lat_j = opp_lat[j];
                    if (opp_lat_j - desired).abs() < 2.9 {
                        let side = if opp_lat_j <= 0.0 { 1.0 } else { -1.0 };
                        let pass_offset = 3.3 + r_aggr * 0.7;
                        desired = opp_lat_j + side * pass_offset;
                    }
                    if gap < 6.8 && (opp_lat_j - r_lat).abs() < 2.4 {
                        if flag == FLAG_GREEN && new_pit_state == PIT_OUT {
                            speed_cap = speed_cap.min(opp_speed[j] + 0.5 + r_aggr * 0.6);
                        } else {
                            speed_cap = speed_cap.min(opp_speed[j]);
                        }
                    }
                }
            }
            let desired_lat = clamp(desired, -max_lat, max_lat);
            if speed_cap.is_finite() {
                target = target.min(speed_cap);
            }
            if new_pit_state == PIT_IN_BOX {
                target = 0.0;
            }
            target = target.max(0.0);

            // --- Integrate speed ---
            let mut speed = r_speed;
            if new_pit_state == PIT_IN_BOX {
                speed = 0.0;
            } else if speed < target {
                let vmax = 86.0 * r_skill;
                let ratio = (speed / vmax).clamp(0.0, 1.0);
                let accel = 10.8 * r_skill * (1.0 - ratio * ratio).max(0.16) + 1.2;
                speed = (speed + accel * dt).min(target);
            } else if speed > target {
                let decel = if target < 1.0 { 35.0 } else { 23.0 * r_skill };
                speed = (speed - decel * dt).max(target);
            }

            // --- Lateral movement ---
            let rate = (2.4 + speed * 0.035).min(5.0);
            let dlat = clamp(desired_lat - r_lat, -rate * dt, rate * dt);
            let new_lat = r_lat + dlat;
            let lat_rate = if dt > 0.0 { dlat / dt } else { 0.0 };

            // --- Advance along spline ---
            let mut new_s = r_s;
            let mut new_laps = r_laps;
            let mut new_lap_running = self.rivals[i].lap_running;
            let mut new_lap_time = self.rivals[i].lap_time + if new_lap_running { dt } else { 0.0 };
            let mut new_distance = self.rivals[i].total_distance;
            let mut new_finished = r_finished;
            let mut new_finish_time = self.rivals[i].finish_time;
            let mut new_last_lap = self.rivals[i].last_lap;
            let mut new_best_lap = self.rivals[i].best_lap;
            if speed > 0.001 {
                let ds = speed * dt;
                new_s = wrap_pos(r_s + ds, total_len);
                new_distance += ds;
                if self.track.crossed(r_s, ds, 0.0) {
                    if !new_lap_running {
                        new_lap_running = true;
                        new_lap_time = 0.0;
                    } else {
                        new_laps += 1;
                        if new_lap_time > 0.0 {
                            new_last_lap = new_lap_time;
                            if new_best_lap <= 0.0 || new_lap_time < new_best_lap {
                                new_best_lap = new_lap_time;
                            }
                            if race && new_lap_running {
                                if self.fastest_lap_time <= 0.0 || new_lap_time < self.fastest_lap_time {
                                    self.fastest_lap_time = new_lap_time;
                                    self.fastest_lap_car = car as i32;
                                }
                            }
                        }
                        if race && total_laps > 0 && new_laps >= total_laps && !new_finished {
                            new_finished = true;
                            new_finish_time = self.race_time;
                        }
                        new_lap_time = 0.0;
                    }
                }
            }

            // --- Tyres and wear ---
            let travelled = speed * dt;
            let load = (1.0 - (r_tyre_mgmt - 0.78) * 0.9).clamp(0.75, 1.15)
                * (1.0 + 0.25 * r_aggr);
            let wear_add = r_compound.wear_per_m() * travelled * load * 1.05;
            let mut new_wear = (r_wear + wear_add).clamp(0.0, 100.0);
            let (lo, hi) = r_compound.temp_window();
            let target_temp = (lo + hi) * 0.5 - wetness * 14.0 + (speed / 90.0) * 6.0;
            let mut new_temp = r_temp + (target_temp - r_temp) * (1.0 - (-dt * 0.18).exp());
            new_temp = new_temp.clamp(20.0, 150.0);

            let mut new_compound = r_compound;
            let mut new_dry_mask = dry_mask;
            let mut new_pit_stops = self.rivals[i].pit_stops;
            let mut new_planned = r_planned;
            let mut new_damage = r_damage;
            if do_pit_stop {
                let next = {
                    let temp_r = Rival {
                        compound: r_compound,
                        dry_mask,
                        ..self.rivals[i]
                    };
                    // choose using current weather and dry mask
                    let w = wetness;
                    if w > 0.52 {
                        TyreCompound::FullWet
                    } else if w > 0.18 {
                        TyreCompound::Intermediate
                    } else if self.race_started_dry && dry_mask.count_ones() < 2 {
                        match r_compound {
                            TyreCompound::Soft => TyreCompound::Medium,
                            TyreCompound::Medium => TyreCompound::Hard,
                            _ => TyreCompound::Medium,
                        }
                    } else if temp_r.compound == TyreCompound::Medium {
                        TyreCompound::Hard
                    } else {
                        TyreCompound::Medium
                    }
                };
                new_compound = next;
                new_wear = 0.0;
                new_temp = next.cold_temp().max(45.0);
                new_pit_stops += 1;
                if next.is_dry() {
                    new_dry_mask |= 1 << (next as u8);
                }
                new_damage = (r_damage * 0.4).max(0.0);
                if next.is_dry() {
                    new_dry_mask |= 1 << (r_compound as u8);
                }
                new_planned = (new_laps + (total_laps / 3).max(3)).min(total_laps.saturating_sub(1).max(1));
                new_pit_done = true;
            }

            // --- Commit rival state ---
            let r = &mut self.rivals[i];
            r.pit_state = new_pit_state;
            r.pit_timer = new_pit_timer;
            r.pit_box_done = new_pit_done;
            r.speed = speed;
            r.lat = new_lat;
            r.target_lat = desired_lat;
            r.s = new_s;
            r.prev_s = prev_s;
            r.laps_completed = new_laps;
            r.lap_running = new_lap_running;
            r.lap_time = new_lap_time;
            r.total_distance = new_distance;
            r.finished = new_finished;
            r.finish_time = new_finish_time;
            r.last_lap = new_last_lap;
            r.best_lap = new_best_lap;
            r.tyre_wear = new_wear;
            r.tyre_temp = new_temp;
            r.compound = new_compound;
            r.dry_mask = new_dry_mask;
            r.pit_stops = new_pit_stops;
            r.planned_pit_lap = new_planned;
            r.damage = new_damage;
            let (_, tangent, _, _, _) = self.track.point_at(new_s);
            r.pos = self.track.point_on_track(new_s, new_lat);
            let tangent_heading = tangent.y.atan2(tangent.x);
            let drift = (lat_rate / speed.max(6.0)).atan();
            r.heading = wrap_angle(tangent_heading + drift);
        }
    }

    // ------------------------------------------------------------------
    // Standings and timing tower
    // ------------------------------------------------------------------
    fn update_standings(&mut self) {
        // Refresh per-car display fields first.
        self.compound_car[0] = self.player.tyre.compound;
        self.wear_car[0] = self.player.tyre.wear;
        self.temp_car[0] = self.player.tyre.temp;
        self.pit_state_car[0] = self.player_pit_state;
        self.damage_car[0] = self.player.damage.total_severity().min(2.0);
        self.retired_car[0] = self.retired;
        self.total_distance_car[0] = self.player_distance;
        self.finish_time_car[0] = self.player_finish_time;
        self.finished_car[0] = self.player_finished;
        self.drs_car[0] = self.player.drs_state as u8;
        let m = if self.session == SESSION_TIME_TRIAL { 0 } else { 1 };
        self.last_lap_car[0] = self.last_lap[m];
        self.best_lap_car[0] = if self.session == SESSION_QUALIFYING {
            let q = self.quali_entries[0].best_time;
            if q > 0.0 {
                q
            } else {
                self.best_lap[m]
            }
        } else {
            self.best_lap[m]
        };
        for i in 0..AI_CARS {
            let car = i + 1;
            let r = &self.rivals[i];
            self.compound_car[car] = r.compound;
            self.wear_car[car] = r.tyre_wear;
            self.temp_car[car] = r.tyre_temp;
            self.pit_state_car[car] = r.pit_state;
            self.damage_car[car] = r.damage;
            self.retired_car[car] = r.retired;
            self.total_distance_car[car] = r.total_distance;
            self.finish_time_car[car] = r.finish_time;
            self.finished_car[car] = r.finished;
            self.drs_car[car] = r.drs;
            self.last_lap_car[car] = r.last_lap;
            self.best_lap_car[car] = if self.session == SESSION_QUALIFYING {
                let q = self.quali_entries[car].best_time;
                if q > 0.0 {
                    q
                } else {
                    r.best_lap
                }
            } else {
                r.best_lap
            };
        }

        if self.session == SESSION_TIME_TRIAL {
            self.player_position = 1;
            self.gap_ahead = 0.0;
            for c in 0..NUM_CARS {
                self.positions[c] = if c == 0 { 1 } else { 0 };
                self.gap_leader[c] = 0.0;
                self.gap_ahead_car[c] = 0.0;
            }
            for r in self.rivals.iter_mut() {
                r.position = 0;
            }
            self.total_distance_car[0] = self.player_distance;
            return;
        }

        #[derive(Clone, Copy)]
        struct Entry {
            car: usize,
            dist: f32,
            best_time: f32,
            finished: bool,
            retired: bool,
            finish_time: f32,
            speed: f32,
        }
        let mut entries = [Entry {
            car: 0,
            dist: 0.0,
            best_time: 0.0,
            finished: false,
            retired: false,
            finish_time: 0.0,
            speed: 1.0,
        }; NUM_CARS];
        let mut count = 0usize;
        for c in 0..NUM_CARS {
            let active = c == 0 || self.rivals[c - 1].active;
            if !active {
                self.positions[c] = 0;
                continue;
            }
            let best_time = self.best_lap_car[c];
            let dist = self.total_distance_car[c];
            let finished = self.finished_car[c];
            let retired = self.retired_car[c];
            let mut finish_time = self.finish_time_car[c];
            if retired && finish_time <= 0.0 {
                finish_time = 1.0e6;
            }
            let speed = if c == 0 {
                self.player.speed()
            } else {
                self.rivals[c - 1].speed
            };
            entries[count] = Entry {
                car: c,
                dist,
                best_time,
                finished: finished || retired,
                retired,
                finish_time,
                speed,
            };
            count += 1;
        }

        let is_race = self.session == SESSION_GRAND_PRIX;
        entries[..count].sort_unstable_by(|a, b| {
            if is_race {
                if a.finished && b.finished {
                    a.finish_time.total_cmp(&b.finish_time)
                } else if a.finished != b.finished {
                    if a.finished {
                        std::cmp::Ordering::Greater
                    } else {
                        std::cmp::Ordering::Less
                    }
                } else {
                    b.dist.total_cmp(&a.dist).then(a.car.cmp(&b.car))
                }
            } else {
                let ta = if a.best_time > 0.0 { a.best_time } else { 1.0e9 };
                let tb = if b.best_time > 0.0 { b.best_time } else { 1.0e9 };
                ta.total_cmp(&tb).then(a.car.cmp(&b.car))
            }
        });

        let leader_dist = entries[0].dist;
        let leader_time = entries[0].best_time;
        let leader_finish = entries[0].finish_time;
        let leader_finished = entries[0].finished;
        for rank in 0..count {
            let e = entries[rank];
            let pos = (rank + 1) as u32;
            self.positions[e.car] = pos;
            if is_race {
                let gap_leader = if e.car == 0 && self.player_finished {
                    (self.player_finish_time - leader_finish).max(0.0)
                } else if e.finished && leader_finished {
                    (e.finish_time - leader_finish).max(0.0)
                } else {
                    (leader_dist - e.dist).max(0.0) / e.speed.max(18.0)
                };
                self.gap_leader[e.car] = gap_leader;
                if rank > 0 {
                    let prev = entries[rank - 1];
                    let gap = if e.finished && prev.finished {
                        (e.finish_time - prev.finish_time).max(0.0)
                    } else {
                        (prev.dist - e.dist).max(0.0) / e.speed.max(18.0)
                    };
                    self.gap_ahead_car[e.car] = gap;
                } else {
                    self.gap_ahead_car[e.car] = 0.0;
                }
            } else {
                let gl = if e.best_time > 0.0 && leader_time > 0.0 {
                    (e.best_time - leader_time).max(0.0)
                } else {
                    0.0
                };
                self.gap_leader[e.car] = gl;
                if rank > 0 {
                    let prev = entries[rank - 1];
                    let gap = if e.best_time > 0.0 && prev.best_time > 0.0 {
                        (e.best_time - prev.best_time).max(0.0)
                    } else {
                        0.0
                    };
                    self.gap_ahead_car[e.car] = gap;
                } else {
                    self.gap_ahead_car[e.car] = 0.0;
                }
            }
        }
        self.player_position = self.positions[0].max(1);
        self.gap_ahead = self.gap_ahead_car[0];
        for i in 0..AI_CARS {
            self.rivals[i].position = self.positions[i + 1];
        }
    }

    // ------------------------------------------------------------------
    // Snapshot
    // ------------------------------------------------------------------
    pub fn fill_snapshot(&self, out: &mut [f32; SNAPSHOT_LEN]) {
        for v in out.iter_mut() {
            *v = 0.0;
        }
        let p = &self.player;
        let mode_idx = if self.session == SESSION_TIME_TRIAL { 0 } else { 1 };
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
        out[SNAP_TOTAL_LAPS] = if self.session == SESSION_GRAND_PRIX {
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
        out[SNAP_TOTAL_CARS] = if self.session == SESSION_TIME_TRIAL {
            1.0
        } else {
            NUM_CARS as f32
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
        out[SNAP_ERS_DEPLOYED_PCT] = (p.ers_deployed_mj / 4.0 * 100.0).clamp(0.0, 100.0);
        out[SNAP_SESSION_MODE] = self.session as f32;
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
        out[SNAP_ELEVATION] = self.track.world_height(p.s, p.lat);
        out[SNAP_BANKING] = self.track.banking_at(p.s);
        out[SNAP_TYRE_CORE_TEMP] = p.tyre.core_temp;
        out[SNAP_TYRE_GRAINING] = p.tyre.graining;
        out[SNAP_TYRE_BLISTERING] = p.tyre.blistering;
        out[SNAP_FLAT_SPOT] = p.tyre.flat_spot;
        out[SNAP_WEATHER_RAIN] = self.weather.rain;
        out[SNAP_TRACK_WETNESS] = self.weather.wetness;
        out[SNAP_STANDING_WATER] = self.weather.standing_water;
        out[SNAP_RUBBER] = self.weather.rubber;
        out[SNAP_FLAG_STATE] = self.flag_state as f32;
        out[SNAP_FLAG_TIMER] = self.flag_timer;
        out[SNAP_VSC_TARGET] = self.vsc_target_speed * 3.6;
        out[SNAP_SC_ACTIVE] = if self.safety_car.active { 1.0 } else { 0.0 };
        out[SNAP_SC_S] = self.safety_car.s;
        out[SNAP_SC_LAT] = self.safety_car.lat;
        out[SNAP_PIT_STATE] = self.player_pit_state as f32;
        out[SNAP_PIT_TIMER] = self.pit_timer;
        out[SNAP_PIT_LIMITER] = if p.pit_limiter { 1.0 } else { 0.0 };
        out[SNAP_PIT_NEXT_COMPOUND] = self.pit_next_compound as u8 as f32;
        out[SNAP_PIT_WING_REPAIR] = if self.pit_wing_repair { 1.0 } else { 0.0 };
        out[SNAP_PIT_SPEED] = p.speed_kmh();
        out[SNAP_WING_LEFT] = p.damage.front_wing_left;
        out[SNAP_WING_RIGHT] = p.damage.front_wing_right;
        out[SNAP_WING_MAIN] = p.damage.front_wing_main;
        out[SNAP_FLOOR_DAMAGE] = p.damage.floor;
        out[SNAP_SUSPENSION_KNOCK] = p.damage.suspension_knock;
        out[SNAP_GEARBOX_WEAR] = p.damage.gearbox_wear;
        out[SNAP_PU_WEAR] = p.damage.pu_wear;
        out[SNAP_RETIRED] = if self.retired { 1.0 } else { 0.0 };
        out[SNAP_PENALTY_TIME] = self.penalty_time;
        out[SNAP_TRACK_LIMITS] = self.track_limit_warnings as f32;
        out[SNAP_JUMP_START] = if self.jump_start { 1.0 } else { 0.0 };
        out[SNAP_CALLOUT_ID] = self.callout_id as f32;
        out[SNAP_CALLOUT_TIMER] = self.callout_timer;
        out[SNAP_QUALI_SEGMENT] = self.quali_segment as f32;
        out[SNAP_QUALI_TIME] = self.session_time_left;
        out[SNAP_QUALI_ACTIVE] = self.quali_active_count() as f32;
        out[SNAP_BEST_S1] = self.best_sectors[mode_idx][0];
        out[SNAP_BEST_S2] = self.best_sectors[mode_idx][1];
        out[SNAP_BEST_S3] = self.best_sectors[mode_idx][2];
        out[SNAP_SECTOR_STATUS] = self.sector_status as f32;
        out[SNAP_DISTANCE_MODE] = self.distance_mode as f32;
        out[SNAP_CIRCUIT_ID] = self.circuit_id as f32;
        out[SNAP_PIT_STOPS] = self.pit_stops as f32;
        out[SNAP_COMPOUND_MASK] = self.dry_compounds_used as f32;
        out[SNAP_MANDATORY_OK] = if self.mandatory_rule_ok { 1.0 } else { 0.0 };
        out[SNAP_SC_LAPS] = self.safety_car.laps_remaining as f32;
        out[SNAP_TYRE_OPTIMAL] = p.tyre.optimal_temp();
        out[SNAP_WEATHER_PHASE] = self.weather.phase as f32;
        out[SNAP_PIT_REQUESTED] = if self.pit_requested { 1.0 } else { 0.0 };
        out[SNAP_SESSION_TIME] = self.session_time;
        out[SNAP_PLAYER_FINISH_TIME] = self.player_finish_time;

        for car in 0..NUM_CARS {
            let base = SNAPSHOT_HEADER + car * CAR_STRIDE;
            let (active, x, y, heading, speed_kmh, lap, finished, team, bank, compound, wear, temp, gap_leader, gap_ahead, last_lap, best_lap, pit_state, damage, drs, retired, elev, finish_time) =
                if car == 0 {
                    let r = &self.player;
                    (
                        1.0f32,
                        r.pos.x,
                        r.pos.y,
                        r.heading,
                        r.speed_kmh(),
                        self.current_lap as f32,
                        if self.player_finished { 1.0 } else { 0.0 },
                        0.0f32,
                        TEAMS[0].engine_bank as f32,
                        r.tyre.compound as u8 as f32,
                        r.tyre.wear,
                        r.tyre.temp,
                        self.gap_leader[0],
                        self.gap_ahead_car[0],
                        self.last_lap_car[0],
                        self.best_lap_car[0],
                        self.player_pit_state as f32,
                        r.damage.total_severity().min(2.0),
                        r.drs_state as u8 as f32,
                        if self.retired { 1.0 } else { 0.0 },
                        self.track.world_height(r.s, r.lat),
                        self.player_finish_time,
                    )
                } else {
                    let ri = car - 1;
                    let r = &self.rivals[ri];
                    let d = &DRIVERS[car];
                    let team = d.team as usize;
                    let lap_num = if self.session == SESSION_GRAND_PRIX {
                        (r.laps_completed + 1).min(self.total_laps.max(1)) as f32
                    } else if self.session == SESSION_TIME_TRIAL {
                        0.0
                    } else {
                        (r.laps_completed + 1) as f32
                    };
                    (
                        if r.active { 1.0 } else { 0.0 },
                        r.pos.x,
                        r.pos.y,
                        r.heading,
                        r.speed * 3.6,
                        lap_num,
                        if r.finished { 1.0 } else { 0.0 },
                        d.team as f32,
                        TEAMS[team].engine_bank as f32,
                        r.compound as u8 as f32,
                        r.tyre_wear,
                        r.tyre_temp,
                        self.gap_leader[car],
                        self.gap_ahead_car[car],
                        r.last_lap,
                        r.best_lap,
                        r.pit_state as f32,
                        r.damage,
                        r.drs as f32,
                        if r.retired { 1.0 } else { 0.0 },
                        self.track.world_height(r.s, r.lat),
                        r.finish_time,
                    )
                };
            let pos = self.positions[car] as f32;
            out[base + CAR_ACTIVE] = active;
            out[base + CAR_X] = x;
            out[base + CAR_Y] = y;
            out[base + CAR_HEADING] = heading;
            out[base + CAR_SPEED_KMH] = speed_kmh;
            out[base + CAR_LAP] = lap;
            out[base + CAR_POSITION] = pos;
            out[base + CAR_FINISHED] = finished;
            out[base + CAR_TEAM] = team;
            out[base + CAR_ENGINE_BANK] = bank;
            out[base + CAR_COMPOUND] = compound;
            out[base + CAR_TYRE_WEAR] = wear;
            out[base + CAR_TYRE_TEMP] = temp;
            out[base + CAR_GAP_LEADER] = gap_leader;
            out[base + CAR_GAP_AHEAD] = gap_ahead;
            out[base + CAR_LAST_LAP] = last_lap;
            out[base + CAR_BEST_LAP] = best_lap;
            out[base + CAR_PIT_STATE] = pit_state;
            out[base + CAR_DAMAGE] = damage;
            out[base + CAR_DRS_STATE] = drs;
            out[base + CAR_RETIRED] = retired;
            out[base + CAR_ELEVATION] = elev;
            out[base + CAR_IS_PLAYER] = if car == 0 { 1.0 } else { 0.0 };
            out[base + CAR_FINISH_TIME] = finish_time;
        }

        out[EXTRA_BASE + EXTRA_SC_X] = self.safety_car.pos.x;
        out[EXTRA_BASE + EXTRA_SC_Y] = self.safety_car.pos.y;
        out[EXTRA_BASE + EXTRA_SC_HEADING] = self.safety_car.heading;
        out[EXTRA_BASE + EXTRA_SC_SPEED] = self.safety_car.speed * 3.6;
        out[EXTRA_BASE + EXTRA_SC_ACTIVE] = if self.safety_car.active { 1.0 } else { 0.0 };
        out[EXTRA_BASE + EXTRA_GHOST_X] = self.ghost.x;
        out[EXTRA_BASE + EXTRA_GHOST_Y] = self.ghost.y;
        out[EXTRA_BASE + EXTRA_GHOST_HEADING] = self.ghost.heading;
        out[EXTRA_BASE + EXTRA_GHOST_ACTIVE] = if self.ghost.active { 1.0 } else { 0.0 };
        out[EXTRA_BASE + EXTRA_GHOST_VALID] = if self.ghost.best_time > 0.0 { 1.0 } else { 0.0 };
    }

    /// Human-readable setup ranges / current values helper used by tests & JNI.
    pub fn setup(&self) -> &Setup {
        &self.setup
    }
}

fn grid_lat(slot: usize) -> f32 {
    if slot % 2 == 0 {
        -2.0
    } else {
        2.0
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

#[allow(dead_code)]
const _SNAP_SAMPLES: usize = NUM_SAMPLES;
#[allow(dead_code)]
const _DRS_DRAG_FACTOR: f32 = DRS_DRAG_FACTOR;
#[allow(dead_code)]
const _TYRE_COUNT: usize = TYRE_COMPOUND_COUNT;

#[cfg(test)]
mod tests {
    use super::*;
    use crate::vehicle::{TyreState, FIXED_DT};

    fn racing_game(session: u8, circuit: u8) -> Game {
        let mut g = Game::new();
        g.start_weekend(session, circuit, DISTANCE_5_LAPS);
        if g.phase == PHASE_GRID {
            g.phase = PHASE_RACING;
            g.race_time = 0.0;
            g.lap_running = false;
        }
        g
    }

    #[test]
    fn snapshot_layout_matches_contract() {
        assert_eq!(SNAPSHOT_LEN, 618);
        assert_eq!(SNAPSHOT_HEADER, 128);
        assert_eq!(NUM_CARS, 20);
        assert_eq!(CAR_STRIDE, 24);
        let g = Game::new();
        let mut out = [0.0f32; SNAPSHOT_LEN];
        g.fill_snapshot(&mut out);
        assert!(out.iter().all(|v| v.is_finite()));
        assert_eq!(out[SNAP_CIRCUIT_ID] as u8, 0);
    }

    #[test]
    fn qualifying_eliminates_five_per_segment_until_ten_remain() {
        let mut g = Game::new();
        g.start_weekend(SESSION_QUALIFYING, 0, DISTANCE_5_LAPS);
        assert_eq!(g.session, SESSION_QUALIFYING);
        assert_eq!(g.phase, PHASE_RACING);
        assert_eq!(g.quali_segment, 1);

        // Player sets a competitive banker lap in each segment.
        for (seg, mult) in [(1u8, 0.95f32), (2, 0.90), (3, 0.86)] {
            assert_eq!(g.quali_segment, seg);
            let base = g.base_lap_time();
            g.lap_running = true;
            g.lap_valid = true;
            g.sector_times = [base * mult * 0.32, 0.0, 0.0];
            g.lap_time = base * mult;
            g.complete_lap();
            assert!(g.quali_entries[0].best_time > 0.0);
            let before = g.quali_active_count();
            assert_eq!(before, match seg { 1 => 20, 2 => 15, _ => 10 });
            g.end_qualifying_segment();
            if seg == 1 {
                assert_eq!(g.quali_segment, 2);
                assert_eq!(g.quali_active_count(), 15);
                let eliminated = g.quali_entries.iter().filter(|e| e.eliminated).count();
                assert_eq!(eliminated, 5);
                assert!(g.quali_entries[0].active);
            } else if seg == 2 {
                assert_eq!(g.quali_segment, 3);
                assert_eq!(g.quali_active_count(), 10);
                let eliminated = g.quali_entries.iter().filter(|e| e.eliminated).count();
                assert_eq!(eliminated, 10);
                assert!(g.quali_entries[0].active);
            } else {
                assert_eq!(g.quali_segment, 0);
                assert_eq!(g.phase, PHASE_FINISHED);
                assert!(g.grid_from_quali);
                // Pole is the fastest of the 10 shootout cars.
                assert!(g.quali_entries[g.grid_order[0] as usize].best_time > 0.0);
                // Grid contains all 20 unique cars.
                let mut seen = [false; NUM_CARS];
                for c in g.grid_order.iter() {
                    seen[*c as usize] = true;
                }
                assert!(seen.iter().all(|&s| s));
            }
        }
    }

    #[test]
    fn pit_stop_changes_tyres_repairs_wing_and_counts_stop() {
        let mut g = racing_game(SESSION_GRAND_PRIX, 0);
        g.total_laps = 5;
        g.pit_requested = true;
        g.pit_wing_repair = true;
        g.pit_next_compound = TyreCompound::Hard;
        g.player.damage.front_wing_left = 0.8;
        g.player.damage.front_wing_main = 0.5;

        // Cross pit entry.
        g.player.prev_s = g.track.pit_entry_s - 1.0;
        g.player.s = g.track.pit_entry_s + 1.0;
        g.update_pit_stop(FIXED_DT);
        assert_eq!(g.player_pit_state, PIT_IN_LANE);
        assert!(!g.pit_requested);

        // Cross pit box, freeze stop timer.
        g.player.prev_s = g.track.pit_box_s - 1.0;
        g.player.s = g.track.pit_box_s + 1.0;
        g.update_pit_stop(FIXED_DT);
        assert_eq!(g.player_pit_state, PIT_IN_BOX);
        assert!(g.pit_timer > 2.0);

        // Wait out the stop; tyres and wing serviced on completion.
        for _ in 0..300 {
            g.update_pit_stop(FIXED_DT);
            if g.pit_box_done {
                break;
            }
        }
        assert!(g.pit_box_done);
        assert_eq!(g.player_pit_state, PIT_IN_LANE);
        assert_eq!(g.player.tyre.compound, TyreCompound::Hard);
        assert_eq!(g.pit_stops, 1);
        assert!((g.player.damage.front_wing_left).abs() < 1e-6);
        assert!((g.player.damage.front_wing_main).abs() < 1e-6);

        // Cross pit exit back onto track.
        g.player.prev_s = g.track.pit_exit_s - 1.0;
        g.player.s = g.track.pit_exit_s + 1.0;
        g.update_pit_stop(FIXED_DT);
        assert_eq!(g.player_pit_state, PIT_OUT);
    }

    #[test]
    fn pit_limiter_holds_car_at_80_kmh() {
        use crate::vehicle::{Inputs, VehicleSim};
        let track = Track::with_circuit(0);
        let mut car = VehicleSim::new(TyreCompound::Medium);
        car.reset_at(&track, track.total_len - 20.0, 0.0);
        car.pit_limiter = true;
        for _ in 0..600 {
            car.step(
                &track,
                Inputs { throttle: 1.0, brake: 0.0, steer: 0.0 },
                FIXED_DT,
                false,
                false,
                None,
            );
        }
        assert!(car.speed_kmh() <= 80.5, "limiter speed {}", car.speed_kmh());
        assert!(car.speed_kmh() > 60.0);
    }

    #[test]
    fn mandatory_two_dry_compounds_rule_and_penalty() {
        let g = Game::new();
        let mut out = [0.0f32; SNAPSHOT_LEN];
        g.fill_snapshot(&mut out);

        // Only one dry compound used -> 30s penalty and rule not satisfied.
        let mut one = racing_game(SESSION_GRAND_PRIX, 0);
        one.race_started_dry = true;
        one.dry_compounds_used = 1 << (TyreCompound::Medium as u8);
        one.finish_session();
        assert!(!one.mandatory_rule_ok);
        assert!((one.penalty_time - 30.0).abs() < 1e-4);

        // Two dry compounds used -> no penalty.
        let mut two = racing_game(SESSION_GRAND_PRIX, 0);
        two.race_started_dry = true;
        two.dry_compounds_used = (1 << (TyreCompound::Medium as u8)) | (1 << (TyreCompound::Hard as u8));
        two.finish_session();
        assert!(two.mandatory_rule_ok);
        assert!(two.penalty_time.abs() < 1e-4);

        // Wet race -> rule is waived.
        let mut wet = racing_game(SESSION_GRAND_PRIX, 3);
        wet.race_started_dry = false;
        wet.dry_compounds_used = 0;
        wet.finish_session();
        assert!(wet.mandatory_rule_ok);
        assert!(wet.penalty_time.abs() < 1e-4);
    }

    #[test]
    fn weather_grip_scaling_prefers_right_tyre_in_rain() {
        let soft_dry = TyreState::new(TyreCompound::Soft, true);
        let soft_wet = TyreState::new(TyreCompound::Soft, true);
        let inter_wet = TyreState::new(TyreCompound::Intermediate, true);
        let full_wet = TyreState::new(TyreCompound::FullWet, true);

        let dry_grip = soft_dry.effective_grip(0.0, 0.0, 1.0);
        let soft_in_rain = soft_wet.effective_grip(0.65, 0.35, 1.0);
        let inter_in_rain = inter_wet.effective_grip(0.65, 0.35, 1.0);
        let full_in_rain = full_wet.effective_grip(0.65, 0.35, 1.0);
        assert!(dry_grip > soft_in_rain * 1.3);
        assert!(inter_in_rain > soft_in_rain);
        assert!(full_in_rain > soft_in_rain);
        assert!(full_wet.effective_grip(0.95, 0.8, 1.0) > soft_wet.effective_grip(0.95, 0.8, 1.0));

        // Rainfall ramps wetness and standing water over time.
        let mut g = racing_game(SESSION_GRAND_PRIX, 3);
        g.set_weather_rain(0.9);
        let before = g.weather.wetness;
        for _ in 0..600 {
            g.step_fixed();
        }
        assert!(g.weather.wetness > before + 0.2);
        assert!(g.weather.standing_water > 0.0);
        assert!(g.weather.phase == WEATHER_HEAVY_RAIN || g.weather.wetness > 0.5);
    }

    #[test]
    fn barrier_impact_causes_component_damage_and_loses_downforce() {
        use crate::vehicle::{Inputs, VehicleSim};
        let track = Track::with_circuit(0);
        let (center, _tangent, normal, _, _) = track.point_at(150.0);
        let mut car = VehicleSim::new(TyreCompound::Medium);
        car.pos = center.add(normal.scale(track.barrier_lat() - 0.35));
        car.heading = normal.y.atan2(normal.x);
        car.vx = 55.0;
        car.vy = 0.0;
        car.s = 150.0;
        car.prev_s = 150.0;
        let (_, _, _, _, idx) = track.point_at(150.0);
        car.track_idx = idx;
        let baseline_df = car.damage.downforce_mul();
        car.step(
            &track,
            Inputs { throttle: 0.2, brake: 0.0, steer: 0.0 },
            FIXED_DT,
            false,
            false,
            None,
        );
        assert!(car.collision, "car should have hit the barrier");
        assert!(car.damage.front_wing_right > 0.0 || car.damage.front_wing_left > 0.0);
        assert!(car.damage.front_wing_main > 0.0);
        assert!(car.damage.floor > 0.0);
        assert!(car.damage.downforce_mul() < baseline_df);
        assert!(car.damage.drag_mul() > 1.0);
        assert!(car.speed() < 55.0);
    }

    #[test]
    fn flags_cycle_yellow_vsc_safety_car_back_to_green() {
        let mut g = racing_game(SESSION_GRAND_PRIX, 0);
        g.total_laps = 5;

        g.trigger_flag(FLAG_YELLOW, 0.15);
        assert_eq!(g.flag_state, FLAG_YELLOW);
        assert_eq!(g.callout_id, CALLOUT_YELLOW);
        for _ in 0..20 {
            g.step_fixed();
        }
        assert_eq!(g.flag_state, FLAG_GREEN);
        assert_eq!(g.callout_id, CALLOUT_GREEN);

        g.trigger_flag(FLAG_VSC, 0.15);
        assert_eq!(g.flag_state, FLAG_VSC);
        assert_eq!(g.callout_id, CALLOUT_VSC);
        assert!(g.vsc_target_speed > 10.0);
        for _ in 0..20 {
            g.step_fixed();
        }
        assert_eq!(g.flag_state, FLAG_GREEN);

        g.trigger_flag(FLAG_SAFETY_CAR, 0.5);
        assert_eq!(g.flag_state, FLAG_SAFETY_CAR);
        assert!(g.safety_car.active);
        assert!(g.safety_car.laps_remaining >= 1);
        assert!(g.safety_car.speed > 20.0);
        for _ in 0..60 {
            g.step_fixed();
        }
        assert_eq!(g.flag_state, FLAG_GREEN);
        assert!(!g.safety_car.active);
    }

    #[test]
    fn track_limits_three_warnings_add_five_second_penalty() {
        let mut g = racing_game(SESSION_GRAND_PRIX, 0);
        g.total_laps = 5;
        // Place the player outside the kerbs with forward speed via set fields.
        g.player.vx = 25.0;
        g.player.vy = 0.0;
        g.player.lat = g.track.half_width + g.track.kerb_width + 1.4;
        g.off_track_prev = false;
        g.update_track_limits();
        g.off_track_prev = false;
        g.update_track_limits();
        g.off_track_prev = false;
        g.update_track_limits();
        assert!((g.penalty_time - 5.0).abs() < 1e-4);
        assert!(!g.lap_valid);
        assert!(g.corner_cut_penalty);
    }

    #[test]
    fn ten_thousand_ticks_stay_finite_for_full_grid_and_weather() {
        let mut g = racing_game(SESSION_GRAND_PRIX, CIRCUIT_HARBOR);
        g.total_laps = 5;
        g.set_weather_rain(0.85);
        g.set_inputs(0.0, 0.7, 0.0);
        let mut snap = [0.0f32; SNAPSHOT_LEN];
        for tick in 0..10_000u32 {
            if tick == 1500 {
                g.trigger_flag(FLAG_YELLOW, 4.0);
            } else if tick == 3000 {
                g.trigger_flag(FLAG_VSC, 4.0);
            } else if tick == 4500 {
                g.trigger_flag(FLAG_SAFETY_CAR, 4.0);
            } else if tick == 6000 {
                g.set_weather_rain(0.0);
            } else if tick == 7500 {
                g.toggle_pit_limiter();
            }
            g.step_fixed();
            if tick % 1000 == 0 {
                g.fill_snapshot(&mut snap);
                assert!(
                    snap.iter().all(|v| v.is_finite()),
                    "non-finite snapshot at tick {tick}"
                );
            }
        }
        g.fill_snapshot(&mut snap);
        assert!(snap.iter().all(|v| v.is_finite()));
        assert!(g.player.pos.x.is_finite() && g.player.pos.y.is_finite());
        assert!(g.weather.wetness >= 0.0 && g.weather.wetness <= 1.0);
        for r in g.rivals.iter() {
            assert!(r.pos.x.is_finite() && r.pos.y.is_finite());
            assert!(r.speed.is_finite() && r.tyre_wear.is_finite());
            assert!(r.s.is_finite() && r.lat.is_finite());
        }
        // Timing tower still ranks every active car.
        for c in 0..NUM_CARS {
            assert!(g.positions[c] >= 1 && g.positions[c] <= NUM_CARS as u32);
        }
    }

    #[test]
    fn time_trial_records_ghost_and_sessions_use_all_circuits() {
        for cid in 0..6u8 {
            let mut g = Game::new();
            g.start_weekend(SESSION_TIME_TRIAL, cid, DISTANCE_5_LAPS);
            assert_eq!(g.track.circuit_id, cid);
            let geom = g.track.geometry_flat();
            assert_eq!(geom[15] as u8, cid);
            assert!(geom.iter().all(|v| v.is_finite()));
        }
        let mut g = racing_game(SESSION_TIME_TRIAL, 0);
        let base = g.base_lap_time();
        g.lap_running = true;
        g.lap_valid = true;
        g.lap_time = base * 0.95;
        g.sector_times = [base * 0.30, 0.0, 0.0];
        g.ghost.recording.push(GhostFrame { t: 0.0, s: g.player.s, lat: 0.0 });
        g.ghost.recording.push(GhostFrame { t: g.lap_time, s: g.player.s, lat: 0.0 });
        g.complete_lap();
        assert!(g.ghost.best_time > 0.0);
        assert!(!g.ghost.best_frames.is_empty());
        let mut snap = [0.0f32; SNAPSHOT_LEN];
        g.fill_snapshot(&mut snap);
        assert_eq!(snap[EXTRA_BASE + EXTRA_GHOST_VALID], 1.0);
    }
}
