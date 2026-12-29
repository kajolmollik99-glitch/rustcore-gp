//! Open-wheel vehicle simulation: bicycle/slip-angle handling, 8-speed gearbox,
//! ERS battery, tyres and downforce. Pure Rust, fixed timestep.

use crate::math::{clamp, wrap_angle, Vec2};
use crate::track::{Surface, Track};

pub const FIXED_DT: f32 = 1.0 / 60.0;
pub const MAX_FRAME_DT: f32 = 0.05;
pub const MAX_SUBSTEPS: u32 = 4;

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

    /// Electrical deploy power in watts.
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
}

impl TyreCompound {
    pub fn cycle(self) -> Self {
        match self {
            TyreCompound::Soft => TyreCompound::Medium,
            TyreCompound::Medium => TyreCompound::Hard,
            TyreCompound::Hard => TyreCompound::Soft,
        }
    }

    pub fn from_index(i: i32) -> Self {
        match i {
            0 => TyreCompound::Soft,
            1 => TyreCompound::Medium,
            _ => TyreCompound::Hard,
        }
    }

    /// Peak mechanical grip multiplier.
    pub fn peak_grip(self) -> f32 {
        match self {
            TyreCompound::Soft => 1.06,
            TyreCompound::Medium => 1.02,
            TyreCompound::Hard => 0.98,
        }
    }

    /// Wear percent added per metre travelled at neutral load.
    pub fn wear_per_m(self) -> f32 {
        match self {
            TyreCompound::Soft => 0.0052,
            TyreCompound::Medium => 0.0038,
            TyreCompound::Hard => 0.0026,
        }
    }

    /// Optimal operating temperature window (low, high) in Celsius.
    pub fn temp_window(self) -> (f32, f32) {
        match self {
            TyreCompound::Soft => (72.0, 98.0),
            TyreCompound::Medium => (78.0, 104.0),
            TyreCompound::Hard => (85.0, 112.0),
        }
    }

    pub fn temp_mid(self) -> f32 {
        let (lo, hi) = self.temp_window();
        (lo + hi) * 0.5
    }

