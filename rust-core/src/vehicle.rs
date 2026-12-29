//! Open-wheel vehicle simulation: slip-angle handling, 8-speed gearbox, ERS,
//! 5 tyre compounds, car setup, damage, wet weather and downforce.
//! Pure Rust, fixed timestep, zero dependencies.

use crate::math::{clamp, smoothstep, wrap_angle, Vec2};
use crate::track::{Surface, Track};

pub const FIXED_DT: f32 = 1.0 / 60.0;
pub const MAX_FRAME_DT: f32 = 0.05;
pub const MAX_SUBSTEPS: u32 = 4;
pub const PIT_SPEED_LIMIT_MS: f32 = 80.0 / 3.6;

pub const ERS_CAPACITY_MJ: f32 = 4.0;
pub const ERS_LAP_LIMIT_MJ: f32 = 4.0;

pub const MASS: f32 = 798.0;
pub const G: f32 = 9.81;
pub const LF: f32 = 1.6;
pub const LR: f32 = 2.0;
pub const WHEELBASE: f32 = LF + LR;
pub const IZ: f32 = 1150.0;
pub const WHEEL_RADIUS: f32 = 0.36;
pub const FINAL_DRIVE: f32 = 5.2;
pub const GEAR_RATIOS: [f32; 8] = [3.2, 2.55, 2.10, 1.78, 1.50, 1.28, 1.10, 0.92];
pub const MAX_RPM: f32 = 15000.0;
pub const IDLE_RPM: f32 = 4000.0;
pub const DOWNFORCE_K: f32 = 1.5; // N / (m/s)^2
pub const DRAG_K: f32 = 1.10; // N / (m/s)^2
pub const DRS_DRAG_FACTOR: f32 = 0.80;
pub const BASE_MU: f32 = 1.62;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum ErsMode {
    None = 0,
    Medium = 1,
    Hotlap = 2,
    Overtake = 3,
}

impl ErsMode {
    pub fn cycle(self) -> Self {
        match self {
            ErsMode::None => ErsMode::Medium,
            ErsMode::Medium => ErsMode::Hotlap,
            ErsMode::Hotlap => ErsMode::Overtake,
            ErsMode::Overtake => ErsMode::None,
        }
    }

