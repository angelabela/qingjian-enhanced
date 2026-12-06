//! 上屏后的联想：先个人接续再语言模型、只给短的汉字词语与短句、上屏联想词推进上文。

use super::*;

use crate::traditional::TraditionalVariant;

/// 「开发」后面常接「者」「了」，还有一个标点与一个过长的片段，联想里都不该出现。
struct FollowModel;

impl LanguageModel for FollowModel {
    fn log_prob(&self, _previous: Option<&str>, _word: &str) -> Option<f64> {
        None
    }

    fn successors(&self, previous: &str, limit: usize) -> Vec<String> {
        let words: &[&str] = match previous {
            "开发" => &[
                "，",
                "了",
                "开发区管理委员会全体工作人员",
                "开发区管委会",
                "者",
                "共同创造美好生活",
            ],
            "了" => &["吧"],
            "智能" => &["化", "手机", "助手"],
            "明" => &["明天", "明明", "明白", "明亮"],
            _ => &[],
        };
        words.iter().take(limit).map(|w| (*w).to_owned()).collect()
    }
}

fn follow_engine() -> Engine {
    engine()
        .with_language_model(Box::new(FollowModel))
        .with_learner(Box::new(WordLearner::default()))
}

fn commit_first(engine: &mut Engine, input: &str) -> String {
    engine.set_input(input);
    let first = engine.query().unwrap().candidates.items[0].clone();
    engine.commit(&first)
}

fn commit_exact(engine: &mut Engine, input: &str, text: &str) -> String {
    engine.set_input(input);
    let candidate = engine
        .query()
        .unwrap()
        .candidates
        .items
        .into_iter()
        .find(|candidate| candidate.kind == CandidateKind::Chinese && candidate.text == text)
        .unwrap_or_else(|| panic!("missing candidate {text} for {input}"));
    engine.commit(&candidate)
}

#[test]
fn a_common_single_character_can_offer_multiple_continuations() {
    let mut engine = follow_engine();
    assert_eq!(engine.commit_follow_up("明"), "明");
    assert_eq!(engine.follow_ups(8), ["明天", "明明", "明白", "明亮"]);
}

#[test]
fn follow_ups_list_short_han_words_after_a_committed_word() {
    let mut engine = follow_engine();
    assert!(engine.follow_ups(8).is_empty(), "句首没有上文");
    assert_eq!(commit_first(&mut engine, "kaifa"), "开发");
    assert_eq!(
        engine.follow_ups(8),
        ["了", "开发区管委会", "者", "共同创造美好生活"]
    );
    assert_eq!(engine.follow_ups(1), ["了"]);
    // 还在组句时不给
    engine.set_input("kai");
    assert!(engine.follow_ups(8).is_empty());
}

#[test]
fn the_users_own_continuations_come_first() {
    let mut engine = follow_engine();
    commit_first(&mut engine, "kaifa");
    commit_first(&mut engine, "kafei");
    commit_first(&mut engine, "kaifa");
    assert_eq!(
        engine.follow_ups(8),
        ["咖啡", "了", "开发区管委会", "者", "共同创造美好生活"]
    );
}

#[test]
fn model_continuations_keep_a_slot_when_personal_history_is_present() {
    let mut engine = follow_engine();
    assert_eq!(commit_exact(&mut engine, "zhineng", "智能"), "智能");
    assert_eq!(commit_first(&mut engine, "kafei"), "咖啡");
    assert_eq!(commit_exact(&mut engine, "zhineng", "智能"), "智能");
    assert_eq!(commit_first(&mut engine, "kafei"), "咖啡");
    assert_eq!(commit_exact(&mut engine, "zhineng", "智能"), "智能");
    assert_eq!(commit_first(&mut engine, "kaifa"), "开发");
    assert_eq!(commit_exact(&mut engine, "zhineng", "智能"), "智能");

    // 即使个人 n-gram 已有多个后续词，模型的直接词内补全「化」仍应留在候选区。
    assert_eq!(engine.follow_ups(2), ["咖啡", "化"]);
}

#[test]
fn committing_a_follow_up_moves_the_context_on() {
    let mut engine = follow_engine();
    commit_first(&mut engine, "kaifa");
    assert_eq!(engine.commit_follow_up("了"), "了");
    assert_eq!(engine.follow_ups(8), ["吧"]);
    // 联想词照常记转移：下次「开发」后面「了」排第一
    commit_first(&mut engine, "kaifa");
    assert_eq!(engine.follow_ups(8)[0], "了");
}

