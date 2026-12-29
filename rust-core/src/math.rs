//! Tiny f32 vector math helpers for the racing simulation (no dependencies).

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Vec2 {
    pub x: f32,
    pub y: f32,
}

impl Vec2 {
    #[inline]
    pub const fn new(x: f32, y: f32) -> Self {
        Self { x, y }
    }

    #[inline]
    pub fn add(self, o: Vec2) -> Vec2 {
        Vec2::new(self.x + o.x, self.y + o.y)
    }

    #[inline]
    pub fn sub(self, o: Vec2) -> Vec2 {
        Vec2::new(self.x - o.x, self.y - o.y)
    }

    #[inline]
    pub fn scale(self, s: f32) -> Vec2 {
        Vec2::new(self.x * s, self.y * s)
    }

    #[inline]
    pub fn dot(self, o: Vec2) -> f32 {
        self.x * o.x + self.y * o.y
    }

    #[inline]
    pub fn len_sq(self) -> f32 {
        self.dot(self)
    }

    #[inline]
    pub fn len(self) -> f32 {
        self.len_sq().sqrt()
    }

    #[inline]
    pub fn normalized(self) -> Vec2 {
        let l = self.len();
        if l > 1e-6 {
            self.scale(1.0 / l)
        } else {
            Vec2::new(1.0, 0.0)
        }
    }

    /// Right-hand perpendicular for screen coordinates (x right, y down).
    #[inline]
    pub fn right_normal(self) -> Vec2 {
        Vec2::new(-self.y, self.x)
    }
}

#[inline]
pub fn clamp(v: f32, lo: f32, hi: f32) -> f32 {
    if v < lo {
        lo
    } else if v > hi {
        hi
    } else {
        v
    }
}

#[inline]
pub fn lerp(a: f32, b: f32, t: f32) -> f32 {
    a + (b - a) * t
}

#[inline]
pub fn wrap_angle(a: f32) -> f32 {
    let two_pi = std::f32::consts::TAU;
    let mut r = a % two_pi;
    if r > std::f32::consts::PI {
        r -= two_pi;
    } else if r < -std::f32::consts::PI {
        r += two_pi;
    }
    r
}

#[inline]
pub fn angle_delta(target: f32, current: f32) -> f32 {
    wrap_angle(target - current)
}

#[inline]
pub fn wrap_pos(v: f32, len: f32) -> f32 {
    if len <= 0.0 {
        return 0.0;
    }
    let mut r = v % len;
    if r < 0.0 {
        r += len;
    }
    r
}

/// Signed shortest delta on a closed loop.
#[inline]
pub fn wrap_delta(from: f32, to: f32, len: f32) -> f32 {
    if len <= 0.0 {
        return 0.0;
    }
    let mut d = to - from;
    let half = len * 0.5;
    if d > half {
        d -= len;
    } else if d < -half {
        d += len;
    }
    d
}

#[inline]
pub fn forward_distance(prev_s: f32, line_s: f32, len: f32) -> f32 {
    let mut d = line_s - prev_s;
    if d <= 0.0 {
        d += len;
    }
    d
}

#[inline]
pub fn smoothstep(edge0: f32, edge1: f32, x: f32) -> f32 {
    let t = clamp((x - edge0) / (edge1 - edge0), 0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}
