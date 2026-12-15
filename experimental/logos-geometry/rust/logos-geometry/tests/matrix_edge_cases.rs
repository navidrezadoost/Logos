use logos_geometry::Matrix;

#[test]
fn singularity_threshold_matches_reference_boundary() {
    assert!(Matrix::scale(0.005, 0.005).inverse().is_none());
    assert!(Matrix::scale(0.01, 0.01).inverse().is_some());
    assert!(Matrix::scale(0.0, 1.0).inverse().is_none());
}

#[test]
fn negative_and_zero_scales_are_preserved() {
    assert_eq!(
        Matrix::scale(-2.0, 3.0),
        Matrix::new(-2.0, 0.0, 0.0, 3.0, 0.0, 0.0)
    );
    assert_eq!(Matrix::scale(0.0, 0.0).determinant(), 0.0);
}

#[test]
fn non_finite_values_follow_ieee_arithmetic_without_normalization() {
    let matrix = Matrix::translation(f64::INFINITY, 0.0);
    let transformed = matrix.transform_point(logos_geometry::Point { x: 0.0, y: 1.0 });
    assert!(transformed.x.is_infinite() && transformed.x.is_sign_positive());
    assert_eq!(transformed.y, 1.0);
    assert!(!Matrix::IDENTITY.approx_eq(matrix, 1.0));
}
