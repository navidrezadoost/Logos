//! Axis-aligned rectangles with Penpot-compatible construction and hit testing.

use crate::{Bounds, Point};

const MIN_DIMENSION: f64 = 0.01;
const EDGE_TOLERANCE: f64 = 1e-4;

/// Axis-aligned rectangle. Cached edges stay private and constructors keep them consistent.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Rect {
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    x1: f64,
    y1: f64,
    x2: f64,
    y2: f64,
}

impl Rect {
    /// Penpot's minimum-size default rectangle.
    pub const EMPTY: Self = Self {
        x: 0.0,
        y: 0.0,
        width: MIN_DIMENSION,
        height: MIN_DIMENSION,
        x1: 0.0,
        y1: 0.0,
        x2: MIN_DIMENSION,
        y2: MIN_DIMENSION,
    };

    /// Construct from origin and size. Non-finite inputs return the reference default;
    /// finite widths and heights clamp independently to at least `0.01`.
    pub fn new(x: f64, y: f64, width: f64, height: f64) -> Self {
        if !(x.is_finite() && y.is_finite() && width.is_finite() && height.is_finite()) {
            return Self::EMPTY;
        }
        let width = width.max(MIN_DIMENSION);
        let height = height.max(MIN_DIMENSION);
        Self {
            x,
            y,
            width,
            height,
            x1: x,
            y1: y,
            x2: x + width,
            y2: y + height,
        }
    }

    /// Construct and normalize from two opposite corners.
    pub fn from_corners(first: Point, second: Point) -> Self {
        if !(first.x.is_finite()
            && first.y.is_finite()
            && second.x.is_finite()
            && second.y.is_finite())
        {
            return Self::EMPTY;
        }
        Self::new(
            first.x.min(second.x),
            first.y.min(second.y),
            (first.x - second.x).abs(),
            (first.y - second.y).abs(),
        )
    }

    /// Construct the smallest axis-aligned rectangle covering points.
    /// Empty or non-finite point lists return `None`.
    pub fn from_points(points: &[Point]) -> Option<Self> {
        Self::enclosing(points.iter().copied())
    }

    /// Compute an axis-aligned enclosure for exactly four corners.
    pub fn from_bounds(points: &[Point; 4]) -> Option<Self> {
        Self::enclosing(points.iter().copied())
    }

    fn enclosing(points: impl Iterator<Item = Point>) -> Option<Self> {
        let mut points = points;
        let first = points.next()?;
        if !(first.x.is_finite() && first.y.is_finite()) {
            return None;
        }
        let (mut min_x, mut min_y, mut max_x, mut max_y) = (first.x, first.y, first.x, first.y);
        for point in points {
            if !(point.x.is_finite() && point.y.is_finite()) {
                return None;
            }
            min_x = min_x.min(point.x);
            min_y = min_y.min(point.y);
            max_x = max_x.max(point.x);
            max_y = max_y.max(point.y);
        }
        Some(Self::new(min_x, min_y, max_x - min_x, max_y - min_y))
    }

    /// Union a collection of rectangles. Empty collections return `None`.
    pub fn union(rectangles: &[Self]) -> Option<Self> {
        let first = *rectangles.first()?;
        let (mut min_x, mut min_y, mut max_x, mut max_y) = (first.x1, first.y1, first.x2, first.y2);
        for rect in &rectangles[1..] {
            min_x = min_x.min(rect.x1);
            min_y = min_y.min(rect.y1);
            max_x = max_x.max(rect.x2);
            max_y = max_y.max(rect.y2);
        }
        if !(min_x.is_finite() && min_y.is_finite() && max_x.is_finite() && max_y.is_finite()) {
            return None;
        }
        Some(Self::new(min_x, min_y, max_x - min_x, max_y - min_y))
    }

    /// Rect point order matches `rect->points`: TL, TR, BR, BL.
    pub fn points(self) -> [Point; 4] {
        [
            Point::new(self.x1, self.y1),
            Point::new(self.x2, self.y1),
            Point::new(self.x2, self.y2),
            Point::new(self.x1, self.y2),
        ]
    }

    /// Center point.
    pub fn center(self) -> Point {
        Point::new(self.x + self.width / 2.0, self.y + self.height / 2.0)
    }

    /// Whether this rectangle contains a point, including the source's 1e-4 edge window.
    pub fn contains_point(self, point: Point) -> bool {
        (point.x > self.x1 || almost_equal(point.x, self.x1))
            && (point.x < self.x2 || almost_equal(point.x, self.x2))
            && (point.y > self.y1 || almost_equal(point.y, self.y1))
            && (point.y < self.y2 || almost_equal(point.y, self.y2))
    }

    /// Whether all edges of `other` lie inside this rectangle; comparisons are exact.
    pub fn contains_rect(self, other: Self) -> bool {
        other.x1 >= self.x1 && other.x2 <= self.x2 && other.y1 >= self.y1 && other.y2 <= self.y2
    }

    /// Whether rectangles overlap, counting touching edges and the source edge window.
    pub fn overlaps(self, other: Self) -> bool {
        (self.x2 > other.x1 || almost_equal(self.x2, other.x1))
            && (other.x2 >= self.x1 || almost_equal(other.x2, self.x1))
            && (other.y1 <= self.y2 || almost_equal(other.y1, self.y2))
            && (self.y1 <= other.y2 || almost_equal(self.y1, other.y2))
    }

    /// Apply the reference's `clip-rect` semantics. Reversed clipped corners normalize,
    /// so disjoint inputs return a gap rectangle rather than an empty result.
    pub fn clip(self, other: Self) -> Self {
        Self::from_corners(
            Point::new(self.x1.max(other.x1), self.y1.max(other.y1)),
            Point::new(self.x2.min(other.x2), self.y2.min(other.y2)),
        )
    }

    /// Transform all four corners and retain their orientation.
    pub fn transformed_bounds(self, matrix: crate::Matrix) -> Bounds {
        Bounds::new(self.points().map(|point| point.transform(matrix)))
    }

    /// Explicit component-wise comparison using a caller-selected tolerance.
    pub fn approx_eq(self, other: Self, tolerance: f64) -> bool {
        (self.x - other.x).abs() <= tolerance
            && (self.y - other.y).abs() <= tolerance
            && (self.width - other.width).abs() <= tolerance
            && (self.height - other.height).abs() <= tolerance
    }

    pub const fn x(self) -> f64 {
        self.x
    }
    pub const fn y(self) -> f64 {
        self.y
    }
    pub const fn width(self) -> f64 {
        self.width
    }
    pub const fn height(self) -> f64 {
        self.height
    }
    pub const fn x1(self) -> f64 {
        self.x1
    }
    pub const fn y1(self) -> f64 {
        self.y1
    }
    pub const fn x2(self) -> f64 {
        self.x2
    }
    pub const fn y2(self) -> f64 {
        self.y2
    }
}

impl Default for Rect {
    fn default() -> Self {
        Self::EMPTY
    }
}

fn almost_equal(first: f64, second: f64) -> bool {
    (first - second).abs() < EDGE_TOLERANCE
}
