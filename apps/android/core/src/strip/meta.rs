//! 一帧候选条的布局与命中元数据（JSON 过 JNI）；候选字形由 Android 统一绘制。

use serde::Serialize;

use super::StripHit;

/// Rust-owned word drawing bounds derived from the same hit snapshot.
#[derive(Clone, Debug, Serialize)]
pub struct StripWordRect {
    pub candidate: usize,
    pub x: f32,
    pub y: f32,
    pub width: f32,
    pub height: f32,
}

pub fn word_rects(candidate_indices: &[usize], hits: &[StripHit]) -> Vec<StripWordRect> {
    candidate_indices.iter().filter_map(|&candidate| {
        let cell = hits.iter().find(|hit| hit.candidate == candidate && hit.sense.is_none())?;
        let bottom = hits.iter()
            .filter(|hit| hit.candidate == candidate && hit.sense.is_some())
            .map(|hit| hit.y)
            .fold(cell.y + cell.height, f32::min);
        Some(StripWordRect { candidate, x: cell.x, y: cell.y, width: cell.width, height: bottom - cell.y })
    }).collect()
}

#[derive(Clone, Debug, Serialize)]
pub struct StripMeta {
    /// 与候选内容同步的单调帧序号；Android 丢弃迟到的旧帧元数据。
    pub frame_id: u64,

    /// 布局快照逻辑宽高（像素单位）；不包含候选字形像素。
    pub width: u32,

    pub height: u32,

    /// 这一行以上是拼音行，壳钉在视口上；以下的候选随横向滚动。
    pub candidates_top: u32,

    /// 主题底色（ARGB），由 Android 绘制背景时使用。
    pub background: u32,

    /// Rust 布局中实际参与排版的本地候选原始下标；Android 必须逐项找到有效主矩形。
    pub candidate_indices: Vec<usize>,

    /// 当前 Rust 帧中完整候选文本快照；Android 用它拒绝同索引但不同内容的迟到布局。
    pub candidate_texts: Vec<String>,

    /// 与布局命中矩形同帧的拼音输入串；Android 拒绝旧 preedit 的迟到布局。
    pub preedit: String,

    /// 可点区域，译文在前（先命中）。
    pub hits: Vec<StripHit>,

    /// Rust 根据同一帧命中区域计算出的候选字绘制区域；Kotlin 不再自行推导。
    pub word_rects: Vec<StripWordRect>,

    /// 拼音行上各字之间的 x 坐标（布局像素），第 `i` 个是第 `i` 个字之前；没有拼音行时为空。
    pub preedit_edges: Vec<f32>,

    /// 拼音行的上下沿（布局像素），用于拼音行触摸命中。
    pub preedit_top: f32,

    pub preedit_bottom: f32,

    /// 候选词里有 emoji 的下标：渲染器画不出 COLRv1 的彩色 emoji，壳在词的位置上自己画。
    pub emoji: Vec<usize>,
}

impl StripMeta {
    /// Validate the complete Rust-owned layout snapshot before it crosses JNI.
    pub fn validate(&self) -> Result<(), &'static str> {
        if self.width == 0 || self.height == 0 { return Err("non-empty strip must have positive dimensions"); }
        if self.candidates_top > self.height { return Err("candidate row starts outside strip height"); }
        if self.candidate_indices.iter().any(|&i| i >= self.candidate_texts.len()) { return Err("candidate index exceeds text snapshot"); }
        let mut indices = self.candidate_indices.clone();
        indices.sort_unstable(); indices.dedup();
        if indices.len() != self.candidate_indices.len() { return Err("duplicate candidate index"); }

        // Check source hit geometry first to preserve precise diagnostics for malformed snapshots.
        for hit in &self.hits {
            if !self.candidate_indices.contains(&hit.candidate) { return Err("hit references candidate outside layout"); }
            if !hit.x.is_finite() || !hit.y.is_finite() || !hit.width.is_finite() || !hit.height.is_finite()
                || hit.x < 0.0 || hit.y < 0.0 || hit.width <= 0.0 || hit.height <= 0.0
                || hit.x + hit.width > self.width as f32 + 1.0 || hit.y + hit.height > self.height as f32 + 1.0 {
                return Err("hit rectangle is invalid or outside layout");
            }
        }
        for &candidate in &self.candidate_indices {
            if !self.hits.iter().any(|hit| hit.candidate == candidate && hit.sense.is_none()) {
                return Err("visible candidate has no primary hit rectangle");
            }
        }

        if self.word_rects.len() != self.candidate_indices.len() { return Err("word rectangle count does not match visible candidates"); }
        let mut word_indices = self.word_rects.iter().map(|rect| rect.candidate).collect::<Vec<_>>();
        word_indices.sort_unstable();
        let mut expected_indices = self.candidate_indices.clone(); expected_indices.sort_unstable();
        if word_indices != expected_indices { return Err("word rectangles do not match visible candidates"); }
        for rect in &self.word_rects {
            if !rect.x.is_finite() || !rect.y.is_finite() || !rect.width.is_finite() || !rect.height.is_finite()
                || rect.x < 0.0 || rect.y < 0.0 || rect.width <= 0.0 || rect.height <= 0.0
                || rect.x + rect.width > self.width as f32 + 1.0 || rect.y + rect.height > self.height as f32 + 1.0 {
                return Err("word rectangle is invalid or outside layout");
            }
            let Some(primary) = self.hits.iter().find(|hit| hit.candidate == rect.candidate && hit.sense.is_none()) else {
                return Err("word rectangle has no matching primary hit rectangle");
            };
            let expected_bottom = self.hits.iter().filter(|hit| hit.candidate == rect.candidate && hit.sense.is_some())
                .map(|hit| hit.y).fold(primary.y + primary.height, f32::min);
            let same = |a: f32, b: f32| (a - b).abs() <= 0.01;
            if !same(rect.x, primary.x) || !same(rect.y, primary.y) || !same(rect.width, primary.width)
                || !same(rect.height, expected_bottom - primary.y) {
                return Err("word rectangle does not match its hit geometry");
            }
        }
        if self.preedit_edges.iter().any(|x| !x.is_finite() || *x < 0.0 || *x > self.width as f32 + 1.0) { return Err("preedit edge is outside layout"); }
        if self.preedit_edges.windows(2).any(|pair| pair[1] < pair[0]) {
            return Err("preedit edges are not ordered from left to right");
        }
        if !self.preedit_top.is_finite() || !self.preedit_bottom.is_finite() || self.preedit_top < 0.0
            || self.preedit_bottom < self.preedit_top || self.preedit_bottom > self.height as f32 + 1.0 {
            return Err("preedit bounds are invalid");
        }
        if self.emoji.iter().any(|&i| i >= self.candidate_texts.len()) { return Err("emoji index exceeds text snapshot"); }
        Ok(())
    }
}

