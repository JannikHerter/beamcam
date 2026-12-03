package org.beamcam

import android.view.Surface
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

sealed interface WebcamStatus {
    data object Stopped : WebcamStatus
    data object Ready : WebcamStatus
    /** [code] is the pairing code; the computer shows the same one unless someone is in between. */
    data class AwaitingApproval(val computerName: String, val code: String) : WebcamStatus
    /** [secretHash] identifies the computer among the allowed ones. */
    data class Streaming(val computerName: String, val secretHash: String) : WebcamStatus
}

data class WebcamUiState(
    val status: WebcamStatus = WebcamStatus.Stopped,
    val port: Int = Protocol.DEFAULT_PORT,
    val facing: Facing = Facing.FRONT,
    /** [Settings.cameraId] for [facing]. */
    val cameraId: String? = null,
    /** Last problem worth telling the user about, cleared when they dismiss it. */
    val message: String? = null,
)

/** Process-wide state shared by [WebcamService] (writer) and the UI (reader). */
object WebcamState {
    private val mutable = MutableStateFlow(WebcamUiState())
    val state: StateFlow<WebcamUiState> = mutable.asStateFlow()

    @Volatile private var pendingApproval: CompletableDeferred<Boolean>? = null

    /** True while the app is on screen; it then shows its own dialog instead of a notification. */
    @Volatile var appVisible = false

    private val preview = AtomicReference<PreviewTarget?>()
    private val previewListener = AtomicReference<(() -> Unit)?>()

    /** Where the app shows the camera picture while it is on screen. The streaming camera draws into it too. */
    val previewTarget: PreviewTarget? get() = preview.get()

    fun showPreview(surface: Surface) {
        preview.set(PreviewTarget(surface))
        previewListener.get()?.invoke()
    }

    /** Call before [surface] is freed; returns once the camera let go of it, or after at most half a second. */
    fun hidePreview(surface: Surface) {
        val shown = preview.get()
        if (shown?.surface === surface && preview.compareAndSet(shown, null)) previewListener.get()?.invoke()
    }

    /** The streaming session's [CameraStreamer.previewChanged]. */
    internal fun listenToPreview(listener: () -> Unit) = previewListener.set(listener)

    internal fun stopListeningToPreview(listener: () -> Unit) = previewListener.compareAndSet(listener, null)

    internal fun update(transform: (WebcamUiState) -> WebcamUiState) = mutable.update(transform)

    internal fun beginApproval(computerName: String, code: String): CompletableDeferred<Boolean> {
        val deferred = CompletableDeferred<Boolean>()
        pendingApproval = deferred
        update { it.copy(status = WebcamStatus.AwaitingApproval(computerName, code)) }
        return deferred
    }

    fun respondToApproval(allow: Boolean) {
        pendingApproval?.complete(allow)
        pendingApproval = null
    }

    fun dismissMessage() = update { it.copy(message = null) }
}
