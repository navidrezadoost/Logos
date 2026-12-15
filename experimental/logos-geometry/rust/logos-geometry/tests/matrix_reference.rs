use logos_geometry::{Matrix, Point};

#[test]
fn source_backed_golden_values_match() {
    assert_eq!(
        Matrix::IDENTITY.multiply(Matrix::IDENTITY),
        Matrix::IDENTITY
    );
    assert_eq!(
        Matrix::new(2.0, 3.0, 4.0, 5.0, 6.0, 7.0)
            .multiply(Matrix::new(11.0, 13.0, 17.0, 19.0, 23.0, 29.0)),
        Matrix::new(74.0, 98.0, 110.0, 146.0, 168.0, 221.0)
    );
    assert_eq!(
        Matrix::translation(2.0, 10.0).multiply(Matrix::translation(17.0, 19.0)),
        Matrix::translation(19.0, 29.0)
    );
    assert_eq!(
        Matrix::scale(2.0, 3.0).multiply(Matrix::scale(5.0, 7.0)),
        Matrix::scale(10.0, 21.0)
    );
    assert_eq!(
        Matrix::new(2.0, 3.0, 4.0, 5.0, 6.0, 7.0).transform_point(Point { x: 11.0, y: 13.0 }),
        Point { x: 80.0, y: 105.0 }
    );
    assert_eq!(
        Matrix::new(2.0, 3.0, 4.0, 5.0, 6.0, 7.0).inverse(),
        Some(Matrix::new(-2.5, 1.5, 2.0, -1.0, 1.0, -2.0))
    );
}
