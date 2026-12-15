use logos_geometry::{Bounds, Matrix, Point, Rect};

const SEED: u64 = 0x4c4f_474f_5350_3034;
const ITERATIONS: usize = 10_000;

struct Rng(u64);

impl Rng {
    fn next(&mut self) -> u64 {
        self.0 = self
            .0
            .wrapping_mul(6_364_136_223_846_793_005)
            .wrapping_add(1_442_695_040_888_963_407);
        self.0
    }

    fn coordinate(&mut self) -> f64 {
        ((self.next() >> 32) as i32 % 100_000) as f64 / 100.0
    }

    fn dimension(&mut self) -> f64 {
        (self.next() % 100_000 + 1) as f64 / 100.0
    }
}

#[test]
fn seeded_geometry_metamorphic_properties() {
    let mut rng = Rng(SEED);
    for iteration in 0..ITERATIONS {
        let point_a = Point::new(rng.coordinate(), rng.coordinate());
        let point_b = Point::new(rng.coordinate(), rng.coordinate());
        let translation = Point::new(rng.coordinate(), rng.coordinate());

        let distance = point_a.distance(point_b);
        let moved_distance = point_a.add(translation).distance(point_b.add(translation));
        assert!(
            (distance - moved_distance).abs() <= 1e-9 * distance.max(1.0),
            "seed={SEED:#x} iteration={iteration}: distance translation invariance"
        );

        let first = Point::new(rng.coordinate(), rng.coordinate());
        let second = Point::new(rng.coordinate(), rng.coordinate());
        let normalized = Rect::from_corners(first, second);
        let normalized_again = Rect::from_corners(
            Point::new(normalized.x2(), normalized.y2()),
            Point::new(normalized.x1(), normalized.y1()),
        );
        assert_eq!(
            normalized, normalized_again,
            "seed={SEED:#x} iteration={iteration}: normalization idempotence"
        );

        let rect_a = Rect::new(
            rng.coordinate(),
            rng.coordinate(),
            rng.dimension(),
            rng.dimension(),
        );
        let rect_b = Rect::new(
            rng.coordinate(),
            rng.coordinate(),
            rng.dimension(),
            rng.dimension(),
        );
        let union_ab = Rect::union(&[rect_a, rect_b]).unwrap();
        let union_ba = Rect::union(&[rect_b, rect_a]).unwrap();
        assert!(
            union_ab.approx_eq(union_ba, 1e-9),
            "seed={SEED:#x} iteration={iteration}: union commutativity"
        );
        assert_eq!(
            rect_a,
            Rect::new(rect_a.x(), rect_a.y(), rect_a.width(), rect_a.height())
        );
        assert_eq!(
            rect_b,
            Rect::new(rect_b.x(), rect_b.y(), rect_b.width(), rect_b.height())
        );

        assert_eq!(
            rect_a.overlaps(rect_b),
            rect_b.overlaps(rect_a),
            "seed={SEED:#x} iteration={iteration}: overlap symmetry"
        );

        let angle = (rng.next() % 36_000) as f64 / 100.0;
        let matrix = Matrix::translation(translation.x, translation.y)
            .multiply(Matrix::rotation(angle))
            .multiply(Matrix::scale(0.25 + rng.dimension() / 10_000.0, 0.25));
        let original = rect_a.transformed_bounds(matrix);
        let identity = rect_a.transformed_bounds(Matrix::IDENTITY);
        assert!(identity.to_rect().unwrap().approx_eq(rect_a, 1e-10));
        let aabb = original
            .to_rect()
            .expect("finite matrix and input must stay finite");
        for corner in original.corners() {
            assert!(aabb.contains_point(*corner));
        }
        assert!(original
            .corners()
            .iter()
            .all(|point| point.x.is_finite() && point.y.is_finite()));

        let as_bounds = Bounds::from_rect(rect_a).transformed(matrix);
        let bounds_union = Bounds::union(&[original, as_bounds]).unwrap();
        assert!(bounds_union.to_rect().unwrap().approx_eq(
            Rect::union(&[aabb, as_bounds.to_rect().unwrap()]).unwrap(),
            1e-10
        ));
    }
}
