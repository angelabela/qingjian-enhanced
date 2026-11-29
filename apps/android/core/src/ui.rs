//! Android UI layout primitives implemented in Rust.
//!
//! The first migration slice owns keyboard key geometry only. Android continues
//! to own View lifecycle, accessibility nodes, touch dispatch, and drawing.

/// Calculate start offsets for horizontally appended candidate slots.
/// Width measurement remains Android-owned because it depends on native font metrics.
pub fn layout_candidate_extras(widths: &[f32], gap: f32) -> Vec<f32> {
    if !gap.is_finite() || gap < 0.0 || widths.iter().any(|w| !w.is_finite() || *w <= 0.0) {
        return Vec::new();
    }
    let mut offset = 0.0f32;
    let mut starts = Vec::with_capacity(widths.len());
    for (index, width) in widths.iter().enumerate() {
        starts.push(offset);
        offset += *width;
        if index + 1 < widths.len() {
            offset += gap;
        }
        if !offset.is_finite() {
            return Vec::new();
        }
    }
    starts
}

/// Build padded rectangles for supplemental candidate slots.
/// Each result is [left, top, right, bottom] in the same coordinate space as the strip.
pub fn layout_candidate_extra_rects(
    widths: &[f32], gap: f32, start_x: f32, side_padding: f32, top: f32, bottom: f32,
) -> Vec<[f32; 4]> {
    if !gap.is_finite() || gap < 0.0 || !start_x.is_finite() || start_x < 0.0
        || !side_padding.is_finite() || side_padding < 0.0
        || !top.is_finite() || !bottom.is_finite() || top < 0.0 || bottom <= top
        || widths.iter().any(|w| !w.is_finite() || *w <= side_padding * 2.0) {
        return Vec::new();
    }
    let mut x = start_x;
    let mut rects = Vec::with_capacity(widths.len());
    for (index, width) in widths.iter().enumerate() {
        let left = x + side_padding;
        let right = x + *width - side_padding;
        if !left.is_finite() || !right.is_finite() || right <= left { return Vec::new(); }
        rects.push([left, top, right, bottom]);
        x += *width;
        if index + 1 < widths.len() { x += gap; }
        if !x.is_finite() { return Vec::new(); }
    }
    rects
}

/// Return the candidate whose primary hit rectangle contains x, or -1 when none does.
/// Each row is [candidate_index, left, right]. Invalid rows are ignored.
pub fn hit_test_candidates(rectangles: &[[f32; 3]], x: f32) -> i32 {
    if !x.is_finite() { return -1; }
    for row in rectangles {
        let [candidate, left, right] = *row;
        if !candidate.is_finite() || candidate < 0.0 || candidate.fract() != 0.0
            || candidate > i32::MAX as f32 || !left.is_finite() || !right.is_finite()
            || left < 0.0 || right <= left {
            continue;
        }
        if x >= left && x < right { return candidate as i32; }
    }
    -1
}

/// Resolve the nearest preedit caret edge for a touch inside the preedit row.
/// Returns -1 when the touch is below the preedit row or geometry is invalid.
pub fn hit_test_preedit_caret(
    edges: &[f32],
    x: f32,
    y: f32,
    top: f32,
    bottom: f32,
    candidates_top: f32,
) -> i32 {
    if edges.is_empty() || !x.is_finite() || !y.is_finite()
        || !top.is_finite() || !bottom.is_finite() || !candidates_top.is_finite()
        || bottom < top || y >= bottom.max(candidates_top)
        || edges.iter().any(|edge| !edge.is_finite())
        || edges.windows(2).any(|pair| pair[1] < pair[0]) {
        return -1;
    }
    edges.iter().enumerate()
        .min_by(|(_, a), (_, b)| (**a - x).abs().total_cmp(&(**b - x).abs()))
        .and_then(|(index, _)| i32::try_from(index).ok())
        .unwrap_or(-1)
}



/// A consistent supplemental-candidate geometry snapshot for Android rendering and hit testing.
#[derive(serde::Serialize)]
pub struct CandidateExtraLayout {
    pub offsets: Vec<f32>,
    pub rects: Vec<[f32; 4]>,
    pub total_width: f32,
}

/// Build offsets, padded drawing rectangles, and total extent from the same measured widths.
pub fn layout_candidate_extra_snapshot(
    widths: &[f32], gap: f32, start_x: f32, side_padding: f32, top: f32, bottom: f32,
) -> Option<CandidateExtraLayout> {
    let offsets = layout_candidate_extras(widths, gap);
    let rects = layout_candidate_extra_rects(widths, gap, start_x, side_padding, top, bottom);
    let total_width = candidate_extras_total_width(widths, gap)?;
    if offsets.len() != widths.len() || rects.len() != widths.len() {
        return None;
    }
    Some(CandidateExtraLayout { offsets, rects, total_width })
}

