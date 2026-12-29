//! Closed spline circuit: geometry, surfaces, racing line, sectors, DRS zones.

use crate::math::{clamp, forward_distance, wrap_delta, wrap_pos, Vec2};

pub const NUM_SAMPLES: usize = 512;
pub const HALF_WIDTH: f32 = 7.0;
pub const KERB_WIDTH: f32 = 1.25;
pub const RUNOFF_WIDTH: f32 = 12.0;
pub const NUM_CHECKPOINTS: usize = 16;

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
            Surface::Kerb => 0.95,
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

pub struct Track {
    pub points: Vec<Vec2>,
    pub tangents: Vec<Vec2>,
    pub normals: Vec<Vec2>,
    pub cum: Vec<f32>,
    pub curvature: Vec<f32>,
    pub racing_offset: Vec<f32>,
    pub kerb: Vec<u8>,
    pub total_len: f32,
    pub half_width: f32,
    pub kerb_width: f32,
    pub runoff_width: f32,
    pub sector1_s: f32,
    pub sector2_s: f32,
    pub drs_zones: [DrsZone; 2],
    pub pit_entry_s: f32,
    pub pit_exit_s: f32,
    pub checkpoints: [f32; NUM_CHECKPOINTS],
}

impl Track {
    pub fn new() -> Self {
        // Clockwise circuit, start/finish on the main straight heading +x.
        // Hand-tuned F1-style layout: long main straight, fast right-hand sweep,
        // esses, long back straight, and a technical final sector.
        let ctrl: [Vec2; 19] = [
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
        ];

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

        // Cumulative arc length of the dense polyline.
        let dn = dense.len();
        let mut dense_cum = Vec::with_capacity(dn + 1);
        dense_cum.push(0.0f32);
        for i in 0..dn {
            let d = dense[(i + 1) % dn].sub(dense[i]).len();
            dense_cum.push(dense_cum[i] + d);
        }
        let total_len = *dense_cum.last().unwrap_or(&1.0);

        // Uniformly resample the closed loop at NUM_SAMPLES points.
        let mut points = Vec::with_capacity(NUM_SAMPLES);
        let mut j = 0usize;
        for k in 0..NUM_SAMPLES {
            let target = total_len * (k as f32 / NUM_SAMPLES as f32);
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
        let total_len = *cum.last().unwrap_or(&1.0);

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

        // Signed curvature (+ = right-hand turn in screen coords).
        let mut curvature = Vec::with_capacity(NUM_SAMPLES);
        let mut raw_c = vec![0.0f32; NUM_SAMPLES];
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
            let ds = (total_len / NUM_SAMPLES as f32).max(0.5);
            raw_c[i] = da / ds;
        }
        for i in 0..NUM_SAMPLES {
            let mut s = 0.0;
            for k in -2i32..=2 {
                let idx = (i as i32 + k + NUM_SAMPLES as i32) as usize % NUM_SAMPLES;
                s += raw_c[idx];
            }
            curvature.push(s / 5.0);
        }

        // Kerbs on corner sections only.
        let kerb: Vec<u8> = curvature
            .iter()
            .map(|&c| if c.abs() > 0.012 { 1u8 } else { 0u8 })
            .collect();

        // Racing line: move toward the inside of each corner, then smooth.
        let max_offset = HALF_WIDTH - 2.0;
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
            points,
            tangents,
            normals,
            cum,
            curvature,
            racing_offset: racing,
            kerb,
            total_len,
            half_width: HALF_WIDTH,
            kerb_width: KERB_WIDTH,
            runoff_width: RUNOFF_WIDTH,
            sector1_s: total_len / 3.0,
            sector2_s: total_len * 2.0 / 3.0,
            drs_zones: [DrsZone { detect_s: 0.0, start_s: 0.0, end_s: 0.0 }; 2],
            pit_entry_s: 0.0,
            pit_exit_s: 0.0,
            checkpoints: [0.0; NUM_CHECKPOINTS],
        };

        // Main straight DRS zone: detect after final corner, activate after S/F.
        track.drs_zones[0] = DrsZone {
            detect_s: wrap_pos(total_len - 80.0, total_len),
            start_s: 42.0,
            end_s: 380.0,
        };
        // Back straight DRS zone.
        track.drs_zones[1] = DrsZone {
            detect_s: 945.0,
            start_s: 1015.0,
            end_s: 1325.0,
        };
        track.pit_entry_s = total_len - 105.0;
        track.pit_exit_s = 95.0;

        // Evenly spaced anti-shortcut checkpoints, all strictly after the S/F line.
        for i in 0..NUM_CHECKPOINTS {
            track.checkpoints[i] = total_len * (i as f32 + 1.0) / (NUM_CHECKPOINTS as f32 + 1.0);
        }
        track
    }

    #[inline]
    pub fn sample_index(&self, s: f32) -> usize {
        let s = wrap_pos(s, self.total_len);
        // Uniform samples (nearly uniform arc length) -> direct index plus refine.
        let mut idx = ((s / self.total_len) * NUM_SAMPLES as f32) as usize;
        if idx >= NUM_SAMPLES {
            idx = 0;
        }
        // Refine to nearest cum entry around idx.
        for _ in 0..3 {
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
                // Only the inside apex gets a kerb; outside of corner is runoff.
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
    /// `hint` is the last known sample index; a global search is done if None.
    pub fn project(&self, pos: Vec2, hint: Option<usize>) -> TrackPos {
        let (start_idx, count) = match hint {
            Some(h) => {
                // Search a wide window around the hint first.
                (h + NUM_SAMPLES - 24, 49)
            }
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
        // If the hint window produced a far projection, fall back to a global scan.
        if hint.is_some() && best_d2 > 100.0 * 100.0 {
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
        let curvature =
            self.curvature[best_i] * (1.0 - best_t) + self.curvature[j] * best_t;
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

    /// True if a small forward movement `ds` from `prev_s` passes `line_s`.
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

    /// Flat primitive geometry for the Android canvas renderer.
    /// Layout:
    /// [0]=n, [1]=total_len, [2]=half_width, [3]=kerb_width, [4]=runoff_width,
    /// [5]=sector1_s, [6]=sector2_s, [7]=pit_entry_s, [8]=pit_exit_s,
    /// [9..12]=zone0 (detect,start,end), [12..15]=zone1,
    /// [15]=reserved,
    /// [16 .. 16+2n] = centerline x,y pairs,
    /// then n racing offsets, then n kerb flags.
    pub fn geometry_flat(&self) -> Vec<f32> {
        let n = NUM_SAMPLES;
        let mut out = Vec::with_capacity(16 + n * 4);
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
            0.0,
        ]);
        for p in &self.points {
            out.push(p.x);
            out.push(p.y);
        }
        out.extend_from_slice(&self.racing_offset);
        for k in &self.kerb {
            out.push(*k as f32);
        }
        out
    }

    /// DRS zone whose activation window contains s, if any.
    pub fn drs_zone_at(&self, s: f32) -> Option<usize> {
        for (i, z) in self.drs_zones.iter().enumerate() {
            if s >= z.start_s && s <= z.end_s {
                return Some(i);
            }
        }
        None
    }
}
