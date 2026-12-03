package dev.snapswitch

import dev.snapswitch.ha.Actions
import dev.snapswitch.ha.EntityState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionsTest {
    private fun e(id: String, state: String, vararg attrs: Pair<String, String>) =
        EntityState(id, state, JsonObject(attrs.associate { (k, v) -> k to JsonPrimitive(v) }))

    @Test fun lightsToggle() {
        assertEquals("turn_off", Actions.forSnap(e("light.a", "on")).call.service)
        assertEquals("turn_on", Actions.forSnap(e("light.a", "off")).call.service)
    }

    @Test fun unlockingNeedsASecondSnapButLockingDoesnt() {
        assertTrue(Actions.forSnap(e("lock.door", "locked")).needsConfirm)
        assertFalse(Actions.forSnap(e("lock.door", "unlocked")).needsConfirm)
    }

    @Test fun garageOpeningNeedsConfirmButBlindsDont() {
        assertTrue(Actions.forSnap(e("cover.garage", "closed", "device_class" to "garage")).needsConfirm)
        assertFalse(Actions.forSnap(e("cover.blind", "closed", "device_class" to "blind")).needsConfirm)
        assertFalse(Actions.forSnap(e("cover.garage", "open", "device_class" to "garage")).needsConfirm)
    }

    @Test fun automationsRunAndNeverSwitchOff() =
        assertEquals("trigger", Actions.forSnap(e("automation.night", "on")).call.service)

    @Test fun mediaPlaysAndPauses() {
        assertEquals("media_pause", Actions.forSnap(e("media_player.tv", "playing")).call.service)
        assertEquals("media_play", Actions.forSnap(e("media_player.tv", "paused")).call.service)
    }

    @Test fun climateHeatingTurnsOff() =
        assertEquals("turn_off", Actions.forSnap(e("climate.living", "heat")).call.service)

    @Test fun dimmingToZeroTurnsTheLightOff() {
        assertEquals("turn_off", Actions.setLevel(Actions.Dial.Brightness, 0f).service)
        assertEquals(mapOf("brightness_pct" to 40), Actions.setLevel(Actions.Dial.Brightness, 0.4f).data)
    }
}
