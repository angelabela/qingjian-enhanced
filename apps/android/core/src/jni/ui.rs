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

/// Calculate horizontal offsets for supplemental candidate slots.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_qingjian_inputmethod_core_Native_candidateExtraOffsets<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    widths_json: JString<'local>,
    gap: jfloat,
) -> jstring {
    let Ok(widths_json) = env.get_string(&widths_json).map(String::from) else {
        return std::ptr::null_mut();
    };
    let Ok(widths) = serde_json::from_str::<Vec<f32>>(&widths_json) else {
        return std::ptr::null_mut();
    };
    let offsets = catch_unwind(AssertUnwindSafe(|| {
        crate::ui::layout_candidate_extras(&widths, gap)
    }));
    let Ok(offsets) = offsets else {
        return std::ptr::null_mut();
    };
    if !widths.is_empty() && offsets.is_empty() {
        return std::ptr::null_mut();
    }
    let Ok(json) = serde_json::to_string(&offsets) else {
        return std::ptr::null_mut();
    };
    env.new_string(json)
        .map(JString::into_raw)
        .unwrap_or(std::ptr::null_mut())
}


/// Calculate padded rectangles for supplemental candidate slots.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_qingjian_inputmethod_core_Native_candidateExtraRects<'local>(
    mut env: JNIEnv<'local>, _this: JObject<'local>, widths_json: JString<'local>,
    gap: jfloat, start_x: jfloat, side_padding: jfloat, top: jfloat, bottom: jfloat,
) -> jstring {
    let Ok(raw) = env.get_string(&widths_json).map(String::from) else { return std::ptr::null_mut(); };
    let Ok(widths) = serde_json::from_str::<Vec<f32>>(&raw) else { return std::ptr::null_mut(); };
    let rects = catch_unwind(AssertUnwindSafe(|| crate::ui::layout_candidate_extra_rects(
        &widths, gap, start_x, side_padding, top, bottom,
    )));
    let Ok(rects) = rects else { return std::ptr::null_mut(); };
    if !widths.is_empty() && rects.is_empty() { return std::ptr::null_mut(); }
    let Ok(json) = serde_json::to_string(&rects) else { return std::ptr::null_mut(); };
    env.new_string(json).map(JString::into_raw).unwrap_or(std::ptr::null_mut())
}



/// Build one consistent supplemental-candidate geometry snapshot.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_qingjian_inputmethod_core_Native_candidateExtraLayout<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    widths_json: JString<'local>,
    gap: jfloat,
    start_x: jfloat,
    side_padding: jfloat,
    top: jfloat,
    bottom: jfloat,
) -> jstring {
    let Ok(widths_json) = env.get_string(&widths_json).map(String::from) else {
        return std::ptr::null_mut();
    };
    let Ok(widths) = serde_json::from_str::<Vec<f32>>(&widths_json) else {
        return std::ptr::null_mut();
    };
    let layout = catch_unwind(AssertUnwindSafe(|| {
        crate::ui::layout_candidate_extra_snapshot(&widths, gap, start_x, side_padding, top, bottom)
    }));
    let Ok(Some(layout)) = layout else {
        return std::ptr::null_mut();
    };
    let Ok(json) = serde_json::to_string(&layout) else {
        return std::ptr::null_mut();
    };
    env.new_string(json).map(JString::into_raw).unwrap_or(std::ptr::null_mut())
}

/// Hit-test supplemental candidate cells using their full measured widths.
/// Returns -1 for no hit and -2 for invalid JNI input.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_qingjian_inputmethod_core_Native_candidateExtraHitTest<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    widths_json: JString<'local>,
    gap: jfloat,
    start_x: jfloat,
    x: jfloat,
) -> jint {
    let Ok(widths_json) = env.get_string(&widths_json).map(String::from) else {
        return -2;
    };
    let Ok(widths) = serde_json::from_str::<Vec<f32>>(&widths_json) else {
        return -2;
    };
    catch_unwind(AssertUnwindSafe(|| {
        crate::ui::hit_test_candidate_extra(&widths, gap, start_x, x)
    })).unwrap_or(-2)
}

/// Calculate the total width of supplemental candidate slots.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_qingjian_inputmethod_core_Native_candidateExtraTotalWidth<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    widths_json: JString<'local>,
    gap: jfloat,
) -> jfloat {
    let Ok(widths_json) = env.get_string(&widths_json).map(String::from) else { return -1.0; };
    let Ok(widths) = serde_json::from_str::<Vec<f32>>(&widths_json) else { return -1.0; };
    catch_unwind(AssertUnwindSafe(|| crate::ui::candidate_extras_total_width(&widths, gap)))
        .ok().flatten().unwrap_or(-1.0)
}

/// Hit-test cached primary candidate rectangles. Returns -1 for no hit and -2 on invalid input.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_qingjian_inputmethod_core_Native_candidateHitTest<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    rectangles_json: JString<'local>,
    x: jfloat,
) -> jint {
    let Ok(rectangles_json) = env.get_string(&rectangles_json).map(String::from) else {
        return -2;
    };
    let Ok(rectangles) = serde_json::from_str::<Vec<[f32; 3]>>(&rectangles_json) else {
        return -2;
    };
    catch_unwind(AssertUnwindSafe(|| crate::ui::hit_test_candidates(&rectangles, x)))
        .unwrap_or(-2)
}

/// Resolve a preedit touch to the nearest Rust-owned caret edge.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_qingjian_inputmethod_core_Native_preeditCaretAt<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    edges_json: JString<'local>,
    x: jfloat,
    y: jfloat,
    top: jfloat,
    bottom: jfloat,
    candidates_top: jfloat,
) -> jint {
    let Ok(edges_json) = env.get_string(&edges_json).map(String::from) else {
        return -1;
    };
    let Ok(edges) = serde_json::from_str::<Vec<f32>>(&edges_json) else {
        return -1;
    };
    catch_unwind(AssertUnwindSafe(|| {
        crate::ui::hit_test_preedit_caret(&edges, x, y, top, bottom, candidates_top)
    })).unwrap_or(-1)
}
