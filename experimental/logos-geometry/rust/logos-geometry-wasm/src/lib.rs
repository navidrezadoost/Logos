use logos_geometry::{Matrix, Point, Rect};
use std::cell::Cell;
use wasm_bindgen::prelude::*;

const BATCH_INPUT_STRIDE: usize = 5;
const BATCH_OUTPUT_STRIDE: usize = 16;
const MAX_BATCH_SHAPES: usize = 100_000;

thread_local! {
    static OPERATION_COUNT: Cell<u32> = const { Cell::new(0) };
}

fn record_operation() {
    OPERATION_COUNT.with(|count| count.set(count.get().wrapping_add(1)));
}

#[wasm_bindgen]
pub fn adapter_version() -> String {
    env!("CARGO_PKG_VERSION").to_owned()
}

#[wasm_bindgen]
pub fn adapter_build_hash() -> String {
    env!("LOGOS_GEOMETRY_BUILD_HASH").to_owned()
}

#[wasm_bindgen]
pub fn geometry_operation_count() -> u32 {
    OPERATION_COUNT.with(Cell::get)
}

#[wasm_bindgen]
pub fn rect_make(x: f64, y: f64, width: f64, height: f64) -> Result<Vec<f64>, JsValue> {
    record_operation();
    checked_rect(x, y, width, height)
        .map(rect_values)
        .map_err(js_error)
}

#[wasm_bindgen]
pub fn matrix_compose(left: &[f64], right: &[f64]) -> Result<Vec<f64>, JsValue> {
    record_operation();
    compose_values(left, right).map_err(js_error)
}

#[wasm_bindgen]
pub fn point_transform(matrix: &[f64], x: f64, y: f64) -> Result<Vec<f64>, JsValue> {
    record_operation();
    transform_point_values(matrix, x, y).map_err(js_error)
}

#[wasm_bindgen]
pub fn rect_translate(
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    dx: f64,
    dy: f64,
) -> Result<Vec<f64>, JsValue> {
    record_operation();
    checked_finite(&[dx, dy])?;
    let rect = checked_rect(x, y, width, height).map_err(js_error)?;
    let moved = rect.transformed_bounds(Matrix::translation(dx, dy));
    moved
        .to_rect()
        .map(rect_values)
        .ok_or_else(|| js_error("translated rectangle overflow"))
}

#[wasm_bindgen]
pub fn rect_resize(x: f64, y: f64, width: f64, height: f64) -> Result<Vec<f64>, JsValue> {
    record_operation();
    rect_make(x, y, width, height)
}

/// Result layout: eight Rect fields followed by four ordered (x,y) corners.
#[wasm_bindgen]
pub fn rect_transformed_bounds(
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    degrees: f64,
) -> Result<Vec<f64>, JsValue> {
    record_operation();
    transformed_rect_bounds_values(x, y, width, height, degrees).map_err(js_error)
}

#[wasm_bindgen]
pub fn rect_pointer_to_local(
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    degrees: f64,
    point_x: f64,
    point_y: f64,
) -> Result<Vec<f64>, JsValue> {
    record_operation();
    pointer_to_local_values(x, y, width, height, degrees, point_x, point_y).map_err(js_error)
}

/// Return a rectangle's center-pivot rotation matrix and inverse.
/// Layout is six matrix coefficients followed by six inverse coefficients.
#[wasm_bindgen]
pub fn rect_rotation_transform(
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    degrees: f64,
) -> Result<Vec<f64>, JsValue> {
    record_operation();
    rotation_transform_values(x, y, width, height, degrees).map_err(js_error)
}

#[wasm_bindgen]
pub fn rect_contains_point(
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    point_x: f64,
    point_y: f64,
) -> Result<bool, JsValue> {
    record_operation();
    checked_finite(&[point_x, point_y])?;
    let rect = checked_rect(x, y, width, height).map_err(js_error)?;
    Ok(rect.contains_point(Point::new(point_x, point_y)))
}

#[wasm_bindgen]
pub fn rects_overlap(left: &[f64], right: &[f64]) -> Result<bool, JsValue> {
    record_operation();
    let left = rect_from_slice(left).map_err(js_error)?;
    let right = rect_from_slice(right).map_err(js_error)?;
    Ok(left.overlaps(right))
}

/// Batch input uses five f64 values per shape: x, y, width, height, degrees.
/// Output uses 16 f64 values per shape: Rect fields, then ordered corner pairs.
#[wasm_bindgen]
pub fn batch_rect_bounds(input: &[f64]) -> Result<Vec<f64>, JsValue> {
    record_operation();
    batch_bounds_values(input).map_err(js_error)
}

