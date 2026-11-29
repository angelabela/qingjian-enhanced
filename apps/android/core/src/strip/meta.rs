//! 一帧候选条的布局与命中元数据（JSON 过 JNI）；候选字形由 Android 统一绘制。

use serde::Serialize;

use super::StripHit;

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
        if self.candidate_indices.iter().any(|&i| i >= self.candidate_texts.len()) { return Err("candidate index exceeds text snapshot"); }
        let mut indices = self.candidate_indices.clone();
        indices.sort_unstable();
        indices.dedup();
        if indices.len() != self.candidate_indices.len() { return Err("duplicate candidate index"); }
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
        if self.preedit_edges.iter().any(|x| !x.is_finite() || *x < 0.0 || *x > self.width as f32 + 1.0) {
            return Err("preedit edge is outside layout");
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
    #[test] fn duplicate_candidate_indices_are_rejected() {
        let mut meta = snapshot(); meta.candidate_indices = vec![0, 0];
        assert_eq!(meta.validate(), Err("duplicate candidate index"));
    }
}
