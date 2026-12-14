//! 候选条的画笔：记住最新一帧要显示的内容，壳要画时按宽度倍数与深浅色出一张位图。

use qingjian_render::{FontLibrary, Frame as RenderFrame, Layout, Mode, Renderer, TextSizes, Theme};

use super::{StripHit, StripMeta, has_emoji, preedit, rows, visible_indices};
use super::meta::word_rects;
use crate::appearance;
use crate::error::AndroidError;
use crate::frame::Frame;
use std::collections::hash_map::DefaultHasher;
use std::hash::{Hash, Hasher};

#[derive(Clone, Debug, PartialEq, Eq)]
struct StripCacheKey {
    theme_id: String,
    font_identity: &'static str,
    text_scale_bits: u32,
    candidate_weight: u16,
    density_bits: u32,
    dark: bool,
    highlighted: Option<usize>,
    visible_width: u32,
    content_signature: u64,
    layout: u8,
}

/// 中日同形字按简体选字形；学习语言是日语时译文里的汉字也用简体字形，与桌面端一致。
const LOCALE: &str = "zh-CN";

pub struct StripPainter {
    renderer: Renderer,

    light: Theme,

    dark: Theme,

    /// 字号档：候选字与译文一起的倍数，1 是主题自己的字号。
    text_scale: f32,

    /// 最新一帧要画的内容。
    content: RenderFrame,

    /// 单调递增的候选帧序号；随布局元数据传给 Android，拒绝旧帧回写。
    frame_id: u64,

    /// 渲染器的连续行下标 -> 原始候选下标（云候选被独立显示）。
    candidate_indices: Vec<usize>,

    /// 与 frame_id 同步的原始候选文本，防止同索引旧布局套到新候选上。 
    candidate_texts: Vec<String>,

    /// 与布局命中矩形同帧的原始拼音串。
    preedit_text: String,

    /// 原始候选中有 emoji 的下标。
    emoji: Vec<usize>,
    theme_id: String,
    candidate_weight: u16,
    content_signature: u64,
    cache: Option<(StripCacheKey, StripMeta)>,

    /// 最近一次引擎原始帧的基准布局；上下文重排始终相对这份顺序应用。
    base_candidate_indices: Vec<usize>,
    base_candidate_texts: Vec<String>,
    base_rows: Vec<qingjian_render::Row>,
    base_emoji: Vec<usize>,
    /// 显示下标到 Session 原始候选下标；用于保留「看到过」统计的原始索引语义。
    display_to_original: Vec<usize>,

}

impl StripPainter {
    /// 加载字体（只按清单读几个系统字体文件，不扫目录）；在装配 Engine 的后台线程里建。
    pub fn new() -> Result<Self, AndroidError> {
        let renderer = Renderer::new(FontLibrary::system(LOCALE)?);
        // 高亮移动的过渡要壳按帧回调，候选条先不播
        Ok(Self {
            renderer,
            light: Theme::light().with_animations(false),
            dark: Theme::dark().with_animations(false),
            text_scale: 1.0,
            content: RenderFrame::default(),
            frame_id: 0,
            candidate_indices: Vec::new(),
            candidate_texts: Vec::new(),
            preedit_text: String::new(),
            emoji: Vec::new(),
            theme_id: "default".to_owned(),
            candidate_weight: 400,
            content_signature: 0,
            cache: None,
            base_candidate_indices: Vec::new(),
            base_candidate_texts: Vec::new(),
            base_rows: Vec::new(),
            base_emoji: Vec::new(),
            display_to_original: Vec::new(),
        })
    }

    /// 换主题（内置主题 id，没有的退回缺省）与字号档；下一帧起生效。
    pub fn set_appearance(&mut self, theme: &str, text_scale: f32, candidate_weight: u16) {
        let sized = |dark: bool| {
            let theme = appearance::theme(theme, dark);
            let base_sizes = appearance::text_sizes(&theme, text_scale);
            // 译文是较细小的辅助信息；略微提高字号，减少低分辨率屏幕上的发虚感。
            let sizes = TextSizes {
                candidate: base_sizes.candidate,
                annotation: theme.theme_size("annotation").map(|size| size * text_scale * 1.25),
            };
            theme
                .with_text_sizes(sizes)
                .with_candidate_weight(Some(candidate_weight))
                .with_animations(false)
        };
        self.light = sized(false);
        self.dark = sized(true);
        self.text_scale = text_scale;
        self.theme_id = theme.to_owned();
        self.candidate_weight = candidate_weight;
        self.cache = None;
    }

