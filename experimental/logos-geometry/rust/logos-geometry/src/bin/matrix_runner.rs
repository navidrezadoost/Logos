use logos_geometry::{Matrix, Point};
use std::env;

fn numbers(value: &str) -> Vec<f64> {
    value
        .split(',')
        .map(|v| v.parse().expect("invalid numeric argument"))
        .collect()
}

fn matrix(value: &str) -> Matrix {
    let v = numbers(value);
    assert_eq!(v.len(), 6);
    Matrix::new(v[0], v[1], v[2], v[3], v[4], v[5])
}

fn output(values: impl IntoIterator<Item = f64>) -> String {
    values
        .into_iter()
        .map(|v| format!("{v:.17e}"))
        .collect::<Vec<_>>()
        .join(",")
}

fn main() {
    let args: Vec<String> = env::args().collect();
    assert_eq!(
        args.len(),
        9,
        "usage: matrix_runner OP ID MATRIX RHS POINT VALUES X Y"
    );
    let op = args[1].as_str();
    let result = match op {
        "multiply" => {
            let m = matrix(&args[3]).multiply(matrix(&args[4]));
            output([m.a, m.b, m.c, m.d, m.e, m.f])
        }
        "translation" => output([
            1.0,
            0.0,
            0.0,
            1.0,
            args[7].parse().unwrap(),
            args[8].parse().unwrap(),
        ]),
        "scale" => output([
            args[7].parse().unwrap(),
            0.0,
            0.0,
            args[8].parse().unwrap(),
            0.0,
            0.0,
        ]),
        "rotation" => {
            let m = Matrix::rotation(args[7].parse().unwrap());
            output([m.a, m.b, m.c, m.d, m.e, m.f])
        }
        "determinant" => format!("{:.17e}", matrix(&args[3]).determinant()),
        "inverse" => match matrix(&args[3]).inverse() {
            Some(m) => output([m.a, m.b, m.c, m.d, m.e, m.f]),
            None => "null".to_owned(),
        },
        "transform_point" => {
            let p = numbers(&args[5]);
            let p = matrix(&args[3]).transform_point(Point { x: p[0], y: p[1] });
            output([p.x, p.y])
        }
        "repeat_multiply" => {
            let m = args[6]
                .split(';')
                .map(matrix)
                .fold(Matrix::IDENTITY, Matrix::multiply);
            output([m.a, m.b, m.c, m.d, m.e, m.f])
        }
        _ => panic!("unknown operation: {op}"),
    };
    println!("{}\t{}", args[2], result);
}
