use logos_geometry::{Matrix, Point};
use std::hint::black_box;
use std::time::Instant;

fn run(name: &str, mut f: impl FnMut(u64), iterations: u64) {
    for index in 0..50_000 {
        f(index);
    }
    let mut samples = Vec::with_capacity(nine_samples());
    for sample in 0..nine_samples() {
        let start = Instant::now();
        for index in 0..iterations {
            f(index.wrapping_add(_sample_offset(sample)));
        }
        samples.push(start.elapsed());
    }
    samples.sort();
    let median = samples[4];
    let p90 = samples[8];
    let ns = median.as_nanos() as f64 / iterations as f64;
    println!("{name}: iterations/sample={iterations} samples=9 median_ns/op={ns:.2} p90_sample={:?} ops/s={:.0} allocations/op=0 (value-only core; no allocation instrumentation)", p90, 1e9/ns);
}

fn _sample_offset(sample: usize) -> u64 {
    sample as u64 * 97
}

const fn nine_samples() -> usize {
    9
}

fn main() {
    let matrices: Vec<Matrix> = (0..1024)
        .map(|index| {
            let scale = 1.0 + index as f64 * 0.0001;
            Matrix::new(
                1.2 * scale,
                -0.4,
                0.7,
                2.1,
                18.0 + index as f64,
                -9.0 - index as f64 * 0.5,
            )
        })
        .collect();
    let points: Vec<Point> = (0..1024)
        .map(|index| Point {
            x: 14.0 + index as f64 * 0.25,
            y: -3.0 - index as f64 * 0.5,
        })
        .collect();
    run(
        "general_multiply",
        |index| {
            let a = black_box(matrices[index as usize % matrices.len()]);
            let b = black_box(matrices[(index as usize * 7 + 3) % matrices.len()]);
            black_box(a.multiply(b));
        },
        1_000_000,
    );
    run(
        "identity_multiply",
        |index| {
            let a = black_box(matrices[index as usize % matrices.len()]);
            black_box(a.multiply(black_box(Matrix::IDENTITY)));
        },
        1_000_000,
    );
    run(
        "repeated_composition_16",
        |index| {
            let mut value = Matrix::IDENTITY;
            for step in 0..16 {
                value = value.multiply(black_box(
                    matrices[(index as usize + step) % matrices.len()],
                ));
            }
            black_box(value);
        },
        100_000,
    );
    run(
        "point_transform",
        |index| {
            let matrix = black_box(matrices[index as usize % matrices.len()]);
            let point = black_box(points[(index as usize * 13 + 5) % points.len()]);
            black_box(matrix.transform_point(point));
        },
        1_000_000,
    );
}