    /// 记下一帧要显示的拼音、提示与候选。
    pub fn show(&mut self, frame: &Frame) {
        self.frame_id = self.frame_id.saturating_add(1);
        let mut signature = DefaultHasher::new();
        // Hash sequence boundaries explicitly: candidate/sense field sequences must not
        // become ambiguous when adjacent variable-length collections change shape.
        frame.preedit.hash(&mut signature);
        frame.preedit_cursor.hash(&mut signature);
        frame.preedit_pinned.hash(&mut signature);
        frame.notice.hash(&mut signature);
        frame.candidates.len().hash(&mut signature);
        for candidate in &frame.candidates {
            candidate.text.hash(&mut signature);
            candidate.forgettable.hash(&mut signature);
            candidate.cloud.hash(&mut signature);
            candidate.contact.hash(&mut signature);
            candidate.custom_phrase.hash(&mut signature);
            candidate.senses.len().hash(&mut signature);
            for sense in &candidate.senses {
                sense.pos.hash(&mut signature);
                sense.text.hash(&mut signature);
                sense.reading.hash(&mut signature);
                sense.fresh.hash(&mut signature);
            }
        }
        self.content_signature = signature.finish();
        self.candidate_indices = visible_indices(&frame.candidates);
        self.candidate_texts = frame.candidates.iter().map(|candidate| candidate.text.clone()).collect();
        self.preedit_text = frame.preedit.clone();
        // Emoji 下标覆盖所有候选，包括被独立追加到 Kotlin 侧的云候选；
        // Kotlin 用自己的 wordRect 取得补充候选区域，再统一绘制彩色 Emoji。
        self.emoji = frame
            .candidates
            .iter()
            .enumerate()
            .filter(|(_, candidate)| has_emoji(&candidate.text))
            .map(|(i, _)| i)
            .collect();
        self.content = RenderFrame {
            preedit: (!frame.preedit.is_empty()).then(|| preedit(frame)),
            rows: rows(&frame.candidates, self.text_scale, |text, size| {
                self.renderer.measure_points(text, size)
            }),
            highlighted: None,
            footer: None,
            previous_page: false,
            next_page: false,
            sentence: None,
            status: (!frame.notice.is_empty()).then(|| frame.notice.clone()),
            mode: Mode::default(),
            columns: 0,
            column_ems: Vec::new(),
            reversed: false,
        };
        self.base_candidate_indices = self.candidate_indices.clone();
        self.base_candidate_texts = self.candidate_texts.clone();
        self.base_rows = self.content.rows.clone();
        self.base_emoji = self.emoji.clone();
        self.display_to_original = (0..self.candidate_texts.len()).collect();
        self.cache = None;
    }

    /// 按 Android 的显示顺序重排同一候选帧；校验文本快照，避免把迟到的排序套到新输入。
    pub fn reorder(&mut self, order: &[usize], expected_texts: &[String]) -> bool {
        let count = self.base_candidate_texts.len();
        if self.base_candidate_texts != expected_texts || order.len() != count {
            return false;
        }
        let mut seen = vec![false; count];
        for &index in order {
            if index >= count || seen[index] {
                return false;
            }
            seen[index] = true;
        }

        let mut reordered_rows = Vec::with_capacity(self.base_rows.len());
        let mut reordered_indices = Vec::with_capacity(self.base_candidate_indices.len());
        for (display_index, &original_index) in order.iter().enumerate() {
            if let Some(row_index) = self.base_candidate_indices.iter().position(|&value| value == original_index) {
                reordered_rows.push(self.base_rows[row_index].clone());
                reordered_indices.push(display_index);
            }
        }
        self.content.rows = reordered_rows;
        self.candidate_indices = reordered_indices;
        self.candidate_texts = order.iter().map(|&index| self.base_candidate_texts[index].clone()).collect();
        self.emoji = order.iter().enumerate()
            .filter_map(|(display_index, &original_index)| self.base_emoji.contains(&original_index).then_some(display_index))
            .collect();
        self.display_to_original = order.to_vec();
        self.frame_id = self.frame_id.saturating_add(1);
        let mut signature = DefaultHasher::new();
        self.candidate_texts.hash(&mut signature);
        order.hash(&mut signature);
        self.content_signature = signature.finish();
        self.cache = None;
        true
    }

    /// 把重排后的显示下标还原为 Session 原始候选下标。
    pub fn original_candidate_index(&self, display_index: usize) -> Option<usize> {
        self.display_to_original.get(display_index).copied()
    }