    /// Cold starting temperature for a race stint.
    pub fn cold_temp(self) -> f32 {
        match self {
            TyreCompound::Soft => 50.0,
            TyreCompound::Medium => 58.0,
            TyreCompound::Hard => 66.0,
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

#[derive(Clone, Copy, Debug)]
pub struct TyreState {
    pub compound: TyreCompound,
    pub wear: f32, // 0..100 %
    pub temp: f32, // Celsius
}

impl TyreState {
    pub fn new(compound: TyreCompound, time_trial: bool) -> Self {
        Self {
            compound,
            wear: 0.0,
            temp: if time_trial {
                compound.temp_mid()
            } else {
                compound.cold_temp()
            },
        }
    }

    pub fn temp_grip_factor(&self) -> f32 {
        let (lo, hi) = self.compound.temp_window();
        if self.temp < lo {
            let cold = 25.0;
            let t = clamp((self.temp - cold) / (lo - cold).max(1.0), 0.0, 1.0);
            0.74 + 0.26 * t
        } else if self.temp > hi {
            let t = clamp((self.temp - hi) / (150.0 - hi).max(1.0), 0.0, 1.0);
            1.0 - 0.22 * t
        } else {
            1.0
        }
    }

    pub fn wear_grip_factor(&self) -> f32 {
        let w = clamp(self.wear / 100.0, 0.0, 1.0);
        1.0 - 0.26 * w.powf(1.10)
    }

    pub fn combined_grip(&self) -> f32 {
        self.compound.peak_grip() * self.temp_grip_factor() * self.wear_grip_factor()
    }
}

pub struct VehicleSim {
    pub pos: Vec2,
    pub heading: f32,
    pub vx: f32, // forward body velocity (m/s)
    pub vy: f32, // right body velocity (m/s)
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

    pub s: f32,
    pub prev_s: f32,
    pub lat: f32,
    pub track_idx: usize,
    pub surface: Surface,
    pub vibration: bool,
    pub collision: bool,
    pub wheel_lock: f32,
    pub last_lat_accel: f32,
    pub last_long_accel: f32,
    pub throttle_applied: f32,
    pub brake_applied: f32,
    pub steer_applied: f32,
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
            s: 0.0,
            prev_s: 0.0,
            lat: 0.0,
            track_idx: 0,
            surface: Surface::Asphalt,
            vibration: false,
            collision: false,
            wheel_lock: 0.0,
            last_lat_accel: 0.0,
            last_long_accel: 0.0,
            throttle_applied: 0.0,
            brake_applied: 0.0,
            steer_applied: 0.0,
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
        self.last_lat_accel = 0.0;
        self.last_long_accel = 0.0;
        self.ers_deploying = false;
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
        self.tyre.temp = if time_trial {
            compound.temp_mid()
        } else {
            compound.cold_temp()
        };
    }

    pub fn shift_up(&mut self) {
        if self.gear < 8 && self.shift_cooldown <= 0.0 {
            self.gear += 1;
            self.shift_cooldown = 0.12;
        }
    }

    pub fn shift_down(&mut self) {
        if self.gear > 1 && self.shift_cooldown <= 0.0 {
            self.gear -= 1;
            self.shift_cooldown = 0.12;
        }
    }

    /// Engine RPM for a given forward speed and gear.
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

    /// Update automatic 8-speed sequential gear selection.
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

    /// Deploy ERS electrical power for this tick. Returns extra drive force (N).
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

    /// Test/helper entry point for the same deploy logic used by `step`.
    #[cfg(test)]
    pub(crate) fn deploy_ers_test(&mut self, throttle: f32, speed_abs: f32, dt: f32) -> f32 {
        self.deploy_ers(throttle, speed_abs, dt)
    }

    /// Harvest MGU-K energy while braking under 350 kW peak. Clamps the store.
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

        // Project current position for surface forces.
        let tp_pre = track.project(self.pos, Some(self.track_idx));
        self.s = tp_pre.s;
        self.lat = tp_pre.lat;
        self.track_idx = tp_pre.index;
        let surface_pre = track.surface_at(self.s, self.lat);
        self.surface = surface_pre;
        self.collision = false;

        // If somehow beyond the barrier before integration, snap back inward.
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

        // --- Tyres / grip ---
        let tyre_grip = self.tyre.combined_grip();
        let surf_grip = surface_pre.grip();
        let speed_sq = planar_speed * planar_speed;
        let downforce = DOWNFORCE_K * speed_sq;
        let fz_total = MASS * G + downforce;
        let fz_front = fz_total * 0.47;
        let fz_rear = fz_total * 0.53;
        let mu = BASE_MU * tyre_grip * surf_grip;

        // --- Engine + ERS drive force ---
        let total_ratio = GEAR_RATIOS[(self.gear.clamp(1, 8) - 1) as usize] * FINAL_DRIVE;
        let torque = Self::torque_curve(self.rpm);
        let engine_force = if self.rev_limiter {
            0.0
        } else {
            torque * total_ratio / WHEEL_RADIUS * 0.92 * inp.throttle
        };
        let ers_force = self.deploy_ers(inp.throttle, speed_abs, dt);
        let traction_max = mu * fz_rear * 1.12;
        let drive_force = (engine_force + ers_force).max(0.0).min(traction_max);

        // --- Braking + wheel lockup (no ABS) ---
        let lock_threshold = 0.84;
        let lock_target = if speed_abs > 5.0 {
            ((inp.brake - lock_threshold) / (1.0 - lock_threshold)).clamp(0.0, 1.0)
        } else {
            0.0
        };
        let lock_blend = 1.0 - (-dt * 12.0).exp();
        self.wheel_lock += (lock_target - self.wheel_lock) * lock_blend;
        self.wheel_lock = self.wheel_lock.clamp(0.0, 1.0);

        let brake_potential = inp.brake * (15_000.0 + 2.4 * speed_abs * speed_abs);
        let brake_tyre_max = mu * fz_total * 1.15;
        let brake_force = brake_potential.min(brake_tyre_max) * (1.0 - 0.26 * self.wheel_lock);

        // Harvest under braking.
        if inp.brake > 0.05 && self.vx > 0.5 {
            self.harvest_ers(brake_force, speed_abs, dt);
        }

        // --- Slip angles and lateral tyre forces ---
        let max_steer = 0.34 / (1.0 + speed_abs * 0.010);
        let steer_angle = inp.steer * max_steer;
        let vx_ref = speed_abs.max(0.75);
        let alpha_f = (self.vy + LF * self.omega).atan2(vx_ref) - steer_angle;
        let alpha_r = (self.vy - LR * self.omega).atan2(vx_ref);

        // Cornering stiffness scales with axle load so peak slip angle stays consistent.
        let c_f = 14.0 * fz_front;
        let c_r = 15.0 * fz_rear;
        let fy_f_max = mu * fz_front * (1.0 - 0.55 * self.wheel_lock);
        let fy_r_max = mu * fz_rear * (1.0 - 0.35 * self.wheel_lock);
        let fy_f = clamp(-c_f * alpha_f, -fy_f_max, fy_f_max);
        let fy_r = clamp(-c_r * alpha_r, -fy_r_max, fy_r_max);
        let cos_d = steer_angle.cos();

        // --- Longitudinal resistance ---
        let drag_k = DRAG_K * if drs_active { DRS_DRAG_FACTOR } else { 1.0 };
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

        let brake_signed = if self.vx.abs() > 0.15 {
            brake_force * self.vx.signum()
        } else {
            0.0
        };
        let mut fx = drive_force - brake_signed - drag - rolling;
        // Don't allow braking to reverse the car.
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
        // Stability clamps keep the model finite even under abuse.
        self.vx = clamp(self.vx, -8.0, 118.0);
        self.vy = clamp(self.vy, -35.0, 35.0);
        self.omega = clamp(self.omega, -2.6, 2.6);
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

        // --- Project new position, handle barrier bounce ---
        let mut tp = track.project(self.pos, Some(self.track_idx));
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
                wv = wv.sub(outward.scale(1.45 * vn));
            }
            wv = wv.scale(0.72);
            self.vx = wv.dot(forward);
            self.vy = wv.dot(right);
            self.omega *= 0.4;
            tp = track.project(self.pos, Some(tp.index));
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
        let mut temp_target = 45.0 + thermal_load * 68.0;
        if time_trial {
            // Time Trial starts on optimal tyres and stays near the window.
            temp_target = self.tyre.compound.temp_mid() + (thermal_load - 0.75) * 14.0;
        }
        let temp_rate = 1.0 - (-dt * 0.32).exp();
        self.tyre.temp += (temp_target - self.tyre.temp) * temp_rate;
        self.tyre.temp = clamp(self.tyre.temp, 20.0, 160.0);

        // Clamp tyre fields defensively.
        if !self.tyre.wear.is_finite() {
            self.tyre.wear = 0.0;
        }
        if !self.tyre.temp.is_finite() {
            self.tyre.temp = 90.0;
        }
    }
}
