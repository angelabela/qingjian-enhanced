package app.qingjian.inputmethod.settings.page

import android.view.View
import android.widget.Toast
import app.qingjian.inputmethod.R
import app.qingjian.inputmethod.core.Engine
import java.io.File

/** 知意 Transformer 独立开关：停用时重装 Rust Engine，释放模型权重但保留已导入文件。 */
class ZhiyiModelActivity : PageActivity() {
    override val title: Int = R.string.zhiyi_transformer_title

    private val modelDir get() = File(Engine.userDir(this), "models/zhiyi")
    private val disabledMarker get() = File(modelDir.parentFile, "zhiyi-transformer.disabled")
    private val requiredFiles get() = listOf(
        "model.safetensors",
        "config.json",
        "tokenizer.json",
        "unified_vocab.json",
    ).map { File(modelDir, it) }

    private fun isInstalled(): Boolean = requiredFiles.all { it.isFile && it.length() > 0L }

    override fun onResume() {
        super.onResume()
        rebuild()
    }

    override fun content(): List<View> {
        val installed = isInstalled()
        val enabled = installed && !disabledMarker.exists()
        val status = when {
            !installed -> getString(R.string.zhiyi_transformer_not_imported)
            enabled -> getString(R.string.zhiyi_transformer_loaded)
            else -> getString(R.string.zhiyi_transformer_disabled)
        }
        return listOf(
            spaced(ui.group(
                getString(R.string.zhiyi_transformer_status),
                listOf(
                    ui.row("模型文件", if (installed) "4 个必需文件均存在" else "未完整导入"),
                    ui.row("运行状态", status),
                    ui.row("模型目录", "应用私有目录 / user/models/zhiyi"),
                ),
                footer = "此开关只控制知意 Transformer。关闭不会删除模型文件，也不会关闭知意三元 .ngram、基础输入或云端 AI；重新启用后会重新装配输入引擎。",
            ), 12),
            spaced(ui.group(
                "模型控制",
                listOf(
                    ui.toggle(
                        getString(R.string.zhiyi_transformer_enable),
                        getString(R.string.zhiyi_transformer_enable_note),
                        enabled,
                        null,
                    ) { turnOn ->
                        if (!installed) {
                            Toast.makeText(this, R.string.zhiyi_transformer_not_imported, Toast.LENGTH_LONG).show()
                            rebuild()
                            return@toggle
                        }
                        val changed = if (turnOn) {
                            !disabledMarker.exists() || disabledMarker.delete()
                        } else {
                            disabledMarker.parentFile?.mkdirs()
                            runCatching { disabledMarker.writeText("disabled") }.isSuccess
                        }
                        if (!changed) {
                            Toast.makeText(this, "设置保存失败，请稍后重试", Toast.LENGTH_LONG).show()
                        } else {
                            Engine.reloadAll()
                            Toast.makeText(
                                this,
                                if (turnOn) R.string.zhiyi_transformer_toggle_on else R.string.zhiyi_transformer_toggle_off,
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                        rebuild()
                    },
                ),
            ), 12),
        )
    }
}
