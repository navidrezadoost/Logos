//! Point values and the source-backed point operations used by this geometry slice.

use crate::matrix::Matrix;

/// A two-dimensional point using Penpot's `f64` coordinate precision.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct Point {
    pub x: f64,
    pub y: f64,
}

impl Point {
    /// Construct a point without normalizing coordinates.
    pub const fn new(x: f64, y: f64) -> Self {
        Self { x, y }
    }

    /// Add coordinates component-wise.
    pub fn add(self, other: Self) -> Self {
        Self::new(self.x + other.x, self.y + other.y)
    }

    /// Subtract coordinates component-wise.
    pub fn subtract(self, other: Self) -> Self {
        Self::new(self.x - other.x, self.y - other.y)
    }

    /// Multiply coordinates component-wise.
    pub fn multiply(self, other: Self) -> Self {
        Self::new(self.x * other.x, self.y * other.y)
    }

    /// Euclidean distance, using the platform's hypot operation.
    pub fn distance(self, other: Self) -> f64 {
        (self.x - other.x).hypot(self.y - other.y)
    }

    /// Component-wise absolute comparison with a caller-selected tolerance.
    pub fn approx_eq(self, other: Self, tolerance: f64) -> bool {
        (self.x - other.x).abs() <= tolerance && (self.y - other.y).abs() <= tolerance
    }

    /// Transform this point using the canonical Penpot affine matrix.
    pub fn transform(self, matrix: Matrix) -> Self {
        matrix.transform_point(self)
    }
}
