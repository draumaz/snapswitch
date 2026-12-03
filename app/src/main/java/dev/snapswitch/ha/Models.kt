package dev.snapswitch.ha

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** One entity's state as Home Assistant reports it (trimmed from Hearth's model). */
data class EntityState(
    val entityId: String,
    val state: String,
    val attributes: JsonObject,
) {
    val domain: String = entityId.substringBefore('.')

    val name: String = attributes.string("friendly_name")?.takeIf { it.isNotBlank() }
        ?: entityId.substringAfter('.').replace('_', ' ').replaceFirstChar { it.uppercase() }

    val deviceClass: String? get() = attributes.string("device_class")
    val isUnavailable: Boolean get() = state == "unavailable" || state == "unknown"

    /** On, open, playing, unlocked... */
    val isActive: Boolean
        get() = when (domain) {
            "cover", "valve" -> state == "open" || state == "opening" || state == "closing"
            "lock" -> state == "unlocked" || state == "open" || state == "unlocking" || state == "opening"
            "media_player" -> state == "playing" || state == "on"
            "climate" -> state != "off" && !isUnavailable
            "vacuum", "lawn_mower" -> state == "cleaning" || state == "mowing" || state == "returning"
            else -> state == "on"
        }

    /** Brightness 0..1, or null when the light is off or can't dim. */
    val brightness: Float? get() = attributes.int("brightness")?.let { (it / 255f).coerceIn(0f, 1f) }
    val percentage: Float? get() = attributes.double("percentage")?.let { (it / 100.0).toFloat().coerceIn(0f, 1f) }
    val volume: Float? get() = attributes.double("volume_level")?.toFloat()
    val position: Float? get() = attributes.int("current_position")?.let { it / 100f }

    companion object {
        fun fromJson(obj: JsonObject): EntityState? {
            val id = obj.string("entity_id") ?: return null
            return EntityState(
                entityId = id,
                state = obj.string("state") ?: "unknown",
                attributes = (obj["attributes"] as? JsonObject) ?: JsonObject(emptyMap()),
            )
        }
    }
}

/** Which room each entity is in, and which entities carry the opt-in label. */
data class Registry(
    val areaNames: Map<String, String> = emptyMap(),
    /** Entity id → area id (its own, or its device's). */
    val entityArea: Map<String, String> = emptyMap(),
    val hidden: Set<String> = emptySet(),
    /**
     * Entities carrying the `snapswitch` label, directly or through their device or area. Empty
     * when nobody uses the label, in which case every supported entity is offered.
     */
    val labelled: Set<String> = emptySet(),
) {
    fun areaName(entityId: String): String? = entityArea[entityId]?.let { areaNames[it] }
}

sealed interface ConnectionState {
    data object SignedOut : ConnectionState
    data object Connecting : ConnectionState
    data object Connected : ConnectionState
    data class Failed(val message: String, val signInAgain: Boolean) : ConnectionState
}

// --- small JSON helpers, tolerant of whatever shape the attribute actually has ---

internal fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content

internal fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.doubleOrNull?.toInt() }

internal fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.stringList(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()

internal val JsonElement.arrOrEmpty: List<JsonElement> get() = (this as? JsonArray) ?: emptyList()
