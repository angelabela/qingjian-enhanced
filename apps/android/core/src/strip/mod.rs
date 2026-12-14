//! 候选条：把帧里的候选换成渲染器的行，画成位图交给壳贴（见 `docs/design/rendering.md`）。

mod hit;
mod meta;
mod painter;

use qingjian_render::{Preedit, PreeditSegment, PreeditStyle, Row, Tone};

use crate::frame::{Frame, FrameCandidate};

pub use self::hit::StripHit;
pub use self::meta::StripMeta;
pub use self::painter::StripPainter;

/// 译文一行最宽（点），超出的截断加省略号；与主题里候选条的译文字号一起定。
const MAX_GLOSS_WIDTH: f32 = 136.0;

/// 候选条译文的字号（点），与主题 `strip_cell` 里的一致，截断时量宽度用。
const GLOSS_SIZE: f32 = 13.0;

/// 单条用户常用语在候选栏的最大宽度（点）；约为常见手机候选区宽度的三分之一。
const MAX_CUSTOM_PHRASE_WIDTH: f32 = 120.0;
/// 候选词字号（点），与主题 `strip_cell` 里的一致。
const CANDIDATE_SIZE: f32 = 19.0;

/// 每个候选只带第一条译文（词性 + 释义），长的截断；更多的译文在长按气泡里。`text_scale` 是设置里的字号档，宽度与字号一起放大。
/// 内部输入残片（如 `:fhd`、`1:zhud`）不能成为候选，也不能占据布局槽位。
/// 只拦截明确的控制前缀与不可显示控制字符，不按普通单词的字母内容猜测。
fn displayable_candidate(candidate: &FrameCandidate) -> bool {
    let text = candidate.text.trim();
    if text.is_empty() || text.chars().any(|ch| {
        ch.is_control() || matches!(
            ch,
            '\u{00AD}' | '\u{034F}' | '\u{061C}' | '\u{180E}' |
            '\u{200B}' | '\u{200E}' | '\u{200F}' |
            '\u{202A}'..='\u{202E}' |
            '\u{2060}'..='\u{206F}' |
            '\u{FEFF}' | '\u{FFF9}'..='\u{FFFB}'
        )
    }) {
        return false;
    }
    if text.starts_with(':') {
        return false;
    }
    let bytes = text.as_bytes();
    let mut digits = 0;
    while digits < bytes.len() && bytes[digits].is_ascii_digit() {
        digits += 1;
    }
    if digits > 0
        && digits < bytes.len()
        && bytes[digits] == b':'
        && bytes.get(digits + 1).is_some_and(|byte| byte.is_ascii_alphabetic())
    {
        return false;
    }
    let has_ascii_letter = bytes.iter().any(u8::is_ascii_alphabetic);
    let has_ascii_digit = bytes.iter().any(u8::is_ascii_digit);
    let has_separator = bytes.iter().any(|byte| matches!(*byte, b':' | b'.' | b'_' | b'-'));
    let trailing_fragment = text.ends_with(':') || text.ends_with("...") || text.ends_with('…');
    let mut embedded_digit_run = 0usize;
    let mut run_start = 0usize;
    while run_start < bytes.len() {
        if bytes[run_start].is_ascii_digit() {
            let mut run_end = run_start;
            while run_end < bytes.len() && bytes[run_end].is_ascii_digit() { run_end += 1; }
            if run_end - run_start >= 3
                && bytes[..run_start].iter().any(u8::is_ascii_alphabetic)
                && bytes[run_end..].iter().any(u8::is_ascii_alphabetic)
            {
                embedded_digit_run = run_end - run_start;
                break;
            }
            run_start = run_end;
        } else {
            run_start += 1;
        }
    }
    !(has_ascii_letter && ((has_ascii_digit && has_separator) || trailing_fragment || embedded_digit_run >= 3))
}

fn visible_indices(candidates: &[FrameCandidate]) -> Vec<usize> {
    candidates
        .iter()
        .enumerate()
        .filter(|(_, candidate)| !candidate.cloud && displayable_candidate(candidate))
        .map(|(index, _)| index)
        .collect()
}

