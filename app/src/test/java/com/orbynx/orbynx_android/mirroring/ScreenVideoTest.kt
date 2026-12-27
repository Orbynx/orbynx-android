package com.orbynx.orbynx_android.mirroring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenVideoTest {
    private val phone = PixelSize(1080, 2400)

    private fun size(screen: PixelSize, multiple: Int = 2, isSupported: (PixelSize) -> Boolean = { true }) =
        videoSize(screen, PixelSize(multiple, multiple), isSupported)

    @Test fun theVideoKeepsTheProportionsOfTheScreen() {
        assertEquals(PixelSize(864, 1920), size(phone))
        assertEquals(PixelSize(1920, 864), size(PixelSize(2400, 1080)))
        assertEquals("never larger than the screen", PixelSize(720, 1604), size(PixelSize(720, 1604)))
        assertEquals("odd sides become even", PixelSize(720, 1610), size(PixelSize(721, 1611)))
        assertEquals("even if the encoder allows odd ones", PixelSize(720, 1610), size(PixelSize(721, 1611), multiple = 1))
        assertEquals(PixelSize(864, 1920), size(phone, multiple = 16))
    }

    @Test fun aWeakEncoderGetsASmallerVideo() {
        assertEquals(PixelSize(576, 1280), size(phone) { it.height <= 1280 })
        assertNull(size(phone) { false })
    }

    @Test fun theBitRateFollowsTheSize() {
        assertEquals(864 * 1920 * 6, bitRate(PixelSize(864, 1920)))
        assertEquals(2_000_000, bitRate(PixelSize(288, 640)))
        assertEquals(12_000_000, bitRate(PixelSize(1440, 1920)))
    }

    @Test fun onlyTheVisiblePartOfAHoleIsDrawn() {
        // A camera, described with everything above it.
        assertEquals(PixelRect(500, 30, 580, 110), visibleHole(PixelRect(500, 0, 580, 110), phone))
        // The same with the phone turned each way.
        assertEquals(PixelRect(30, 500, 110, 580), visibleHole(PixelRect(0, 500, 110, 580), PixelSize(2400, 1080)))
        assertEquals(PixelRect(2290, 500, 2370, 580), visibleHole(PixelRect(2290, 500, 2400, 580), PixelSize(2400, 1080)))
        assertEquals(PixelRect(500, 2290, 580, 2370), visibleHole(PixelRect(500, 2290, 580, 2400), phone))
        // These are as they look: a notch, a pill and a circle.
        for (hole in listOf(PixelRect(300, 0, 780, 90), PixelRect(400, 30, 680, 110), PixelRect(500, 30, 580, 110))) {
            assertEquals(hole, visibleHole(hole, phone))
        }
    }

    @Test fun holesAreScaledToTheVideoAndStayInside() {
        val video = PixelSize(864, 1920)
        assertEquals(PixelRect(400, 24, 464, 88), PixelRect(500, 30, 580, 110).scaled(phone, video))
        assertEquals(PixelRect(0, 0, 864, 80), PixelRect(-50, -10, 5000, 100).scaled(phone, video))
        assertNull(PixelRect(0, -20, 100, 0).scaled(phone, video))
    }
}
