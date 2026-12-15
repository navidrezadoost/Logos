use logos_geometry::{Bounds, Matrix, Point, Rect};
use std::collections::HashMap;
use std::env;

fn numbers(value: &str) -> Vec<f64> {
    if value.is_empty() {
        return Vec::new();
    }
    value
        .split(',')
        .map(|item| item.parse().expect("invalid number"))
        .collect()
}

fn vector(input: &HashMap<&str, &str>, key: &str) -> Vec<f64> {
    numbers(input.get(key).expect("missing input field"))
}

fn point(values: &[f64]) -> Point {
    Point::new(values[0], values[1])
}

fn points(value: &str) -> Vec<Point> {
    if value.is_empty() {
        return Vec::new();
    }
    value.split('/').map(|pair| point(&numbers(pair))).collect()
}

fn rect(values: &[f64]) -> Rect {
    Rect::new(values[0], values[1], values[2], values[3])
}

fn matrix(values: &[f64]) -> Matrix {
    Matrix::new(
        values[0], values[1], values[2], values[3], values[4], values[5],
    )
}

fn format_number(value: f64) -> String {
    format!("{value:.17e}")
}
fn format_values(values: impl IntoIterator<Item = f64>) -> String {
    values
        .into_iter()
        .map(format_number)
        .collect::<Vec<_>>()
        .join(",")
}
fn format_point(point: Point) -> String {
    format_values([point.x, point.y])
}
fn format_rect(rect: Rect) -> String {
    format_values([
        rect.x(),
        rect.y(),
        rect.width(),
        rect.height(),
        rect.x1(),
        rect.y1(),
        rect.x2(),
        rect.y2(),
    ])
}
fn format_points(points: &[Point]) -> String {
    points
        .iter()
        .map(|point| format_point(*point))
        .collect::<Vec<_>>()
        .join("/")
}

fn main() {
    let args: Vec<String> = env::args().collect();
    assert_eq!(
        args.len(),
        4,
        "usage: geometry_runner OP ID KEY=VALUE;KEY=VALUE"
    );
    let operation = args[1].as_str();
    let id = args[2].as_str();
    let input: HashMap<&str, &str> = args[3]
        .split(';')
        .filter_map(|field| field.split_once('='))
        .collect();
    let result = match operation {
        "point" => format_point(Point::new(
            input.get("x").unwrap().parse().unwrap(),
            input.get("y").unwrap().parse().unwrap(),
        )),
        "point_add" => {
            format_point(point(&vector(&input, "left")).add(point(&vector(&input, "right"))))
        }
        "point_subtract" => {
            format_point(point(&vector(&input, "left")).subtract(point(&vector(&input, "right"))))
        }
        "point_multiply" => {
            format_point(point(&vector(&input, "left")).multiply(point(&vector(&input, "right"))))
        }
        "point_distance" => {
            format_number(point(&vector(&input, "left")).distance(point(&vector(&input, "right"))))
        }
        "point_close" => {
            let left = point(&vector(&input, "left"));
            let right = point(&vector(&input, "right"));
            left.approx_eq(right, 0.001).to_string()
        }
        "rect_make" => format_rect(rect(&vector(&input, "rect"))),
        "rect_corners" => {
            let values = vector(&input, "corners");
            format_rect(Rect::from_corners(
                Point::new(values[0], values[1]),
                Point::new(values[2], values[3]),
            ))
        }
        "rect_points" | "bounds_from_rect" => {
            format_points(&rect(&vector(&input, "rect")).points())
        }
        "rect_center" => format_point(rect(&vector(&input, "rect")).center()),
        "points_rect" => match Rect::from_points(&points(input.get("points").unwrap())) {
            Some(rect) => format_rect(rect),
            None => "null".to_owned(),
        },
        "bounds_rect" => {
            let values = points(input.get("points").unwrap());
            let points: [Point; 4] = values.try_into().expect("bounds needs four points");
            match Rect::from_bounds(&points) {
                Some(rect) => format_rect(rect),
                None => "null".to_owned(),
            }
        }
        "rect_contains_point" => rect(&vector(&input, "rect"))
            .contains_point(point(&vector(&input, "point")))
            .to_string(),
        "rect_contains_rect" => rect(&vector(&input, "rect"))
            .contains_rect(rect(&vector(&input, "other")))
            .to_string(),
        "rect_overlaps" => rect(&vector(&input, "rect"))
            .overlaps(rect(&vector(&input, "other")))
            .to_string(),
        "rect_clip" => {
            format_rect(rect(&vector(&input, "rect")).clip(rect(&vector(&input, "other"))))
        }
        "rect_union" => {
            let values = input.get("rects").unwrap();
            let rects: Vec<Rect> = if values.is_empty() {
                Vec::new()
            } else {
                values
                    .split('/')
                    .map(|value| rect(&numbers(value)))
                    .collect()
            };
            match Rect::union(&rects) {
                Some(rect) => format_rect(rect),
                None => "null".to_owned(),
            }
        }
        "rect_transform" => {
            let transformed =
                rect(&vector(&input, "rect")).transformed_bounds(matrix(&vector(&input, "matrix")));
            format_points(transformed.corners())
        }
        "rect_transform_rotation" => {
            let degrees = input.get("degrees").unwrap().parse().unwrap();
            format_points(
                rect(&vector(&input, "rect"))
                    .transformed_bounds(Matrix::rotation(degrees))
                    .corners(),
            )
        }
        "bounds_transform" => {
            let bounds = points(input.get("points").unwrap());
            let corners: [Point; 4] = bounds.try_into().expect("bounds needs four points");
            format_points(
                Bounds::new(corners)
                    .transformed(matrix(&vector(&input, "matrix")))
                    .corners(),
            )
        }
        "bounds_transform_chain" => {
            let bounds = points(input.get("points").unwrap());
            let corners: [Point; 4] = bounds.try_into().expect("bounds needs four points");
            let matrices = input
                .get("matrices")
                .unwrap()
                .split('/')
                .map(|item| matrix(&numbers(item)));
            let composed = matrices.fold(Matrix::IDENTITY, Matrix::multiply);
            format_points(Bounds::new(corners).transformed(composed).corners())
        }
        "bounds_union" => {
            let values = input.get("bounds").unwrap();
            let bounds: Vec<Bounds> = values
                .split('|')
                .map(|bound| {
                    let corners: [Point; 4] =
                        points(bound).try_into().expect("bounds needs four points");
                    Bounds::new(corners)
                })
                .collect();
            match Bounds::union(&bounds) {
                Some(bounds) => format_points(bounds.corners()),
                None => "null".to_owned(),
            }
        }
        _ => panic!("unknown operation: {operation}"),
    };
    println!("{id}\t{result}");
}
