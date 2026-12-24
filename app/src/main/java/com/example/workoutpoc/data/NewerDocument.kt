package com.example.workoutpoc.data

import com.example.workoutpoc.exchange.ExchangeCodec
import com.example.workoutpoc.exchange.ExchangePackage
import com.example.workoutpoc.migration.ObsidianParser
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Whether a document this app refused was written by a later version of it, going by what the format shows: a higher version
 * number, or a complete document that only differs from the known shape in additions (a new field, a new name in a closed list).
 * Damage does not look like that: it cuts the JSON, or loses a field where it makes up another. When in doubt it is damaged,
 * because a person told to update an app that is already the latest one would have no way out.
 */
internal fun isNewerDocument(bytes: ByteArray, descriptor: SerialDescriptor): Boolean {
    val root = try { Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) }
        catch (_: SerializationException) { return false }
        catch (_: CharacterCodingException) { return false }
    val comparison = Comparison()
    return comparison.fits(root, descriptor) && comparison.additions
}

@OptIn(ExperimentalSerializationApi::class)
private class Comparison {
    var additions = false; private set

    /** False as soon as something is not explained by a later version. */
    fun fits(value: JsonElement, type: SerialDescriptor): Boolean = when {
        value is JsonNull -> type.isNullable
        type.kind == StructureKind.CLASS -> value is JsonObject && objectFits(value, type)
        type.kind == StructureKind.LIST -> value is JsonArray && value.all { fits(it, type.getElementDescriptor(0)) }
        type.kind == StructureKind.MAP -> value is JsonObject && value.values.all { fits(it, type.getElementDescriptor(1)) }
        type.kind == SerialKind.ENUM -> value is JsonPrimitive && value.isString && (value.content in type.elementNames ||
            value.content.matches(IDENTIFIER).also { if (it) additions = true })
        value !is JsonPrimitive -> false
        type.kind == PrimitiveKind.STRING -> value.isString
        value.isString -> false
        type.kind == PrimitiveKind.BOOLEAN -> value.booleanOrNull != null
        type.kind == PrimitiveKind.DOUBLE || type.kind == PrimitiveKind.FLOAT -> value.doubleOrNull != null
        else -> value.longOrNull != null
    }

    private fun objectFits(value: JsonObject, type: SerialDescriptor): Boolean {
        for ((field, known) in listOf("schemaVersion" to if (type.serialName == PACKAGE) ExchangeCodec.SCHEMA_VERSION else 1,
                "parserVersion" to ObsidianParser.VERSION)) {
            if (field !in type.elementNames) continue
            val version = (value[field] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: return false
            // From here on nothing is known about its shape.
            if (version > known) { additions = true; return true }
        }
        val names = type.elementNames.toList()
        val missing = names.withIndex().filter { it.value !in value }
        if (missing.any { !type.isElementOptional(it.index) }) return false
        if ((value.keys - names.toSet()).isNotEmpty()) {
            // This app writes every field, so a later version does too: an unknown one in place of a known one is damage.
            if (missing.any { it.value !in WRITTEN_ONLY_WHEN_SET }) return false
            additions = true
        }
        return names.withIndex().zip(type.elementDescriptors).all { (name, element) -> value[name.value]?.let { fits(it, element) } ?: true }
    }

    private companion object {
        val IDENTIFIER = Regex("[A-Za-z][A-Za-z0-9_]{1,63}")
        val PACKAGE = ExchangePackage.serializer().descriptor.serialName
        /** The fields marked `EncodeDefault.Mode.NEVER`. */
        val WRITTEN_ONLY_WHEN_SET = setOf("weekAttempt", "referenceAttempt", "referenceAttempts", "unitNote")
    }
}
