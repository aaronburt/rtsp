package uk.co.aaronburt.rtsp.ui.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ZoomPresetsTest {
    @Test
    fun presetsSurviveBeingSaved() {
        val presets = listOf(ZoomPreset(2f, 0.25f, -0.1f), ZoomPreset(3.5f, -0.4f, 0.3f))
        val decoded = ZoomPresetCodec.decode(ZoomPresetCodec.encode(presets))
        assertEquals(presets.size, decoded.size)
        presets.zip(decoded).forEach { (a, b) ->
            assertEquals(a.scale, b.scale, 0.001f)
            assertEquals(a.centreX, b.centreX, 0.0001f)
            assertEquals(a.centreY, b.centreY, 0.0001f)
        }
    }

    @Test
    fun unreadableEntriesAreSkipped() {
        val decoded = ZoomPresetCodec.decode("2,0.1,0.1;nonsense;0.5,0,0;NaN,0,0;9,2,-2")
        assertEquals(listOf(ZoomPreset(2f, 0.1f, 0.1f), ZoomPreset(4f, 0.5f, -0.5f)), decoded)
        assertEquals(emptyList<ZoomPreset>(), ZoomPresetCodec.decode(null))
    }

    @Test
    fun onlyFourPresetsAreKept() {
        val many = List(6) { ZoomPreset(2f + it * 0.1f, 0f, 0f) }
        assertEquals(ZoomPreset.MAX_PER_CAMERA, ZoomPresetCodec.decode(ZoomPresetCodec.encode(many)).size)
    }

    @Test
    fun aPresetLandsOnTheSameSpotAtAnotherViewSize() {
        // Zoomed 2x on a 400x225 video in portrait, panned towards the top left.
        val portrait = VideoZoomTransform(2f, 100f, 50f)
        val preset = ZoomPresetMath.toPreset(portrait, 400f, 225f)!!
        // The same point is in the middle when the video is 1600x900 in fullscreen.
        val fullscreen = ZoomPresetMath.toTransform(preset, 1600f, 900f)
        assertEquals(2f, fullscreen.scale, 0f)
        assertEquals(400f, fullscreen.x, 0.01f)
        assertEquals(200f, fullscreen.y, 0.01f)
    }

    @Test
    fun notZoomedHasNoPreset() {
        assertNull(ZoomPresetMath.toPreset(VideoZoomTransform(), 400f, 225f))
        assertNull(ZoomPresetMath.toPreset(VideoZoomTransform(2f), 0f, 0f))
    }

    @Test
    fun applyingAPresetBeforeLayoutWaitsForTheVideoSize() {
        val state = VideoZoomState()
        state.apply(ZoomPreset(2f, -0.25f, 0f))
        assertEquals(1f, state.transform.scale, 0f)
        state.resize(400, 225, 400, 225)
        assertEquals(2f, state.transform.scale, 0f)
        assertEquals(200f, state.transform.x, 0.01f)
    }

    @Test
    fun inMemoryStoreKeepsPresetsPerCamera() {
        val store = InMemoryZoomPresetStore()
        store.setPresets("a", listOf(ZoomPreset(2f, 0f, 0f)))
        assertEquals(1, store.presets("a").size)
        assertEquals(0, store.presets("b").size)
        store.setPresets("a", emptyList())
        assertEquals(0, store.presets("a").size)
    }
}