#[cfg(test)]
mod validation_tests {
    use super::StripMeta;
    use crate::strip::StripHit;
    fn snapshot() -> StripMeta {
        StripMeta {
            frame_id: 7, width: 100, height: 40, candidates_top: 12, background: 0,
            candidate_indices: vec![0, 2], candidate_texts: vec!["甲".into(), "云".into(), "乙".into()],
            preedit: "jia".into(),
            hits: vec![
                StripHit { candidate: 0, sense: None, x: 0.0, y: 12.0, width: 40.0, height: 28.0 },
                StripHit { candidate: 2, sense: None, x: 40.0, y: 12.0, width: 40.0, height: 28.0 },
            ],
            word_rects: vec![
                super::StripWordRect { candidate: 0, x: 0.0, y: 12.0, width: 40.0, height: 28.0 },
                super::StripWordRect { candidate: 2, x: 40.0, y: 12.0, width: 40.0, height: 28.0 },
            ],
            preedit_edges: vec![0.0, 8.0, 16.0], preedit_top: 0.0, preedit_bottom: 12.0, emoji: vec![],
        }
    }
    #[test] fn complete_snapshot_is_valid() { assert!(snapshot().validate().is_ok()); }
    #[test] fn every_visible_candidate_requires_a_primary_hit_box() {
        let mut meta = snapshot(); meta.hits.pop();
        assert_eq!(meta.validate(), Err("visible candidate has no primary hit rectangle"));
    }
    #[test] fn invalid_hit_geometry_and_hidden_candidate_refs_are_rejected() {
        let mut meta = snapshot(); meta.hits[0].x = 99.0;
        assert_eq!(meta.validate(), Err("hit rectangle is invalid or outside layout"));
        let mut meta = snapshot(); meta.hits[0].candidate = 1;
        assert_eq!(meta.validate(), Err("hit references candidate outside layout"));
    }
    #[test] fn word_rectangles_must_cover_exactly_the_visible_candidates() {
        let mut meta = snapshot(); meta.word_rects.pop();
        assert_eq!(meta.validate(), Err("word rectangle count does not match visible candidates"));
        let mut meta = snapshot(); meta.word_rects[0].candidate = 1;
        assert_eq!(meta.validate(), Err("word rectangles do not match visible candidates"));
    }
    #[test] fn word_rectangles_must_have_valid_geometry() {
        let mut meta = snapshot(); meta.word_rects[0].height = 0.0;
        assert_eq!(meta.validate(), Err("word rectangle is invalid or outside layout"));
    }
    #[test] fn word_rectangles_must_match_their_hit_geometry() {
        let mut meta = snapshot(); meta.word_rects[0].x = 1.0;
        assert_eq!(meta.validate(), Err("word rectangle does not match its hit geometry"));
        let mut meta = snapshot(); meta.word_rects[1].height = 20.0;
        assert_eq!(meta.validate(), Err("word rectangle does not match its hit geometry"));
    }
    #[test] fn word_rects_are_derived_from_primary_and_first_sense() {
        let hits = vec![
            StripHit { candidate: 4, sense: None, x: 5.0, y: 10.0, width: 30.0, height: 40.0 },
            StripHit { candidate: 4, sense: Some(1), x: 5.0, y: 31.0, width: 30.0, height: 19.0 },
            StripHit { candidate: 4, sense: Some(0), x: 5.0, y: 25.0, width: 30.0, height: 6.0 },
        ];
        let rects = super::word_rects(&[4], &hits);
        assert_eq!(rects.len(), 1);
        assert_eq!(rects[0].x, 5.0);
        assert_eq!(rects[0].y, 10.0);
        assert_eq!(rects[0].width, 30.0);
        assert_eq!(rects[0].height, 15.0);
    }
    #[test] fn duplicate_candidate_indices_are_rejected() {
        let mut meta = snapshot(); meta.candidate_indices = vec![0, 0];
        assert_eq!(meta.validate(), Err("duplicate candidate index"));
    }
    #[test] fn candidate_row_must_start_inside_the_strip() {
        let mut meta = snapshot(); meta.candidates_top = meta.height + 1;
        assert_eq!(meta.validate(), Err("candidate row starts outside strip height"));
    }
    #[test] fn preedit_edges_must_be_ordered_left_to_right() {
        let mut meta = snapshot(); meta.preedit_edges = vec![0.0, 16.0, 8.0];
        assert_eq!(meta.validate(), Err("preedit edges are not ordered from left to right"));
    }
}
