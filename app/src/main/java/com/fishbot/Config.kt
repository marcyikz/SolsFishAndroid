package com.fishbot

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager

/** Normalized screen coordinates (0.0 - 1.0) & macro settings for Sol's RNG on Android. */
object Config {
    /** Sol's RNG WalkSpeed: 16 default -> 20 with VIP Gamepass (+25% / 1.25x). */
    const val VIP_SPEED_MULTIPLIER = 20f / 16f // 1.25f

    /** Reference landscape aspect ratio (1024x472 = 2.1695:1) where baseline UI defaults were measured. */
    const val REF_ASPECT = 1024f / 472f

    private const val PREFS_VERSION = 6

    // --- Fishing minigame bar bounds ---
    @Volatile var trackX1 = 0.340f
    @Volatile var trackY1 = 0.635f
    @Volatile var trackX2 = 0.680f
    @Volatile var trackY2 = 0.635f

    /** Start ("Fish" / "Exit") button inside Fishing dialog. */
    @Volatile var startX = 0.405f
    @Volatile var startY = 0.749f

    /** Safe screen tap spot for "Click / Touch Screen to Reel" (open area above dialog). */
    @Volatile var reelX = 0.50f
    @Volatile var reelY = 0.42f

    /** Close ('X') button on "Fish Caught!" / "Fishing Failed" popup. */
    @Volatile var popupCloseX = 0.637f
    @Volatile var popupCloseY = 0.114f

    @Volatile var reverseControl = false
    @Volatile var autoCast = true
    /** Tap period in rapid-fire burst (ms per tap, default 34ms = ~29 taps/sec). */
    @Volatile var reelTapMs = 34L

    // --- Failsafes ---
    @Volatile var fishingFailsafeSec = 31
    @Volatile var pathingFailsafeSec = 61

    // --- Auto-Sell & Pathing ---
    @Volatile var autoSell = true
    /** Successful catches required before going to sell. */
    @Volatile var sellAfterCatches = 10
    /** How many times to repeat (Select fish -> Sell All -> Confirm Sell) in shop. */
    @Volatile var sellLoopCount = 6
    /** true = use "Sell All" button, false = use single "Sell" button. */
    @Volatile var sellAllToggle = true
    /** true = Respawn + Collection(3.2s)->Exit before walking pathToSell. */
    @Volatile var resetBeforeSell = true
    /** true = also Respawn + Collection->Exit after selling before walking pathToSpot. */
    @Volatile var resetAfterSell = false
    @Volatile var vipGamepass = false

    @Volatile var respawnDelayMs = 4500L
    /** Wait time after opening Collection so 3D Aura Collections finishes loading before tapping [Exit]. */
    @Volatile var collectionLoadWaitMs = 3200L
    @Volatile var actionDelayMs = 600L

    /** Walk paths recorded via 🧭 Path or entered manually (e.g. "upleft:1500, up:1200"). */
    @Volatile var pathToSell = ""
    @Volatile var pathToSpot = ""

    // --- Landscape UI button coordinates (measured from user's Sol's RNG screenshots) ---
    @Volatile var joyX = 0.117f
    @Volatile var joyY = 0.828f
    @Volatile var joyRadius = 0.085f

    @Volatile var jumpX = 0.874f
    @Volatile var jumpY = 0.858f

    /** Collection (Book icon with red dot, 2nd icon on left sidebar). */
    @Volatile var collectionBtnX = 0.078f
    @Volatile var collectionBtnY = 0.347f

    /** "[Exit]" button inside Aura Collections. */
    @Volatile var collectionExitX = 0.229f
    @Volatile var collectionExitY = 0.216f

    /** Captain Flarg "Talk" button at center screen. */
    @Volatile var interactX = 0.509f
    @Volatile var interactY = 0.479f

    /** "[ Sell Fish ]" blue button inside Captain Flarg's dialog. */
    @Volatile var sellDialogX = 0.500f
    @Volatile var sellDialogY = 0.873f

    /** First fish slot in Fishing Shop -> Sell tab. */
    @Volatile var firstFishSlotX = 0.436f
    @Volatile var firstFishSlotY = 0.355f

