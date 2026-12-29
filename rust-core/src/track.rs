//! Closed spline circuits: geometry, elevation, banking, surfaces, racing line,
//! sectors, DRS zones, pit lane and circuit metadata. Pure Rust, zero deps.

use crate::math::{clamp, forward_distance, wrap_delta, wrap_pos, Vec2};

pub const NUM_SAMPLES: usize = 512;
pub const NUM_CHECKPOINTS: usize = 16;
pub const CIRCUIT_COUNT: usize = 6;

pub const CIRCUIT_PARKLAND: u8 = 0;
pub const CIRCUIT_FIGURE8: u8 = 1;
pub const CIRCUIT_MOUNTAIN: u8 = 2;
pub const CIRCUIT_HARBOR: u8 = 3;
pub const CIRCUIT_DESERT: u8 = 4;
pub const CIRCUIT_SUNSET: u8 = 5;

#[derive(Clone, Copy, Debug)]
pub struct CircuitInfo {
    pub id: u8,
    pub key: &'static str,
    pub name: &'static str,
    pub location: &'static str,
    pub biome: &'static str,
    pub time_of_day: u8, // 0 day, 1 morning, 2 overcast, 3 afternoon, 4 night, 5 sunset
    pub base_laps: u32,
    pub half_width: f32,
    pub kerb_width: f32,
    pub runoff_width: f32,
    pub pit_speed_kmh: f32,
    pub banked: bool,
    pub tunnel: bool,
    pub crossover: bool,
    pub night: bool,
    pub default_rain: f32,
    pub grip_base: f32,
}

pub const CIRCUITS: [CircuitInfo; CIRCUIT_COUNT] = [
    CircuitInfo {
        id: CIRCUIT_PARKLAND,
        key: "parkland",
        name: "Temple Park",
        location: "Parkland",
        biome: "temperate_parkland",
        time_of_day: 0,
        base_laps: 52,
        half_width: 7.2,
        kerb_width: 1.25,
        runoff_width: 12.0,
        pit_speed_kmh: 80.0,
        banked: false,
        tunnel: false,
        crossover: false,
        night: false,
        default_rain: 0.0,
        grip_base: 1.0,
    },
    CircuitInfo {
        id: CIRCUIT_FIGURE8,
        key: "figure8",
        name: "Apex Figure Eight",
        location: "Valley Park",
        biome: "morning_valley",
        time_of_day: 1,
        base_laps: 54,
        half_width: 7.0,
        kerb_width: 1.25,
        runoff_width: 10.0,
        pit_speed_kmh: 80.0,
        banked: false,
        tunnel: false,
        crossover: true,
        night: false,
        default_rain: 0.0,
        grip_base: 1.0,
    },
    CircuitInfo {
        id: CIRCUIT_MOUNTAIN,
        key: "mountain",
        name: "Alpine Rollercoaster",
        location: "High Forest",
        biome: "overcast_forest",
        time_of_day: 2,
        base_laps: 48,
        half_width: 6.6,
        kerb_width: 1.2,
        runoff_width: 9.0,
        pit_speed_kmh: 80.0,
        banked: false,
        tunnel: false,
        crossover: false,
        night: false,
        default_rain: 0.18,
        grip_base: 0.985,
    },
    CircuitInfo {
        id: CIRCUIT_HARBOR,
        key: "harbor",
        name: "Harbor Street",
        location: "Port Marina",
        biome: "coastal_harbor",
        time_of_day: 3,
        base_laps: 62,
        half_width: 5.4,
        kerb_width: 1.0,
        runoff_width: 1.2,
        pit_speed_kmh: 80.0,
        banked: false,
        tunnel: true,
        crossover: false,
        night: false,
        default_rain: 0.05,
        grip_base: 0.97,
    },
    CircuitInfo {
        id: CIRCUIT_DESERT,
        key: "desert",
        name: "Dunes Night Circuit",
        location: "Desert Arena",
        biome: "desert_night",
        time_of_day: 4,
        base_laps: 56,
        half_width: 7.3,
        kerb_width: 1.3,
        runoff_width: 13.0,
        pit_speed_kmh: 80.0,
        banked: false,
        tunnel: false,
        crossover: false,
        night: true,
        default_rain: 0.0,
        grip_base: 0.99,
    },
    CircuitInfo {
        id: CIRCUIT_SUNSET,
        key: "sunset",
        name: "Costa Sunset",
        location: "Costa Bay",
        biome: "coastal_sunset",
        time_of_day: 5,
        base_laps: 58,
        half_width: 7.0,
        kerb_width: 1.25,
        runoff_width: 10.5,
        pit_speed_kmh: 80.0,
        banked: true,
        tunnel: false,
        crossover: false,
        night: false,
        default_rain: 0.0,
        grip_base: 1.0,
    },
];

