use logos_geometry::{Bounds, Matrix, Point, Rect};

#[test]
fn points_match_reference_component_operations() {
    let left = Point::new(1.0, 2.0);
    let right = Point::new(2.0, 3.0);
    assert_eq!(left.add(right), Point::new(3.0, 5.0));
    assert_eq!(left.subtract(right), Point::new(-1.0, -1.0));
    assert_eq!(
        Point::new(-2.0, 3.0).multiply(Point::new(4.0, -5.0)),
        Point::new(-8.0, -15.0)
    );
    assert_eq!(left.distance(Point::new(4.0, 6.0)), 5.0);
}

#[test]
fn rectangles_clamp_dimensions_and_keep_all_edges_consistent() {
    let rect = Rect::new(2.0, 3.0, 0.0, -4.0);
    assert_eq!(
        (rect.x(), rect.y(), rect.width(), rect.height()),
        (2.0, 3.0, 0.01, 0.01)
    );
    assert_eq!(
        (rect.x1(), rect.y1(), rect.x2(), rect.y2()),
        (2.0, 3.0, 2.01, 3.01)
    );
    assert_eq!(Rect::new(f64::INFINITY, 1.0, 1.0, 1.0), Rect::default());
}

#[test]
fn non_finite_geometry_matches_reference_fallbacks_and_propagation() {
    assert_eq!(Rect::new(f64::NAN, 1.0, 2.0, 3.0), Rect::default());
    assert_eq!(Rect::new(1.0, 2.0, f64::INFINITY, 3.0), Rect::default());
    assert_eq!(
        Rect::from_points(&[Point::new(0.0, 1.0), Point::new(f64::NAN, 2.0)]),
        None
    );
    assert_eq!(
        Rect::from_bounds(&[
            Point::new(0.0, 0.0),
            Point::new(1.0, 0.0),
            Point::new(f64::INFINITY, 1.0),
            Point::new(0.0, 1.0),
        ]),
        None
    );
    assert!(Point::new(f64::NAN, 0.0)
        .add(Point::new(1.0, 2.0))
        .x
        .is_nan());
}

#[test]
fn rectangle_hit_testing_preserves_reference_epsilon_rules() {
    let rect = Rect::new(0.0, 0.0, 10.0, 10.0);
    assert!(rect.contains_point(Point::new(10.00005, 5.0)));
    assert!(!rect.contains_point(Point::new(10.0002, 5.0)));
    assert!(rect.overlaps(Rect::new(10.00005, 0.0, 5.0, 5.0)));
    assert!(rect.contains_rect(Rect::new(2.0, 3.0, 4.0, 5.0)));
    assert!(!rect.contains_rect(Rect::new(9.0, 9.0, 2.0, 2.0)));
}

#[test]
fn clip_preserves_penpot_disjoint_corner_normalization() {
    let left = Rect::new(0.0, 0.0, 10.0, 10.0);
    let right = Rect::new(20.0, 0.0, 5.0, 5.0);
    assert_eq!(left.clip(right), Rect::new(10.0, 0.0, 10.0, 5.0));
}

#[test]
fn transformed_rect_keeps_oriented_bounds_and_aabb_is_separate() {
    let rect = Rect::new(0.0, 0.0, 10.0, 20.0);
    let bounds = rect.transformed_bounds(Matrix::rotation(90.0));
    assert_eq!(bounds.corners().len(), 4);
    let aabb = bounds.to_rect().unwrap();
    assert!(aabb.approx_eq(Rect::new(-20.0, 0.0, 20.0, 10.0), 1e-14));
    assert_eq!(Bounds::from_rect(rect).to_rect(), Some(rect));
}
