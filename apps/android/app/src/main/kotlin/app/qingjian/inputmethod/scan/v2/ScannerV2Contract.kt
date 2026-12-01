package app.qingjian.inputmethod.scan.v2

/**
 * Stable UI/domain contract for the isolated floating scanner V2.
 *
 * This file deliberately contains no Android View, CameraX, ML Kit, or V1 service references.
 * Platform adapters and UI are added in later stages behind this contract.
 */
enum class ScannerV2Phase {
    IDLE,
    PERMISSION_REQUIRED,
    STARTING,
    PREVIEWING,
    RECOGNIZING,
    RESULT,
    ERROR,
    STOPPING,
}

enum class ScannerV2Mode {
    BARCODE,
    OCR,
}

enum class ScannerV2Shape {
    RECTANGLE,
    SQUARE,
}

data class ScannerV2Rect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    init {
        require(left <= right) { "left must not exceed right" }
        require(top <= bottom) { "top must not exceed bottom" }
    }
}

sealed interface ScannerV2Payload {
    data class Barcode(
        val value: String,
        val format: String,
        val bounds: ScannerV2Rect? = null,
    ) : ScannerV2Payload

    data class Text(
        val value: String,
        val languageTag: String? = null,
        val bounds: ScannerV2Rect? = null,
    ) : ScannerV2Payload
}

data class ScannerV2Result(
    val id: String,
    val payload: ScannerV2Payload,
    val capturedAtEpochMillis: Long,
)

data class ScannerV2UiState(
    val phase: ScannerV2Phase = ScannerV2Phase.IDLE,
    val mode: ScannerV2Mode = ScannerV2Mode.BARCODE,
    val shape: ScannerV2Shape = ScannerV2Shape.RECTANGLE,
    val torchEnabled: Boolean = false,
    val continuousScan: Boolean = true,
    val result: ScannerV2Result? = null,
    val errorCode: String? = null,
) {
    init {
        require((phase == ScannerV2Phase.RESULT) == (result != null)) {
            "A result must exist exactly while the result phase is visible"
        }
        require((phase == ScannerV2Phase.ERROR) == (errorCode != null)) {
            "An error code must exist exactly while the error phase is visible"
        }
    }
}

sealed interface ScannerV2Event {
    data object Open : ScannerV2Event
    data object PermissionGranted : ScannerV2Event
    data object PermissionDenied : ScannerV2Event
    data object CameraReady : ScannerV2Event
    data object BeginRecognition : ScannerV2Event
    data class ResultFound(val result: ScannerV2Result) : ScannerV2Event
    data object DismissResult : ScannerV2Event
    data object ContinueScanning : ScannerV2Event
    data class SetMode(val mode: ScannerV2Mode) : ScannerV2Event
    data class SetShape(val shape: ScannerV2Shape) : ScannerV2Event
    data class SetTorch(val enabled: Boolean) : ScannerV2Event
    data class SetContinuous(val enabled: Boolean) : ScannerV2Event
    data class Failed(val code: String) : ScannerV2Event
    data object Close : ScannerV2Event
    data object Closed : ScannerV2Event
}

/**
 * Pure reducer: platform code sends events, UI observes the returned state.
 * Invalid/stale events are ignored rather than reviving a stopped scanner session.
 */
object ScannerV2Reducer {
    fun reduce(state: ScannerV2UiState, event: ScannerV2Event): ScannerV2UiState {
        return when (event) {
            ScannerV2Event.Open -> when (state.phase) {
                ScannerV2Phase.IDLE, ScannerV2Phase.ERROR ->
                    state.copy(
                        phase = ScannerV2Phase.PERMISSION_REQUIRED,
                        result = null,
                        errorCode = null,
                        torchEnabled = false,
                    )
                else -> state
            }

            ScannerV2Event.PermissionGranted ->
                if (state.phase == ScannerV2Phase.PERMISSION_REQUIRED) {
                    state.copy(phase = ScannerV2Phase.STARTING)
                } else state

            ScannerV2Event.PermissionDenied ->
                if (state.phase == ScannerV2Phase.PERMISSION_REQUIRED) {
                    state.copy(phase = ScannerV2Phase.ERROR, errorCode = "camera_permission_denied")
                } else state

            ScannerV2Event.CameraReady ->
                if (state.phase == ScannerV2Phase.STARTING) {
                    state.copy(phase = ScannerV2Phase.PREVIEWING, errorCode = null)
                } else state

            ScannerV2Event.BeginRecognition ->
                if (state.phase == ScannerV2Phase.PREVIEWING) {
                    state.copy(phase = ScannerV2Phase.RECOGNIZING)
                } else state

            is ScannerV2Event.ResultFound ->
                if (state.phase == ScannerV2Phase.PREVIEWING ||
                    state.phase == ScannerV2Phase.RECOGNIZING
                ) {
                    state.copy(phase = ScannerV2Phase.RESULT, result = event.result)
                } else state

            ScannerV2Event.DismissResult ->
                if (state.phase == ScannerV2Phase.RESULT) {
                    state.copy(phase = ScannerV2Phase.PREVIEWING, result = null)
                } else state

            ScannerV2Event.ContinueScanning ->
                if (state.phase == ScannerV2Phase.RESULT) {
                    state.copy(phase = ScannerV2Phase.PREVIEWING, result = null)
                } else state

            is ScannerV2Event.SetMode ->
                if (state.phase == ScannerV2Phase.PREVIEWING ||
                    state.phase == ScannerV2Phase.RESULT
                ) {
                    state.copy(mode = event.mode, phase = ScannerV2Phase.PREVIEWING, result = null)
                } else state

            is ScannerV2Event.SetShape ->
                if (state.phase != ScannerV2Phase.IDLE &&
                    state.phase != ScannerV2Phase.STOPPING
                ) state.copy(shape = event.shape) else state

            is ScannerV2Event.SetTorch ->
                if (state.phase == ScannerV2Phase.PREVIEWING ||
                    state.phase == ScannerV2Phase.RECOGNIZING
                ) state.copy(torchEnabled = event.enabled) else state

            is ScannerV2Event.SetContinuous ->
                state.copy(continuousScan = event.enabled)

            is ScannerV2Event.Failed ->
                if (state.phase != ScannerV2Phase.IDLE &&
                    state.phase != ScannerV2Phase.STOPPING
                ) {
                    state.copy(
                        phase = ScannerV2Phase.ERROR,
                        result = null,
                        errorCode = event.code.ifBlank { "unknown_scanner_error" },
                        torchEnabled = false,
                    )
                } else state

            ScannerV2Event.Close ->
                if (state.phase == ScannerV2Phase.IDLE) state
                else state.copy(
                    phase = ScannerV2Phase.STOPPING,
                    result = null,
                    errorCode = null,
                    torchEnabled = false,
                )

            ScannerV2Event.Closed ->
                if (state.phase == ScannerV2Phase.STOPPING) {
                    ScannerV2UiState(
                        mode = state.mode,
                        shape = state.shape,
                        continuousScan = state.continuousScan,
                    )
                } else state
        }
    }
}
