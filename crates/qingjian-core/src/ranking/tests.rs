//! 词级排序：结构项、上下文得分、去重，以及前缀词与单字的先后。

use super::*;
use qingjian_dictionary::Match;

fn hit<'a>(text: &'a str, pinyin: &'a str, frequency: u32, exact: bool) -> Match<'a> {
    Match {
        text,
        pinyin,
        frequency,
        reading_total: 0,
        tones: Default::default(),
        secondary: false,
        exact,
    }
}

#[test]
fn exact_and_reading_structure_still_beat_frequency() {
    let mut items = vec![
        Scored {
            hit: hit("开发者", "kai fa zhe", 99999, false),
            full_last: true,
            coverage: 5,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
        Scored {
            hit: hit("开放", "kai fang", 20000, true),
            full_last: false,
            coverage: 5,
            abbreviated: 0,
            weight: 5,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
        Scored {
            hit: hit("开发", "kai fa", 9000, true),
            full_last: true,
            coverage: 5,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
    ];
    rank(&mut items, usize::MAX, |_| (0, 0.0));
    let texts: Vec<&str> = items.iter().map(|s| s.hit.text).collect();
    assert_eq!(texts, ["开发", "开放", "开发者"]);
}

#[test]
fn high_static_frequency_beats_personal_weight_within_same_reading_tier() {
    let mut items = vec![
        Scored {
            hit: hit("低频词", "shi", 120_000, true),
            full_last: true,
            coverage: 3,
            abbreviated: 0,
            weight: 50,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
        Scored {
            hit: hit("常用词", "shi", 2_000_000, true),
            full_last: true,
            coverage: 3,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
    ];
    rank(&mut items, usize::MAX, |_| (0, 0.0));
    assert_eq!(items[0].hit.text, "常用词");
}

#[test]
fn exact_typed_pinyin_beats_high_frequency_fuzzy_reading() {
    let mut items = vec![
        Scored {
            hit: hit("想死", "xiang si", 8_000_000, true),
            full_last: true,
            coverage: 7,
            abbreviated: 0,
            weight: 0,
            penalty: FUZZY_PENALTY * 2.0,
            tone_cost: 0,
            split: false,
        },
        Scored {
            hit: hit("现实", "xian shi", 120_000, true),
            full_last: true,
            coverage: 7,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
    ];
    rank(&mut items, usize::MAX, |_| (0, 0.0));
    assert_eq!(items[0].hit.text, "现实");

    // 即使模糊音候选有历史学习权重，也不能冒充本次输入的原样读音。
    for item in &mut items {
        if item.hit.text == "想死" {
            item.weight = 3;
        }
    }
    rank(&mut items, usize::MAX, |_| (0, 0.0));
    assert_eq!(items[0].hit.text, "现实");
}

#[test]
fn context_score_orders_within_the_same_structure() {
    let mut items = vec![
        Scored {
            hit: hit("把", "ba", 3_000_000, true),
            full_last: true,
            coverage: 2,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
        Scored {
            hit: hit("吧", "ba", 2_000_000, true),
            full_last: true,
            coverage: 2,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
    ];
    // 同一读音结构档内先按词库频率排序：高频的 把 不被较低频但更符合上下文的 吧 压过。
    let by_context = |s: &Scored<'_>| (0, if s.hit.text == "吧" { -1.0 } else { -6.0 });
    rank(&mut items, usize::MAX, by_context);
    let texts: Vec<&str> = items.iter().map(|s| s.hit.text).collect();
    assert_eq!(texts, ["把", "吧"]);
    // 同一输入串下选过的记录在词频相同的情况下仍然有效。
    for item in &mut items {
        item.hit.frequency = 2_000_000;
    }
    rank(&mut items, usize::MAX, |s| {
        (
            u32::from(s.hit.text == "把"),
            if s.hit.text == "吧" { -1.0 } else { -6.0 },
        )
    });
    assert_eq!(items[0].hit.text, "把");
    // 同分时用户选过的、非模糊音的靠前
    for item in &mut items {
        item.weight = u32::from(item.hit.text == "把") * 3;
    }
    rank(&mut items, usize::MAX, |_| (0, -2.0));
    assert_eq!(items[0].hit.text, "把");
    for item in &mut items {
        item.weight = 3;
        // 让静态词频相同，单独验证模糊音代价能否打破平手。
        item.hit.frequency = 2_000_000;
        item.penalty = if item.hit.text == "把" {
            FUZZY_PENALTY
        } else {
            0.0
        };
    }
    rank(&mut items, usize::MAX, |_| (0, -2.0));
    assert_eq!(items[0].hit.text, "吧");
}

#[test]
fn same_pinyin_words_and_single_chars_are_ordered_by_frequency() {
    let mut items = vec![
        Scored {
            hit: hit("是", "shi", 100, true),
            full_last: true,
            coverage: 2,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
        Scored {
            hit: hit("世事", "shi", 900, true),
            full_last: true,
            coverage: 4,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
        Scored {
            hit: hit("时", "shi", 500, true),
            full_last: true,
            coverage: 2,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
        Scored {
            hit: hit("事", "shi", 300, true),
            full_last: true,
            coverage: 2,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
    ];
    rank(&mut items, usize::MAX, |_| (0, 0.0));
    let texts: Vec<&str> = items.iter().map(|item| item.hit.text).collect();
    assert_eq!(texts, ["世事", "时", "事", "是"]);
}

#[test]
fn fewer_abbreviated_syllables_win_at_equal_coverage() {
    let mut items = vec![
        Scored {
            hit: hit("开放啊", "kai fang a", 132, true),
            full_last: true,
            coverage: 5,
            abbreviated: 1,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
        Scored {
            hit: hit("开放", "kai fang", 500_000, true),
            full_last: false,
            coverage: 5,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
    ];
    rank(&mut items, usize::MAX, |_| (0, 0.0));
    assert_eq!(items[0].hit.text, "开放");
}

#[test]
fn weight_bonus_is_logarithmic_and_capped() {
    assert_eq!(weight_bonus(0), 0.0);
    assert!(weight_bonus(1) < weight_bonus(10));
    assert_eq!(weight_bonus(WEIGHT_CAP), weight_bonus(WEIGHT_CAP * 50));
    assert!(weight_bonus(u32::MAX) < 1.6);
}

#[test]
fn deduplicates_by_text_keeping_best() {
    let mut items = vec![
        Scored {
            hit: hit("西安", "xi an", 4000, false),
            full_last: true,
            coverage: 4,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
        Scored {
            hit: hit("西安", "xi an", 4000, true),
            full_last: true,
            coverage: 4,
            abbreviated: 0,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
    ];
    rank(&mut items, usize::MAX, |_| (0, 0.0));
    assert_eq!(items.len(), 1);
    assert!(items[0].hit.exact);
}

fn candidate<'a>(text: &'a str, coverage: usize, secondary: bool) -> Scored<'a> {
    Scored {
        hit: Match {
            secondary,
            ..hit(text, "", 100, true)
        },
        full_last: true,
        coverage,
        abbreviated: 0,
        weight: 0,
        penalty: 0.0,
        tone_cost: 0,
        split: false,
    }
}

#[test]
fn a_few_words_then_single_chars_and_secondary_prefix_words_last() {
    // `rizhi`：整段 5 个字母，首音节 ri 两个；日职 来自补充词库，盖住整段照样占名额，你邮 这类补充词库的前缀词排最后
    let mut items = vec![
        candidate("日至", 5, false),
        candidate("日治", 5, false),
        candidate("日止", 5, false),
        candidate("日志", 5, false),
        candidate("日职", 5, true),
        candidate("日值", 5, false),
        candidate("日职业", 3, true),
        candidate("日制", 5, false),
        candidate("日", 2, false),
        candidate("驲", 2, false),
    ];
    arrange(&mut items, 5, 5, 2, true, |_| false, |_| false);
    let texts: Vec<&str> = items.iter().map(|s| s.hit.text).collect();
    assert_eq!(
        texts,
        [
            "日至",
            "日治",
            "日止",
            "日志",
            "日值",
            "日制",
            "日",
            "驲",
            "日职",
            "日职业"
        ]
    );
}

#[test]
fn a_single_syllable_keeps_the_ranked_order() {
    let mut items = vec![
        candidate("你", 2, false),
        candidate("尼", 2, true),
        candidate("妮", 2, false),
    ];
    arrange(&mut items, 2, 2, 2, true, |_| false, |_| false);
    let texts: Vec<&str> = items.iter().map(|s| s.hit.text).collect();
    // 扩展词库的单字不再抢在主词库候选之前。
    assert_eq!(texts, ["你", "妮", "尼"]);
}

#[test]
fn a_single_syllable_puts_fuzzy_chars_after_the_first_typed_chars() {
    let fuzzy = |text| Scored {
        penalty: FUZZY_PENALTY,
        ..candidate(text, 2, false)
    };
    let typed = ["子", "字", "自", "兹", "仔", "紫", "姊", "资", "滋"];
    let mut items = vec![fuzzy("只"), fuzzy("之"), fuzzy("知")];
    items.extend(typed.iter().map(|text| candidate(text, 2, false)));
    items.push(candidate("孖", 2, false));
    // 这个输入串下选过的 知 不等
    arrange(
        &mut items,
        2,
        2,
        2,
        true,
        |item| item.hit.text == "知",
        |_| false,
    );
    let texts: Vec<&str> = items.iter().map(|s| s.hit.text).collect();
    let mut expected = vec!["知"];
    expected.extend(typed);
    expected.extend(["只", "之", "孖"]);
    assert_eq!(texts, expected);
}


#[test]
fn zero_frequency_and_secondary_single_chars_are_delayed() {
    let mut zero = candidate("㕯", 2, false);
    zero.hit.frequency = 0;
    let mut secondary = candidate("䇱", 2, true);
    let mut items = vec![zero, secondary, candidate("你", 2, false)];
    arrange(&mut items, 2, 2, 2, true, |_| false, |_| false);
    let texts: Vec<&str> = items.iter().map(|item| item.hit.text).collect();
    assert_eq!(texts, ["你", "㕯", "䇱"]);
}

#[test]
fn a_prefix_choice_cannot_promote_a_split_reading_over_full_input_matches() {
    let mut split_prefix = candidate("你", 1, false);
    split_prefix.split = true;
    split_prefix.weight = 28;
    let mut items = vec![split_prefix, candidate("那", 2, false)];
    // 「你」曾在前缀 n 下被选过；它不能因此绕过 na 的整段匹配分类。
    arrange(
        &mut items,
        2,
        2,
        1,
        true,
        |item| item.hit.text == "你",
        |_| false,
    );
    let texts: Vec<&str> = items.iter().map(|item| item.hit.text).collect();
    assert_eq!(texts, ["那", "你"]);
}


#[test]
fn long_tail_words_are_demoted_only_for_long_abbreviations() {
    let mut items = vec![
        Scored {
            hit: hit("稀有标题", "xi yao", 120, true),
            full_last: true,
            coverage: 4,
            abbreviated: 3,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
        Scored {
            hit: hit("常用词组", "xi yang", 900, true),
            full_last: true,
            coverage: 4,
            abbreviated: 3,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
    ];
    rank(&mut items, usize::MAX, |_| (0, 0.0));
    assert_eq!(items[0].hit.text, "常用词组");
    assert_eq!(items[1].hit.text, "稀有标题");

    // 完整拼音不触发长尾降权。
    for item in &mut items {
        item.abbreviated = 0;
    }
    rank(&mut items, usize::MAX, |_| (0, 0.0));
    assert_eq!(items[0].hit.text, "常用词组"); // 词频仍然正常参与排序
}

#[test]
fn learned_long_tail_word_is_exempt_from_abbreviation_demotion() {
    let mut items = vec![
        Scored {
            hit: hit("稀有标题", "xi yao", 120, true),
            full_last: true,
            coverage: 4,
            abbreviated: 3,
            weight: 1,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
        Scored {
            hit: hit("常用词组", "xi yang", 120, true),
            full_last: true,
            coverage: 4,
            abbreviated: 3,
            weight: 0,
            penalty: 0.0,
            tone_cost: 0,
            split: false,
        },
    ];
    rank(&mut items, usize::MAX, |_| (0, 0.0));
    assert_eq!(items[0].hit.text, "稀有标题");
}