/// Return the supplemental candidate slot containing x, or -1 when no slot is hit.
/// The hit area uses the full measured cell width (not the inset drawing rectangle).
pub fn hit_test_candidate_extra(widths: &[f32], gap: f32, start_x: f32, x: f32) -> i32 {
    if !gap.is_finite() || gap < 0.0 || !start_x.is_finite() || start_x < 0.0
        || !x.is_finite() || widths.iter().any(|w| !w.is_finite() || *w <= 0.0) {
        return -1;
    }
    let mut left = start_x;
    for (index, width) in widths.iter().enumerate() {
        let right = left + *width;
        if !right.is_finite() { return -1; }
        if x >= left && x < right {
            return i32::try_from(index).unwrap_or(-1);
        }
        left = right;
        if index + 1 < widths.len() {
            left += gap;
            if !left.is_finite() { return -1; }
        }
    }
    -1
}

/// Calculate the total horizontal extent of supplemental candidate slots.
pub fn candidate_extras_total_width(widths: &[f32], gap: f32) -> Option<f32> {
    if !gap.is_finite() || gap < 0.0 || widths.iter().any(|w| !w.is_finite() || *w <= 0.0) {
        return None;
    }
    if widths.is_empty() { return Some(0.0); }
    let total = widths.iter().sum::<f32>() + (widths.len() - 1) as f32 * gap;
    total.is_finite().then_some(total)
}

/// Calculate key rectangles in row-major order.
///
/// This intentionally mirrors the existing Kotlin KeyboardMetrics algorithm.
/// The caller supplies density-scaled dimensions and row weights, so this
/// module has no Android dependencies and can be tested on every host.
pub fn layout_keyboard(
    rows: &[Vec<f32>],
    width: i32,
    row_height: f32,
    top_padding: f32,
    gap_x: f32,
    gap_y: f32,
    edge: f32,
    side: bool,
    side_width: f32,
    side_rows: usize,
    units_per_row: f32,
) -> Vec<[f32; 4]> {
    if width <= 0
        || !row_height.is_finite()
        || row_height <= 0.0
        || !units_per_row.is_finite()
        || units_per_row <= 0.0
    {
        return Vec::new();
    }
    let unit = (width as f32 - edge * 2.0) / units_per_row;
    if !unit.is_finite() || unit <= 0.0 {
        return Vec::new();
    }

    let visible_rows = 4usize.max(rows.len());
    let effective_row_height = row_height * 4.0 / visible_rows as f32;
    let mut rectangles = Vec::with_capacity(rows.iter().map(Vec::len).sum());

    for (row_index, keys) in rows.iter().enumerate() {
        let total: f32 = keys.iter().copied().sum();
        if keys.iter().any(|weight| !weight.is_finite() || *weight <= 0.0)
            || !total.is_finite()
        {
            return Vec::new();
        }
        let row_offset = if side && row_index < side_rows {
            side_width
        } else {
            (units_per_row - total) / 2.0
        };
        let mut x = edge + unit * row_offset;
        let top = top_padding + row_index as f32 * effective_row_height + gap_y / 2.0;

        for weight in keys {
            let key_width = *weight * unit;
            rectangles.push([
                x + gap_x,
                top,
                x + key_width - gap_x,
                top + effective_row_height - gap_y,
            ]);
            x += key_width;
        }
    }
    rectangles
}

#[cfg(test)]
mod tests {
    use super::{candidate_extras_total_width, hit_test_candidate_extra, hit_test_candidates, hit_test_preedit_caret, layout_candidate_extra_rects, layout_candidate_extra_snapshot, layout_candidate_extras, layout_keyboard};

    #[test]
    fn preedit_caret_uses_nearest_edge_inside_the_preedit_row() {
        assert_eq!(hit_test_preedit_caret(&[0.0, 10.0, 20.0], 16.0, 8.0, 0.0, 12.0, 12.0), 2);
        assert_eq!(hit_test_preedit_caret(&[0.0, 10.0, 20.0], 4.0, 8.0, 0.0, 12.0, 12.0), 0);
    }

    #[test]
    fn preedit_caret_rejects_outside_or_invalid_geometry() {
        assert_eq!(hit_test_preedit_caret(&[0.0, 10.0], 5.0, 12.0, 0.0, 12.0, 12.0), -1);
        assert_eq!(hit_test_preedit_caret(&[0.0, f32::NAN], 5.0, 8.0, 0.0, 12.0, 12.0), -1);
        assert_eq!(hit_test_preedit_caret(&[10.0, 0.0], 5.0, 8.0, 0.0, 12.0, 12.0), -1);
    }

    #[test]
    fn extra_candidate_offsets_share_one_gap_and_preserve_order() {
        let offsets = layout_candidate_extras(&[42.0, 60.0, 48.0], 4.0);
        assert_eq!(offsets, vec![0.0, 46.0, 110.0]);
    }

    #[test]
    fn invalid_extra_candidate_geometry_is_rejected() {
        assert!(layout_candidate_extras(&[42.0, f32::NAN], 4.0).is_empty());
        assert!(layout_candidate_extras(&[42.0], -1.0).is_empty());
    }

