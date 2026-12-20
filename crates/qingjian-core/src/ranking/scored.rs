use std::cmp::Reverse;

use qingjian_dictionary::Match;

use super::abbreviated_long_tail_penalty;

/// 简拼长尾词的首档词频下限。低于此值仍可翻页找到，不参与简拼首档竞争。
const ABBREV_LONG_TAIL_FREQUENCY: u32 = 500;

/// 一条待排序的词库命中。
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Scored<'a> {
    /// 词库命中，含词、拼音、词频与是否精确。
    pub hit: Match<'a>,

    /// 输入的最后一个音节是完整的，且与词的对应音节相同（而非前缀扩展）。
    pub full_last: bool,

    /// 词覆盖了输入开头多少个字母（不含 `'`）。按字母而不是音节算，不同切分之间才可比：
    /// `xian` 的 先（1 音节）和 西安（2 音节）覆盖同样 4 个字母。前缀词（`kaifazhe` → 开发）覆盖得少。
    pub coverage: usize,

    /// 切分里非末尾的简拼音节数（`kai f a` 是 1，`kai fa` 是 0）：越少越像用户敲的原话，
    /// 否则 `kaifa` 会因 `kai f a` 这种切法让 开放啊 排到 开放 前面。
    pub abbreviated: usize,

    /// 用户选择过的次数，来自 Learner。
    pub weight: u32,

    /// 靠模糊音 / 敲错变体命中的代价（某个音节与敲的不同；0 是敲的原样）：从上下文得分里扣掉，
    /// 预选时词频按 e^(-代价) 打折，同分排在原样命中后面。
    pub penalty: f64,

    /// 注音敲了声调时的声调代价（[`crate::zhuyin::tone::cost`]，越小越对得上）；全拼 / 双拼 / 形码恒为 0。
    pub tone_cost: u8,

    /// 靠把完整音节拆开才读得出（`shishan` 按 `shi s h an` 读出的 事实、按 `shi sha n` 读出的 是啥呢）：同一段输入有一种全是完整音节的切法时才算。
    /// 有词的读音正好是敲的音节时，这类读法排到首音节的头一页单字之后（[`super::arrange`]），免得几百条把单字挤到翻不到的地方。
    pub split: bool,
}

/// 预选键：结构项之后先按打折后的词库词频，再按用户选择次数预选；命中太多时先用它砍到够排的量（不必算上下文得分）。
/// 打包成一个整数、越大越靠前：单字母简拼一键命中几万条，逐条比元组太慢。
/// 位从高到低：不是拆开的读法(1) 精确(1) 非长尾(1) 覆盖字母数(8) 简拼数的补(8) 末音节完整(1) 声调代价的补(8) 词库词频(32) 选择次数(32) 原样命中(1) 字数的补(8)；
/// 与 [`SortKey`] 的前几项同序，只是不拿文本做最后的平手项（预选边界上的平手谁留下无所谓）。
pub type PreselectKey = u128;

/// 排序键，越小越靠前。先比较读音结构，再比较当前输入串选择偏好（明确选择或全拼带来的简拼偏好），
/// 然后比较打折后的静态词频、个人累计使用次数与上下文分；模糊音频率已按惩罚放大折扣。
pub type SortKey<'a> = (
    Reverse<bool>,
    Reverse<bool>,
    Reverse<usize>,
    usize,
    Reverse<bool>,
    u8,
    (Reverse<u32>, Reverse<u32>, Reverse<u32>, Reverse<i64>),
    bool,
    usize,
    bool,
    &'a str,
);

impl<'a> Scored<'a> {
    /// 第一档只接受用户实际敲出的原样读音；模糊音不能因累计学习权重冒充精确命中。
    fn long_tail_abbreviation(&self, choice: u32) -> bool {
        self.abbreviated >= 3
            && self.hit.frequency < ABBREV_LONG_TAIL_FREQUENCY
            && self.weight == 0
            && choice == 0
    }

    fn first_tier(&self, choice: u32) -> bool {
        // 三个及以上简拼位置时，低频精确命中常是人名、标题或语料长尾。
        // 不过滤候选，但从精确首档和普通候选组中后移；全拼、用户词和已学习词不受影响。
        self.hit.exact && !self.hit.secondary && !self.altered() && !self.long_tail_abbreviation(choice)
    }

    /// 命中不是敲的原样（模糊音或敲错变体）。
    pub fn altered(&self) -> bool {
        self.penalty > 0.0
    }

    pub(super) fn preselect_key(&self) -> PreselectKey {
        // 模糊音/敲错候选的词频折扣加大，避免高频误读仅靠原始词频挤到精确候选前面。
        // 系数 4 与上下文惩罚保持同一 penalty；常见 0.69 惩罚约折为原频率的 1/16。
        let frequency = if self.altered() {
            (f64::from(self.hit.frequency) * (-self.penalty * 4.0).exp()) as u32
        } else if self.long_tail_abbreviation(0) {
            (f64::from(self.hit.frequency)
                * (-abbreviated_long_tail_penalty(self.hit.frequency)).exp()) as u32
        } else {
            self.hit.frequency
        };
        let chars = u128::from(u8::try_from(self.hit.text.chars().count()).unwrap_or(u8::MAX));
        let coverage = u128::from(u8::try_from(self.coverage).unwrap_or(u8::MAX));
        let abbreviated = u128::from(u8::try_from(self.abbreviated).unwrap_or(u8::MAX));
        (u128::from(!self.split) << 99)
            | (u128::from(self.first_tier(0)) << 98)
            | (u128::from(!self.long_tail_abbreviation(0)) << 97)
            | (coverage << 89)
            | ((0xFF - abbreviated) << 81)
            | (u128::from(self.full_last) << 80)
            | (u128::from(0xFF - self.tone_cost) << 72)
            | (u128::from(frequency) << 40)
            | (u128::from(self.weight) << 8)
            | (u128::from(!self.altered()) << 7)
            | (0xFF - chars)
    }

    /// `choice` 是同输入串下的选择次数，`score` 是上下文得分（log 概率，已含用户加分与模糊音 / 敲错扣分）。
    pub(super) fn key(&self, choice: u32, score: f64) -> SortKey<'a> {
        // 预选与最终排序使用同一份模糊音折扣；系数 4 使常见 0.69 惩罚约折为原频率的 1/16。
        let frequency = if self.altered() {
            (f64::from(self.hit.frequency) * (-self.penalty * 4.0).exp()) as u32
        } else if self.long_tail_abbreviation(choice) {
            (f64::from(self.hit.frequency)
                * (-abbreviated_long_tail_penalty(self.hit.frequency)).exp()) as u32
        } else {
            self.hit.frequency
        };
        (
            Reverse(self.first_tier(choice)),
            Reverse(!self.long_tail_abbreviation(choice)),
            Reverse(self.coverage),
            self.abbreviated,
            Reverse(self.full_last),
            self.tone_cost,
            (
                Reverse(choice),
                Reverse(frequency),
                Reverse(self.weight),
                Reverse((score * 1000.0).round() as i64),
            ),
            self.altered(),
            self.hit.text.chars().count(),
            // 同一个词两种读法都命中时，去重留下不拆开的那条
            self.split,
            self.hit.text,
        )
    }
}
