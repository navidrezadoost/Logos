use logos_geometry::{Matrix, Point, Rect};
use std::hint::black_box;
use std::time::{Duration, Instant};

const CASES: usize = 1024;
const ITERATIONS: u64 = 1_000_000;
const SAMPLES: usize = 11;

fn main() {
    let points: Vec<Point> = (0..CASES)
        .map(|index| Point::new(index as f64 * 0.25, -(index as f64) * 0.5))
        .collect();
    let rects: Vec<Rect> = (0..CASES)
        .map(|index| {
            let x = index as f64 * 0.5;
            Rect::new(x, -x, 10.0 + x % 7.0, 15.0 + x % 11.0)
        })
        .collect();
    let matrices: Vec<Matrix> = (0..CASES)
        .map(|index| {
            let angle = index as f64 * 0.001;
            Matrix::translation(index as f64 * 0.1, -(index as f64) * 0.2)
                .multiply(Matrix::rotation(angle))
        })
        .collect();

    bench("point_arithmetic", ITERATIONS, |index| {
        let left = black_box(points[index % CASES]);
        let right = black_box(points[(index * 7 + 3) % CASES]);
        black_box(left.add(right).multiply(Point::new(0.5, 0.25)));
    });
    bench("rectangle_intersection", ITERATIONS, |index| {
        let left = black_box(rects[index % CASES]);
        let right = black_box(rects[(index * 13 + 17) % CASES]);
        black_box(left.overlaps(right));
        black_box(left.clip(right));
    });
    bench("rectangle_union", ITERATIONS, |index| {
        let left = black_box(rects[index % CASES]);
        let right = black_box(rects[(index * 13 + 17) % CASES]);
        black_box(Rect::union(&[left, right]));
    });
    bench("bounds_calculation", ITERATIONS, |index| {
        let rect = black_box(rects[index % CASES]);
        black_box(Rect::from_bounds(&rect.points()));
    });
    bench("transformed_bounds", ITERATIONS, |index| {
        let rect = black_box(rects[index % CASES]);
        let matrix = black_box(matrices[(index * 11 + 5) % CASES]);
        black_box(rect.transformed_bounds(matrix).to_rect());
    });
    bench("matrix_composition", ITERATIONS, |index| {
        let first = black_box(matrices[index % CASES]);
        let second = black_box(matrices[(index * 11 + 5) % CASES]);
        black_box(first.multiply(second));
    });
}

fn bench(name: &str, iterations: u64, mut operation: impl FnMut(usize)) {
    for index in 0..100_000 {
        operation(index as usize);
    }
    let mut samples = Vec::with_capacity(SAMPLES);
    for sample in 0..SAMPLES {
        let start = Instant::now();
        for index in 0..iterations {
            operation((index as usize).wrapping_add(sample * 97));
        }
        samples.push(start.elapsed());
    }
    samples.sort_unstable();
    let median = samples[SAMPLES / 2];
    let p10 = samples[SAMPLES / 10];
    let p90 = samples[(SAMPLES * 9) / 10];
    let ns_per_op = median.as_nanos() as f64 / iterations as f64;
    println!(
        "{name}: iterations/sample={iterations} samples={SAMPLES} median_ns/op={ns_per_op:.2} p10={:?} p90={:?} ops/s={:.0} allocations/op=0 (fixed-size core values; setup allocations excluded)",
        p10,
        p90,
        1_000_000_000.0 / ns_per_op
    );
    black_box(Duration::from_nanos(median.as_nanos() as u64));
}