    #[test]
    fn supplemental_candidate_rectangles_include_padding_and_vertical_bounds() {
        assert_eq!(layout_candidate_extra_rects(&[40.0, 50.0], 5.0, 100.0, 4.0, 8.0, 42.0), vec![[104.0, 8.0, 136.0, 42.0], [149.0, 8.0, 191.0, 42.0]]);
        assert!(layout_candidate_extra_rects(&[8.0], 2.0, 0.0, 4.0, 8.0, 42.0).is_empty());
        assert!(layout_candidate_extra_rects(&[40.0], -1.0, 0.0, 4.0, 8.0, 42.0).is_empty());
    }

    #[test]
    fn supplemental_candidate_total_width_matches_slot_geometry() {
        assert_eq!(candidate_extras_total_width(&[42.0, 60.0, 48.0], 4.0), Some(158.0));
        assert_eq!(candidate_extras_total_width(&[], 4.0), Some(0.0));
        assert_eq!(candidate_extras_total_width(&[42.0, f32::NAN], 4.0), None);
        assert_eq!(candidate_extras_total_width(&[42.0], -1.0), None);
    }

    
    #[test]
    fn supplemental_candidate_hit_test_uses_full_cells_and_excludes_gaps() {
        let widths = [42.0, 60.0, 48.0];
        assert_eq!(hit_test_candidate_extra(&widths, 4.0, 100.0, 100.0), 0);
        assert_eq!(hit_test_candidate_extra(&widths, 4.0, 100.0, 141.999), 0);
        assert_eq!(hit_test_candidate_extra(&widths, 4.0, 100.0, 142.0), -1);
        assert_eq!(hit_test_candidate_extra(&widths, 4.0, 100.0, 146.0), 1);
        assert_eq!(hit_test_candidate_extra(&widths, 4.0, 100.0, 206.0), -1);
        assert_eq!(hit_test_candidate_extra(&widths, 4.0, 100.0, 210.0), 2);
        assert_eq!(hit_test_candidate_extra(&widths, 4.0, 100.0, 257.999), 2);
        assert_eq!(hit_test_candidate_extra(&widths, 4.0, 100.0, 258.0), -1);
    }

    #[test]
    fn supplemental_candidate_hit_test_rejects_invalid_geometry() {
        assert_eq!(hit_test_candidate_extra(&[42.0, f32::NAN], 4.0, 100.0, 110.0), -1);
        assert_eq!(hit_test_candidate_extra(&[42.0], -1.0, 100.0, 110.0), -1);
        assert_eq!(hit_test_candidate_extra(&[42.0], 4.0, f32::INFINITY, 110.0), -1);
        assert_eq!(hit_test_candidate_extra(&[42.0], 4.0, 100.0, f32::NAN), -1);
    }

    
    #[test]
    fn supplemental_candidate_snapshot_keeps_offsets_rectangles_and_total_in_sync() {
        let layout = layout_candidate_extra_snapshot(&[42.0, 60.0], 4.0, 100.0, 4.0, 8.0, 40.0).unwrap();
        assert_eq!(layout.offsets, vec![0.0, 46.0]);
        assert_eq!(layout.rects, vec![[104.0, 8.0, 138.0, 40.0], [150.0, 8.0, 206.0, 40.0]]);
        assert_eq!(layout.total_width, 106.0);
    }

    #[test]
    fn supplemental_candidate_snapshot_rejects_inconsistent_or_invalid_geometry() {
        assert!(layout_candidate_extra_snapshot(&[42.0], -1.0, 100.0, 4.0, 8.0, 40.0).is_none());
        assert!(layout_candidate_extra_snapshot(&[42.0], 4.0, 100.0, 30.0, 8.0, 40.0).is_none());
    }

    #[test]
    fn qwerty_rows_are_centered_and_keep_existing_gaps() {
        let rows = vec![vec![1.0; 10], vec![1.0; 9]];
        let rects = layout_keyboard(&rows, 1000, 54.0, 4.0, 2.5, 4.0, 2.0, false, 1.5, 3, 10.0);
        assert_eq!(rects.len(), 19);
        assert!((rects[0][0] - 4.5).abs() < 0.001);
        assert!((rects[10][0] - 54.3).abs() < 0.001);
        assert!((rects[0][3] - 56.0).abs() < 0.001);
    }

    #[test]
    fn side_column_offsets_only_the_configured_rows() {
        let rows = vec![vec![1.0; 3]; 4];
        let rects = layout_keyboard(&rows, 1000, 54.0, 4.0, 2.5, 4.0, 2.0, true, 1.5, 3, 10.0);
        let unit = (1000.0 - 4.0) / 10.0;
        assert!((rects[0][0] - (2.0 + unit * 1.5 + 2.5)).abs() < 0.001);
        assert!((rects[9][0] - (2.0 + unit * 3.5 + 2.5)).abs() < 0.001);
    }

    #[test]
    fn invalid_dimensions_return_no_rectangles() {
        assert!(layout_keyboard(&[vec![1.0]], 0, 54.0, 4.0, 2.5, 4.0, 2.0, false, 1.5, 3, 10.0).is_empty());
        assert!(layout_keyboard(&[vec![0.0]], 1000, 54.0, 4.0, 2.5, 4.0, 2.0, false, 1.5, 3, 10.0).is_empty());
    }
}
