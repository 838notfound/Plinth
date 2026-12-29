package com.plinth.clock.prefs

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class ClockFontAxisSpec(
    val tag: String,
    val label: String,
    val min: Float,
    val max: Float,
    val defaultValue: Float,
    val step: Float,
    val isToggle: Boolean = false
) {
    fun clamp(raw: Float): Float {
        if (raw.isNaN() || raw.isInfinite()) return defaultValue
        val bounded = raw.coerceIn(min, max)
        if (isToggle) return if (bounded >= 0.5f) 1f else 0f
        if (step <= 0f) return bounded
        val snapped = (bounded / step).roundToInt() * step
        return snapped.coerceIn(min, max)
    }

    fun formatValue(value: Float): String {
        val v = clamp(value)
        if (isToggle) return if (v >= 0.5f) "On" else "Off"
        val rounded = v.roundToInt().toFloat()
        return if (abs(v - rounded) < 0.01f) {
            rounded.toInt().toString()
        } else {
            String.format(Locale.US, "%.1f", v)
        }
    }

    fun formatNumeric(value: Float): String {
        val v = clamp(value)
        val rounded = v.roundToInt().toFloat()
        return if (abs(v - rounded) < 0.01f) {
            rounded.toInt().toString()
        } else {
            String.format(Locale.US, "%.1f", v)
        }
    }
}

/**
 * Pure-JVM OpenType variable font axis definitions verified against Google Fonts OFL fvar tables.
 */
object ClockVariableFontSpec {

    val GOOGLE_SANS_FLEX_AXES: List<ClockFontAxisSpec> = listOf(
        ClockFontAxisSpec("wght", "Weight", 1f, 1000f, 300f, 5f),
        ClockFontAxisSpec("wdth", "Width", 25f, 151f, 100f, 1f),
        ClockFontAxisSpec("opsz", "Optical size", 1f, 144f, 144f, 1f),
        ClockFontAxisSpec("ROND", "Roundness", 0f, 100f, 0f, 1f),
        ClockFontAxisSpec("slnt", "Slant", -10f, 0f, 0f, 0.5f)
    )

    // Roboto variable font exposes wght + wdth inside fvar, plus ital via Roboto-Italic[wdth,wght].ttf.
    val ROBOTO_AXES: List<ClockFontAxisSpec> = listOf(
        ClockFontAxisSpec("wght", "Weight", 100f, 900f, 100f, 10f),
        ClockFontAxisSpec("wdth", "Width", 75f, 100f, 100f, 1f),
        ClockFontAxisSpec("ital", "Italic", 0f, 1f, 0f, 1f, isToggle = true)
    )

    // Inter variable font exposes opsz + wght inside fvar, plus ital via Inter-Italic[opsz,wght].ttf.
    val INTER_AXES: List<ClockFontAxisSpec> = listOf(
        ClockFontAxisSpec("wght", "Weight", 100f, 900f, 300f, 10f),
        ClockFontAxisSpec("opsz", "Optical size", 14f, 32f, 32f, 1f),
        ClockFontAxisSpec("ital", "Italic", 0f, 1f, 0f, 1f, isToggle = true)
    )

    // Montserrat variable font exposes wght inside fvar, plus ital via Montserrat-Italic[wght].ttf.
    val MONTSERRAT_AXES: List<ClockFontAxisSpec> = listOf(
        ClockFontAxisSpec("wght", "Weight", 100f, 900f, 300f, 10f),
        ClockFontAxisSpec("ital", "Italic", 0f, 1f, 0f, 1f, isToggle = true)
    )

    fun axesFor(fontKey: String): List<ClockFontAxisSpec> = when (fontKey) {
        "default" -> ROBOTO_AXES
        "google_sans_flex" -> GOOGLE_SANS_FLEX_AXES
        "inter" -> INTER_AXES
        "montserrat" -> MONTSERRAT_AXES
        else -> emptyList()
    }

