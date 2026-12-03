package dev.snapswitch.ha

/** A Home Assistant service call. [data] holds extra fields beside the entity id. */
data class ServiceCall(
    val domain: String,
    val service: String,
    val data: Map<String, Any> = emptyMap(),
)

/** What a snap does to an entity, and what the screen says about it. */
data class SnapAction(
    val call: ServiceCall,
    /** Shown after the snap: "On", "Off", "Unlocking"... */
    val label: String,
    /** True when it turns something on (or opens, plays, starts): picks the haptic. */
    val turnsOn: Boolean,
    /**
     * Unlocking a lock or opening a garage door, gate or front door never happens on one snap:
     * the first one arms it and a second snap within a few seconds confirms.
     */
    val needsConfirm: Boolean = false,
    /** The state to show until Home Assistant confirms, when it can be guessed. */
    val predictedState: String? = null,
)

object Actions {
    /** Domains a snap can act on: what the teach list offers. */
    val SupportedDomains = setOf(
        "light", "switch", "input_boolean", "fan", "cover", "valve", "lock", "media_player",
        "climate", "humidifier", "siren", "vacuum", "lawn_mower", "scene", "script", "automation",
        "button", "input_button", "remote",
    )

    private val SecureCovers = setOf("garage", "gate", "door")

    fun isSupported(entityId: String): Boolean = entityId.substringBefore('.') in SupportedDomains

    /** What a snap does to [e], given its current state. */
    fun forSnap(e: EntityState): SnapAction {
        val on = e.isActive
        return when (e.domain) {
            "scene" -> SnapAction(ServiceCall("scene", "turn_on"), "Activated", true)
            "script" -> SnapAction(ServiceCall("script", "turn_on"), "Running", true)
            // Pointing at an automation runs its actions; it never switches the automation off.
            "automation" -> SnapAction(ServiceCall("automation", "trigger"), "Triggered", true)
            "button", "input_button" -> SnapAction(ServiceCall(e.domain, "press"), "Pressed", true)
            "lock" -> if (e.state == "locked") {
                SnapAction(ServiceCall("lock", "unlock"), "Unlocking", true, needsConfirm = true, predictedState = "unlocking")
            } else {
                SnapAction(ServiceCall("lock", "lock"), "Locking", false, predictedState = "locking")
            }
            "cover" -> if (on) {
                SnapAction(ServiceCall("cover", "close_cover"), "Closing", false, predictedState = "closing")
            } else {
                SnapAction(
                    ServiceCall("cover", "open_cover"), "Opening", true,
                    needsConfirm = e.deviceClass in SecureCovers, predictedState = "opening",
                )
            }
            "valve" -> if (on) {
                SnapAction(ServiceCall("valve", "close_valve"), "Closing", false, predictedState = "closing")
            } else {
                SnapAction(ServiceCall("valve", "open_valve"), "Opening", true, predictedState = "opening")
            }
            "media_player" -> when (e.state) {
                "playing" -> SnapAction(ServiceCall("media_player", "media_pause"), "Paused", false, predictedState = "paused")
                "paused", "idle", "on" -> SnapAction(ServiceCall("media_player", "media_play"), "Playing", true, predictedState = "playing")
                "off", "standby" -> SnapAction(ServiceCall("media_player", "turn_on"), "On", true, predictedState = "on")
                else -> SnapAction(ServiceCall("media_player", "media_play_pause"), "Play/pause", true)
            }
            "vacuum" -> if (on) {
                SnapAction(ServiceCall("vacuum", "return_to_base"), "Going home", false)
            } else {
                SnapAction(ServiceCall("vacuum", "start"), "Starting", true)
            }
            "lawn_mower" -> if (on) {
                SnapAction(ServiceCall("lawn_mower", "dock"), "Docking", false)
            } else {
                SnapAction(ServiceCall("lawn_mower", "start_mowing"), "Mowing", true)
            }
            else -> when (e.state) {
                "on" -> SnapAction(ServiceCall(e.domain, "turn_off"), "Off", false, predictedState = "off")
                "off" -> SnapAction(ServiceCall(e.domain, "turn_on"), "On", true, predictedState = "on")
                // climate is "heat", "cool"... when on; anything unknown just toggles.
                else -> if (e.domain == "climate" && e.state != "off") {
                    SnapAction(ServiceCall("climate", "turn_off"), "Off", false, predictedState = "off")
                } else {
                    SnapAction(ServiceCall("homeassistant", "toggle"), "Toggled", !on)
                }
            }
        }
    }

    /** What turning the crown adjusts on [e], if anything. */
    enum class Dial(val label: String) { Brightness("Brightness"), Speed("Speed"), Volume("Volume"), Position("Position") }

    fun dialFor(e: EntityState): Dial? = when (e.domain) {
        "light" -> if (e.attributes.stringList("supported_color_modes").any { it != "onoff" }) Dial.Brightness else null
        "fan" -> if (e.attributes.containsKey("percentage") || e.attributes.containsKey("percentage_step")) Dial.Speed else null
        "media_player" -> if (e.attributes.containsKey("volume_level")) Dial.Volume else null
        "cover" -> if ((e.attributes.int("supported_features") ?: 0) and 4 != 0) Dial.Position else null
        else -> null
    }

    /** The dial's current level 0..1 (0 when off). */
    fun dialLevel(e: EntityState, dial: Dial): Float = when (dial) {
        Dial.Brightness -> if (e.state == "on") e.brightness ?: 1f else 0f
        Dial.Speed -> if (e.state == "on") e.percentage ?: 1f else 0f
        Dial.Volume -> e.volume ?: 0f
        Dial.Position -> e.position ?: if (e.isActive) 1f else 0f
    }

    /** The call that sets [dial] to [level] (0..1). */
    fun setLevel(dial: Dial, level: Float): ServiceCall {
        val pct = (level.coerceIn(0f, 1f) * 100).toInt()
        return when (dial) {
            Dial.Brightness -> if (pct == 0) ServiceCall("light", "turn_off")
            else ServiceCall("light", "turn_on", mapOf("brightness_pct" to pct))
            Dial.Speed -> if (pct == 0) ServiceCall("fan", "turn_off")
            else ServiceCall("fan", "set_percentage", mapOf("percentage" to pct))
            Dial.Volume -> ServiceCall("media_player", "volume_set", mapOf("volume_level" to pct / 100.0))
            Dial.Position -> ServiceCall("cover", "set_cover_position", mapOf("position" to pct))
        }
    }
}
