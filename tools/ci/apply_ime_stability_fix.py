#!/usr/bin/env python3
"""CI: same-page field handoff, verify-code notice stability, entry effect 12-14 clamp."""
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
IMS = ROOT / "apps/android/app/src/main/kotlin/app/qingjian/inputmethod/service/QingjianInputMethodService.kt"
IP = ROOT / "apps/android/app/src/main/kotlin/app/qingjian/inputmethod/service/InputPanel.kt"

def rep(text: str, old: str, new: str, label: str) -> str:
    if old in text:
        print(f"OK: {label}")
        return text.replace(old, new, 1)
    if new.strip()[:60] in text:
        print(f"skip: {label} already")
        return text
    print(f"ERROR: {label} pattern missing", file=sys.stderr)
    sys.exit(1)

def main() -> None:
    ip = IP.read_text(encoding="utf-8")
    ims = IMS.read_text(encoding="utf-8")

    ip = rep(
        ip,
        """    val candidateEntryEffect = Settings.preferences(context)
        .getInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, 5).coerceIn(0, 11)""",
        """    val candidateEntryEffect = Settings.preferences(context)
        .getInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, 12).let { if (it == 7) 5 else it.coerceIn(0, 14) }""",
        "InputPanel entryEffect 0..14",
    )

    if "samePackageNoRebuild" in ims:
        print("skip: same-package no stale rebuild already")
    else:
        ims = rep(
            ims,
            """        val stalePanelRebuild = !keepActivePanel && inputPanelStale &&
            !keepNumericKeyboardForSameEditor && !sameEditorHandoff""",
            """        // 同一应用内切输入框（含 WebView 多框）不因导航栏 inset 短暂不一致整页重建输入法。
        val samePackageNoRebuild = info.packageName == lastInputEditorPackage
        val stalePanelRebuild = !keepActivePanel && inputPanelStale &&
            !keepNumericKeyboardForSameEditor && !sameEditorHandoff && !samePackageNoRebuild""",
            "same-package no stale rebuild",
        )

    ims = rep(
        ims,
        """        if (codeForNotice != null) {
            val previousCode = noticePrefs.getString("sms_notice_last_code", null)
            val previousAt = noticePrefs.getLong("sms_notice_last_at", 0L)
            val now = System.currentTimeMillis()
            if (previousCode == codeForNotice && now - previousAt in 0L..8_000L) {
                AppLog.info("[SMS_CODE_DIAG] duplicate notice suppressed length=${codeForNotice.length}")
                return
            }
            noticePrefs.edit().putString("sms_notice_last_code", codeForNotice).putLong("sms_notice_last_at", now).apply()
        }""",
        """        if (codeForNotice != null) {
            val previousCode = noticePrefs.getString("sms_notice_last_code", null)
            val previousAt = noticePrefs.getLong("sms_notice_last_at", 0L)
            val now = System.currentTimeMillis()
            // 仅抑制“已成功展示过”的重复码；展示失败时不写入，避免重试被 8s 去重挡掉。
            if (previousCode == codeForNotice && now - previousAt in 0L..8_000L &&
                noticePrefs.getBoolean("sms_notice_last_shown", false)
            ) {
                AppLog.info("[SMS_CODE_DIAG] duplicate notice suppressed length=${codeForNotice.length}")
                return
            }
        }""",
        "sms dedupe after shown",
    )

    ims = rep(
        ims,
        """        if (codeForNotice != null && noticePrefs.getString(SmsCodeReceiver.KEY_LATEST, null) == codeForNotice) {
            noticePrefs.edit().remove(SmsCodeReceiver.KEY_LATEST)
                .remove(SmsCodeReceiver.KEY_LATEST_AT).apply()
            AppLog.info("[SMS_CODE_DIAG] persisted code consumed by visible notice")
        }
        AppLog.info("[CLIPBOARD_NOTICE] displayed source=$source length=${text.length} attached=${bar.isAttachedToWindow} shown=${bar.isShown}")""",
        """        if (codeForNotice != null) {
            noticePrefs.edit()
                .putString("sms_notice_last_code", codeForNotice)
                .putLong("sms_notice_last_at", System.currentTimeMillis())
                .putBoolean("sms_notice_last_shown", true)
                .apply()
            if (noticePrefs.getString(SmsCodeReceiver.KEY_LATEST, null) == codeForNotice) {
                noticePrefs.edit().remove(SmsCodeReceiver.KEY_LATEST)
                    .remove(SmsCodeReceiver.KEY_LATEST_AT).apply()
                AppLog.info("[SMS_CODE_DIAG] persisted code consumed by visible notice")
            }
        }
        AppLog.info("[CLIPBOARD_NOTICE] displayed source=$source length=${text.length} attached=${bar.isAttachedToWindow} shown=${bar.isShown}")""",
        "sms mark shown after display",
    )

    ims = rep(
        ims,
        """            clipboardNoticeHandler.postDelayed({
                if (!isInputViewShown || shownPreedit.isNotEmpty()) {
                    clipboardNoticeRetryPending = false
                    return@postDelayed
                }
                val bar = panel?.bar
                if (bar?.isAttachedToWindow == true && bar.isShown) {
                    clipboardNoticeRetryPending = false
                    AppLog.info("[CLIPBOARD_NOTICE] candidate bar became visible; retrying latest content")
                    showLatestClipboardNotice(preferredCode)
                } else retry(index + 1)
            }, delays[index])""",
        """            clipboardNoticeHandler.postDelayed({
                if (!isInputViewShown) {
                    clipboardNoticeRetryPending = false
                    return@postDelayed
                }
                // 组句中短暂有 preedit 时继续排队，不要直接放弃验证码提示。
                if (shownPreedit.isNotEmpty()) {
                    retry(index + 1)
                    return@postDelayed
                }
                val bar = panel?.bar
                if (bar?.isAttachedToWindow == true && bar.isShown) {
                    clipboardNoticeRetryPending = false
                    AppLog.info("[CLIPBOARD_NOTICE] candidate bar became visible; retrying latest content")
                    showLatestClipboardNotice(preferredCode)
                } else retry(index + 1)
            }, delays[index])""",
        "notice retry keep across preedit",
    )

    IP.write_text(ip, encoding="utf-8")
    IMS.write_text(ims, encoding="utf-8")
    print("OK: ime stability fixes applied")

if __name__ == "__main__":
    main()
