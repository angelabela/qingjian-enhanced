//! JNI bridge for Rust-owned Android UI calculations.

use ::jni::JNIEnv;
use ::jni::objects::{JObject, JString};
use ::jni::sys::{jboolean, jfloat, jint, jstring};
use std::panic::{AssertUnwindSafe, catch_unwind};

/// Calculate keyboard key rectangles. Returns a JSON array of [left, top, right, bottom].
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_qingjian_inputmethod_core_Native_keyboardLayout<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    rows_json: JString<'local>,
    width: jint,
    row_height: jfloat,
    top_padding: jfloat,
    gap_x: jfloat,
    gap_y: jfloat,
    edge: jfloat,
    side: jboolean,
    side_width: jfloat,
    side_rows: jint,
    units_per_row: jfloat,
) -> jstring {
    let Ok(rows_json) = env.get_string(&rows_json).map(String::from) else {
        return std::ptr::null_mut();
    };
    let Ok(rows) = serde_json::from_str::<Vec<Vec<f32>>>(&rows_json) else {
        return std::ptr::null_mut();
    };
    let Ok(side_rows) = usize::try_from(side_rows) else {
        return std::ptr::null_mut();
    };
    let rectangles = catch_unwind(AssertUnwindSafe(|| {
        crate::ui::layout_keyboard(
            &rows,
            width,
            row_height,
            top_padding,
            gap_x,
            gap_y,
            edge,
            side != 0,
            side_width,
            side_rows,
            units_per_row,
        )
    }));
    let Ok(rectangles) = rectangles else {
        return std::ptr::null_mut();
    };
    let Ok(json) = serde_json::to_string(&rectangles) else {
        return std::ptr::null_mut();
    };
    env.new_string(json)
        .map(JString::into_raw)
        .unwrap_or(std::ptr::null_mut())
}
