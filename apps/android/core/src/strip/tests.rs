//! 帧里的候选换成候选条要画的东西：译文只留第一条、长译文截断、emoji 与云端标记。

use super::*;
use crate::frame::FrameSense;

/// 一个字符算 1 点宽，量得准、好算。
fn chars(text: &str, _size: f32) -> f32 {
    text.chars().count() as f32
}

fn candidate(text: &str, senses: &[(Option<&'static str>, &str, bool)]) -> FrameCandidate {
    FrameCandidate {
        text: text.to_owned(),
        senses: senses
            .iter()
            .map(|&(pos, text, fresh)| FrameSense {
                pos,
                text: text.to_owned(),
                reading: None,
                fresh,
            })
            .collect(),
        forgettable: true,
        cloud: false,
        contact: false,
        custom_phrase: false,
    }
}

#[test]
fn only_the_first_sense_goes_under_the_word() {
    let rows = rows(
        &[
            candidate(
                "你好",
                &[(Some("int."), "hello", false), (None, "hi", false)],
            ),
            candidate("你好像", &[(Some("phr."), "you seem", true)]),
            candidate("你哈", &[]),
        ],
        1.0,
        chars,
    );
    assert_eq!(rows[0].index, "");
    assert_eq!(
        rows[0].annotation,
        vec![
            ("int. ".to_owned(), Tone::Pos),
            ("hello".to_owned(), Tone::Gloss)
        ]
    );
    assert_eq!(rows[1].annotation[1], ("you seem".to_owned(), Tone::Fresh));
    assert!(rows[2].annotation.is_empty());
}

#[test]
fn long_custom_phrases_are_limited_before_layout() {
    let mut phrase = candidate(&"常用语".repeat(60), &[]);
    phrase.custom_phrase = true;
    let rendered = rows(&[phrase], 1.0, chars);
    assert_eq!(rendered[0].text.chars().count(), MAX_CUSTOM_PHRASE_WIDTH as usize);
    assert!(rendered[0].text.ends_with('…'));
}

#[test]
fn long_glosses_are_cut_with_an_ellipsis() {
    assert_eq!(fit("hello", 5.0, |t| chars(t, 0.0)), "hello");
    assert_eq!(fit("hello world", 5.0, |t| chars(t, 0.0)), "hell…");
    assert_eq!(fit("hello", 0.0, |t| chars(t, 0.0)), "…");
}

#[test]
fn emoji_candidates_are_flagged() {
    assert!(has_emoji("👋"));
    assert!(has_emoji("❤️"));
    assert!(has_emoji("🇨🇳"));
    assert!(has_emoji("⌛"));
    assert!(has_emoji("⌚"));
    assert!(has_emoji("⏰"));
    assert!(!has_emoji("你好"));
    assert!(!has_emoji("hello"));
}

#[test]
fn emoji_candidates_only_hold_their_place() {
    let rows = rows(
        &[
            candidate("😄", &[]),
            candidate("👨‍👩‍👧", &[]),
            candidate("🇨🇳🇯🇵", &[]),
            candidate("微笑", &[]),
        ],
        1.0,
        chars,
    );
    assert_eq!(rows[0].text, "\u{3000}");
    assert_eq!(rows[1].text, "\u{3000}".repeat(3));
    assert_eq!(rows[2].text, "\u{3000}".repeat(2));
    assert_eq!(rows[3].text, "微笑");
}

#[test]
fn cloud_candidates_are_left_for_the_android_cloud_suggestion_row() {
    let mut cloud = candidate("空间改造方案", &[]);
    cloud.cloud = true;
    let rows = rows(&[candidate("空间", &[]), cloud], 1.0, chars);
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].text, "空间");
    assert!(!rows[0].cloud);
}

#[test]
fn malformed_input_fragments_are_removed_before_layout_and_do_not_take_slots() {
    let candidates = vec![
        candidate(":fhd", &[]),
        candidate(":xoxfpfdnBadm", &[]),
        candidate("1:zhud", &[]),
        candidate("2:cy", &[]),
        candidate("hello", &[]),
        candidate("你好", &[]),
    ];
    assert_eq!(visible_indices(&candidates), vec![4, 5]);
    let rendered = rows(&candidates, 1.0, chars);
    assert_eq!(rendered.len(), 2);
    assert_eq!(rendered[0].text, "hello");
    assert_eq!(rendered[1].text, "你好");
}

#[test]
fn embedded_numeric_internal_tokens_are_removed_but_short_ids_remain() {
    let candidates = vec![
        candidate("jbus2342aawt", &[]),
        candidate("hhw1", &[]),
        candidate("xoxfpfdnBadm", &[]),
        candidate("mtkg:0", &[]),
        candidate("nihzi:", &[]),
        candidate("你好", &[]),
    ];
    assert_eq!(visible_indices(&candidates), vec![1, 2, 5]);
    let rendered = rows(&candidates, 1.0, chars);
    assert_eq!(rendered.len(), 3);
    assert_eq!(rendered[0].text, "hhw1");
}
#[test]
fn ordinary_colons_inside_valid_text_are_not_filtered() {
    let candidates = vec![candidate("a:b", &[]), candidate("1st", &[])];
    assert_eq!(visible_indices(&candidates), vec![0, 1]);
}

#[test]
fn raw_input_tokens_are_not_accidentally_hidden_by_the_layout_filter() {
    // These strings can be valid literal input (IDs, abbreviations, punctuation, email/URL parts).
    // The layout filter only removes the explicitly malformed internal prefix patterns above.
    let candidates = vec![
        candidate("hhw1", &[]),
        candidate("hhgh.", &[]),
        candidate("xoxfpfdnBadm", &[]),
        candidate("user@example.com", &[]),
        candidate("https://example.com", &[]),
    ];
    assert_eq!(visible_indices(&candidates), vec![0, 1, 2, 3, 4]);
    let rendered = rows(&candidates, 1.0, chars);
    assert_eq!(rendered.len(), candidates.len());
}

#[test]
fn filtered_cloud_rows_keep_a_contiguous_display_index_mapping() {
    let mut cloud = candidate("云端词", &[]);
    cloud.cloud = true;
    let candidates = vec![candidate("😄", &[]), cloud, candidate("本地候选", &[])];
    assert_eq!(visible_indices(&candidates), vec![0, 2]);
    let rendered = rows(&candidates, 1.0, chars);
    assert_eq!(rendered.len(), 2);
    // 第二条显示行对应原候选下标 2；renderer 内部只能使用连续的显示下标 0、1。
    assert_eq!(rendered[0].text, "\u{3000}");
    assert_eq!(rendered[1].text, "本地候选");
}

#[test]
fn pinned_syllables_are_their_own_underlined_segment() {
    let frame = Frame {
        commit: String::new(),
        replace: 0,
        preedit: "开kai'fa".into(),
        preedit_cursor: 7,
        preedit_pinned: (1, 4),
        notice: String::new(),
        pinyin_choices: Vec::new(),
        candidates: Vec::new(),
        expression: false,
        single_chars: false,
        next_key_probabilities: Default::default(),
    };
    let preedit = preedit(&frame);
    let parts: Vec<(&str, PreeditStyle)> = preedit
        .segments
        .iter()
        .map(|s| (s.text.as_str(), s.style))
        .collect();
    assert_eq!(
        parts,
        [
            ("开", PreeditStyle::Typed),
            ("kai", PreeditStyle::Pinned),
            ("'fa", PreeditStyle::Typed)
        ]
    );
    assert_eq!(preedit.text(), "开kai'fa");
}
