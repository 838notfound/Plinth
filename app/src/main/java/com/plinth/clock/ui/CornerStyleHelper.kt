package com.plinth.clock.ui

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import com.plinth.clock.prefs.PlinthPrefs

object PlinthCornerStyle {
    const val SHARP_RADIUS_DP = 2
    const val DEFAULT_RADIUS_DP = 6
    const val MIN_RADIUS_DP = 2
    const val MAX_RADIUS_DP = 12

    fun resolveRadiusDp(enabled: Boolean, configuredDp: Int): Int =
        if (enabled) configuredDp.coerceIn(MIN_RADIUS_DP, MAX_RADIUS_DP) else SHARP_RADIUS_DP
}

object CornerStyleHelper {
    fun radiusPx(context: Context): Float {
        val dp = PlinthCornerStyle.resolveRadiusDp(
            enabled = PlinthPrefs.isRoundedCornersEnabled(context),
            configuredDp = PlinthPrefs.getCornerRadiusDp(context)
        )
        return dp * context.resources.displayMetrics.density
    }

    fun apply(view: View?, radiusPx: Float) {
        applyToDrawable(view?.background, radiusPx)
    }

    fun applyToDrawable(drawable: Drawable?, radiusPx: Float) {
        when (val d = drawable?.mutate()) {
            is GradientDrawable -> d.cornerRadius = radiusPx
        }
    }
}