fn rows(
    candidates: &[FrameCandidate],
    text_scale: f32,
    mut measure: impl FnMut(&str, f32) -> f32,
) -> Vec<Row> {
    let (room, size) = (MAX_GLOSS_WIDTH * text_scale, GLOSS_SIZE * text_scale);
    // 渲染器只接收本地候选，行内下标必须连续；原始候选下标由 painter 单独映射回去。
    visible_indices(candidates)
        .into_iter()
        .enumerate()
        .map(|(display_index, original_index)| {
            let candidate = &candidates[original_index];
            // emoji 由壳在词的位置上画，这里只占位：系统字体画得出彩色 emoji 时两份会叠成重影（#902）
            let text = if has_emoji(&candidate.text) {
                emoji_placeholder(&candidate.text)
            } else {
                candidate.text.clone()
            };
            // 常用语的原文可能很长；先在 Rust 排版前按 1/3 候选区宽度截断，
            // 否则即使 Android 覆盖绘制时省略文字，底层布局仍会为整段原文预留宽度。
            let text = if candidate.custom_phrase {
                fit(&text, MAX_CUSTOM_PHRASE_WIDTH * text_scale, |value| {
                    measure(value, CANDIDATE_SIZE * text_scale)
                })
            } else {
                text
            };
            let mut row = Row::plain(display_index, text);
            row.index.clear();
            row.cloud = candidate.cloud;
            if let Some(sense) = candidate.senses.first() {
                let pos = sense.pos.map(|pos| format!("{pos} ")).unwrap_or_default();
                let room = room - measure(&pos, size);
                let gloss = fit(&sense.text, room, |text| measure(text, size));
                if !pos.is_empty() {
                    row.annotation.push((pos, Tone::Pos));
                }
                let tone = if sense.fresh {
                    Tone::Fresh
                } else {
                    Tone::Gloss
                };
                row.annotation.push((gloss, tone));
            }
            row
        })
        .collect()
}

/// 拼音行：九宫格选定的那几个字（[`Frame::preedit_pinned`]）一段画下划线，前后照常。
fn preedit(frame: &Frame) -> Preedit {
    let chars: Vec<char> = frame.preedit.chars().collect();
    let end = frame.preedit_pinned.1.min(chars.len());
    let start = frame.preedit_pinned.0.min(end);
    let segments = [
        (0, start, PreeditStyle::Typed),
        (start, end, PreeditStyle::Pinned),
        (end, chars.len(), PreeditStyle::Typed),
    ]
    .into_iter()
    .filter(|(from, to, _)| from < to)
    .map(|(from, to, style)| PreeditSegment {
        text: chars[from..to].iter().collect(),
        style,
    })
    .collect();
    Preedit {
        segments,
        cursor: frame.preedit_cursor,
    }
}

/// 放不下 `room` 点宽就从尾部去字加「…」。
fn fit(text: &str, room: f32, mut width: impl FnMut(&str) -> f32) -> String {
    if width(text) <= room {
        return text.to_owned();
    }
    let mut chars: Vec<char> = text.chars().collect();
    while !chars.is_empty() {
        chars.pop();
        let candidate: String = chars.iter().collect::<String>() + "…";
        if width(&candidate) <= room {
            return candidate;
        }
    }
    String::from("…")
}

/// 文本里有没有要按彩色 emoji 画的字：象形符号区、杂项技术符号（⌚⌛⏰ 这些默认就是 emoji，不带 FE0F）、
/// 杂项符号、变体选择符 U+FE0F。
fn has_emoji(text: &str) -> bool {
    text.chars().any(|c| {
        matches!(c as u32,
            0x1F000..=0x1FAFF | 0x2300..=0x23FF | 0x2600..=0x27BF | 0x2B00..=0x2BFF | 0xFE0F)
    })
}

/// emoji 候选的占位：每个看得见的 emoji 一个全角空格，与壳画的 emoji 差不多宽。
/// 连接符、变体选择符、肤色、标签与键帽组合符不占位，国旗的两个区域指示符算一个。
fn emoji_placeholder(text: &str) -> String {
    let mut regional = 0;
    let count = text
        .chars()
        .filter(|&c| match c as u32 {
            0x200D | 0xFE0E | 0xFE0F | 0x20E3 | 0x1F3FB..=0x1F3FF | 0xE0020..=0xE007F => false,
            0x1F1E6..=0x1F1FF => {
                regional += 1;
                regional % 2 == 1
            }
            _ => true,
        })
        .count();
    "\u{3000}".repeat(count.max(1))
}

#[cfg(test)]
mod tests;
