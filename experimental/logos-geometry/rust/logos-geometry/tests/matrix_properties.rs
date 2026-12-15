use logos_geometry::{Matrix, Point};

fn seeded(seed: &mut u64) -> f64 {
    *seed = seed
        .wrapping_mul(6364136223846793005)
        .wrapping_add(1442695040888963407);
    ((*seed >> 11) as f64 / ((1u64 << 53) as f64)) * 20.0 - 10.0
}

fn near(a: Matrix, b: Matrix, epsilon: f64) -> bool {
    a.approx_eq(b, epsilon)
}

#[test]
fn seeded_algebraic_properties() {
    let mut seed = 0x0030_03A6_FF1_u64;
    for _ in 0..5000 {
        let (a, b, c, d, e, f) = (
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
        );
        let m = Matrix::new(a, b, c, d, e, f);
        assert!(near(m.multiply(Matrix::IDENTITY), m, 1e-12));
        assert!(near(Matrix::IDENTITY.multiply(m), m, 1e-12));
        assert_eq!(m.determinant(), a * d - c * b);
        let p = Point {
            x: seeded(&mut seed),
            y: seeded(&mut seed),
        };
        let nested = Matrix::translation(3.0, -5.0)
            .multiply(m)
            .transform_point(p);
        let sequential = Matrix::translation(3.0, -5.0).transform_point(m.transform_point(p));
        assert!((nested.x - sequential.x).abs() < 1e-10 && (nested.y - sequential.y).abs() < 1e-10);
        if m.determinant().abs() > 0.1 {
            let reconstructed = m.multiply(m.inverse().unwrap());
            assert!(near(reconstructed, Matrix::IDENTITY, 1e-9));
        }
        let lhs = Matrix::new(
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
        );
        let rhs = Matrix::new(
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
        );
        let third = Matrix::new(
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
            seeded(&mut seed),
        );
        assert!(near(
            lhs.multiply(rhs).multiply(third),
            lhs.multiply(rhs.multiply(third)),
            1e-10
        ));
        assert!(
            m.a.is_finite()
                && m.b.is_finite()
                && m.c.is_finite()
                && m.d.is_finite()
                && m.e.is_finite()
                && m.f.is_finite()
        );
        let original = m;
        let _ = m.multiply(rhs);
        assert_eq!(m, original);
    }
}