fn checked_rect(x: f64, y: f64, width: f64, height: f64) -> Result<Rect, String> {
    checked_finite(&[x, y, width, height]).map_err(|_| "rectangle values must be finite")?;
    let rect = Rect::new(x, y, width, height);
    if rect.x2().is_finite() && rect.y2().is_finite() {
        Ok(rect)
    } else {
        Err("rectangle edges are outside the finite coordinate range".to_owned())
    }
}

fn checked_finite(values: &[f64]) -> Result<(), JsValue> {
    if values.iter().all(|value| value.is_finite()) {
        Ok(())
    } else {
        Err(js_error("geometry inputs must be finite numbers"))
    }
}

fn matrix_from_slice(values: &[f64]) -> Result<Matrix, String> {
    if values.len() != 6 {
        return Err("matrix input must contain six values".to_owned());
    }
    if !values.iter().all(|value| value.is_finite()) {
        return Err("matrix values must be finite".to_owned());
    }
    Ok(Matrix::new(
        values[0], values[1], values[2], values[3], values[4], values[5],
    ))
}

fn rect_from_slice(values: &[f64]) -> Result<Rect, String> {
    if values.len() != 4 {
        return Err("rectangle input must contain x, y, width, and height".to_owned());
    }
    checked_rect(values[0], values[1], values[2], values[3])
}

fn compose_values(left: &[f64], right: &[f64]) -> Result<Vec<f64>, String> {
    let left = matrix_from_slice(left)?;
    let right = matrix_from_slice(right)?;
    let result = left.multiply(right);
    let values = [result.a, result.b, result.c, result.d, result.e, result.f];
    if !values.iter().all(|value| value.is_finite()) {
        return Err("composed matrix is outside the finite coordinate range".to_owned());
    }
    Ok(values.to_vec())
}

fn transform_point_values(matrix: &[f64], x: f64, y: f64) -> Result<Vec<f64>, String> {
    if !(x.is_finite() && y.is_finite()) {
        return Err("point values must be finite".to_owned());
    }
    let point = Point::new(x, y).transform(matrix_from_slice(matrix)?);
    if !(point.x.is_finite() && point.y.is_finite()) {
        return Err("transformed point is outside the finite coordinate range".to_owned());
    }
    Ok(vec![point.x, point.y])
}

fn transformed_rect_bounds_values(
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    degrees: f64,
) -> Result<Vec<f64>, String> {
    if !degrees.is_finite() {
        return Err("rotation must be finite".to_owned());
    }
    let rect = checked_rect(x, y, width, height)?;
    let center = rect.center();
    let transform = Matrix::translation(center.x, center.y)
        .multiply(Matrix::rotation(degrees))
        .multiply(Matrix::translation(-center.x, -center.y));
    let bounds = rect.transformed_bounds(transform);
    let aabb = bounds
        .to_rect()
        .ok_or_else(|| "transformed rectangle is outside the finite coordinate range".to_owned())?;
    let mut values = Vec::with_capacity(BATCH_OUTPUT_STRIDE);
    push_rect_values(&mut values, aabb);
    for point in bounds.corners() {
        if !(point.x.is_finite() && point.y.is_finite()) {
            return Err("transformed corner is outside the finite coordinate range".to_owned());
        }
        values.extend([point.x, point.y]);
    }
    Ok(values)
}

fn pointer_to_local_values(
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    degrees: f64,
    point_x: f64,
    point_y: f64,
) -> Result<Vec<f64>, String> {
    if !(degrees.is_finite() && point_x.is_finite() && point_y.is_finite()) {
        return Err("rotation and pointer coordinates must be finite".to_owned());
    }
    let rect = checked_rect(x, y, width, height)?;
    let center = rect.center();
    let transform = Matrix::translation(center.x, center.y)
        .multiply(Matrix::rotation(degrees))
        .multiply(Matrix::translation(-center.x, -center.y));
    let inverse = transform
        .inverse()
        .ok_or_else(|| "rectangle transform cannot be inverted".to_owned())?;
    transform_point_values(&matrix_values(inverse), point_x, point_y)
}

fn matrix_values(matrix: Matrix) -> [f64; 6] {
    [matrix.a, matrix.b, matrix.c, matrix.d, matrix.e, matrix.f]
}