#[test]
fn learned_character_sequence_suggests_the_next_word_from_a_combined_prefix() {
    let mut engine = follow_engine();

    // 用户第一次逐字选择「智能化一点」：前两个字分别上屏，也要学出「智能 → 化」。
    for (input, text) in [
        ("zhi", "智"),
        ("neng", "能"),
        ("hua", "化"),
        ("yi", "一"),
        ("dian", "点"),
    ] {
        assert_eq!(commit_exact(&mut engine, input, text), text);
    }

    // 后来把「智能」作为一个完整词上屏，联想应当从之前逐字学习的短语中接出「化」。
    assert_eq!(commit_exact(&mut engine, "zhineng", "智能"), "智能");
    assert_eq!(engine.follow_ups(8).first().map(String::as_str), Some("化"));

    // 「化」上屏后，上下文向前推进，自动联想下一段「一」。
    assert_eq!(engine.commit_follow_up("化"), "化");
    assert_eq!(engine.follow_ups(8).first().map(String::as_str), Some("一"));
}

#[test]
fn a_whole_learned_word_teaches_its_internal_prefixes() {
    let mut engine = follow_engine();
    let phrase = Candidate {
        text: "智能化".to_owned(),
        kind: CandidateKind::Chinese,
        syllables: vec!["zhi".into(), "neng".into(), "hua".into()],
        reading: None,
        translation: None,
        aux_code: None,
    };
    engine.set_input("zhinenghua");
    assert_eq!(engine.commit(&phrase), "智能化");
    assert_eq!(commit_exact(&mut engine, "zhineng", "智能"), "智能");
    assert_eq!(engine.follow_ups(8).first().map(String::as_str), Some("化"));
}

#[test]
fn fuzzy_partial_digraphs_do_not_expand_to_unrelated_initials() {
    use qingjian_dictionary::SyllablePattern;

    let rules = crate::fuzzy::FuzzyRules::ALL;
    for typed in ["zh", "ch", "sh"] {
        let expanded = rules.expand(&[SyllablePattern::prefix(typed)]);
        let positions = expanded.positions();
        let forms: Vec<&str> = positions[0].iter().map(|pattern| pattern.text).collect();
        assert_eq!(forms, [typed]);
    }
    // 完整音节仍保留正常的模糊音双向匹配。
    let expanded = rules.expand(&[SyllablePattern::complete("zhi")]);
    let complete = expanded.positions();
    let forms: Vec<&str> = complete[0].iter().map(|pattern| pattern.text).collect();
    assert_eq!(forms, ["zhi", "zi"]);
}

#[test]
fn dictionary_prefixes_supply_common_follow_ups_when_the_lm_has_no_entry() {
    let dictionary = crate::dictionary::Dictionary::parse(
        "明\tming\t9000\n明天\tming tian\t8000\n明明\tming ming\t7000\n明白\tming bai\t6000\n明亮\tming liang\t5000\n智能\tzhi neng\t9000\n智能化\tzhi neng hua\t8500\n"
    ).unwrap();
    let mut engine = Engine::new(dictionary).with_learner(Box::new(WordLearner::default()));

    // 句首刚提交「明」时，不能依赖 LM 的 bigram 词表才能给出常见词。
    assert_eq!(engine.commit_follow_up("明"), "明");
    assert_eq!(engine.follow_ups(3), ["明天", "明明", "明白"]);

    // 多字前缀只给下一字，不把整个长词重复显示。
    assert_eq!(engine.commit_follow_up("智能"), "智能");
    assert_eq!(engine.follow_ups(3), ["化"]);
}

#[test]
fn follow_ups_follow_traditional_output() {
    let mut engine = follow_engine();
    engine.set_traditional(TraditionalVariant::Taiwan);
    assert_eq!(commit_first(&mut engine, "kaifa"), "開發");
    assert_eq!(
        engine.follow_ups(8),
        ["了", "開發區管委會", "者", "共同創造美好生活"]
    );
    assert_eq!(engine.commit_follow_up("了"), "了");
    assert_eq!(engine.follow_ups(8), ["吧"]);
}
