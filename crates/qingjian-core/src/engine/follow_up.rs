//! 上屏后的联想：一个中文词上屏、组句也结束了，列出最可能接在它后面的词，点了直接上屏（Android 候选条用）。
//!
//! 先列用户自己在这个词后面接过的（个人 n-gram），再补语言模型里最常见的接续；只给全是汉字、不超过
//! [`MAX_FOLLOW_UP_CHARS`] 个字的词或短句。上屏的联想词照常记词频与转移，并接着推进上文，可以一路点下去。

use super::commit::LastCommit;
use super::input_log::InputSource;
use super::learning::Learner;
use super::{EXPLICIT_TRANSITION_WEIGHT, Engine};
use crate::candidate::{Candidate, CandidateKind};

/// 联想候选允许词语与短句；12 字足以覆盖常见短表达，同时避免整段长文本挤满候选栏。
const MAX_FOLLOW_UP_CHARS: usize = 12;

impl Engine {
    /// 接在刚上屏的中文词后面的联想，最多 `limit` 个；上文断了（句首、标点、英文、回车上屏拼音之后）或还在组句时为空。
    /// 繁体输出开着时给繁体。
    pub fn follow_ups(&self, limit: usize) -> Vec<String> {
        if limit == 0 || !self.composition.is_empty() {
            return Vec::new();
        }
        let Some(previous) = self.chain.previous() else {
            return Vec::new();
        };
        let fits = |word: &str| {
            let chars = word.chars().count();
            (1..=MAX_FOLLOW_UP_CHARS).contains(&chars) && word.chars().all(crate::sentence::is_han)
        };
        let mut user_words: Vec<String> = Vec::new();
        if let Some(ngram) = self.learner.user_ngram() {
            for (word, _) in ngram.successors(previous) {
                if fits(word) && !user_words.iter().any(|existing| existing == word) {
                    user_words.push(word.to_owned());
                }
            }
        }
        // 多取一些：过滤掉的（标点、英文、长片段）不占名额
        let mut model_words: Vec<String> = Vec::new();
        for word in self.language_model.successors(previous, limit * 4) {
            if fits(&word) && !model_words.contains(&word) {
                model_words.push(word);
            }
        }

        // 个人接续仍优先，但不能让一长串个人记录把语言模型的直接补全全部挤掉。
        // 多字前缀（如「智能」）的词内续写排在模型结果前面，因此至少保留 1–2 个模型位置。
        let reserve_cap = if limit >= 4 { 2 } else if limit >= 2 { 1 } else { 0 };
        let user_prefix_len = limit.saturating_sub(reserve_cap);
        let reserved_model: Vec<String> = model_words
            .iter()
            .filter(|model| !user_words.iter().take(user_prefix_len).any(|user| user == *model))
            .take(reserve_cap)
            .cloned()
            .collect();
        let user_budget = limit.saturating_sub(reserved_model.len());
        let mut words: Vec<String> = user_words.iter().take(user_budget).cloned().collect();
        for word in reserved_model {
            if words.len() >= limit {
                break;
            }
            if !words.contains(&word) {
                words.push(word);
            }
        }
        for word in model_words {
            if words.len() >= limit {
                break;
            }
            if !words.contains(&word) {
                words.push(word);
            }
        }
        for word in user_words {
            if words.len() >= limit {
                break;
            }
            if !words.contains(&word) {
                words.push(word);
            }
        }
        words
            .into_iter()
            .map(|word| self.traditional.convert(&word))
            .collect()
    }

    /// 点了联想词 `text`（[`Self::follow_ups`] 给的那份，繁体输出时是繁体）：记词频与转移、推进上文，返回交给应用的文字。
    /// 不算选词、不计键数：没有敲键。
    pub fn commit_follow_up(&mut self, text: &str) -> String {
        if text.is_empty() {
            return String::new();
        }
        let word = self
            .traditional
            .restore(text)
            .unwrap_or_else(|| text.to_owned());
        *self.last_query.borrow_mut() = None;
        self.learner.record(&Candidate {
            text: word.clone(),
            kind: CandidateKind::Chinese,
            syllables: Vec::new(),
            reading: None,
            translation: None,
            aux_code: None,
        });
        // 没有音节：联想词不参与两词自动造词（`try_auto_word` 要字数与音节数对上）
        self.record_word(&word, &[], EXPLICIT_TRANSITION_WEIGHT, false, false);
        self.recording.clear();
        self.log_commit("", &word, InputSource::FollowUp);
        self.meter_commit(&word, InputSource::FollowUp, false);
        self.remember_commit(LastCommit::plain(&word));
        self.punctuation.note_committed(&word);
        self.note_text(&word);
        self.traditional.convert(&word)
    }
}