    pub fn deploy_power_w(self) -> f32 {
        match self {
            ErsMode::None => 0.0,
            ErsMode::Medium => 90_000.0,
            ErsMode::Hotlap => 170_000.0,
            ErsMode::Overtake => 230_000.0,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum DrsState {
    Off = 0,
    Available = 1,
    Active = 2,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum TyreCompound {
    Soft = 0,
    Medium = 1,
    Hard = 2,
    Intermediate = 3,
    FullWet = 4,
}

pub const TYRE_COMPOUND_COUNT: usize = 5;

impl TyreCompound {
    pub fn cycle_dry(self) -> Self {
        match self {
            TyreCompound::Soft => TyreCompound::Medium,
            TyreCompound::Medium => TyreCompound::Hard,
            TyreCompound::Hard => TyreCompound::Soft,
            TyreCompound::Intermediate => TyreCompound::Soft,
            TyreCompound::FullWet => TyreCompound::Soft,
        }
    }

    pub fn cycle_all(self) -> Self {
        match self {
            TyreCompound::Soft => TyreCompound::Medium,
            TyreCompound::Medium => TyreCompound::Hard,
            TyreCompound::Hard => TyreCompound::Intermediate,
            TyreCompound::Intermediate => TyreCompound::FullWet,
            TyreCompound::FullWet => TyreCompound::Soft,
        }
    }

    pub fn from_index(i: i32) -> Self {
        match i {
            0 => TyreCompound::Soft,
            1 => TyreCompound::Medium,
            2 => TyreCompound::Hard,
            3 => TyreCompound::Intermediate,
            4 => TyreCompound::FullWet,
            _ => TyreCompound::Medium,
        }
    }

    pub fn is_dry(self) -> bool {
        matches!(
            self,
            TyreCompound::Soft | TyreCompound::Medium | TyreCompound::Hard
        )
    }

    pub fn is_wet(self) -> bool {
        !self.is_dry()
    }

    pub fn short_name(self) -> &'static str {
        match self {
            TyreCompound::Soft => "S",
            TyreCompound::Medium => "M",
            TyreCompound::Hard => "H",
            TyreCompound::Intermediate => "I",
            TyreCompound::FullWet => "W",
        }
    }

    /// Peak mechanical grip on a dry track.
    pub fn peak_grip(self) -> f32 {
        match self {
            TyreCompound::Soft => 1.07,
            TyreCompound::Medium => 1.03,
            TyreCompound::Hard => 0.99,
            TyreCompound::Intermediate => 0.86,
            TyreCompound::FullWet => 0.80,
        }
    }

    /// Wet-weather benchmark grip (used by grip_in_conditions).
    pub fn wet_grip(self) -> f32 {
        match self {
            TyreCompound::Soft => 1.07,
            TyreCompound::Medium => 1.03,
            TyreCompound::Hard => 0.99,
            TyreCompound::Intermediate => 1.02,
            TyreCompound::FullWet => 1.07,
        }
    }

    /// Wear percent added per metre travelled at neutral load.
    pub fn wear_per_m(self) -> f32 {
        match self {
            TyreCompound::Soft => 0.0052,
            TyreCompound::Medium => 0.0038,
            TyreCompound::Hard => 0.0026,
            TyreCompound::Intermediate => 0.0042,
            TyreCompound::FullWet => 0.0036,
        }
    }

    /// Optimal operating temperature window (low, high) in Celsius.
    pub fn temp_window(self) -> (f32, f32) {
        match self {
            TyreCompound::Soft => (72.0, 98.0),
            TyreCompound::Medium => (78.0, 104.0),
            TyreCompound::Hard => (85.0, 112.0),
            TyreCompound::Intermediate => (60.0, 90.0),
            TyreCompound::FullWet => (50.0, 80.0),
        }
    }

    pub fn temp_mid(self) -> f32 {
        let (lo, hi) = self.temp_window();
        (lo + hi) * 0.5
    }

    pub fn cold_temp(self) -> f32 {
        match self {
            TyreCompound::Soft => 50.0,
            TyreCompound::Medium => 58.0,
            TyreCompound::Hard => 66.0,
            TyreCompound::Intermediate => 46.0,
            TyreCompound::FullWet => 42.0,
        }
    }

    pub fn nominal_life_m(self) -> f32 {
        match self {
            TyreCompound::Soft => 16_000.0,
            TyreCompound::Medium => 22_000.0,
            TyreCompound::Hard => 30_000.0,
            TyreCompound::Intermediate => 20_000.0,
            TyreCompound::FullWet => 24_000.0,
        }
    }

    /// Grip multiplier for this compound in the given track wetness (0 dry .. 1 flooded).
    pub fn wetness_grip_factor(self, wetness: f32, standing_water: f32) -> f32 {
        let w = clamp(wetness, 0.0, 1.0);
        let water = clamp(standing_water, 0.0, 1.0);
        match self {
            TyreCompound::Soft | TyreCompound::Medium | TyreCompound::Hard => {
                (1.0 - 0.58 * w - 0.22 * water).clamp(0.18, 1.0)
            }
            TyreCompound::Intermediate => {
                if w < 0.18 {
                    0.72 + 0.28 * smoothstep(0.0, 0.18, w)
                } else if w > 0.82 {
                    1.0 - 0.10 * smoothstep(0.82, 1.0, w)
                } else {
                    1.0
                };
                let base = if w < 0.18 {
                    0.72 + 0.28 * smoothstep(0.0, 0.18, w)
                } else if w > 0.82 {
                    1.0 - 0.10 * (w - 0.82) / 0.18
                } else {
                    1.0
                };
                (base - 0.06 * water).clamp(0.4, 1.0)
            }
            TyreCompound::FullWet => {
                let dry_penalty = 0.58 + 0.42 * smoothstep(0.08, 0.55, w);
                ((dry_penalty + 0.04 * smoothstep(0.55, 0.9, w)) - 0.02 * water).clamp(0.5, 1.08)
            }
        }
    }
}

#[derive(Clone, Copy, Debug, Default)]
pub struct Inputs {
    pub throttle: f32,
    pub brake: f32,
    pub steer: f32,
}

impl Inputs {
    pub fn clamped(self) -> Self {
        Self {
            throttle: clamp(self.throttle, 0.0, 1.0),
            brake: clamp(self.brake, 0.0, 1.0),
            steer: clamp(self.steer, -1.0, 1.0),
        }
    }
}

/// Full car setup. Persisted by the app and applied live to physics.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Setup {
    pub front_wing: f32,      // 1..11 (degrees)
    pub rear_wing: f32,       // 1..11 (degrees)
    pub diff_on: f32,         // 0..100 %
    pub diff_off: f32,        // 0..100 %
    pub front_camber: f32,    // -3.5..-0.5 deg
    pub rear_camber: f32,     // -2.5..-0.5 deg
    pub front_toe: f32,       // -0.4..0.4 deg
    pub rear_toe: f32,        // 0..0.5 deg
    pub suspension: f32,      // 1..11 stiffness
    pub front_arb: f32,       // 1..11
    pub rear_arb: f32,        // 1..11
    pub ride_height: f32,     // 1..5 (1 lowest)
    pub brake_pressure: f32,  // 80..100 %
    pub brake_bias: f32,      // 50..62 % front
    pub front_pressure: f32,  // 20..30 psi
    pub rear_pressure: f32,   // 20..30 psi
}

pub const SETUP_LEN: usize = 16;

impl Default for Setup {
    fn default() -> Self {
        Self {
            front_wing: 6.0,
            rear_wing: 6.0,
            diff_on: 55.0,
            diff_off: 45.0,
            front_camber: -2.6,
            rear_camber: -2.0,
            front_toe: 0.1,
            rear_toe: 0.2,
            suspension: 6.0,
            front_arb: 6.0,
            rear_arb: 5.0,
            ride_height: 2.5,
            brake_pressure: 92.0,
            brake_bias: 56.0,
            front_pressure: 23.5,
            rear_pressure: 22.5,
        }
    }
}

impl Setup {
    pub fn clamped(mut self) -> Self {
        self.front_wing = clamp(self.front_wing, 1.0, 11.0);
        self.rear_wing = clamp(self.rear_wing, 1.0, 11.0);
        self.diff_on = clamp(self.diff_on, 0.0, 100.0);
        self.diff_off = clamp(self.diff_off, 0.0, 100.0);
        self.front_camber = clamp(self.front_camber, -3.5, -0.5);
        self.rear_camber = clamp(self.rear_camber, -2.5, -0.5);
        self.front_toe = clamp(self.front_toe, -0.4, 0.4);
        self.rear_toe = clamp(self.rear_toe, 0.0, 0.5);
        self.suspension = clamp(self.suspension, 1.0, 11.0);
        self.front_arb = clamp(self.front_arb, 1.0, 11.0);
        self.rear_arb = clamp(self.rear_arb, 1.0, 11.0);
        self.ride_height = clamp(self.ride_height, 1.0, 5.0);
        self.brake_pressure = clamp(self.brake_pressure, 80.0, 100.0);
        self.brake_bias = clamp(self.brake_bias, 50.0, 62.0);
        self.front_pressure = clamp(self.front_pressure, 20.0, 30.0);
        self.rear_pressure = clamp(self.rear_pressure, 20.0, 30.0);
        self
    }

    pub fn from_flat(v: &[f32]) -> Self {
        if v.len() < SETUP_LEN {
            return Self::default();
        }
        let safe = |i: usize, d: f32| if v[i].is_finite() { v[i] } else { d };
        Self {
            front_wing: safe(0, 6.0),
            rear_wing: safe(1, 6.0),
            diff_on: safe(2, 55.0),
            diff_off: safe(3, 45.0),
            front_camber: safe(4, -2.6),
            rear_camber: safe(5, -2.0),
            front_toe: safe(6, 0.1),
            rear_toe: safe(7, 0.2),
            suspension: safe(8, 6.0),
            front_arb: safe(9, 6.0),
            rear_arb: safe(10, 5.0),
            ride_height: safe(11, 2.5),
            brake_pressure: safe(12, 92.0),
            brake_bias: safe(13, 56.0),
            front_pressure: safe(14, 23.5),
            rear_pressure: safe(15, 22.5),
        }
        .clamped()
    }

    pub fn to_flat(&self) -> [f32; SETUP_LEN] {
        [
            self.front_wing,
            self.rear_wing,
            self.diff_on,
            self.diff_off,
            self.front_camber,
            self.rear_camber,
            self.front_toe,
            self.rear_toe,
            self.suspension,
            self.front_arb,
            self.rear_arb,
            self.ride_height,
            self.brake_pressure,
            self.brake_bias,
            self.front_pressure,
            self.rear_pressure,
        ]
    }

    pub fn aero_downforce_mul(&self) -> f32 {
        let wing = 1.0 + (self.front_wing - 6.0) * 0.030 + (self.rear_wing - 6.0) * 0.038;
        let ride = 1.0 - (self.ride_height - 2.5) * 0.018;
        (wing * ride).clamp(0.62, 1.55)
    }

    pub fn aero_drag_mul(&self) -> f32 {
        let wing = 1.0 + (self.front_wing - 6.0) * 0.011 + (self.rear_wing - 6.0) * 0.022;
        let ride = 1.0 + (self.ride_height - 2.5) * 0.030;
        (wing * ride).clamp(0.78, 1.40)
    }

    pub fn front_grip_mul(&self) -> f32 {
        let camber = 1.0 - ((self.front_camber + 2.6) / 1.4).powi(2) * 0.05;
        let toe = 1.0 - ((self.front_toe - 0.1) / 0.35).powi(2) * 0.025;
        let press = 1.0 - ((self.front_pressure - 23.5) / 5.0).powi(2) * 0.045;
        let arb = 1.0 - ((self.front_arb - 6.0) / 5.0).powi(2) * 0.015;
        (camber * toe * press * arb).clamp(0.88, 1.03)
    }

    pub fn rear_grip_mul(&self) -> f32 {
        let camber = 1.0 - ((self.rear_camber + 2.0) / 1.15).powi(2) * 0.05;
        let toe = 1.0 - ((self.rear_toe - 0.2) / 0.4).powi(2) * 0.02;
        let press = 1.0 - ((self.rear_pressure - 22.5) / 5.0).powi(2) * 0.045;
        let arb = 1.0 - ((self.rear_arb - 5.0) / 5.0).powi(2) * 0.015;
        (camber * toe * press * arb).clamp(0.88, 1.03)
    }

    pub fn suspension_grip_mul(&self) -> f32 {
        let s = 1.0 - ((self.suspension - 6.0) / 5.0).powi(2) * 0.025;
        s.clamp(0.95, 1.02)
    }

    pub fn brake_pressure_mul(&self) -> f32 {
        (self.brake_pressure / 92.0).clamp(0.82, 1.10)
    }

    pub fn brake_bias_front(&self) -> f32 {
        (self.brake_bias / 100.0).clamp(0.50, 0.62)
    }

    pub fn diff_traction_mul(&self) -> f32 {
        0.98 + (self.diff_on / 100.0) * 0.04
    }
}

/// Component damage. Values are normalised 0..1 (1 = destroyed).
#[derive(Clone, Copy, Debug, Default)]
pub struct Damage {
    pub front_wing_left: f32,
    pub front_wing_right: f32,
    pub front_wing_main: f32,
    pub floor: f32,
    pub suspension_knock: f32,
    pub steering_pull: f32,
    pub gearbox_wear: f32,
    pub pu_wear: f32,
    pub retired: bool,
}

impl Damage {
    pub fn side_wing_total(&self) -> f32 {
        (self.front_wing_left + self.front_wing_right).clamp(0.0, 2.0)
    }

    pub fn downforce_mul(&self) -> f32 {
        let wing = 1.0 - 0.22 * self.front_wing_main - 0.12 * self.side_wing_total();
        let floor = 1.0 - 0.38 * self.floor;
        (wing.clamp(0.35, 1.0) * floor.clamp(0.30, 1.0)).clamp(0.22, 1.0)
    }

    pub fn drag_mul(&self) -> f32 {
        1.0 + 0.20 * self.front_wing_main + 0.10 * self.side_wing_total() + 0.08 * self.floor
    }

    pub fn front_grip_mul(&self) -> f32 {
        (1.0 - 0.24 * self.front_wing_main - 0.09 * self.side_wing_total() - 0.10 * self.suspension_knock)
            .clamp(0.45, 1.0)
    }

    pub fn rear_grip_mul(&self) -> f32 {
        (1.0 - 0.08 * self.floor - 0.24 * self.suspension_knock).clamp(0.45, 1.0)
    }

    pub fn power_mul(&self) -> f32 {
        (1.0 - 0.14 * self.pu_wear - 0.05 * self.gearbox_wear).clamp(0.72, 1.0)
    }

    pub fn total_severity(&self) -> f32 {
        self.front_wing_left
            + self.front_wing_right
            + self.front_wing_main
            + self.floor
            + self.suspension_knock
    }

    pub fn clamp_all(&mut self) {
        self.front_wing_left = clamp(self.front_wing_left, 0.0, 1.0);
        self.front_wing_right = clamp(self.front_wing_right, 0.0, 1.0);
        self.front_wing_main = clamp(self.front_wing_main, 0.0, 1.0);
        self.floor = clamp(self.floor, 0.0, 1.0);
        self.suspension_knock = clamp(self.suspension_knock, 0.0, 1.0);
        self.steering_pull = clamp(self.steering_pull, -1.0, 1.0);
        self.gearbox_wear = clamp(self.gearbox_wear, 0.0, 1.0);
        self.pu_wear = clamp(self.pu_wear, 0.0, 1.0);
    }
}

#[derive(Clone, Copy, Debug)]
pub struct TyreState {
    pub compound: TyreCompound,
    pub wear: f32,        // 0..100 %
    pub temp: f32,        // surface temperature Celsius
    pub core_temp: f32,   // carcass/core temperature Celsius
    pub graining: f32,    // 0..1
    pub blistering: f32,  // 0..1
    pub flat_spot: f32,   // 0..1
}

impl TyreState {
    pub fn new(compound: TyreCompound, time_trial: bool) -> Self {
        let t = if time_trial {
            compound.temp_mid()
        } else {
            compound.cold_temp()
        };
        Self {
            compound,
            wear: 0.0,
            temp: t,
            core_temp: t,
            graining: 0.0,
            blistering: 0.0,
            flat_spot: 0.0,
        }
    }

    pub fn temp_grip_factor(&self) -> f32 {
        let (lo, hi) = self.compound.temp_window();
        let surface = if self.temp < lo {
            let cold = 20.0;
            let t = clamp((self.temp - cold) / (lo - cold).max(1.0), 0.0, 1.0);
            0.74 + 0.26 * t
        } else if self.temp > hi {
            let t = clamp((self.temp - hi) / (150.0 - hi).max(1.0), 0.0, 1.0);
            1.0 - 0.22 * t
        } else {
            1.0
        };
        let core_penalty = if self.core_temp > hi + 8.0 {
            1.0 - 0.14 * clamp((self.core_temp - hi - 8.0) / 40.0, 0.0, 1.0)
        } else {
            1.0
        };
        surface * core_penalty
    }

    pub fn wear_grip_factor(&self) -> f32 {
        let w = clamp(self.wear / 100.0, 0.0, 1.0);
        let cliff = clamp((w - 0.84) / 0.16, 0.0, 1.0);
        1.0 - 0.24 * w.powf(1.10) - 0.20 * cliff
    }

    pub fn condition_grip_factor(&self) -> f32 {
        (1.0 - 0.10 * self.graining - 0.12 * self.blistering - 0.14 * self.flat_spot)
            .clamp(0.55, 1.0)
    }

    /// Dry-track baseline grip (no weather multiplier).
    pub fn combined_grip(&self) -> f32 {
        self.compound.peak_grip()
            * self.temp_grip_factor()
            * self.wear_grip_factor()
            * self.condition_grip_factor()
    }

    /// Full grip including weather, standing water and track evolution.
    pub fn effective_grip(&self, wetness: f32, standing_water: f32, env_grip: f32) -> f32 {
        let weather = self
            .compound
            .wetness_grip_factor(wetness, standing_water)
            .clamp(0.25, 1.05);
        let base = if self.compound.is_wet() {
            self.compound.wet_grip() * weather
        } else {
            self.compound.peak_grip() * weather
        };
        base * self.temp_grip_factor()
            * self.wear_grip_factor()
            * self.condition_grip_factor()
            * env_grip
    }

    pub fn optimal_temp(&self) -> f32 {
        self.compound.temp_mid()
    }
}

pub struct VehicleSim {
    pub pos: Vec2,
    pub heading: f32,
    pub vx: f32,
    pub vy: f32,
    pub omega: f32,
    pub gear: u8,
    pub rpm: f32,
    pub shift_cooldown: f32,
    pub rev_limiter: bool,
    pub auto_gearbox: bool,

    pub ers_store_mj: f32,
    pub ers_deployed_mj: f32,
    pub ers_mode: ErsMode,
    pub ers_deploying: bool,

    pub drs_state: DrsState,
    pub drs_armed: bool,
    pub drs_active_forces: bool,

    pub tyre: TyreState,
    pub setup: Setup,
    pub damage: Damage,
    pub pit_limiter: bool,
    pub env_grip: f32,
    pub track_wetness: f32,
    pub standing_water: f32,

    pub s: f32,
    pub prev_s: f32,
    pub lat: f32,
    pub track_idx: usize,
    pub surface: Surface,
    pub vibration: bool,
    pub collision: bool,
    pub collision_speed: f32,
    pub wheel_lock: f32,
    pub last_lat_accel: f32,
    pub last_long_accel: f32,
    pub throttle_applied: f32,
    pub brake_applied: f32,
    pub steer_applied: f32,
    pub spray: f32,
}

impl VehicleSim {
    pub fn new(compound: TyreCompound) -> Self {
        Self {
            pos: Vec2::new(0.0, 0.0),
            heading: 0.0,
            vx: 0.0,
            vy: 0.0,
            omega: 0.0,
            gear: 1,
            rpm: IDLE_RPM,
            shift_cooldown: 0.0,
            rev_limiter: false,
            auto_gearbox: true,
            ers_store_mj: ERS_CAPACITY_MJ,
            ers_deployed_mj: 0.0,
            ers_mode: ErsMode::Medium,
            ers_deploying: false,
            drs_state: DrsState::Off,
            drs_armed: true,
            drs_active_forces: false,
            tyre: TyreState::new(compound, false),
            setup: Setup::default(),
            damage: Damage::default(),
            pit_limiter: false,
            env_grip: 1.0,
            track_wetness: 0.0,
            standing_water: 0.0,
            s: 0.0,
            prev_s: 0.0,
            lat: 0.0,
            track_idx: 0,
            surface: Surface::Asphalt,
            vibration: false,
            collision: false,
            collision_speed: 0.0,
            wheel_lock: 0.0,
            last_lat_accel: 0.0,
            last_long_accel: 0.0,
            throttle_applied: 0.0,
            brake_applied: 0.0,
            steer_applied: 0.0,
            spray: 0.0,
        }
    }

    pub fn speed(&self) -> f32 {
        (self.vx * self.vx + self.vy * self.vy).sqrt()
    }

    pub fn speed_kmh(&self) -> f32 {
        self.speed() * 3.6
    }

    pub fn reset_at(&mut self, track: &Track, s: f32, lat: f32) {
        let s = crate::math::wrap_pos(s, track.total_len);
        let (center, tangent, _, _, idx) = track.point_at(s);
        let normal = tangent.right_normal();
        self.pos = center.add(normal.scale(lat));
        self.heading = tangent.y.atan2(tangent.x);
        self.vx = 0.0;
        self.vy = 0.0;
        self.omega = 0.0;
        self.gear = 1;
        self.rpm = IDLE_RPM;
        self.shift_cooldown = 0.0;
        self.rev_limiter = false;
        self.wheel_lock = 0.0;
        self.s = s;
        self.prev_s = s;
        self.lat = lat;
        self.track_idx = idx;
        self.surface = track.surface_at(s, lat);
        self.vibration = false;
        self.collision = false;
        self.collision_speed = 0.0;
        self.last_lat_accel = 0.0;
        self.last_long_accel = 0.0;
        self.ers_deploying = false;
        self.spray = 0.0;
    }

    pub fn reset_session_energy(&mut self) {
        self.ers_store_mj = ERS_CAPACITY_MJ;
        self.ers_deployed_mj = 0.0;
        self.ers_deploying = false;
        self.drs_state = DrsState::Off;
        self.drs_armed = true;
        self.drs_active_forces = false;
    }

    pub fn reset_tyres(&mut self, compound: TyreCompound, time_trial: bool) {
        self.tyre = TyreState::new(compound, time_trial);
    }

    pub fn select_compound(&mut self, compound: TyreCompound, time_trial: bool) {
        self.tyre.compound = compound;
        self.tyre.wear = 0.0;
        let t = if time_trial {
            compound.temp_mid()
        } else {
            compound.cold_temp()
        };
        self.tyre.temp = t;
        self.tyre.core_temp = t;
        self.tyre.graining = 0.0;
        self.tyre.blistering = 0.0;
        self.tyre.flat_spot = 0.0;
    }

    pub fn repair_damage_full(&mut self) {
        self.damage = Damage::default();
    }

    pub fn repair_front_wing(&mut self) {
        self.damage.front_wing_left = 0.0;
        self.damage.front_wing_right = 0.0;
        self.damage.front_wing_main = 0.0;
    }

    pub fn shift_up(&mut self) {
        let delay = 0.12 + 0.10 * self.damage.gearbox_wear;
        if self.gear < 8 && self.shift_cooldown <= 0.0 {
            self.gear += 1;
            self.shift_cooldown = delay;
        }
    }

    pub fn shift_down(&mut self) {
        let delay = 0.12 + 0.10 * self.damage.gearbox_wear;
        if self.gear > 1 && self.shift_cooldown <= 0.0 {
            self.gear -= 1;
            self.shift_cooldown = delay;
        }
    }

    pub fn rpm_for(&self, speed_abs: f32, gear: u8, throttle: f32) -> f32 {
        let g = gear.clamp(1, 8) as usize;
        if speed_abs < 2.5 {
            IDLE_RPM + clamp(throttle, 0.0, 1.0) * 3500.0
        } else {
            let ratio = GEAR_RATIOS[g - 1] * FINAL_DRIVE;
            let wheel_rps = speed_abs / (std::f32::consts::TAU * WHEEL_RADIUS);
            let rpm = wheel_rps * ratio * 60.0;
            clamp(rpm, IDLE_RPM, MAX_RPM)
        }
    }

    pub fn torque_curve(rpm: f32) -> f32 {
        let t = 720.0 - (rpm - 11000.0).powi(2) * 0.000021;
        clamp(t, 360.0, 720.0)
    }

    fn update_gearbox(&mut self, speed_abs: f32, throttle: f32, dt: f32) {
        self.shift_cooldown = (self.shift_cooldown - dt).max(0.0);
        let rpm_now = self.rpm_for(speed_abs, self.gear, throttle);
        if self.auto_gearbox && self.shift_cooldown <= 0.0 {
            if rpm_now > 13400.0 && self.gear < 8 {
                self.gear += 1;
                self.shift_cooldown = 0.12;
            } else if self.gear > 1 && rpm_now < 7200.0 {
                self.gear -= 1;
                self.shift_cooldown = 0.12;
            }
        }
        self.rpm = self.rpm_for(speed_abs, self.gear, throttle);
        if self.rpm >= 14900.0 {
            self.rev_limiter = true;
        } else if self.rpm < 14600.0 {
            self.rev_limiter = false;
        }
    }

    fn deploy_ers(&mut self, throttle: f32, speed_abs: f32, dt: f32) -> f32 {
        self.ers_deploying = false;
        if self.ers_mode == ErsMode::None
            || throttle <= 0.15
            || self.ers_store_mj <= 0.0
            || self.ers_deployed_mj >= ERS_LAP_LIMIT_MJ
        {
            return 0.0;
        }
        let power_w = self.ers_mode.deploy_power_w();
        let mut energy_mj = power_w * dt * 1e-6;
        let remain_store = self.ers_store_mj.max(0.0);
        let remain_lap = (ERS_LAP_LIMIT_MJ - self.ers_deployed_mj).max(0.0);
        let allowed = energy_mj.min(remain_store).min(remain_lap);
        if allowed <= 1e-9 {
            return 0.0;
        }
        let scale = allowed / energy_mj;
        energy_mj = allowed;
        self.ers_store_mj = (self.ers_store_mj - energy_mj).clamp(0.0, ERS_CAPACITY_MJ);
        self.ers_deployed_mj = (self.ers_deployed_mj + energy_mj).clamp(0.0, ERS_LAP_LIMIT_MJ);
        self.ers_deploying = true;
        (power_w * scale) / speed_abs.max(8.0)
    }

    #[cfg(test)]
    pub(crate) fn deploy_ers_test(&mut self, throttle: f32, speed_abs: f32, dt: f32) -> f32 {
        self.deploy_ers(throttle, speed_abs, dt)
    }

    pub fn harvest_ers(&mut self, brake_force: f32, speed_abs: f32, dt: f32) -> f32 {
        if brake_force <= 0.0 || speed_abs <= 3.0 {
            return 0.0;
        }
        let power_w = (brake_force * speed_abs * 0.35).min(350_000.0);
        let energy_mj = power_w * dt * 1e-6;
        let before = self.ers_store_mj;
        self.ers_store_mj = (self.ers_store_mj + energy_mj).clamp(0.0, ERS_CAPACITY_MJ);
        self.ers_store_mj - before
    }

    pub fn spray_level(&self) -> f32 {
        clamp(self.speed() / 80.0, 0.0, 1.2) * self.track_wetness * (0.6 + 0.4 * self.standing_water)
    }

    /// Advance the vehicle by one fixed timestep.
    pub fn step(
        &mut self,
        track: &Track,
        inputs: Inputs,
        dt: f32,
        drs_active: bool,
        time_trial: bool,
        launch_rpm_override: Option<f32>,
    ) {
        let inp = inputs.clamped();
        self.throttle_applied = inp.throttle;
        self.brake_applied = inp.brake;
        self.steer_applied = inp.steer;
        self.drs_active_forces = drs_active;
        self.prev_s = self.s;
        self.collision_speed = 0.0;

        let tp_pre = track.project(self.pos, Some(self.track_idx));
        self.s = tp_pre.s;
        self.lat = tp_pre.lat;
        self.track_idx = tp_pre.index;
        let surface_pre = track.surface_at(self.s, self.lat);
        self.surface = surface_pre;
        self.collision = false;

        let limit = track.barrier_lat();
        if self.lat.abs() > limit {
            let side = self.lat.signum();
            self.pos = tp_pre.center.add(tp_pre.normal.scale(side * limit * 0.98));
        }

        let speed_abs = self.vx.abs();
        let planar_speed = self.speed().max(speed_abs);

        // --- Gearbox / RPM ---
        if self.auto_gearbox {
            self.update_gearbox(speed_abs, inp.throttle, dt);
        } else {
            self.shift_cooldown = (self.shift_cooldown - dt).max(0.0);
            self.rpm = self.rpm_for(speed_abs, self.gear, inp.throttle);
            if self.rpm >= 14900.0 {
                self.rev_limiter = true;
            } else if self.rpm < 14600.0 {
                self.rev_limiter = false;
            }
        }
        if let Some(rpm_override) = launch_rpm_override {
            self.rpm = clamp(rpm_override, IDLE_RPM, MAX_RPM);
        }

        // --- Tyres / aero / setup / damage ---
        let tyre_grip = self
            .tyre
            .effective_grip(self.track_wetness, self.standing_water, self.env_grip);
        let surf_grip = surface_pre.grip();
        let setup = self.setup;
        let dmg = self.damage;
        let speed_sq = planar_speed * planar_speed;
        let downforce = DOWNFORCE_K
            * setup.aero_downforce_mul()
            * dmg.downforce_mul()
            * speed_sq;
        let fz_total = MASS * G + downforce;
        let fz_front = fz_total * 0.47;
        let fz_rear = fz_total * 0.53;
        let mu = BASE_MU
            * tyre_grip
            * surf_grip
            * setup.suspension_grip_mul()
            * 0.985
            + 0.0;

        // --- Engine + ERS drive force ---
        let total_ratio = GEAR_RATIOS[(self.gear.clamp(1, 8) - 1) as usize] * FINAL_DRIVE;
        let torque = Self::torque_curve(self.rpm) * dmg.power_mul();
        let mut throttle_eff = inp.throttle;
        if self.pit_limiter && self.speed_kmh() > 79.0 {
            throttle_eff = 0.0;
        }
        let engine_force = if self.rev_limiter {
            0.0
        } else {
            torque * total_ratio / WHEEL_RADIUS * 0.92 * throttle_eff
        };
        let ers_force = self.deploy_ers(throttle_eff, speed_abs, dt);
        let traction_max = mu * fz_rear * 1.12 * setup.diff_traction_mul();
        let drive_force = (engine_force + ers_force).max(0.0).min(traction_max);

        // --- Braking + wheel lockup (no ABS) ---
        let bias = setup.brake_bias_front();
        let bias_lock_offset = (bias - 0.56) * 1.8;
        let lock_threshold = (0.84 - bias_lock_offset).clamp(0.68, 0.95);
        let lock_target = if speed_abs > 5.0 {
            ((inp.brake - lock_threshold) / (1.0 - lock_threshold).max(0.05)).clamp(0.0, 1.0)
        } else {
            0.0
        };
        let lock_blend = 1.0 - (-dt * 12.0).exp();
        self.wheel_lock += (lock_target - self.wheel_lock) * lock_blend;
        self.wheel_lock = self.wheel_lock.clamp(0.0, 1.0);

        let brake_potential = inp.brake
            * setup.brake_pressure_mul()
            * (15_000.0 + 2.4 * speed_abs * speed_abs);
        let brake_tyre_max = mu * fz_total * 1.15;
        let mut brake_force =
            brake_potential.min(brake_tyre_max) * (1.0 - 0.26 * self.wheel_lock);

        if inp.brake > 0.05 && self.vx > 0.5 {
            self.harvest_ers(brake_force, speed_abs, dt);
        }

        // --- Slip angles and lateral tyre forces ---
        let max_steer = 0.34 / (1.0 + speed_abs * 0.010);
        let steer_angle = inp.steer * max_steer
            + dmg.steering_pull * 0.06
            + dmg.suspension_knock * 0.07 * dmg.steering_pull.signum();
        let vx_ref = speed_abs.max(0.75);
        let alpha_f = (self.vy + LF * self.omega).atan2(vx_ref) - steer_angle;
        let alpha_r = (self.vy - LR * self.omega).atan2(vx_ref);

        let c_f = 14.0 * fz_front * setup.front_grip_mul() * dmg.front_grip_mul();
        let c_r = 15.0 * fz_rear * setup.rear_grip_mul() * dmg.rear_grip_mul();
        let fy_f_max = mu * fz_front * setup.front_grip_mul() * dmg.front_grip_mul()
            * (1.0 - 0.55 * self.wheel_lock)
            * (1.0 - 0.35 * bias * inp.brake * self.wheel_lock);
        let fy_r_max = mu * fz_rear * setup.rear_grip_mul() * dmg.rear_grip_mul()
            * (1.0 - 0.35 * self.wheel_lock);
        let fy_f = clamp(-c_f * alpha_f, -fy_f_max, fy_f_max);
        let fy_r = clamp(-c_r * alpha_r, -fy_r_max, fy_r_max);
        let cos_d = steer_angle.cos();

        // --- Longitudinal resistance ---
        let drag_k = DRAG_K
            * setup.aero_drag_mul()
            * dmg.drag_mul()
            * if drs_active { DRS_DRAG_FACTOR } else { 1.0 }
            * (1.0 + 0.16 * self.track_wetness + 0.10 * self.standing_water);
        let drag = drag_k * self.vx * self.vx.abs();
        let mut rolling = if speed_abs > 0.2 {
            0.015 * MASS * G * self.vx.signum()
        } else {
            0.0
        };
        if surface_pre == Surface::Runoff || surface_pre == Surface::Barrier {
            if speed_abs > 0.2 {
                rolling += 0.30 * MASS * G * self.vx.signum() + 1.2 * self.vx * self.vx.abs();
            }
        }
        if self.pit_limiter && self.speed_kmh() > 80.0 && self.vx > 0.0 {
            brake_force = brake_force.max(MASS * 3.5);
        }

        let brake_signed = if self.vx.abs() > 0.15 {
            brake_force * self.vx.signum()
        } else {
            0.0
        };
        let mut fx = drive_force - brake_signed - drag - rolling;
        if inp.brake > 0.01 && inp.throttle < 0.01 && self.vx > 0.0 {
            let next_vx = self.vx + fx / MASS * dt;
            if next_vx < 0.0 {
                fx = -self.vx * MASS / dt;
            }
        }
        let fy = fy_f * cos_d + fy_r;
        let yaw_torque = LF * fy_f * cos_d - LR * fy_r;

        // --- Integrate body-frame dynamics ---
        let ax = fx / MASS + self.vy * self.omega;
        let ay = fy / MASS - self.vx * self.omega;
        self.last_long_accel = ax;
        self.last_lat_accel = ay;

        self.vx += ax * dt;
        self.vy += ay * dt;
        self.omega += (yaw_torque / IZ) * dt;
        self.vx = clamp(self.vx, -8.0, 118.0);
        self.vy = clamp(self.vy, -35.0, 35.0);
        self.omega = clamp(self.omega, -2.6, 2.6);
        if self.pit_limiter && self.vx > PIT_SPEED_LIMIT_MS {
            self.vx = PIT_SPEED_LIMIT_MS;
        }
        if self.speed() < 0.45 && inp.throttle < 0.02 {
            self.vx *= 0.80;
            self.vy *= 0.80;
            self.omega *= 0.75;
        }
        if !self.vx.is_finite() || !self.vy.is_finite() || !self.omega.is_finite() {
            self.vx = 0.0;
            self.vy = 0.0;
            self.omega = 0.0;
        }

        self.heading = wrap_angle(self.heading + self.omega * dt);
        let forward = Vec2::new(self.heading.cos(), self.heading.sin());
        let right = Vec2::new(-self.heading.sin(), self.heading.cos());
        let world_vel = forward.scale(self.vx).add(right.scale(self.vy));
        self.pos = self.pos.add(world_vel.scale(dt));

        // --- Project new position, handle barrier bounce + damage ---
        let mut tp = track.project(self.pos, Some(self.track_idx));
        let mut impact = 0.0f32;
        if tp.lat.abs() > limit {
            self.collision = true;
            let side = tp.lat.signum();
            self.pos = tp.center.add(tp.normal.scale(side * limit));
            let outward = tp.normal.scale(side);
            let forward = Vec2::new(self.heading.cos(), self.heading.sin());
            let right = Vec2::new(-self.heading.sin(), self.heading.cos());
            let mut wv = forward.scale(self.vx).add(right.scale(self.vy));
            let vn = wv.dot(outward);
            if vn > 0.0 {
                impact = vn;
                wv = wv.sub(outward.scale(1.45 * vn));
            }
            wv = wv.scale(0.72);
            self.vx = wv.dot(forward);
            self.vy = wv.dot(right);
            self.omega *= 0.4;
            tp = track.project(self.pos, Some(tp.index));
        }
        self.collision_speed = impact;
        if impact > 6.0 {
            // Impact direction determines which corner/wing takes the hit.
            let side = if self.lat >= 0.0 { 1.0 } else { -1.0 };
            let sev = clamp((impact - 6.0) / 34.0, 0.0, 1.0);
            if side > 0.0 {
                self.damage.front_wing_right = (self.damage.front_wing_right + sev * 0.9).min(1.0);
            } else {
                self.damage.front_wing_left = (self.damage.front_wing_left + sev * 0.9).min(1.0);
            }
            self.damage.front_wing_main = (self.damage.front_wing_main + sev * 0.45).min(1.0);
            self.damage.floor = (self.damage.floor + sev * 0.35).min(1.0);
            self.damage.suspension_knock = (self.damage.suspension_knock + sev * 0.55).min(1.0);
            if self.damage.steering_pull == 0.0 {
                self.damage.steering_pull = side * sev * 0.8;
            }
            self.damage.pu_wear = (self.damage.pu_wear + sev * 0.05).min(1.0);
            self.damage.clamp_all();
            if impact > 42.0 || self.damage.total_severity() > 2.4 {
                self.damage.retired = true;
            }
        }
        self.s = tp.s;
        self.lat = tp.lat;
        self.track_idx = tp.index;
        let surface_now = if self.collision {
            Surface::Barrier
        } else {
            track.surface_at(tp.s, tp.lat)
        };
        self.surface = surface_now;
        self.vibration = self.collision || surface_now == Surface::Kerb;

        // --- Tyre wear and thermal model ---
        let travelled = planar_speed * dt;
        let load_wear = 1.0
            + 0.45 * clamp(ay.abs() / 20.0, 0.0, 1.5)
            + 0.25 * inp.brake
            + 0.10 * inp.steer.abs();
        let wear_add = self.tyre.compound.wear_per_m() * travelled * load_wear;
        self.tyre.wear = (self.tyre.wear + wear_add).clamp(0.0, 100.0);

        let thermal_load = clamp(
            (planar_speed / 75.0).clamp(0.0, 1.2) * 0.55
                + (ay.abs() / 26.0).clamp(0.0, 1.1) * 0.50
                + inp.brake * 0.15,
            0.0,
            1.3,
        );
        let mut temp_target = 34.0 + thermal_load * 70.0 - self.track_wetness * 16.0;
        if time_trial {
            temp_target = self.tyre.compound.temp_mid() + (thermal_load - 0.75) * 14.0;
        }
        let temp_rate = 1.0 - (-dt * 0.32).exp();
        self.tyre.temp += (temp_target - self.tyre.temp) * temp_rate;
        self.tyre.temp = clamp(self.tyre.temp, 15.0, 170.0);
        let core_rate = 1.0 - (-dt * 0.055).exp();
        self.tyre.core_temp += (self.tyre.temp - self.tyre.core_temp) * core_rate;
        self.tyre.core_temp = clamp(self.tyre.core_temp, 15.0, 180.0);

        // Graining when cold + sliding, blistering when overheated, flat-spots on lockup.
        let (lo, hi) = self.tyre.compound.temp_window();
        if self.tyre.temp < lo + 4.0 && ay.abs() > 12.0 {
            self.tyre.graining = (self.tyre.graining + dt * 0.006 * (1.0 + self.track_wetness * 0.5))
                .min(1.0);
        } else {
            self.tyre.graining = (self.tyre.graining - dt * 0.003).max(0.0);
        }
        if self.tyre.core_temp > hi + 8.0 {
            self.tyre.blistering = (self.tyre.blistering + dt * 0.010).min(1.0);
        } else {
            self.tyre.blistering = (self.tyre.blistering - dt * 0.004).max(0.0);
        }
        if self.wheel_lock > 0.35 && speed_abs > 8.0 {
            self.tyre.flat_spot = (self.tyre.flat_spot + self.wheel_lock * dt * 0.14).min(1.0);
        } else {
            self.tyre.flat_spot = (self.tyre.flat_spot - dt * 0.004).max(0.0);
        }

        // Component wear over distance (PU / gearbox).
        let component_wear = travelled / 120_000.0;
        self.damage.pu_wear = (self.damage.pu_wear + component_wear * (0.6 + inp.throttle * 0.8))
            .min(1.0);
        self.damage.gearbox_wear =
            (self.damage.gearbox_wear + component_wear * 0.5).min(1.0);
        self.damage.clamp_all();

        self.spray = self.spray_level();

        if !self.tyre.wear.is_finite() {
            self.tyre.wear = 0.0;
        }
        if !self.tyre.temp.is_finite() {
            self.tyre.temp = 90.0;
        }
        if !self.tyre.core_temp.is_finite() {
            self.tyre.core_temp = 90.0;
        }
    }
}
