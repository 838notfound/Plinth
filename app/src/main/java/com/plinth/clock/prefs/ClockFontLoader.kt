package com.plinth.clock.prefs

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import androidx.core.content.res.ResourcesCompat

data class ResolvedClockTypefaces(
    val display: Typeface?,
    val label: Typeface?
)

/**
 * Loads static or OpenType variable clock typefaces safely across Android 7 (API 24–25)
 * and Android 8+ (API 26+ Typeface.Builder fontVariationSettings).
 */
object ClockFontLoader {

    private var cachedKey: String? = null
    private var cachedPair: ResolvedClockTypefaces? = null

    fun loadSingleTypeface(
        context: Context,
        fontOption: ClockFontOption,
        axisOverrides: Map<String, Float>?,
        weightOffset: Float = 0f,
        forceVariable: Boolean = false
    ): Typeface? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && fontOption.variableFontAsset != null) {
            val shouldUseVariable = forceVariable ||
                fontOption != ClockFontOption.DEFAULT ||
                ClockVariableFontSpec.hasCustomValues(fontOption.key, axisOverrides)
            if (shouldUseVariable) {
                val useItalic = ClockVariableFontSpec.isItalicEnabled(fontOption.key, axisOverrides) &&
                    fontOption.italicVariableFontAsset != null
                val assetPath = if (useItalic) {
                    fontOption.italicVariableFontAsset!!
                } else {
                    fontOption.variableFontAsset
                }
                val variation = ClockVariableFontSpec.buildVariationSettings(
                    fontKey = fontOption.key,
                    overrides = axisOverrides,
                    weightOffset = weightOffset
                )
                try {
                    val builder = Typeface.Builder(context.assets, assetPath)
                    if (variation.isNotBlank()) {
                        builder.setFontVariationSettings(variation)
                    }
                    val built = builder.build()
                    if (built != null) return built
                } catch (_: Exception) {
                    // Fall through to static / default asset loader.
                }
            }
        }

        val staticRes = if (weightOffset > 0f) {
            fontOption.labelFontRes ?: fontOption.displayFontRes
        } else {
            fontOption.displayFontRes
        }
        if (staticRes != null) {
            return ResourcesCompat.getFont(context, staticRes)
        }

        if (fontOption.variableFontAsset != null && fontOption != ClockFontOption.DEFAULT) {
            return try {
                Typeface.createFromAsset(context.assets, fontOption.variableFontAsset)
            } catch (_: Exception) {
                null
            }
        }
        return null
    }

    @Synchronized
    fun loadClockTypefaces(
        context: Context,
        fontOption: ClockFontOption,
        axisOverrides: Map<String, Float>?
    ): ResolvedClockTypefaces {
        val displayVar = ClockVariableFontSpec.buildVariationSettings(fontOption.key, axisOverrides, 0f)
        val italic = ClockVariableFontSpec.isItalicEnabled(fontOption.key, axisOverrides)
        val hasCustom = ClockVariableFontSpec.hasCustomValues(fontOption.key, axisOverrides)
        val key = "${fontOption.key}|${Build.VERSION.SDK_INT}|$italic|$hasCustom|$displayVar"
        if (cachedKey == key && cachedPair != null) {
            return cachedPair!!
        }

        val displayTf = loadSingleTypeface(
            context = context,
            fontOption = fontOption,
            axisOverrides = axisOverrides,
            weightOffset = 0f,
            forceVariable = false
        )
        val labelTf = loadSingleTypeface(
            context = context,
            fontOption = fontOption,
            axisOverrides = axisOverrides,
            weightOffset = 150f,
            forceVariable = false
        )
        val resolved = ResolvedClockTypefaces(display = displayTf, label = labelTf)
        cachedKey = key
        cachedPair = resolved
        return resolved
    }
}
