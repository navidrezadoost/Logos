//! Ordered four-corner bounds for transformed geometry.

use crate::{Matrix, Point, Rect};

/// Four transformed points in top-left, top-right, bottom-right, bottom-left order.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Bounds {
    corners: [Point; 4],
}

impl Bounds {
    pub const fn new(corners: [Point; 4]) -> Self {
        Self { corners }
    }

    pub fn from_rect(rect: Rect) -> Self {
        Self::new(rect.points())
    }

    pub const fn corners(&self) -> &[Point; 4] {
        &self.corners
    }

    /// Transform each corner without flattening rotation or reflection to an AABB.
    pub fn transformed(self, matrix: Matrix) -> Self {
        Self::new(self.corners.map(|point| point.transform(matrix)))
    }

    /// Return the axis-aligned enclosure, or `None` when any corner is non-finite.
    pub fn to_rect(self) -> Option<Rect> {
        Rect::from_bounds(&self.corners)
    }

    /// Join bounds through the reference sequence: bounds->rect, join-rects, rect->points.
    pub fn union(bounds: &[Self]) -> Option<Self> {
        let mut joined: Option<Rect> = None;
        for bound in bounds {
            let rect = bound.to_rect()?;
            joined = Some(match joined {
                Some(current) => Rect::union(&[current, rect])?,
                None => rect,
            });
        }
        let joined = joined?;
        Some(Self::from_rect(joined))
    }
}
