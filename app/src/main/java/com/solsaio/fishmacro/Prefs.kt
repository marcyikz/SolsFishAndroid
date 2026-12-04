package com.solsaio.fishmacro

import android.content.Context
import android.graphics.RectF

object Prefs {
    private const val FILE = "sols_fish_prefs_v2"

    // Measured directly from Sol's RNG fishing minigame (16:9 landscape):
    // Horizontal cyan reel bar sits around x=[0.390..0.610], y=[0.700..0.735]
    private const val DEF_BAR_L = 0.390f
    private const val DEF_BAR_T = 0.700f
    private const val DEF_BAR_R = 0.610f
    private const val DEF_BAR_B = 0.735f

    // Safe neutral tap spot (upper-center sky, away from Roll / Exit / Hotbar buttons)
    private const val DEF_TAP_X = 0.50f
    private const val DEF_TAP_Y = 0.35f

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun getBarRect(ctx: Context): RectF {
        val p = sp(ctx)
        return RectF(
            p.getFloat("bar_l", DEF_BAR_L),
            p.getFloat("bar_t", DEF_BAR_T),
            p.getFloat("bar_r", DEF_BAR_R),
            p.getFloat("bar_b", DEF_BAR_B)
        )
    }

    fun setBarRect(ctx: Context, r: RectF) {
        sp(ctx).edit()
            .putFloat("bar_l", r.left.coerceIn(0.01f, 0.90f))
            .putFloat("bar_t", r.top.coerceIn(0.01f, 0.95f))
            .putFloat("bar_r", r.right.coerceIn(0.10f, 0.99f))
            .putFloat("bar_b", r.bottom.coerceIn(0.05f, 0.99f))
            .apply()
    }

    fun getTapPoint(ctx: Context): Pair<Float, Float> {
        val p = sp(ctx)
        return p.getFloat("tap_x", DEF_TAP_X) to p.getFloat("tap_y", DEF_TAP_Y)
    }

    fun setTapPoint(ctx: Context, x: Float, y: Float) {
        sp(ctx).edit()
            .putFloat("tap_x", x.coerceIn(0.05f, 0.95f))
            .putFloat("tap_y", y.coerceIn(0.05f, 0.95f))
            .apply()
    }

    /** Tap interval in ms during active reeling (default 65ms ≈ 15 taps/sec). */
    fun getTapIntervalMs(ctx: Context): Long = sp(ctx).getLong("tap_interval_ms", 65L)

    fun setTapIntervalMs(ctx: Context, ms: Long) {
        sp(ctx).edit().putLong("tap_interval_ms", ms.coerceIn(40L, 180L)).apply()
    }
}
