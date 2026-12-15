//! A 2D affine matrix matching Penpot's six coefficient representation.
//!
//! A point `(x, y)` maps to `(a*x + c*y + e, b*x + d*y + f)`. `lhs.multiply(rhs)`
//! applies `rhs` first and `lhs` second, matching Penpot's multiplication formula.

/// Affine coefficients in Penpot's `(a, b, c, d, e, f)` order.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Matrix {
    pub a: f64,
    pub b: f64,
    pub c: f64,
    pub d: f64,
    pub e: f64,
    pub f: f64,
}

impl Matrix {
    /// Identity transform.
    pub const IDENTITY: Self = Self::new(1.0, 0.0, 0.0, 1.0, 0.0, 0.0);

    /// Construct from Penpot-ordered coefficients.
    pub const fn new(a: f64, b: f64, c: f64, d: f64, e: f64, f: f64) -> Self {
        Self { a, b, c, d, e, f }
    }

    /// Translation by `(x, y)`.
    pub const fn translation(x: f64, y: f64) -> Self {
        Self::new(1.0, 0.0, 0.0, 1.0, x, y)
    }

    /// Scale around the origin.
    pub const fn scale(x: f64, y: f64) -> Self {
        Self::new(x, 0.0, 0.0, y, 0.0, 0.0)
    }

    /// Rotation in degrees, using the reference's positive-angle convention.
    pub fn rotation(degrees: f64) -> Self {
        let radians = degrees.to_radians();
        let (sin, cos) = radians.sin_cos();
        Self::new(cos, sin, -sin, cos, 0.0, 0.0)
    }

    /// Multiply as Penpot does: the resulting transform applies `rhs`, then `self`.
    pub fn multiply(self, rhs: Self) -> Self {
        Self::new(
            self.a * rhs.a + self.c * rhs.b,
            self.b * rhs.a + self.d * rhs.b,
            self.a * rhs.c + self.c * rhs.d,
            self.b * rhs.c + self.d * rhs.d,
            self.a * rhs.e + self.c * rhs.f + self.e,
            self.b * rhs.e + self.d * rhs.f + self.f,
        )
    }

    /// Determinant of the linear 2×2 portion.
    pub fn determinant(self) -> f64 {
        self.a * self.d - self.c * self.b
    }

    /// Return the inverse unless `abs(det) < 1e-4`, matching the reference.
    pub fn inverse(self) -> Option<Self> {
        let det = self.determinant();
        if det.abs() < 1e-4 {
            return None;
        }
        Some(Self::new(
            self.d / det,
            -self.b / det,
            -self.c / det,
            self.a / det,
            (self.c * self.f - self.d * self.e) / det,
            (self.b * self.e - self.a * self.f) / det,
        ))
    }

    /// Transform a point using Penpot's point convention.
    pub fn transform_point(self, point: crate::point::Point) -> crate::point::Point {
        crate::point::Point::new(
            point.x * self.a + point.y * self.c + self.e,
            point.x * self.b + point.y * self.d + self.f,
        )
    }

    /// Component-wise absolute comparison, matching the reference's `m-equal`.
    pub fn approx_eq(self, other: Self, threshold: f64) -> bool {
        [self.a, self.b, self.c, self.d, self.e, self.f]
            .into_iter()
            .zip([other.a, other.b, other.c, other.d, other.e, other.f])
            .all(|(left, right)| (left - right).abs() <= threshold)
    }
}