pub fn circuit_info(id: u8) -> &'static CircuitInfo {
    &CIRCUITS[(id as usize).min(CIRCUIT_COUNT - 1)]
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum Surface {
    Asphalt = 0,
    Kerb = 1,
    Runoff = 2,
    Barrier = 3,
}

impl Surface {
    #[inline]
    pub fn grip(self) -> f32 {
        match self {
            Surface::Asphalt => 1.0,
            Surface::Kerb => 0.94,
            Surface::Runoff => 0.45,
            Surface::Barrier => 0.35,
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub struct DrsZone {
    pub detect_s: f32,
    pub start_s: f32,
    pub end_s: f32,
}

#[derive(Clone, Copy, Debug)]
pub struct TrackPos {
    pub s: f32,
    pub lat: f32,
    pub index: usize,
    pub tangent: Vec2,
    pub normal: Vec2,
    pub center: Vec2,
    pub curvature: f32,
}

fn control_points(id: u8) -> Vec<Vec2> {
    match id {
        CIRCUIT_FIGURE8 => {
            // Lemniscate of Gerono sampled into a smooth closed loop; crosses itself at origin.
            let mut pts = Vec::with_capacity(16);
            for k in 0..16 {
                let t = std::f32::consts::TAU * k as f32 / 16.0 + 0.42;
                let x = 310.0 * t.sin();
                let y = 205.0 * (2.0 * t).sin();
                pts.push(Vec2::new(x + 18.0, y + 12.0));
            }
            pts
        }
        CIRCUIT_MOUNTAIN => vec![
            Vec2::new(-170.0, 0.0),
            Vec2::new(-40.0, 0.0),
            Vec2::new(100.0, 0.0),
            Vec2::new(230.0, 18.0),
            Vec2::new(315.0, 92.0),
            Vec2::new(300.0, 190.0),
            Vec2::new(215.0, 262.0),
            Vec2::new(245.0, 345.0),
            Vec2::new(140.0, 400.0),
            Vec2::new(10.0, 380.0),
            Vec2::new(-95.0, 312.0),
            Vec2::new(-220.0, 318.0),
            Vec2::new(-322.0, 250.0),
            Vec2::new(-338.0, 150.0),
            Vec2::new(-278.0, 78.0),
            Vec2::new(-285.0, 22.0),
        ],
        CIRCUIT_HARBOR => vec![
            Vec2::new(-180.0, 0.0),
            Vec2::new(-40.0, 0.0),
            Vec2::new(100.0, 0.0),
            Vec2::new(210.0, 0.0),
            Vec2::new(220.0, 80.0),
            Vec2::new(220.0, 170.0),
            Vec2::new(150.0, 188.0),
            Vec2::new(70.0, 188.0),
            Vec2::new(62.0, 265.0),
            Vec2::new(140.0, 285.0),
            Vec2::new(142.0, 360.0),
            Vec2::new(20.0, 372.0),
            Vec2::new(-100.0, 370.0),
            Vec2::new(-120.0, 280.0),
            Vec2::new(-220.0, 268.0),
            Vec2::new(-246.0, 180.0),
            Vec2::new(-248.0, 88.0),
            Vec2::new(-215.0, 28.0),
        ],
        CIRCUIT_DESERT => vec![
            Vec2::new(-210.0, 0.0),
            Vec2::new(-40.0, 0.0),
            Vec2::new(140.0, 0.0),
            Vec2::new(300.0, 0.0),
            Vec2::new(365.0, 62.0),
            Vec2::new(342.0, 125.0),
            Vec2::new(240.0, 140.0),
            Vec2::new(228.0, 205.0),
            Vec2::new(342.0, 225.0),
            Vec2::new(360.0, 302.0),
            Vec2::new(280.0, 360.0),
            Vec2::new(130.0, 362.0),
            Vec2::new(20.0, 362.0),
            Vec2::new(-20.0, 300.0),
            Vec2::new(-140.0, 335.0),
            Vec2::new(-275.0, 315.0),
            Vec2::new(-356.0, 240.0),
            Vec2::new(-352.0, 145.0),
            Vec2::new(-292.0, 80.0),
            Vec2::new(-280.0, 25.0),
        ],
        CIRCUIT_SUNSET => vec![
            Vec2::new(-230.0, 0.0),
            Vec2::new(-90.0, -10.0),
            Vec2::new(50.0, -10.0),
            Vec2::new(190.0, 10.0),
            Vec2::new(300.0, 70.0),
            Vec2::new(350.0, 155.0),
            Vec2::new(305.0, 232.0),
            Vec2::new(195.0, 245.0),
            Vec2::new(155.0, 320.0),
            Vec2::new(45.0, 358.0),
            Vec2::new(-75.0, 330.0),
            Vec2::new(-150.0, 262.0),
            Vec2::new(-260.0, 276.0),
            Vec2::new(-350.0, 220.0),
            Vec2::new(-380.0, 132.0),
            Vec2::new(-332.0, 58.0),
        ],
        _ => vec![
            Vec2::new(-150.0, 0.0),
            Vec2::new(-40.0, 0.0),
            Vec2::new(80.0, 0.0),
            Vec2::new(200.0, 0.0),
            Vec2::new(310.0, 20.0),
            Vec2::new(370.0, 90.0),
            Vec2::new(360.0, 170.0),
            Vec2::new(305.0, 225.0),
            Vec2::new(325.0, 285.0),
            Vec2::new(260.0, 330.0),
            Vec2::new(140.0, 330.0),
            Vec2::new(0.0, 330.0),
            Vec2::new(-140.0, 330.0),
            Vec2::new(-275.0, 335.0),
            Vec2::new(-360.0, 285.0),
            Vec2::new(-385.0, 200.0),
            Vec2::new(-345.0, 125.0),
            Vec2::new(-285.0, 75.0),
            Vec2::new(-270.0, 15.0),
        ],
    }
}

pub struct Track {
    pub circuit_id: u8,
    pub points: Vec<Vec2>,
    pub tangents: Vec<Vec2>,
    pub normals: Vec<Vec2>,
    pub cum: Vec<f32>,
    pub curvature: Vec<f32>,
    pub racing_offset: Vec<f32>,
    pub kerb: Vec<u8>,
    pub elevation: Vec<f32>,
    pub banking: Vec<f32>,
    pub total_len: f32,
    pub half_width: f32,
    pub kerb_width: f32,
    pub runoff_width: f32,
    pub sector1_s: f32,
    pub sector2_s: f32,
    pub drs_zones: [DrsZone; 2],
    pub pit_entry_s: f32,
    pub pit_exit_s: f32,
    pub pit_box_s: f32,
    pub checkpoints: [f32; NUM_CHECKPOINTS],
    pub tunnel_start_s: f32,
    pub tunnel_end_s: f32,
    pub crossover_s: f32,
    pub elevator_s: f32,
    pub max_bank: f32,
    pub elev_min: f32,
    pub elev_max: f32,
}

impl Track {
    pub fn new() -> Self {
        Self::with_circuit(CIRCUIT_PARKLAND)
    }

    pub fn with_circuit(id: u8) -> Self {
        let id = id.min(CIRCUIT_COUNT as u8 - 1);
        let info = *circuit_info(id);
        let ctrl = control_points(id);

        // Dense Catmull-Rom sampling.
        let subdiv = 48usize;
        let mut dense: Vec<Vec2> = Vec::with_capacity(ctrl.len() * subdiv);
        let n = ctrl.len();
        for i in 0..n {
            let p0 = ctrl[(i + n - 1) % n];
            let p1 = ctrl[i];
            let p2 = ctrl[(i + 1) % n];
            let p3 = ctrl[(i + 2) % n];
            for k in 0..subdiv {
                let t = k as f32 / subdiv as f32;
                let t2 = t * t;
                let t3 = t2 * t;
                let x = 0.5
                    * ((2.0 * p1.x)
                        + (-p0.x + p2.x) * t
                        + (2.0 * p0.x - 5.0 * p1.x + 4.0 * p2.x - p3.x) * t2
                        + (-p0.x + 3.0 * p1.x - 3.0 * p2.x + p3.x) * t3);
                let y = 0.5
                    * ((2.0 * p1.y)
                        + (-p0.y + p2.y) * t
                        + (2.0 * p0.y - 5.0 * p1.y + 4.0 * p2.y - p3.y) * t2
                        + (-p0.y + 3.0 * p1.y - 3.0 * p2.y + p3.y) * t3);
                dense.push(Vec2::new(x, y));
            }
        }

        let dn = dense.len();
        let mut dense_cum = Vec::with_capacity(dn + 1);
        dense_cum.push(0.0f32);
        for i in 0..dn {
            let d = dense[(i + 1) % dn].sub(dense[i]).len();
            dense_cum.push(dense_cum[i] + d);
        }
        let dense_len = (*dense_cum.last().unwrap_or(&1.0)).max(1.0);

        // Uniformly resample the closed loop at NUM_SAMPLES points.
        let mut points = Vec::with_capacity(NUM_SAMPLES);
        let mut j = 0usize;
        for k in 0..NUM_SAMPLES {
            let target = dense_len * (k as f32 / NUM_SAMPLES as f32);
            while j + 1 < dn && dense_cum[j + 1] < target {
                j += 1;
            }
            let a = dense[j];
            let b = dense[(j + 1) % dn];
            let seg = (dense_cum[j + 1] - dense_cum[j]).max(1e-6);
            let t = clamp((target - dense_cum[j]) / seg, 0.0, 1.0);
            points.push(Vec2::new(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t));
        }

        let mut cum = Vec::with_capacity(NUM_SAMPLES + 1);
        cum.push(0.0f32);
        for i in 0..NUM_SAMPLES {
            let d = points[(i + 1) % NUM_SAMPLES].sub(points[i]).len();
            cum.push(cum[i] + d);
        }
        let total_len = (*cum.last().unwrap_or(&1.0)).max(100.0);

        // Tangents & right-hand normals.
        let mut tangents = Vec::with_capacity(NUM_SAMPLES);
        let mut normals = Vec::with_capacity(NUM_SAMPLES);
        for i in 0..NUM_SAMPLES {
            let prev = points[(i + NUM_SAMPLES - 1) % NUM_SAMPLES];
            let next = points[(i + 1) % NUM_SAMPLES];
            let t = next.sub(prev).normalized();
            tangents.push(t);
            normals.push(t.right_normal());
        }

        // Signed curvature (+ = right-hand turn).
        let mut curvature = Vec::with_capacity(NUM_SAMPLES);
        let mut raw_c = vec![0.0f32; NUM_SAMPLES];
        let ds_avg = (total_len / NUM_SAMPLES as f32).max(0.5);
        for i in 0..NUM_SAMPLES {
            let p0 = points[(i + NUM_SAMPLES - 1) % NUM_SAMPLES];
            let p1 = points[i];
            let p2 = points[(i + 1) % NUM_SAMPLES];
            let a1 = (p1.y - p0.y).atan2(p1.x - p0.x);
            let a2 = (p2.y - p1.y).atan2(p2.x - p1.x);
            let mut da = a2 - a1;
            while da > std::f32::consts::PI {
                da -= std::f32::consts::TAU;
            }
            while da < -std::f32::consts::PI {
                da += std::f32::consts::TAU;
            }
            raw_c[i] = da / ds_avg;
        }
        for i in 0..NUM_SAMPLES {
            let mut s = 0.0;
            for k in -2i32..=2 {
                let idx = (i as i32 + k + NUM_SAMPLES as i32) as usize % NUM_SAMPLES;
                s += raw_c[idx];
            }
            curvature.push(s / 5.0);
        }
        // Smooth curvature once more for cleaner kerb/racing-line placement.
        let mut curv_s = curvature.clone();
        for _ in 0..3 {
            let prev = curv_s.clone();
            for i in 0..NUM_SAMPLES {
                let a = prev[(i + NUM_SAMPLES - 1) % NUM_SAMPLES];
                let b = prev[i];
                let c = prev[(i + 1) % NUM_SAMPLES];
                curv_s[i] = (a + 2.0 * b + c) * 0.25;
            }
        }
        curvature = curv_s;

        let kerb: Vec<u8> = curvature
            .iter()
            .map(|&c| if c.abs() > 0.009 { 1u8 } else { 0u8 })
            .collect();

        let max_offset = (info.half_width - 2.0).max(1.5);
        let mut racing: Vec<f32> = curvature
            .iter()
            .map(|&c| clamp(c * 55.0, -max_offset, max_offset))
            .collect();
        for _ in 0..8 {
            let mut next = racing.clone();
            for i in 0..NUM_SAMPLES {
                let a = racing[(i + NUM_SAMPLES - 1) % NUM_SAMPLES];
                let b = racing[i];
                let c = racing[(i + 1) % NUM_SAMPLES];
                next[i] = (a + 2.0 * b + c) * 0.25;
            }
            racing = next;
        }

        let mut track = Track {
            circuit_id: id,
            points,
            tangents,
            normals,
            cum,
            curvature,
            racing_offset: racing,
            kerb,
            elevation: vec![0.0; NUM_SAMPLES],
            banking: vec![0.0; NUM_SAMPLES],
            total_len,
            half_width: info.half_width,
            kerb_width: info.kerb_width,
            runoff_width: info.runoff_width,
            sector1_s: total_len / 3.0,
            sector2_s: total_len * 2.0 / 3.0,
            drs_zones: [DrsZone { detect_s: 0.0, start_s: 0.0, end_s: 0.0 }; 2],
            pit_entry_s: 0.0,
            pit_exit_s: 0.0,
            pit_box_s: 0.0,
            checkpoints: [0.0; NUM_CHECKPOINTS],
            tunnel_start_s: 0.0,
            tunnel_end_s: 0.0,
            crossover_s: -1.0,
            elevator_s: 0.0,
            max_bank: 0.0,
            elev_min: 0.0,
            elev_max: 0.0,
        };

        // Locate self-crossing for the figure-eight circuit.
        if info.crossover {
            let mut best = (f32::INFINITY, 0usize, 0usize);
            for a in 0..NUM_SAMPLES {
                for b in (a + 40)..NUM_SAMPLES {
                    if NUM_SAMPLES - b + a < 40 {
                        continue;
                    }
                    let d2 = track.points[a].sub(track.points[b]).len_sq();
                    if d2 < best.0 {
                        best = (d2, a, b);
                    }
                }
            }
            let s_bridge = (best.2 as f32 + 0.5) * total_len / NUM_SAMPLES as f32;
            track.crossover_s = s_bridge;
        }

        // Elevation profile per circuit (metres above base plane).
        for i in 0..NUM_SAMPLES {
            let u = i as f32 / NUM_SAMPLES as f32;
            let s = u * total_len;
            let e = match id {
                CIRCUIT_FIGURE8 => {
                    // Bridge over the crossover pass; smooth raised deck.
                    let ds = wrap_delta(track.crossover_s, s, total_len).abs();
                    let bridge = 6.5 * (1.0 - clamp(ds / 95.0, 0.0, 1.0)).powi(2);
                    let gentle = 1.2 * (u * std::f32::consts::TAU * 2.0).sin();
                    bridge + gentle
                }
                CIRCUIT_MOUNTAIN => {
                    // Heavy climb and drop: 45 m range rollercoaster.
                    26.0 * (u * std::f32::consts::TAU * 1.0 - 0.4).sin()
                        + 15.0 * (u * std::f32::consts::TAU * 2.0 + 0.9).sin()
                        + 6.0 * (u * std::f32::consts::TAU * 5.0).sin()
                        + 20.0
                }
                CIRCUIT_SUNSET => 5.0 * (u * std::f32::consts::TAU).sin() + 2.0,
                CIRCUIT_HARBOR => 0.6 * (u * std::f32::consts::TAU * 2.0).sin(),
                CIRCUIT_DESERT => 2.2 * (u * std::f32::consts::TAU * 1.0 + 0.5).sin() + 2.0,
                _ => 2.4 * (u * std::f32::consts::TAU * 1.0 + 0.3).sin()
                    + 1.2 * (u * std::f32::consts::TAU * 3.0).sin(),
            };
            track.elevation[i] = e;
        }
        // Smooth elevation transitions (not the figure-eight bridge).
        if id != CIRCUIT_FIGURE8 {
            for _ in 0..6 {
                let prev = track.elevation.clone();
                for i in 0..NUM_SAMPLES {
                    let a = prev[(i + NUM_SAMPLES - 1) % NUM_SAMPLES];
                    let b = prev[i];
                    let c = prev[(i + 1) % NUM_SAMPLES];
                    track.elevation[i] = (a + 2.0 * b + c) * 0.25;
                }
            }
        }
        // Banking derived from curvature for banked circuits.
        let mut max_bank = 0.0f32;
        for i in 0..NUM_SAMPLES {
            let bank = if info.banked {
                clamp(track.curvature[i] * 7.5, -0.24, 0.24)
            } else if id == CIRCUIT_FIGURE8 {
                clamp(track.curvature[i] * 1.0, -0.04, 0.04)
            } else {
                0.0
            };
            track.banking[i] = bank;
            max_bank = max_bank.max(bank.abs());
        }
        track.max_bank = max_bank;
        track.elev_min = track.elevation.iter().cloned().fold(f32::INFINITY, f32::min);
        track.elev_max = track.elevation.iter().cloned().fold(f32::NEG_INFINITY, f32::max);

        // DRS zones tailored to circuit length (main straight + back straight).
        let z0_start = (total_len * 0.018).max(35.0);
        let z0_end = (z0_start + total_len * 0.165).min(total_len * 0.28);
        track.drs_zones[0] = DrsZone {
            detect_s: wrap_pos(total_len - 70.0, total_len),
            start_s: z0_start,
            end_s: z0_end,
        };
        track.drs_zones[1] = DrsZone {
            detect_s: total_len * 0.47,
            start_s: total_len * 0.515,
            end_s: total_len * 0.66,
        };
        track.pit_entry_s = total_len - 95.0;
        track.pit_exit_s = 82.0;
        track.pit_box_s = total_len - 58.0;
        if info.tunnel {
            track.tunnel_start_s = total_len * 0.56;
            track.tunnel_end_s = total_len * 0.69;
        }
        for i in 0..NUM_CHECKPOINTS {
            track.checkpoints[i] = total_len * (i as f32 + 1.0) / (NUM_CHECKPOINTS as f32 + 1.0);
        }
        track
    }

    #[inline]
    pub fn sample_index(&self, s: f32) -> usize {
        let s = wrap_pos(s, self.total_len);
        let mut idx = ((s / self.total_len) * NUM_SAMPLES as f32) as usize;
        if idx >= NUM_SAMPLES {
            idx = 0;
        }
        for _ in 0..4 {
            let next = (idx + 1) % NUM_SAMPLES;
            if self.cum[next] < self.cum[idx] {
                break;
            }
            if s > self.cum[next] {
                idx = next;
            } else {
                break;
            }
        }
        while idx > 0 && s < self.cum[idx] {
            idx -= 1;
        }
        idx
    }

    /// Interpolated centerline point, tangent, normal, curvature at arc-length s.
    pub fn point_at(&self, s: f32) -> (Vec2, Vec2, Vec2, f32, usize) {
        let s = wrap_pos(s, self.total_len);
        let i = self.sample_index(s);
        let j = (i + 1) % NUM_SAMPLES;
        let seg_start = self.cum[i];
        let seg_len = {
            let mut l = self.cum[j] - seg_start;
            if l <= 0.0 {
                l += self.total_len;
            }
            l
        };
        let mut t = (s - seg_start) / seg_len.max(1e-5);
        t = clamp(t, 0.0, 1.0);
        let p = Vec2::new(
            self.points[i].x + (self.points[j].x - self.points[i].x) * t,
            self.points[i].y + (self.points[j].y - self.points[i].y) * t,
        );
        let tangent = Vec2::new(
            self.tangents[i].x + (self.tangents[j].x - self.tangents[i].x) * t,
            self.tangents[i].y + (self.tangents[j].y - self.tangents[i].y) * t,
        )
        .normalized();
        let normal = tangent.right_normal();
        let curvature = self.curvature[i] + (self.curvature[j] - self.curvature[i]) * t;
        (p, tangent, normal, curvature, i)
    }

    pub fn elevation_at(&self, s: f32) -> f32 {
        let s = wrap_pos(s, self.total_len);
        let f = s / self.total_len * NUM_SAMPLES as f32;
        let i = (f.floor() as usize) % NUM_SAMPLES;
        let j = (i + 1) % NUM_SAMPLES;
        let t = f - f.floor();
        self.elevation[i] + (self.elevation[j] - self.elevation[i]) * t
    }

    pub fn banking_at(&self, s: f32) -> f32 {
        let s = wrap_pos(s, self.total_len);
        let f = s / self.total_len * NUM_SAMPLES as f32;
        let i = (f.floor() as usize) % NUM_SAMPLES;
        let j = (i + 1) % NUM_SAMPLES;
        let t = f - f.floor();
        self.banking[i] + (self.banking[j] - self.banking[i]) * t
    }

    /// World height for a point on/around the circuit (banked cross-section).
    pub fn world_height(&self, s: f32, lat: f32) -> f32 {
        self.elevation_at(s) + lat * self.banking_at(s).sin()
    }

    #[inline]
    pub fn racing_offset_at(&self, s: f32) -> f32 {
        let s = wrap_pos(s, self.total_len);
        let f = s / self.total_len * NUM_SAMPLES as f32;
        let i = f.floor() as usize % NUM_SAMPLES;
        let j = (i + 1) % NUM_SAMPLES;
        let t = f - f.floor();
        self.racing_offset[i] + (self.racing_offset[j] - self.racing_offset[i]) * t
    }

    #[inline]
    pub fn point_on_track(&self, s: f32, lat: f32) -> Vec2 {
        let (center, _, normal, _, _) = self.point_at(s);
        center.add(normal.scale(lat))
    }

    #[inline]
    pub fn heading_at(&self, s: f32) -> f32 {
        let (_, t, _, _, _) = self.point_at(s);
        t.y.atan2(t.x)
    }

    #[inline]
    pub fn kerb_at(&self, s: f32) -> bool {
        let idx = self.sample_index(s);
        self.kerb[idx] != 0
    }

    pub fn surface_at(&self, s: f32, lat: f32) -> Surface {
        let abs_lat = lat.abs();
        if abs_lat <= self.half_width {
            Surface::Asphalt
        } else if abs_lat <= self.half_width + self.kerb_width {
            if self.kerb_at(s) {
                Surface::Kerb
            } else {
                Surface::Runoff
            }
        } else if abs_lat <= self.half_width + self.kerb_width + self.runoff_width {
            Surface::Runoff
        } else {
            Surface::Barrier
        }
    }

    #[inline]
    pub fn barrier_lat(&self) -> f32 {
        self.half_width + self.kerb_width + self.runoff_width
    }

    /// Project a world position onto the nearest centerline segment.
    pub fn project(&self, pos: Vec2, hint: Option<usize>) -> TrackPos {
        let (start_idx, count) = match hint {
            Some(h) => (h + NUM_SAMPLES - 8, 17),
            None => (0, NUM_SAMPLES),
        };
        let mut best_d2 = f32::INFINITY;
        let mut best_i = 0usize;
        let mut best_t = 0.0f32;
        let mut best_pt = Vec2::new(0.0, 0.0);
        for k in 0..count {
            let i = (start_idx + k) % NUM_SAMPLES;
            let j = (i + 1) % NUM_SAMPLES;
            let a = self.points[i];
            let b = self.points[j];
            let ab = b.sub(a);
            let ab2 = ab.len_sq().max(1e-8);
            let t = clamp(pos.sub(a).dot(ab) / ab2, 0.0, 1.0);
            let p = Vec2::new(a.x + ab.x * t, a.y + ab.y * t);
            let d2 = pos.sub(p).len_sq();
            if d2 < best_d2 {
                best_d2 = d2;
                best_i = i;
                best_t = t;
                best_pt = p;
            }
        }
        // If the local window lost the car (teleport/reset/cut), scan globally.
        if hint.is_some() && best_d2 > 30.0 * 30.0 {
            return self.project(pos, None);
        }
        let j = (best_i + 1) % NUM_SAMPLES;
        let seg_start = self.cum[best_i];
        let seg_len = {
            let mut l = self.cum[j] - seg_start;
            if l <= 0.0 {
                l += self.total_len;
            }
            l
        };
        let s = wrap_pos(seg_start + seg_len * best_t, self.total_len);
        let tangent = self.tangents[best_i]
            .scale(1.0 - best_t)
            .add(self.tangents[j].scale(best_t))
            .normalized();
        let normal = tangent.right_normal();
        let lat = pos.sub(best_pt).dot(normal);
        let curvature = self.curvature[best_i] * (1.0 - best_t) + self.curvature[j] * best_t;
        TrackPos {
            s,
            lat,
            index: best_i,
            tangent,
            normal,
            center: best_pt,
            curvature,
        }
    }

    #[inline]
    pub fn crossed(&self, prev_s: f32, ds: f32, line_s: f32) -> bool {
        if ds <= 0.0 {
            return false;
        }
        let dist = forward_distance(prev_s, line_s, self.total_len);
        dist <= ds + 1e-4 && dist < self.total_len * 0.5
    }

    #[inline]
    pub fn signed_ds(&self, prev_s: f32, new_s: f32) -> f32 {
        wrap_delta(prev_s, new_s, self.total_len)
    }

    /// Flat primitive geometry for the OpenGL 3D renderer.
    /// Header (32 floats):
    /// [0]=n, [1]=total_len, [2]=half_width, [3]=kerb_width, [4]=runoff_width,
    /// [5]=sector1_s, [6]=sector2_s, [7]=pit_entry_s, [8]=pit_exit_s,
    /// [9..12]=zone0 detect/start/end, [12..15]=zone1 detect/start/end,
    /// [15]=circuit_id, [16]=tunnel_start, [17]=tunnel_end, [18]=pit_box_s,
    /// [19]=crossover_s, [20]=max_bank, [21]=base_laps, [22]=pit_speed_kmh,
    /// [23]=elev_min, [24]=elev_max, [25]=time_of_day, [26]=banked flag,
    /// [27]=night flag, [28]=default_rain, [29]=grip_base, [30]=tunnel flag,
    /// [31]=reserved.
    /// Then n x,y pairs, n elevation, n banking, n racing offsets, n kerb flags.
    pub fn geometry_flat(&self) -> Vec<f32> {
        let n = NUM_SAMPLES;
        let info = circuit_info(self.circuit_id);
        let mut out = Vec::with_capacity(32 + n * 6);
        out.extend_from_slice(&[
            n as f32,
            self.total_len,
            self.half_width,
            self.kerb_width,
            self.runoff_width,
            self.sector1_s,
            self.sector2_s,
            self.pit_entry_s,
            self.pit_exit_s,
            self.drs_zones[0].detect_s,
            self.drs_zones[0].start_s,
            self.drs_zones[0].end_s,
            self.drs_zones[1].detect_s,
            self.drs_zones[1].start_s,
            self.drs_zones[1].end_s,
            self.circuit_id as f32,
            self.tunnel_start_s,
            self.tunnel_end_s,
            self.pit_box_s,
            self.crossover_s,
            self.max_bank,
            info.base_laps as f32,
            info.pit_speed_kmh,
            self.elev_min,
            self.elev_max,
            info.time_of_day as f32,
            if info.banked { 1.0 } else { 0.0 },
            if info.night { 1.0 } else { 0.0 },
            info.default_rain,
            info.grip_base,
            if info.tunnel { 1.0 } else { 0.0 },
            0.0,
        ]);
        for p in &self.points {
            out.push(p.x);
            out.push(p.y);
        }
        out.extend_from_slice(&self.elevation);
        out.extend_from_slice(&self.banking);
        out.extend_from_slice(&self.racing_offset);
        for k in &self.kerb {
            out.push(*k as f32);
        }
        out
    }


    pub fn peak_pit_speed(&self) -> f32 {
        circuit_info(self.circuit_id).pit_speed_kmh
    }

    pub fn drs_zone_at(&self, s: f32) -> Option<usize> {
        for (i, z) in self.drs_zones.iter().enumerate() {
            if s >= z.start_s && s <= z.end_s {
                return Some(i);
            }
        }
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn six_circuits_are_finite_and_distinct() {
        let mut lens = Vec::new();
        let mut elevations = Vec::new();
        for id in 0..CIRCUIT_COUNT as u8 {
            let t = Track::with_circuit(id);
            assert!(t.total_len > 1200.0 && t.total_len < 4200.0, "circuit {id} len {}", t.total_len);
            let g = t.geometry_flat();
            assert!(g.iter().all(|v| v.is_finite()));
            assert_eq!(g[0] as usize, NUM_SAMPLES);
            assert_eq!(g[15] as usize, id as usize);
            assert!(t.elevation.iter().all(|v| v.is_finite()));
            assert!(t.banking.iter().all(|v| v.is_finite()));
            let p = t.point_on_track(100.0, 0.0);
            let tp = t.project(p, None);
            assert!((tp.s - 100.0).abs() < 6.0 || (tp.s - t.total_len - 100.0).abs() < 6.0);
            lens.push(t.total_len);
            elevations.push(t.elev_max - t.elev_min);
        }
        // Every circuit has a distinct length.
        for i in 0..lens.len() {
            for j in (i + 1)..lens.len() {
                assert!((lens[i] - lens[j]).abs() > 1.0, "circuits {i} and {j} share length");
            }
        }
        assert!(elevations[2] > 20.0, "mountain circuit must have heavy elevation");
        assert!(elevations[2] > elevations[0] + 15.0);
        let fig = Track::with_circuit(CIRCUIT_FIGURE8);
        assert!(fig.crossover_s > 0.0);
        let harbor = Track::with_circuit(CIRCUIT_HARBOR);
        assert!(harbor.tunnel_end_s > harbor.tunnel_start_s);
        let sunset = Track::with_circuit(CIRCUIT_SUNSET);
        assert!(sunset.max_bank > 0.05);
    }
}
