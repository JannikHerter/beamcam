package org.beamcam

import org.junit.Assert.assertEquals
import org.junit.Test

class CamerasTest {
    private fun describe(vararg cameras: CameraInfo) = describeCameras(cameras.toList()).map { Triple(it.facing, it.lens, it.number) }

    @Test
    fun firstOnEachSideIsMain() {
        assertEquals(
            listOf(Triple(Facing.BACK, Lens.MAIN, 0), Triple(Facing.FRONT, Lens.MAIN, 0)),
            describe(CameraInfo("0", Facing.BACK, 0.7), CameraInfo("1", Facing.FRONT, 0.7)),
        )
    }

    @Test
    fun namesLensesAfterTheMainCamera() {
        // Galaxy A52s: main, front, ultra-wide, and a second front camera that crops a little.
        assertEquals(
            listOf(
                Triple(Facing.BACK, Lens.MAIN, 0),
                Triple(Facing.FRONT, Lens.MAIN, 0),
                Triple(Facing.BACK, Lens.WIDE, 0),
                Triple(Facing.FRONT, Lens.OTHER, 2),
                Triple(Facing.BACK, Lens.ZOOM, 0),
            ),
            describe(
                CameraInfo("0", Facing.BACK, 0.707),
                CameraInfo("1", Facing.FRONT, 0.723),
                CameraInfo("2", Facing.BACK, 1.287),
                CameraInfo("3", Facing.FRONT, 0.596),
                CameraInfo("4", Facing.BACK, 0.2),
            ),
        )
    }

    @Test
    fun numbersCamerasThatWouldLookTheSame() {
        assertEquals(
            listOf(
                Triple(Facing.BACK, Lens.MAIN, 0),
                Triple(Facing.BACK, Lens.ZOOM, 1),
                Triple(Facing.BACK, Lens.OTHER, 2),
                Triple(Facing.BACK, Lens.ZOOM, 2),
                Triple(Facing.BACK, Lens.OTHER, 3),
            ),
            describe(
                CameraInfo("0", Facing.BACK, 0.7),
                CameraInfo("1", Facing.BACK, 0.3),
                CameraInfo("2", Facing.BACK, null),
                CameraInfo("3", Facing.BACK, 0.2),
                CameraInfo("4", Facing.BACK, 0.7),
            ),
        )
    }
}
