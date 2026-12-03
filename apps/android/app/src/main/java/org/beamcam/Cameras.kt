package org.beamcam

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager

/** What sets a camera apart from the first one on the same side. */
enum class Lens { MAIN, WIDE, ZOOM, OTHER }

/** A camera offered in "Choose camera". [number] tells apart cameras whose [facing] and [lens] are the same; 0 when unique. */
data class PhoneCamera(val id: String, val facing: Facing, val lens: Lens, val number: Int)

/** [tanHalfFov] is the tangent of half the horizontal field of view, null when the camera does not say. */
class CameraInfo(val id: String, val facing: Facing, val tanHalfFov: Double?)

/** The first camera on each side is its main one, as the front/back choice opens it; the others are named after it. */
fun describeCameras(cameras: List<CameraInfo>): List<PhoneCamera> {
    val main = cameras.groupBy { it.facing }.mapValues { it.value.first() }
    val lenses = cameras.map { camera ->
        val first = main.getValue(camera.facing)
        val zoom = first.tanHalfFov?.let { wide -> camera.tanHalfFov?.let { wide / it } }
        when {
            camera === first -> Lens.MAIN
            zoom == null -> Lens.OTHER
            zoom < WIDE_BELOW -> Lens.WIDE
            zoom > ZOOM_ABOVE -> Lens.ZOOM
            else -> Lens.OTHER
        }
    }
    return cameras.mapIndexed { index, camera ->
        val lens = lenses[index]
        fun sameSide(other: Int) = cameras[other].facing == camera.facing
        val number = if (lens == Lens.OTHER) {
            // "Back camera 2": the main camera is the first.
            cameras.indices.count { it <= index && sameSide(it) && lenses[it] in listOf(Lens.MAIN, Lens.OTHER) }
        } else {
            val same = cameras.indices.filter { sameSide(it) && lenses[it] == lens }
            if (same.size > 1) same.indexOf(index) + 1 else 0
        }
        PhoneCamera(camera.id, camera.facing, lens, number)
    }
}

private const val WIDE_BELOW = 0.8
private const val ZOOM_ABOVE = 1.4

object Cameras {
    /** Front and back cameras apps may use, in the phone's order; USB cameras do not turn with the phone, so they are left out. */
    fun list(context: Context): List<PhoneCamera> = runCatching {
        val manager = context.getSystemService(CameraManager::class.java)
        val infos = manager.cameraIdList.mapNotNull { id ->
            val characteristics = manager.getCameraCharacteristics(id)
            val facing = when (characteristics.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_FRONT -> Facing.FRONT
                CameraCharacteristics.LENS_FACING_BACK -> Facing.BACK
                else -> return@mapNotNull null
            }
            val capabilities = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
            if (CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE !in capabilities) return@mapNotNull null
            val width = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width
            val focal = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()
            val tan = if (width != null && focal != null && width > 0 && focal > 0) width / (2.0 * focal) else null
            CameraInfo(id, facing, tan)
        }
        describeCameras(infos)
    }.getOrDefault(emptyList())
}
