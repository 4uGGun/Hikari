package app.hikari.sources

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** Declarative settings only: the application owns the UI, validation and persistence. */
@Serializable
sealed class HikariSetting {
    abstract val key: String
    abstract val label: String
    abstract val description: String?
    abstract val defaultValue: JsonPrimitive

    @Serializable
    @SerialName("switch")
    data class Switch(
        override val key: String,
        override val label: String,
        override val description: String? = null,
        @SerialName("default") override val defaultValue: JsonPrimitive,
    ) : HikariSetting()

    @Serializable
    @SerialName("select")
    data class Select(
        override val key: String,
        override val label: String,
        override val description: String? = null,
        @SerialName("default") override val defaultValue: JsonPrimitive,
        val options: List<Option>,
    ) : HikariSetting()

    @Serializable
    @SerialName("text")
    data class Text(
        override val key: String,
        override val label: String,
        override val description: String? = null,
        @SerialName("default") override val defaultValue: JsonPrimitive,
        @SerialName("maxLength") val limit: JsonPrimitive = JsonPrimitive(120),
    ) : HikariSetting() {
        val maxLength: Int get() = checkNotNull(limit.takeUnless { it.isString }?.intOrNull)
    }

    @Serializable
    data class Option(val value: String, val label: String)

    internal fun accepts(value: JsonElement): Boolean {
        if (value !is JsonPrimitive) return false
        return when (this) {
            is Switch -> !value.isString && value.booleanOrNull != null
            is Select -> value.isString && options.any { it.value == value.content }
            is Text -> value.isString && boundedText(value.content, maxLength, allowBlank = true)
        }
    }

    internal fun validDefinition(): Boolean {
        if (!KEY.matches(key) || !boundedText(label, 80) ||
            (description != null && !boundedText(description.orEmpty(), 240))
        ) return false
        when (this) {
            is Select -> if (options.size !in 1..24 ||
                options.any { !boundedText(it.value, 80) || !boundedText(it.label, 80) } ||
                options.map { it.value }.toSet().size != options.size
            ) return false
            is Text -> if (limit.isString || (limit.intOrNull ?: 0) !in 1..512) return false
            is Switch -> Unit
        }
        return accepts(defaultValue)
    }

}

private val KEY = Regex("[a-zA-Z][a-zA-Z0-9_]{0,47}")

private fun boundedText(value: String, limit: Int, allowBlank: Boolean = false) =
    value.length <= limit && (allowBlank || value.isNotBlank()) && value.none(Char::isISOControl)

/** Drop undeclared or obsolete values and fill gaps from the current manifest. */
internal fun HikariManifest.resolveSettings(overrides: JsonObject): JsonObject =
    JsonObject(settings.associate { field ->
        field.key to (overrides[field.key]?.takeIf(field::accepts) ?: field.defaultValue)
    })