    /// 画最新一帧。`scale` 是 dp → 像素的倍数（`displayMetrics.density`）。
    pub fn paint(
        &mut self,
        highlighted: Option<usize>,
        scale: f32,
        dark: bool,
        visible_width: u32,
    ) -> Result<StripMeta, AndroidError> {
        // 空候选帧不进入栅格渲染器；无可绘制内容时返回空元数据，避免生成 0×N 位图。
        if self.content.rows.is_empty()
            && self.content.preedit.is_none()
            && self.content.status.is_none()
        {
            return Ok(StripMeta {
                frame_id: self.frame_id,
                width: 0,
                height: 0,
                candidates_top: 0,
                background: 0,
                candidate_indices: self.candidate_indices.clone(),
                candidate_texts: self.candidate_texts.clone(),
                preedit: self.preedit_text.clone(),
                hits: Vec::new(),
                word_rects: Vec::new(),
                preedit_edges: Vec::new(),
                preedit_top: 0.0,
                preedit_bottom: 0.0,
                emoji: Vec::new(),
            });
        }
        // 防止无效 density 进入渲染器的像素尺寸换算。
        let scale = if scale.is_finite() && scale > 0.0 { scale } else { 1.0 };
        self.content.highlighted = highlighted.and_then(|original| {
            self.candidate_indices
                .iter()
                .position(|&index| index == original)
        });
        let theme = if dark { &self.dark } else { &self.light };
        let key = StripCacheKey {
            theme_id: self.theme_id.clone(),
            font_identity: LOCALE,
            text_scale_bits: self.text_scale.to_bits(),
            candidate_weight: self.candidate_weight,
            density_bits: scale.to_bits(),
            dark,
            highlighted: self.content.highlighted,
            visible_width,
            content_signature: self.content_signature,
            layout: 0,
        };
        if let Some((cached_key, cached_meta)) = &self.cache {
            if cached_key == &key {
                let mut cached = cached_meta.clone();
                cached.frame_id = self.frame_id;
                return Ok(cached);
            }
        }
        let snapshot = self.renderer.layout_only(&self.content, Layout::Strip, theme, scale)?;
        let width = snapshot.width.ceil().max(0.0) as u32;
        let height = snapshot.height.ceil().max(0.0) as u32;
        if width == 0 || height == 0 {
            return Ok(StripMeta {
                frame_id: self.frame_id,
                width: 0,
                height: 0,
                candidates_top: 0,
                background: 0,
                candidate_indices: self.candidate_indices.clone(),
                candidate_texts: self.candidate_texts.clone(),
                preedit: self.preedit_text.clone(),
                hits: Vec::new(),
                word_rects: Vec::new(),
                preedit_edges: Vec::new(),
                preedit_top: 0.0,
                preedit_bottom: 0.0,
                emoji: Vec::new(),
            });
        }
        let background = theme.variable("surface").map_or(0, appearance::argb);
        let hits: Vec<StripHit> = snapshot.hits.iter()
            .filter_map(|region| StripHit::new(region, (0, 0)))
            .filter_map(|mut hit| {
                let original = *self.candidate_indices.get(hit.candidate)?;
                if !hit.x.is_finite() || !hit.y.is_finite() || !hit.width.is_finite() || !hit.height.is_finite()
                    || hit.width <= 0.0 || hit.height <= 0.0 { return None; }
                hit.candidate = original;
                Some(hit)
            }).collect();
        let word_rects = word_rects(&self.candidate_indices, &hits);
        let meta = StripMeta {
            frame_id: self.frame_id,
            width,
            height,
            candidates_top: snapshot.candidates_top().ceil().max(0.0) as u32,
            background,
            candidate_indices: self.candidate_indices.clone(),
                candidate_texts: self.candidate_texts.clone(),
            preedit: self.preedit_text.clone(),
            hits,
            word_rects,
            preedit_edges: snapshot.preedit.as_ref().map_or_else(Vec::new, |hit| hit.edges.clone()),
            preedit_top: snapshot.preedit.as_ref().map_or(0.0, |hit| hit.y),
            preedit_bottom: snapshot.preedit.as_ref().map_or(0.0, |hit| hit.y + hit.height),
            emoji: self.emoji.clone(),
        };
        meta.validate().map_err(AndroidError::InvalidStripMetadata)?;
        self.cache = Some((key, meta.clone()));
        Ok(meta)
    }

    /// 兼容旧 JNI 符号；布局快照不生成可复制的位图像素。
    pub fn copy_pixels(&self, _out: &mut [u8]) -> bool { false }
}
