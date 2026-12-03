package org.beamcam

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

enum class Facing(val wire: String) {
    FRONT("front"),
    BACK("back"),
    ;

    companion object {
        fun fromWire(value: String) = if (value == BACK.wire) BACK else FRONT
    }
}

data class StreamFormat(val width: Int, val height: Int, val fps: Int, val bitrate: Int)

/** One showing of the preview. A SurfaceView hands out the same [Surface] object again; this tells showings apart. */
class PreviewTarget(val surface: Surface)

/**
 * Camera2 frames go straight into the hardware H.264 encoder's input surface, so no pixel data
 * passes through app code. Encoded access units are delivered on the encoder thread via [onFrame].
 * While [preview] returns a surface, the camera also draws into it; call [previewChanged] when it does.
 */
class CameraStreamer(
    private val context: Context,
    private val format: StreamFormat,
    private val preview: () -> PreviewTarget?,
    private val onFrame: (ptsMicros: Long, flags: Int, data: ByteArray) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    // Rebuilding the capture session blocks the camera thread for ~0.4 s. Output delivered there would
    // arrive as one burst afterwards, which looks like a backed-up network to the sender.
    private val encoderThread = HandlerThread("encoder").apply { start() }
    private val executor = Executor { handler.post(it) }

    private var encoder: MediaCodec? = null
    private var encoderSurface: Surface? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var fpsRange: Range<Int>? = null
    /** Called once the camera opened by [start] or [switchCamera] delivers frames. */
    private var onReady: (() -> Unit)? = null
    /** Bumped on every new capture session, so a session that was replaced before it was configured closes itself. */
    private var sessionAttempt = 0
    /** The open camera could not serve the preview next to the encoder; it streams without it. */
    private var previewUnsupported = false
    @Volatile private var released = false

    /** Bumped on every open and close, so callbacks from a camera that was switched away from do nothing. */
    private var generation = 0

    /** Sensor orientation and facing of the camera currently open, for [imageRotation]. */
    @Volatile var sensorOrientation = 0
        private set
    @Volatile var frontFacing = false
        private set

    /** False while a camera is opening; [sensorOrientation] and [frontFacing] are only valid when true. */
    @Volatile var ready = false
        private set

    /** Opens [cameraId] if it is on the [facing] side, else that side's main camera. */
    fun start(facing: Facing, cameraId: String?, onCameraReady: () -> Unit) = handler.post {
        try {
            startEncoder()
            openCamera(facing, cameraId, onCameraReady)
        } catch (e: Exception) {
            Log.e(TAG, "start failed", e)
            onError(e.message ?: e.javaClass.simpleName)
        }
    }

    fun switchCamera(facing: Facing, cameraId: String?, onCameraReady: () -> Unit) = handler.post {
        closeCamera()
        try {
            openCamera(facing, cameraId, onCameraReady)
            requestKeyframe()
        } catch (e: Exception) {
            Log.e(TAG, "switch failed", e)
            onError(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Rebuilds the capture session with or without the preview surface. When it was removed, returns
     * only once the camera stopped drawing into it (or after a short timeout), so the caller may free it.
     */
    fun previewChanged() {
        val done = CountDownLatch(1)
        val posted = handler.post {
            try {
                val device = camera
                // A camera that cannot serve the preview keeps its encoder-only session.
                if (!released && device != null && !previewUnsupported) {
                    val opened = generation
                    session?.let { runCatching { it.stopRepeating() } }
                    try {
                        createSession(device, { !released && opened == generation })
                    } catch (e: CameraAccessException) {
                        if (opened == generation) onError(e.message ?: e.javaClass.simpleName)
                    } catch (e: IllegalStateException) {
                        if (opened == generation) onError(e.message ?: e.javaClass.simpleName)
                    }
                }
            } finally {
                done.countDown()
            }
        }
        if (posted && preview() == null) done.await(PREVIEW_HANDOVER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    }

    fun requestKeyframe() = handler.post {
        encoder?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
    }

    /** Changes the encoder's target bitrate on the fly. */
    fun setBitrate(bitsPerSecond: Int) = handler.post {
        encoder?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitsPerSecond) })
    }

    /** While paused, camera frames are dropped before the encoder; it goes on from the last frame. */
    fun pauseInput(paused: Boolean) = handler.post {
        encoder?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_SUSPEND, if (paused) 1 else 0) })
    }

    fun release() {
        handler.post {
            released = true
            closeCamera()
            try {
                encoder?.stop()
            } catch (_: IllegalStateException) {
            }
            encoder?.release()
            encoderSurface?.release()
            encoder = null
            encoderSurface = null
            encoderThread.quitSafely()
            thread.quitSafely()
        }
    }

    private fun startEncoder() {
        val mediaFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, format.width, format.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, format.bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, format.fps)
            // Rare: on a slow link every keyframe is a stutter. Computers ask for one when they need it.
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            // Without this, a static scene can stall output on some encoders and the receiver freezes.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / format.fps * 2)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                if (released) return
                try {
                    deliver(codec, index, info)
                } catch (_: IllegalStateException) {
                    // [release] stopped the codec on the camera thread meanwhile.
                }
            }

            private fun deliver(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                val buffer = codec.getOutputBuffer(index)
                if (buffer != null && info.size > 0) {
                    val bytes = ByteArray(info.size)
                    buffer.position(info.offset)
                    buffer.get(bytes)
                    var flags = 0
                    if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) flags = flags or Protocol.FLAG_KEYFRAME
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) flags = flags or Protocol.FLAG_CONFIG
                    onFrame(info.presentationTimeUs, flags, bytes)
                }
                codec.releaseOutputBuffer(index, false)
            }

            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                Log.e(TAG, "encoder error", e)
                onError("encoder: ${e.diagnosticInfo}")
            }

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = Unit
        }, Handler(encoderThread.looper))
        codec.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoderSurface = codec.createInputSurface()
        codec.start()
        encoder = codec
    }

    @SuppressLint("MissingPermission") // The service only starts streaming after CAMERA is granted.
    private fun openCamera(facing: Facing, cameraId: String?, onCameraReady: () -> Unit) {
        val id = pickCamera(cameraManager, facing, cameraId) ?: throw IllegalStateException("No camera found")
        val characteristics = cameraManager.getCameraCharacteristics(id)
        sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        frontFacing = characteristics.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        fpsRange = pickFpsRange(characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES), format.fps)
        onReady = onCameraReady
        previewUnsupported = false
        val opened = ++generation
        // Callbacks run on the camera thread, like every change to [generation].
        fun current() = !released && opened == generation

        cameraManager.openCamera(id, executor, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                if (!current()) {
                    device.close()
                    return
                }
                camera = device
                // The camera can be taken away at any moment, even between these calls.
                try {
                    createSession(device, ::current)
                } catch (e: CameraAccessException) {
                    failed(device, e)
                } catch (e: IllegalStateException) {
                    failed(device, e)
                }
            }

            override fun onDisconnected(device: CameraDevice) {
                device.close()
                if (camera == device) camera = null
                if (current()) onError("Camera was taken by another app")
            }

            override fun onError(device: CameraDevice, error: Int) {
                device.close()
                if (camera == device) camera = null
                if (current()) onError("Camera error $error")
            }

            private fun failed(device: CameraDevice, e: Exception) {
                Log.w(TAG, "camera went away while starting", e)
                device.close()
                if (camera == device) camera = null
                if (current()) onError(e.message ?: e.javaClass.simpleName)
            }
        })
    }

    private fun createSession(device: CameraDevice, current: () -> Boolean, withPreview: Boolean = true) {
        val encoder = encoderSurface ?: return
        val target = preview()?.takeIf { withPreview && !previewUnsupported && it.surface.isValid }
        val shown = target?.surface
        val targets = listOfNotNull(encoder, shown)
        val attempt = ++sessionAttempt
        fun latest() = current() && attempt == sessionAttempt && camera == device

        fun retryWithoutPreview() {
            try {
                createSession(device, current, withPreview = false)
            } catch (e: CameraAccessException) {
                onError(e.message ?: e.javaClass.simpleName)
            } catch (e: IllegalStateException) {
                onError(e.message ?: e.javaClass.simpleName)
            }
        }

        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (!latest()) {
                    session.close()
                    return
                }
                this@CameraStreamer.session = session
                try {
                    val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                        targets.forEach { addTarget(it) }
                        fpsRange?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    }.build()
                    session.setRepeatingRequest(request, null, handler)
                } catch (e: CameraAccessException) {
                    lost(e)
                    return
                } catch (e: IllegalStateException) {
                    lost(e)
                    return
                } catch (e: IllegalArgumentException) {
                    lost(e)
                    return
                }
                ready = true
                onReady?.also { onReady = null }?.invoke()
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                if (!latest()) return
                if (shown != null) {
                    Log.w(TAG, "camera cannot also draw the preview, streaming without it")
                    // A surface being freed fails too. Every hide and show publishes a new target before it
                    // queues its rebuild, so only a failure for the showing still on screen is the camera's.
                    if (shown.isValid && preview() === target) previewUnsupported = true
                    retryWithoutPreview()
                } else {
                    onError("Could not configure camera")
                }
            }

            private fun lost(e: Exception) {
                if (!latest()) return
                if (shown != null) {
                    Log.w(TAG, "preview went away while configuring", e)
                    retryWithoutPreview()
                } else {
                    Log.w(TAG, "camera went away while configuring", e)
                    onError(e.message ?: e.javaClass.simpleName)
                }
            }
        }

        try {
            // Both throw IllegalArgumentException for a surface that was freed in the meantime.
            val outputs = targets.map { OutputConfiguration(it) }
            device.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor, callback))
        } catch (e: IllegalArgumentException) {
            if (shown != null) {
                Log.w(TAG, "preview went away before configuring", e)
                retryWithoutPreview()
            } else {
                onError(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun closeCamera() {
        generation++
        ready = false
        try {
            session?.close()
        } catch (_: Exception) {
        }
        session = null
        camera?.close()
        camera = null
    }

    companion object {
        private const val TAG = "CameraStreamer"
        private const val PREVIEW_HANDOVER_TIMEOUT_MS = 500L

        private fun pickCamera(manager: CameraManager, facing: Facing, cameraId: String?): String? {
            val wanted = if (facing == Facing.FRONT) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            val ids = manager.cameraIdList
            fun onSide(id: String) = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == wanted
            return cameraId?.takeIf { it in ids && onSide(it) }
                ?: ids.firstOrNull(::onSide)
                ?: ids.firstOrNull()
        }

        /** The camera [start] opens. */
        fun pick(context: Context, facing: Facing, cameraId: String?): String? = runCatching {
            pickCamera(context.getSystemService(CameraManager::class.java), facing, cameraId)
        }.getOrNull()

        /** Sensor orientation of the camera [start] opens. */
        fun sensorOrientation(context: Context, facing: Facing, cameraId: String?): Int = runCatching {
            val manager = context.getSystemService(CameraManager::class.java)
            pickCamera(manager, facing, cameraId)?.let { manager.getCameraCharacteristics(it).get(CameraCharacteristics.SENSOR_ORIENTATION) }
        }.getOrNull() ?: 0

        fun hasCamera(context: Context, facing: Facing): Boolean {
            val manager = context.getSystemService(CameraManager::class.java)
            val wanted = if (facing == Facing.FRONT) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            return manager.cameraIdList.any { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == wanted }
        }
    }
}

/** Prefer a fixed range at [fps] (steady frame rate for video calls), else the widest one reaching it. */
fun pickFpsRange(ranges: Array<Range<Int>>?, fps: Int): Range<Int>? {
    if (ranges.isNullOrEmpty()) return null
    return ranges.firstOrNull { it.lower == fps && it.upper == fps }
        ?: ranges.filter { it.upper == fps }.minByOrNull { it.lower }
        ?: ranges.filter { it.upper >= fps }.minByOrNull { it.upper }
        ?: ranges.maxByOrNull { it.upper }
}
