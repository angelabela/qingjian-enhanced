//! 模糊音：把用户敲的音节扩展成若干等价写法（`zi` 也查 `zhi`，`lan` 也查 `nan`，`fen` 也查 `feng`），
//! 词库按「每个位置多种写法」一次查出，排序时模糊命中的词频减半（见 `ranking`）。
//!
//! 声母规则对完整音节和前缀 / 简拼都生效；但不允许把更长的原始前缀缩成更宽泛的替代前缀，
//! 例如输入 `zh` 不能直接变成 `z`，否则会误收 `za/ze/zu` 等无关音节。韵母规则只对完整音节生效。

mod expanded;
mod rules;

pub use expanded::Expanded;
pub use rules::FuzzyRules;