    /** Single green "Sell" button in Fishing Shop. */
    @Volatile var sellSingleBtnX = 0.287f
    @Volatile var sellSingleBtnY = 0.745f

    /** Blue "Sell All" button in Fishing Shop. */
    @Volatile var sellBtnX = 0.357f
    @Volatile var sellBtnY = 0.745f

    /** Green "Sell" confirm button inside "Sell Confirm" popup. */
    @Volatile var sellConfirmX = 0.423f
    @Volatile var sellConfirmY = 0.585f

    /** Top-right 'X' button to close Fishing Shop. */
    @Volatile var closeShopX = 0.743f
    @Volatile var closeShopY = 0.243f

    /** Roblox menu icon (top-left). */
    @Volatile var menuX = 0.091f
    @Volatile var menuY = 0.095f

    /** "Respawn" button inside Roblox Menu. */
    @Volatile var resetBtnX = 0.498f
    @Volatile var resetBtnY = 0.419f

    /** Blue "Respawn" confirm button inside Respawn dialog. */
    @Volatile var resetConfirmX = 0.359f
    @Volatile var resetConfirmY = 0.706f

    // --- Biome OCR alert ---
    @Volatile var biomeAlert = true
    @Volatile var biomeLeft = 0.04f
    @Volatile var biomeRight = 0.18f
    @Volatile var biomeTop = 0.80f
    @Volatile var biomeBottom = 0.86f
    @Volatile var webhook = ""
    @Volatile var biomes = "glitched,dreamspace,cyberspace,null,corruption"

    fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    /**
     * Queries the physical default display real pixel dimensions (Display.DEFAULT_DISPLAY) so
     * MediaProjection capture coordinates, overlay calibration, and AccessibilityService.dispatchGesture
     * always align 1:1 even in multi-window / Pop-up View / OEM scaled contexts.
     */
    fun getRealScreenSize(context: Context): Pair<Int, Int> {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val defaultDisplay = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        if (defaultDisplay != null) {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION")
            defaultDisplay.getRealMetrics(m)
            if (m.widthPixels > 0 && m.heightPixels > 0) {
                return m.widthPixels to m.heightPixels
            }
        }
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= 30) {
                val b = wm.maximumWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) {
                    return b.width() to b.height()
                }
            }
            val m = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay?.getRealMetrics(m)
            if (m.widthPixels > 0 && m.heightPixels > 0) {
                return m.widthPixels to m.heightPixels
            }
        }
        val res = context.resources.displayMetrics
        return res.widthPixels to res.heightPixels
    }

    /**
     * Computes aspect-adapted default UI coordinates for the current phone's landscape aspect ratio
     * relative to the 1024x472 (2.1695:1) reference screen and saves ONLY UI coordinate keys + prefsVersion
     * in "fb" SharedPreferences (never overwriting pathToSell, pathToSpot, or user settings).
     */
    fun applyAspectDefaultsForScreen(context: Context, sw: Int, sh: Int) {
        val longSide = maxOf(sw, sh).coerceAtLeast(1).toFloat()
        val shortSide = minOf(sw, sh).coerceAtLeast(1).toFloat()
        val currentAspect = (longSide / shortSide).coerceIn(1.30f, 2.60f)
        val scale = (REF_ASPECT / currentAspect).coerceIn(0.75f, 1.45f)

        fun centerX(refX: Float): Float = (0.50f + (refX - 0.50f) * scale).coerceIn(0.04f, 0.96f)
        fun leftX(refX: Float): Float = (refX * scale).coerceIn(0.01f, 0.45f)
        fun rightX(refX: Float): Float = (1.0f - (1.0f - refX) * scale).coerceIn(0.55f, 0.98f)

        trackX1 = centerX(0.340f)
        trackY1 = 0.635f
        trackX2 = centerX(0.680f)
        trackY2 = 0.635f

        startX = centerX(0.405f)
        startY = 0.749f

        reelX = 0.50f
        reelY = 0.42f

        popupCloseX = centerX(0.637f)
        popupCloseY = 0.114f

        joyX = leftX(0.117f)
        joyY = 0.828f

        jumpX = rightX(0.874f)
        jumpY = 0.858f

        collectionBtnX = leftX(0.078f)
        collectionBtnY = 0.347f

        collectionExitX = centerX(0.229f)
        collectionExitY = 0.216f

        interactX = centerX(0.509f)
        interactY = 0.479f

        sellDialogX = centerX(0.500f)
        sellDialogY = 0.873f

        firstFishSlotX = centerX(0.436f)
        firstFishSlotY = 0.355f

        sellSingleBtnX = centerX(0.287f)
        sellSingleBtnY = 0.745f

        sellBtnX = centerX(0.357f)
        sellBtnY = 0.745f

        sellConfirmX = centerX(0.423f)
        sellConfirmY = 0.585f

        closeShopX = centerX(0.743f)
        closeShopY = 0.243f

        menuX = leftX(0.091f)
        menuY = 0.095f

        resetBtnX = centerX(0.498f)
        resetBtnY = 0.419f

        resetConfirmX = centerX(0.359f)
        resetConfirmY = 0.706f

        biomeLeft = (0.04f * scale).coerceIn(0.01f, 0.40f)
        biomeRight = (0.18f * scale).coerceIn(biomeLeft + 0.05f, 0.55f)
        biomeTop = 0.80f
        biomeBottom = 0.86f

        context.getSharedPreferences("fb", Context.MODE_PRIVATE).edit()
            .putInt("prefsVersion", PREFS_VERSION)
            .putFloat("trackX1", trackX1).putFloat("trackY1", trackY1)
            .putFloat("trackX2", trackX2).putFloat("trackY2", trackY2)
            .putFloat("startX", startX).putFloat("startY", startY)
            .putFloat("reelX", reelX).putFloat("reelY", reelY)
            .putFloat("popupCloseX", popupCloseX).putFloat("popupCloseY", popupCloseY)
            .putFloat("joyX", joyX).putFloat("joyY", joyY)
            .putFloat("jumpX", jumpX).putFloat("jumpY", jumpY)
            .putFloat("collectionBtnX", collectionBtnX).putFloat("collectionBtnY", collectionBtnY)
            .putFloat("collectionExitX", collectionExitX).putFloat("collectionExitY", collectionExitY)
            .putFloat("interactX", interactX).putFloat("interactY", interactY)
            .putFloat("sellDialogX", sellDialogX).putFloat("sellDialogY", sellDialogY)
            .putFloat("firstFishSlotX", firstFishSlotX).putFloat("firstFishSlotY", firstFishSlotY)
            .putFloat("sellSingleBtnX", sellSingleBtnX).putFloat("sellSingleBtnY", sellSingleBtnY)
            .putFloat("sellBtnX", sellBtnX).putFloat("sellBtnY", sellBtnY)
            .putFloat("sellConfirmX", sellConfirmX).putFloat("sellConfirmY", sellConfirmY)
            .putFloat("closeShopX", closeShopX).putFloat("closeShopY", closeShopY)
            .putFloat("menuX", menuX).putFloat("menuY", menuY)
            .putFloat("resetBtnX", resetBtnX).putFloat("resetBtnY", resetBtnY)
            .putFloat("resetConfirmX", resetConfirmX).putFloat("resetConfirmY", resetConfirmY)
            .putFloat("biomeLeft", biomeLeft).putFloat("biomeRight", biomeRight)
            .putFloat("biomeTop", biomeTop).putFloat("biomeBottom", biomeBottom)
            .apply()
    }

    fun load(c: Context) {
        val p = c.getSharedPreferences("fb", Context.MODE_PRIVATE)
        val hasPrefsVersion = p.contains("prefsVersion")
        val ver = p.getInt("prefsVersion", 1)

        if (!hasPrefsVersion) {
            val (sw, sh) = getRealScreenSize(c)
            if (sw > 0 && sh > 0) {
                applyAspectDefaultsForScreen(c, sw, sh)
            } else {
                p.edit().putInt("prefsVersion", PREFS_VERSION).apply()
            }
        } else if (ver >= PREFS_VERSION) {
            trackX1 = p.getFloat("trackX1", trackX1)
            trackY1 = p.getFloat("trackY1", trackY1)
            trackX2 = p.getFloat("trackX2", trackX2)
            trackY2 = p.getFloat("trackY2", trackY2)
            startX = p.getFloat("startX", startX)
            startY = p.getFloat("startY", startY)
            reelX = p.getFloat("reelX", reelX)
            reelY = p.getFloat("reelY", reelY)
            popupCloseX = p.getFloat("popupCloseX", popupCloseX)
            popupCloseY = p.getFloat("popupCloseY", popupCloseY)
            joyX = p.getFloat("joyX", joyX)
            joyY = p.getFloat("joyY", joyY)
            jumpX = p.getFloat("jumpX", jumpX)
            jumpY = p.getFloat("jumpY", jumpY)
            collectionBtnX = p.getFloat("collectionBtnX", collectionBtnX)
            collectionBtnY = p.getFloat("collectionBtnY", collectionBtnY)
            collectionExitX = p.getFloat("collectionExitX", collectionExitX)
            collectionExitY = p.getFloat("collectionExitY", collectionExitY)
            interactX = p.getFloat("interactX", interactX)
            interactY = p.getFloat("interactY", interactY)
            sellDialogX = p.getFloat("sellDialogX", sellDialogX)
            sellDialogY = p.getFloat("sellDialogY", sellDialogY)
            firstFishSlotX = p.getFloat("firstFishSlotX", firstFishSlotX)
            firstFishSlotY = p.getFloat("firstFishSlotY", firstFishSlotY)
            sellSingleBtnX = p.getFloat("sellSingleBtnX", sellSingleBtnX)
            sellSingleBtnY = p.getFloat("sellSingleBtnY", sellSingleBtnY)
            sellBtnX = p.getFloat("sellBtnX", sellBtnX)
            sellBtnY = p.getFloat("sellBtnY", sellBtnY)
            sellConfirmX = p.getFloat("sellConfirmX", sellConfirmX)
            sellConfirmY = p.getFloat("sellConfirmY", sellConfirmY)
            closeShopX = p.getFloat("closeShopX", closeShopX)
            closeShopY = p.getFloat("closeShopY", closeShopY)
            menuX = p.getFloat("menuX", menuX)
            menuY = p.getFloat("menuY", menuY)
            resetBtnX = p.getFloat("resetBtnX", resetBtnX)
            resetBtnY = p.getFloat("resetBtnY", resetBtnY)
            resetConfirmX = p.getFloat("resetConfirmX", resetConfirmX)
            resetConfirmY = p.getFloat("resetConfirmY", resetConfirmY)
            biomeLeft = p.getFloat("biomeLeft", biomeLeft).coerceIn(0f, 0.95f)
            biomeRight = p.getFloat("biomeRight", biomeRight).coerceIn(0.05f, 1f)
            biomeTop = p.getFloat("biomeTop", biomeTop).coerceIn(0f, 0.95f)
            biomeBottom = p.getFloat("biomeBottom", biomeBottom).coerceIn(0.05f, 1f)
        } else {
            p.edit().putInt("prefsVersion", PREFS_VERSION).apply()
        }

        reverseControl = p.getBoolean("reverseControl", reverseControl)
        autoCast = p.getBoolean("autoCast", autoCast)
        reelTapMs = p.getLong("reelPeriodMs", reelTapMs).coerceIn(24L, 120L)
        fishingFailsafeSec = p.getInt("fishingFailsafeSec", fishingFailsafeSec).coerceIn(10, 300)
        pathingFailsafeSec = p.getInt("pathingFailsafeSec", pathingFailsafeSec).coerceIn(20, 600)

        autoSell = p.getBoolean("autoSell", autoSell)
        sellAfterCatches = p.getInt("sellAfterCatches", sellAfterCatches).coerceAtLeast(1)
        sellLoopCount = p.getInt("sellLoopCount", sellLoopCount).coerceIn(1, 60)
        sellAllToggle = p.getBoolean("sellAllToggle", sellAllToggle)
        resetBeforeSell = p.getBoolean("resetBeforeSell", resetBeforeSell)
        resetAfterSell = p.getBoolean("resetAfterSell", resetAfterSell)
        vipGamepass = p.getBoolean("vipGamepass", vipGamepass)

        pathToSell = p.getString("pathToSell", pathToSell) ?: ""
        pathToSpot = p.getString("pathToSpot", pathToSpot) ?: ""

        webhook = p.getString("webhook", "") ?: ""
        biomes = p.getString("biomes", biomes) ?: biomes
        biomeAlert = p.getBoolean("alert", true)
    }

    fun save(c: Context) {
        c.getSharedPreferences("fb", Context.MODE_PRIVATE).edit()
            .putInt("prefsVersion", PREFS_VERSION)
            .putFloat("trackX1", trackX1).putFloat("trackY1", trackY1)
            .putFloat("trackX2", trackX2).putFloat("trackY2", trackY2)
            .putFloat("startX", startX).putFloat("startY", startY)
            .putFloat("reelX", reelX).putFloat("reelY", reelY)
            .putFloat("popupCloseX", popupCloseX).putFloat("popupCloseY", popupCloseY)
            .putBoolean("reverseControl", reverseControl)
            .putBoolean("autoCast", autoCast)
            .putLong("reelPeriodMs", reelTapMs.coerceIn(24L, 120L))
            .putInt("fishingFailsafeSec", fishingFailsafeSec.coerceIn(10, 300))
            .putInt("pathingFailsafeSec", pathingFailsafeSec.coerceIn(20, 600))
            .putBoolean("autoSell", autoSell)
            .putInt("sellAfterCatches", sellAfterCatches.coerceAtLeast(1))
            .putInt("sellLoopCount", sellLoopCount.coerceIn(1, 60))
            .putBoolean("sellAllToggle", sellAllToggle)
            .putBoolean("resetBeforeSell", resetBeforeSell)
            .putBoolean("resetAfterSell", resetAfterSell)
            .putBoolean("vipGamepass", vipGamepass)
            .putString("pathToSell", pathToSell)
            .putString("pathToSpot", pathToSpot)
            .putFloat("joyX", joyX).putFloat("joyY", joyY)
            .putFloat("jumpX", jumpX).putFloat("jumpY", jumpY)
            .putFloat("collectionBtnX", collectionBtnX).putFloat("collectionBtnY", collectionBtnY)
            .putFloat("collectionExitX", collectionExitX).putFloat("collectionExitY", collectionExitY)
            .putFloat("interactX", interactX).putFloat("interactY", interactY)
            .putFloat("sellDialogX", sellDialogX).putFloat("sellDialogY", sellDialogY)
            .putFloat("firstFishSlotX", firstFishSlotX).putFloat("firstFishSlotY", firstFishSlotY)
            .putFloat("sellSingleBtnX", sellSingleBtnX).putFloat("sellSingleBtnY", sellSingleBtnY)
            .putFloat("sellBtnX", sellBtnX).putFloat("sellBtnY", sellBtnY)
            .putFloat("sellConfirmX", sellConfirmX).putFloat("sellConfirmY", sellConfirmY)
            .putFloat("closeShopX", closeShopX).putFloat("closeShopY", closeShopY)
            .putFloat("menuX", menuX).putFloat("menuY", menuY)
            .putFloat("resetBtnX", resetBtnX).putFloat("resetBtnY", resetBtnY)
            .putFloat("resetConfirmX", resetConfirmX).putFloat("resetConfirmY", resetConfirmY)
            .putFloat("biomeLeft", biomeLeft).putFloat("biomeRight", biomeRight)
            .putFloat("biomeTop", biomeTop).putFloat("biomeBottom", biomeBottom)
            .putString("webhook", webhook)
            .putString("biomes", biomes)
            .putBoolean("alert", biomeAlert)
            .apply()
    }
}

object Bot {
    @Volatile var running = false
    @Volatile var busyMacro = false
    @Volatile var startTimeMs = 0L
    @Volatile var catchCount = 0
    @Volatile var totalCatches = 0
    @Volatile var failCount = 0
    @Volatile var currentBiome = "--"
    @Volatile var lastOcrRaw = ""
    @Volatile var trackingDebug = ""
    @Volatile var statusText = "Ready"
    @Volatile var captainDialogVisible = false
    @Volatile var sellConfirmVisible = false
}