    fun defaultValuesFor(fontKey: String): Map<String, Float> {
        val axes = axesFor(fontKey)
        if (axes.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, Float>(axes.size)
        for (axis in axes) {
            out[axis.tag] = axis.defaultValue
        }
        return out
    }

    fun resolvedValuesFor(fontKey: String, overrides: Map<String, Float>?): Map<String, Float> {
        val axes = axesFor(fontKey)
        if (axes.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, Float>(axes.size)
        for (axis in axes) {
            val raw = overrides?.get(axis.tag)
            out[axis.tag] = if (raw != null) axis.clamp(raw) else axis.defaultValue
        }
        return out
    }

    fun hasCustomValues(fontKey: String, overrides: Map<String, Float>?): Boolean {
        val axes = axesFor(fontKey)
        if (axes.isEmpty() || overrides.isNullOrEmpty()) return false
        for (axis in axes) {
            val raw = overrides[axis.tag] ?: continue
            if (abs(axis.clamp(raw) - axis.defaultValue) >= 0.01f) return true
        }
        return false
    }

    fun isItalicEnabled(fontKey: String, overrides: Map<String, Float>?): Boolean {
        val values = resolvedValuesFor(fontKey, overrides)
        return (values["ital"] ?: 0f) >= 0.5f
    }

    /**
     * Formats OpenType fontVariationSettings string for Android/CSS (omits discrete "ital" axis,
     * which selects the dedicated *_italic_vf.ttf file instead).
     */
    fun buildVariationSettings(
        fontKey: String,
        overrides: Map<String, Float>?,
        weightOffset: Float = 0f
    ): String {
        val axes = axesFor(fontKey)
        if (axes.isEmpty()) return ""
        val parts = ArrayList<String>(axes.size)
        for (axis in axes) {
            if (axis.tag == "ital") continue
            val baseVal = overrides?.get(axis.tag)?.let { axis.clamp(it) } ?: axis.defaultValue
            val effective = if (axis.tag == "wght" && weightOffset != 0f) {
                axis.clamp(baseVal + weightOffset)
            } else {
                baseVal
            }
            parts.add("'${axis.tag}' ${axis.formatNumeric(effective)}")
        }
        return parts.joinToString(", ")
    }

    fun formatSummary(fontKey: String, overrides: Map<String, Float>?): String {
        val axes = axesFor(fontKey)
        if (axes.isEmpty()) return ""
        val values = resolvedValuesFor(fontKey, overrides)
        return axes.joinToString(" · ") { axis ->
            val v = values[axis.tag] ?: axis.defaultValue
            if (axis.isToggle) {
                if (v >= 0.5f) axis.label else "Upright"
            } else {
                "${axis.tag} ${axis.formatValue(v)}"
            }
        }
    }

    fun serializeAllAxes(allAxes: Map<String, Map<String, Float>>): String {
        val root = JSONObject()
        for ((fontKey, axisMap) in allAxes) {
            val axes = axesFor(fontKey)
            if (axes.isEmpty() || axisMap.isEmpty()) continue
            val inner = JSONObject()
            for (axis in axes) {
                val raw = axisMap[axis.tag] ?: continue
                val clamped = axis.clamp(raw)
                inner.put(axis.tag, clamped.toDouble())
            }
            if (inner.length() > 0) {
                root.put(fontKey, inner)
            }
        }
        return root.toString()
    }

    fun parseAllAxesJson(rawJson: String): Map<String, Map<String, Float>> {
        if (rawJson.isBlank()) return emptyMap()
        return try {
            val root = JSONObject(rawJson)
            val result = LinkedHashMap<String, Map<String, Float>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val fontKey = keys.next().trim().lowercase(Locale.US)
                val axes = axesFor(fontKey)
                if (axes.isEmpty()) continue
                val axisObj = root.optJSONObject(fontKey) ?: continue
                val parsedAxes = LinkedHashMap<String, Float>()
                for (axis in axes) {
                    if (!axisObj.has(axis.tag) || axisObj.isNull(axis.tag)) continue
                    val d = axisObj.optDouble(axis.tag, Double.NaN)
                    if (!d.isNaN() && !d.isInfinite()) {
                        parsedAxes[axis.tag] = axis.clamp(d.toFloat())
                    }
                }
                if (parsedAxes.isNotEmpty()) {
                    result[fontKey] = parsedAxes
                }
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun parseAxesPatchObject(
        patchObj: JSONObject,
        current: Map<String, Map<String, Float>>
    ): Result<Map<String, Map<String, Float>>> {
        val merged = LinkedHashMap<String, Map<String, Float>>()
        for ((k, v) in current) {
            merged[k] = v.toMap()
        }
        val keys = patchObj.keys()
        while (keys.hasNext()) {
            val fontKey = keys.next().trim().lowercase(Locale.US)
            val specs = axesFor(fontKey)
            if (specs.isEmpty()) {
                return Result.failure(
                    IllegalArgumentException(
                        "'clock.fontAxes.$fontKey' does not support variable axes (supported: default, google_sans_flex, inter, montserrat)"
                    )
                )
            }
            if (patchObj.isNull(fontKey)) {
                merged.remove(fontKey)
                continue
            }
            val axisObj = patchObj.optJSONObject(fontKey)
                ?: return Result.failure(IllegalArgumentException("'clock.fontAxes.$fontKey' must be an object"))
            val specMap = specs.associateBy { it.tag }
            val nextFontMap = LinkedHashMap<String, Float>(merged[fontKey].orEmpty())
            val axisKeys = axisObj.keys()
            while (axisKeys.hasNext()) {
                val tag = axisKeys.next()
                val spec = specMap[tag]
                    ?: return Result.failure(
                        IllegalArgumentException("Unsupported axis '$tag' for font '$fontKey'")
                    )
                if (axisObj.isNull(tag)) {
                    nextFontMap.remove(tag)
                    continue
                }
                val num = axisObj.optDouble(tag, Double.NaN)
                if (num.isNaN() || num.isInfinite()) {
                    return Result.failure(
                        IllegalArgumentException("'clock.fontAxes.$fontKey.$tag' must be a finite number")
                    )
                }
                val f = num.toFloat()
                if (f < spec.min - 0.001f || f > spec.max + 0.001f) {
                    return Result.failure(
                        IllegalArgumentException(
                            "'clock.fontAxes.$fontKey.$tag' must be ${spec.formatNumeric(spec.min)}..${spec.formatNumeric(spec.max)}"
                        )
                    )
                }
                nextFontMap[tag] = spec.clamp(f)
            }
            if (nextFontMap.isEmpty()) {
                merged.remove(fontKey)
            } else {
                merged[fontKey] = nextFontMap
            }
        }
        return Result.success(merged)
    }

    fun allAxesToJson(allAxes: Map<String, Map<String, Float>>): JSONObject {
        val root = JSONObject()
        for ((fontKey, axisMap) in allAxes) {
            val specs = axesFor(fontKey)
            if (specs.isEmpty() || axisMap.isEmpty()) continue
            val obj = JSONObject()
            for (spec in specs) {
                val value = axisMap[spec.tag] ?: continue
                obj.put(spec.tag, spec.clamp(value).toDouble())
            }
            if (obj.length() > 0) {
                root.put(fontKey, obj)
            }
        }
        return root
    }

    fun supportedAxesDescriptorToJson(): JSONObject {
        val root = JSONObject()
        for (fontKey in listOf("default", "google_sans_flex", "inter", "montserrat")) {
            val arr = JSONArray()
            for (axis in axesFor(fontKey)) {
                arr.put(
                    JSONObject().apply {
                        put("tag", axis.tag)
                        put("label", axis.label)
                        put("min", axis.min.toDouble())
                        put("max", axis.max.toDouble())
                        put("default", axis.defaultValue.toDouble())
                        put("step", axis.step.toDouble())
                        put("isToggle", axis.isToggle)
                    }
                )
            }
            root.put(fontKey, arr)
        }
        return root
    }
}