fn batch_bounds_values(input: &[f64]) -> Result<Vec<f64>, String> {
    if input.len() % BATCH_INPUT_STRIDE != 0 {
        return Err("batch input length must be a multiple of five".to_owned());
    }
    let shape_count = input.len() / BATCH_INPUT_STRIDE;
    if shape_count > MAX_BATCH_SHAPES {
        return Err("batch exceeds the 100000 shape limit".to_owned());
    }
    let mut output = Vec::with_capacity(shape_count * BATCH_OUTPUT_STRIDE);
    for shape in input.chunks_exact(BATCH_INPUT_STRIDE) {
        output.extend(transformed_rect_bounds_values(
            shape[0], shape[1], shape[2], shape[3], shape[4],
        )?);
    }
    Ok(output)
}

fn rect_values(rect: Rect) -> Vec<f64> {
    let mut values = Vec::with_capacity(8);
    push_rect_values(&mut values, rect);
    values
}

fn push_rect_values(values: &mut Vec<f64>, rect: Rect) {
    values.extend([
        rect.x(),
        rect.y(),
        rect.width(),
        rect.height(),
        rect.x1(),
        rect.y1(),
        rect.x2(),
        rect.y2(),
    ]);
}

fn js_error(message: impl AsRef<str>) -> JsValue {
    JsValue::from_str(message.as_ref())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn transform_bounds_keeps_the_aabb_and_oriented_corners() {
        let result = transformed_rect_bounds_values(10.0, 20.0, 30.0, 10.0, 90.0).unwrap();
        assert_eq!(result.len(), 16);
        assert!((result[0] - 20.0).abs() < 1e-12);
        assert!((result[1] - 10.0).abs() < 1e-12);
        assert!((result[2] - 10.0).abs() < 1e-12);
        assert!((result[3] - 30.0).abs() < 1e-12);
    }

    #[test]
    fn batch_bounds_matches_individual_results_and_validates_layout() {
        let input = [0.0, 0.0, 10.0, 20.0, 0.0, 30.0, 40.0, 5.0, 6.0, 45.0];
        let batch = batch_bounds_values(&input).unwrap();
        assert_eq!(batch.len(), 32);
        assert_eq!(
            batch[..16],
            transformed_rect_bounds_values(0.0, 0.0, 10.0, 20.0, 0.0).unwrap()
        );
        assert!(batch_bounds_values(&[0.0, 1.0]).is_err());
    }

    #[test]
    fn invalid_matrix_and_non_finite_coordinates_are_rejected_at_the_boundary() {
        assert!(compose_values(&[1.0], &[1.0; 6]).is_err());
        assert!(transform_point_values(&[1.0; 6], f64::NAN, 0.0).is_err());
        assert!(transformed_rect_bounds_values(0.0, 0.0, 1.0, 1.0, f64::INFINITY).is_err());
    }

    #[test]
    fn rotated_pointer_conversion_uses_the_shape_center_pivot() {
        let local = pointer_to_local_values(10.0, 20.0, 30.0, 10.0, 90.0, 10.0, 30.0).unwrap();
        assert!((local[0] - 30.0).abs() < 1e-12);
        assert!((local[1] - 40.0).abs() < 1e-12);
    }

    #[test]
    fn rotation_transform_and_inverse_keep_the_rectangle_center_fixed() {
        let values = rotation_transform_values(10.0, 20.0, 30.0, 10.0, 90.0).unwrap();
        assert_eq!(values.len(), 12);
        let center = Point::new(25.0, 25.0);
        let transform = matrix_from_slice(&values[..6]).unwrap();
        let inverse = matrix_from_slice(&values[6..]).unwrap();
        let rotated = center.transform(transform);
        let restored = rotated.transform(inverse);
        assert!((rotated.x - center.x).abs() < 1e-12);
        assert!((rotated.y - center.y).abs() < 1e-12);
        assert!((restored.x - center.x).abs() < 1e-12);
        assert!((restored.y - center.y).abs() < 1e-12);
    }
}

fn rotation_transform_values(
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    degrees: f64,
) -> Result<Vec<f64>, String> {
    if !degrees.is_finite() {
        return Err("rotation must be finite".to_owned());
    }
    let rect = checked_rect(x, y, width, height)?;
    let center = rect.center();
    let transform = Matrix::translation(center.x, center.y)
        .multiply(Matrix::rotation(degrees))
        .multiply(Matrix::translation(-center.x, -center.y));
    let inverse = transform
        .inverse()
        .ok_or_else(|| "rectangle transform cannot be inverted".to_owned())?;
    let mut values = matrix_values(transform).to_vec();
    values.extend(matrix_values(inverse));
    if !values.iter().all(|value| value.is_finite()) {
        return Err("rotation transform is outside the finite coordinate range".to_owned());
    }
    Ok(values)
}
