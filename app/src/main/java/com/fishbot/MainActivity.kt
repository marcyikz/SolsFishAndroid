package com.fishbot

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {
    private val REQ_CAPTURE = 100

    private lateinit var swAutoSell: Switch
    private lateinit var swSellAll: Switch
    private lateinit var etReelTapMs: EditText
    private lateinit var etSellAfter: EditText
    private lateinit var etSellLoops: EditText
    private lateinit var swVip: Switch
    private lateinit var swResetBeforeSell: Switch
    private lateinit var swResetAfterSell: Switch
    private lateinit var etPathToSell: EditText
    private lateinit var etPathToSpot: EditText
    private lateinit var etFishFailsafe: EditText
    private lateinit var etPathFailsafe: EditText

    private lateinit var tvAspectPill: TextView
    private lateinit var statusDotView: View
    private lateinit var tvLiveStatus: TextView
    private lateinit var tvOverlayChip: TextView
    private lateinit var tvAccChip: TextView
    private lateinit var tvOverlayBadge: TextView
    private lateinit var tvAccBadge: TextView

    private lateinit var tvStatusInfo: TextView
    private lateinit var etWebhook: EditText
    private lateinit var etBiomes: EditText
    private lateinit var swAlert: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureSystemBars()
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        }
        Config.load(this)

        val outerRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.BG_CANVAS)
            isFocusable = true
            isFocusableInTouchMode = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }

        // --- Header ---
        val header = buildHeader()
        outerRoot.addView(header)
        outerRoot.addView(View(this).apply {
            setBackgroundColor(UiKit.BORDER_SUBTLE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                UiKit.dp(this@MainActivity, 1f).coerceAtLeast(1)
            )
        })

        // --- Scrollable Content ---
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val hPad = UiKit.dp(this@MainActivity, 16f)
            val vPad = UiKit.dp(this@MainActivity, 14f)
            setPadding(hPad, vPad, hPad, UiKit.dp(this@MainActivity, 20f))
        }

        val cardSetup = buildSetupCard()
        val cardFishing = buildFishingCard()
        val cardFailsafe = buildFailsafeBiomeCard()

        content.addView(cardSetup)
        content.addView(cardFishing)
        content.addView(cardFailsafe)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addView(content)
        }
        outerRoot.addView(scroll)

        // --- Sticky Action Footer ---
        outerRoot.addView(View(this).apply {
            setBackgroundColor(UiKit.BORDER_SUBTLE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                UiKit.dp(this@MainActivity, 1f).coerceAtLeast(1)
            )
        })
        val footer = buildFooter()
        outerRoot.addView(footer)

        // Handle Android 15 / edge-to-edge & display cutout insets cleanly
        val baseHeaderTop = UiKit.dp(this, 14f)
        val baseHeaderH = UiKit.dp(this, 16f)
        val baseHeaderBottom = UiKit.dp(this, 12f)
        val baseFooterH = UiKit.dp(this, 14f)
        val baseFooterV = UiKit.dp(this, 10f)
        outerRoot.setOnApplyWindowInsetsListener { _, insets ->
            val top: Int
            val bottom: Int
            val left: Int
            val right: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val sys = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                top = sys.top; bottom = sys.bottom; left = sys.left; right = sys.right
            } else {
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
                @Suppress("DEPRECATION")
                left = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                right = insets.systemWindowInsetRight
            }
            header.setPadding(baseHeaderH + left, baseHeaderTop + top, baseHeaderH + right, baseHeaderBottom)
            content.setPadding(
                UiKit.dp(this, 16f) + left,
                UiKit.dp(this, 14f),
                UiKit.dp(this, 16f) + right,
                UiKit.dp(this, 20f)
            )
            footer.setPadding(baseFooterH + left, baseFooterV, baseFooterH + right, baseFooterV + bottom)
            insets
        }

        setContentView(outerRoot)
        refreshStatusInfo()

        // Subtle ease-out entrance on initial launch (fade-only under reduced motion)
        UiKit.animateEntrance(cardSetup, delayMs = 0L)
        UiKit.animateEntrance(cardFishing, delayMs = 45L)
        UiKit.animateEntrance(cardFailsafe, delayMs = 90L)
    }

    private fun configureSystemBars() {
        @Suppress("DEPRECATION")
        window.statusBarColor = UiKit.BG_HEADER
        @Suppress("DEPRECATION")
        window.navigationBarColor = UiKit.BG_HEADER
        if (Build.VERSION.SDK_INT >= 30) {
            window.decorView.post {
                window.insetsController?.setSystemBarsAppearance(
                    0,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                )
            }
        } else if (Build.VERSION.SDK_INT >= 26) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility and
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() and
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
        }
    }

    private fun buildHeader(): LinearLayout {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.BG_HEADER)
            setPadding(
                UiKit.dp(this@MainActivity, 16f),
                UiKit.dp(this@MainActivity, 14f),
                UiKit.dp(this@MainActivity, 16f),
                UiKit.dp(this@MainActivity, 12f)
            )
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleGroup = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleGroup.addView(TextView(this).apply {
            text = "FishBot"
            setTextColor(UiKit.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = -0.02f
        })

        tvAspectPill = TextView(this).apply {
            setTextColor(UiKit.ACCENT_CYAN)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            background = UiKit.roundedBg(this@MainActivity, UiKit.BG_INPUT, 6f, UiKit.BORDER_SUBTLE, 1f)
            setPadding(UiKit.dp(this@MainActivity, 7f), UiKit.dp(this@MainActivity, 3f), UiKit.dp(this@MainActivity, 7f), UiKit.dp(this@MainActivity, 3f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = UiKit.dp(this@MainActivity, 8f) }
        }
        titleGroup.addView(tvAspectPill)
        topRow.addView(titleGroup)

        // Live status indicator pill
        val statusPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundedBg(this@MainActivity, UiKit.BG_INPUT, 99f, UiKit.BORDER_SUBTLE, 1f)
            setPadding(UiKit.dp(this@MainActivity, 9f), UiKit.dp(this@MainActivity, 4f), UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 4f))
        }
        statusDotView = View(this).apply {
            val sz = UiKit.dp(this@MainActivity, 7f)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { rightMargin = UiKit.dp(this@MainActivity, 6f) }
        }
        tvLiveStatus = TextView(this).apply {
            setTextColor(UiKit.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
        }
        statusPill.addView(statusDotView)
        statusPill.addView(tvLiveStatus)
        topRow.addView(statusPill)
        header.addView(topRow)

        // Readiness chips row
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiKit.dp(this@MainActivity, 8f) }
        }
        tvOverlayChip = buildChip()
        tvAccChip = buildChip()
        chipRow.addView(tvOverlayChip)
        chipRow.addView(tvAccChip)
        header.addView(chipRow)

        return header
    }

    private fun buildChip(): TextView = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        setPadding(UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 3f), UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 3f))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = UiKit.dp(this@MainActivity, 6f) }
    }

    private fun buildCard(kicker: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = UiKit.roundedBg(this@MainActivity, UiKit.BG_CARD, 14f, UiKit.BORDER_SUBTLE, 1f)
        val p = UiKit.dp(this@MainActivity, 14f)
        setPadding(p, p, p, p)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = UiKit.dp(this@MainActivity, 12f) }

        addView(TextView(this@MainActivity).apply {
            text = kicker
            setTextColor(UiKit.ACCENT_CYAN)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.08f
            setPadding(0, 0, 0, UiKit.dp(this@MainActivity, 8f))
        })
    }

    private fun buildSetupCard(): LinearLayout {
        val card = buildCard("SETUP & PERMISSIONS")

        card.addView(TextView(this).apply {
            text = "Grant Overlay and Accessibility, launch the floating HUD, then set Track bounds and Path inside Roblox."
            setTextColor(UiKit.TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setLineSpacing(UiKit.dpf(this@MainActivity, 2f), 1f)
            setPadding(0, 0, 0, UiKit.dp(this@MainActivity, 10f))
        })

        val (overlayRow, overlayBadge) = buildPermissionRow(
            iconRes = R.drawable.ic_lucide_layers,
            title = "Display Over Apps",
            subtitle = "Required for floating HUD and calibration markers"
        ) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: Throwable) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                } catch (_: Throwable) {
                    toast("Open Settings -> Display over other apps -> FishBot")
                }
            }
        }
        tvOverlayBadge = overlayBadge
        card.addView(overlayRow)

        val (accRow, accBadge) = buildPermissionRow(
            iconRes = R.drawable.ic_lucide_hand,
            title = "Accessibility Service",
            subtitle = "Dispatches reel taps, walk gestures, and shop actions"
        ) {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Throwable) {
                toast("Open Settings -> Accessibility -> FishBot")
            }
        }
        tvAccBadge = accBadge
        card.addView(accRow)

        val autoFitBtn = UiKit.iconPill(
            ctx = this,
            iconRes = R.drawable.ic_lucide_maximize,
            label = "Auto-Fit Coordinates for This Display",
            bgColor = UiKit.BG_INPUT,
            borderColor = UiKit.BORDER_SUBTLE,
            iconTint = UiKit.ACCENT_CYAN,
            textColor = UiKit.TEXT_PRIMARY,
            iconSizeDp = 15f,
            textSizeSp = 12.5f,
            padH = 12f,
            padV = 11f,
            radiusDp = 10f,
            pressedScale = 0.97f
        ) {
            val (sw, sh) = Config.getRealScreenSize(this)
            if (sw > 0 && sh > 0) {
                Config.applyAspectDefaultsForScreen(this, sw, sh)
                val longSide = maxOf(sw, sh)
                val shortSide = minOf(sw, sh).coerceAtLeast(1)
                val aspect = longSide.toFloat() / shortSide.toFloat()
                refreshStatusInfo()
                toast(String.format(Locale.US, "Auto-fit coordinates saved for %dx%d (%.2f:1)", longSide, shortSide, aspect))
            } else {
                toast("Unable to read display size")
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiKit.dp(this@MainActivity, 2f) }
        }
        card.addView(autoFitBtn)

        return card
    }

    private fun buildPermissionRow(
        iconRes: Int,
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ): Pair<LinearLayout, TextView> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            background = UiKit.roundedBg(this@MainActivity, UiKit.BG_INPUT, 10f, UiKit.BORDER_SUBTLE, 1f)
            setPadding(UiKit.dp(this@MainActivity, 12f), UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 12f), UiKit.dp(this@MainActivity, 10f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiKit.dp(this@MainActivity, 8f) }
            setOnClickListener { onClick() }
        }

        val iconWrap = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = UiKit.roundedBg(this@MainActivity, UiKit.BG_CARD, 8f, UiKit.BORDER_SUBTLE, 1f)
            val sz = UiKit.dp(this@MainActivity, 34f)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { rightMargin = UiKit.dp(this@MainActivity, 10f) }
        }
        iconWrap.addView(UiKit.lucideIcon(this, iconRes, 17f, UiKit.ACCENT_CYAN))
        row.addView(iconWrap)

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = UiKit.dp(this@MainActivity, 8f) }
        }
        textCol.addView(TextView(this).apply {
            text = title
            setTextColor(UiKit.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        })
        textCol.addView(TextView(this).apply {
            text = subtitle
            setTextColor(UiKit.TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        })
        row.addView(textCol)

        val badge = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 4f), UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 4f))
        }
        row.addView(badge)

        UiKit.attachPressMotion(row, 0.985f)
        return row to badge
    }

    private fun buildFishingCard(): LinearLayout {
        val card = buildCard("FISHING & AUTO-SELL")

        // 3-column compact numeric telemetry inputs
        val numRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val gap = UiKit.dp(this, 8f)

        val (tapCol, tapEt) = buildNumericTile("Reel Tap", "ms", Config.reelTapMs.toString(), "34", gap)
        val (sellCol, sellEt) = buildNumericTile("Sell After", "catches", Config.sellAfterCatches.toString(), "10", gap)
        val (loopCol, loopEt) = buildNumericTile("Shop Cap", "loops", Config.sellLoopCount.toString(), "6", 0)
        etReelTapMs = tapEt
        etSellAfter = sellEt
        etSellLoops = loopEt
        numRow.addView(tapCol)
        numRow.addView(sellCol)
        numRow.addView(loopCol)
        card.addView(numRow)

        card.addView(TextView(this).apply {
            text = "Lower reel period climbs faster (34ms = ~29 taps/sec). Auto-Sell stops early when no fish remain."
            setTextColor(UiKit.TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, UiKit.dp(this@MainActivity, 6f), 0, 0)
        })

        card.addView(UiKit.divider(this, 10f))

        swAutoSell = addSwitchRow(card, "Enable Auto-Sell", "Walk to Captain Flarg after reaching catch target", Config.autoSell)
        swSellAll = addSwitchRow(card, "Use Sell All Button", "OFF uses single Sell button per slot", Config.sellAllToggle)
        swVip = addSwitchRow(card, "VIP Gamepass (+25% Speed)", "Scales walk timing for WalkSpeed 20 vs 16", Config.vipGamepass)
        swResetBeforeSell = addSwitchRow(card, "Respawn Before Selling", "Respawn + Collection (3.2s) -> Exit before NPC walk", Config.resetBeforeSell)
        swResetAfterSell = addSwitchRow(card, "Respawn After Selling", "Respawn + Collection (3.2s) -> Exit before spot walk", Config.resetAfterSell, isLast = true)

        card.addView(UiKit.divider(this, 10f))

        etPathToSell = addLabeledInput(
            parent = card,
            label = "Path to Captain Flarg",
            hint = "Record with Path HUD or e.g. upleft:1500, up:1200",
            value = Config.pathToSell,
            monospace = true
        )
        etPathToSpot = addLabeledInput(
            parent = card,
            label = "Path Back to Fishing Spot",
            hint = "Leave empty for auto-reverse if not resetting",
            value = Config.pathToSpot,
            monospace = true,
            isLast = true
        )

        return card
    }

    private fun buildFailsafeBiomeCard(): LinearLayout {
        val card = buildCard("FAILSAFES & BIOME ALERT")

        val fsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val gap = UiKit.dp(this, 8f)
        val (fishCol, fishEt) = buildNumericTile("Fishing Timeout", "sec", Config.fishingFailsafeSec.toString(), "31", gap)
        val (pathCol, pathEt) = buildNumericTile("Pathing Timeout", "sec", Config.pathingFailsafeSec.toString(), "61", 0)
        etFishFailsafe = fishEt
        etPathFailsafe = pathEt
        fsRow.addView(fishCol)
        fsRow.addView(pathCol)
        card.addView(fsRow)

        card.addView(UiKit.divider(this, 10f))

        swAlert = addSwitchRow(
            card,
            "Biome OCR & Discord Alert",
            "OFF saves ~30MB RAM when biome alerts are not needed",
            Config.biomeAlert
        )

        tvStatusInfo = TextView(this).apply {
            setTextColor(UiKit.TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            background = UiKit.roundedBg(this@MainActivity, UiKit.BG_CANVAS, 8f, UiKit.BORDER_SUBTLE, 1f)
            setPadding(UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 8f))
            setLineSpacing(UiKit.dpf(this@MainActivity, 2f), 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiKit.dp(this@MainActivity, 2f)
                bottomMargin = UiKit.dp(this@MainActivity, 10f)
            }
        }
        card.addView(tvStatusInfo)

        etBiomes = addLabeledInput(
            parent = card,
            label = "Target Biomes (comma-separated)",
            hint = "glitched,dreamspace,cyberspace,null,corruption",
            value = Config.biomes,
            monospace = true
        )
        etWebhook = addLabeledInput(
            parent = card,
            label = "Discord Webhook URL",
            hint = "https://discord.com/api/webhooks/...",
            value = Config.webhook,
            monospace = true
        )

        val testBtn = UiKit.iconPill(
            ctx = this,
            iconRes = R.drawable.ic_lucide_send,
            label = "Save & Test Discord Webhook",
            bgColor = UiKit.BG_INPUT,
            borderColor = UiKit.BORDER_SUBTLE,
            iconTint = UiKit.ACCENT_CYAN,
            textColor = UiKit.TEXT_PRIMARY,
            iconSizeDp = 15f,
            textSizeSp = 12.5f,
            padH = 12f,
            padV = 10f,
            radiusDp = 10f,
            pressedScale = 0.97f
        ) {
            saveSettings()
            if (Config.webhook.isNotBlank()) {
                sendDiscord(Config.webhook, "FishBot: Discord webhook connected!")
                toast("Saved & sent test message")
            } else {
                toast("Saved (no webhook URL entered)")
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiKit.dp(this@MainActivity, 2f) }
        }
        card.addView(testBtn)

        return card
    }

    private fun buildFooter(): LinearLayout {
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.BG_HEADER)
            setPadding(
                UiKit.dp(this@MainActivity, 14f),
                UiKit.dp(this@MainActivity, 10f),
                UiKit.dp(this@MainActivity, 14f),
                UiKit.dp(this@MainActivity, 10f)
            )
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val gap = UiKit.dp(this, 8f)

        val btnSave = UiKit.iconPill(
            ctx = this,
            iconRes = R.drawable.ic_lucide_save,
            label = "Save",
            bgColor = UiKit.BG_INPUT,
            borderColor = UiKit.BORDER_SUBTLE,
            iconTint = UiKit.TEXT_PRIMARY,
            textColor = UiKit.TEXT_PRIMARY,
            iconSizeDp = 15f,
            textSizeSp = 12.5f,
            padH = 10f,
            padV = 12f,
            radiusDp = 10f,
            pressedScale = 0.97f
        ) {
            saveSettings()
            refreshStatusInfo()
            toast("Saved (Sell after ${Config.sellAfterCatches} | Cap ${Config.sellLoopCount}x)")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f)
                .apply { rightMargin = gap }
        }

        val btnLaunch = UiKit.iconPill(
            ctx = this,
            iconRes = R.drawable.ic_lucide_play,
            label = "Launch HUD",
            bgColor = UiKit.ACCENT_CYAN,
            borderColor = Color.TRANSPARENT,
            iconTint = UiKit.TEXT_ON_ACCENT,
            textColor = UiKit.TEXT_ON_ACCENT,
            iconSizeDp = 15f,
            textSizeSp = 13f,
            padH = 12f,
            padV = 12f,
            radiusDp = 10f,
            pressedScale = 0.97f
        ) {
            saveSettings()
            when {
                !Settings.canDrawOverlays(this) -> toast("Overlay permission not granted")
                BotAccessibilityService.instance == null -> toast("Accessibility service not enabled")
                else -> {
                    val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val captureIntent = if (Build.VERSION.SDK_INT >= 34) {
                        mgr.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                    } else {
                        mgr.createScreenCaptureIntent()
                    }
                    startActivityForResult(captureIntent, REQ_CAPTURE)
                }
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.45f)
                .apply { rightMargin = gap }
        }

        val btnStop = UiKit.iconPill(
            ctx = this,
            iconRes = R.drawable.ic_lucide_square,
            label = "Stop",
            bgColor = UiKit.ACCENT_CRIMSON_BG,
            borderColor = UiKit.ACCENT_CRIMSON_BORDER,
            iconTint = UiKit.ACCENT_CRIMSON,
            textColor = UiKit.TEXT_PRIMARY,
            iconSizeDp = 14f,
            textSizeSp = 12.5f,
            padH = 10f,
            padV = 12f,
            radiusDp = 10f,
            pressedScale = 0.97f
        ) {
            stopService(Intent(this, ProjectionService::class.java))
            refreshStatusInfo()
            toast("Service stopped")
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f)
        }

        row.addView(btnSave)
        row.addView(btnLaunch)
        row.addView(btnStop)
        footer.addView(row)
        return footer
    }

    private fun buildNumericTile(
        label: String,
        unit: String,
        value: String,
        hint: String,
        rightMarginPx: Int
    ): Pair<LinearLayout, EditText> {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = rightMarginPx
            }
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(this@MainActivity, 5f))
        }
        headerRow.addView(TextView(this).apply {
            text = label
            setTextColor(UiKit.TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
        })
        headerRow.addView(TextView(this).apply {
            text = unit
            setTextColor(UiKit.TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
        })
        col.addView(headerRow)

        val et = createStyledEditText(value, hint, numeric = true, monospace = true)
        col.addView(et)
        return col to et
    }

    private fun addSwitchRow(
        parent: LinearLayout,
        title: String,
        subtitle: String,
        checked: Boolean,
        isLast: Boolean = false
    ): Switch {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(this@MainActivity, 6f), 0, UiKit.dp(this@MainActivity, if (isLast) 2f else 6f))
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = UiKit.dp(this@MainActivity, 10f) }
        }
        textCol.addView(TextView(this).apply {
            text = title
            setTextColor(UiKit.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        })
        textCol.addView(TextView(this).apply {
            text = subtitle
            setTextColor(UiKit.TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        })
        val sw = Switch(this).apply {
            isChecked = checked
        }
        UiKit.styleSwitch(this, sw)
        row.setOnClickListener { sw.toggle() }
        row.addView(textCol)
        row.addView(sw)
        parent.addView(row)
        return sw
    }

    private fun addLabeledInput(
        parent: LinearLayout,
        label: String,
        hint: String,
        value: String,
        monospace: Boolean = false,
        isLast: Boolean = false
    ): EditText {
        parent.addView(TextView(this).apply {
            text = label
            setTextColor(UiKit.TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(0, 0, 0, UiKit.dp(this@MainActivity, 5f))
        })
        val et = createStyledEditText(value, hint, numeric = false, monospace = monospace).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiKit.dp(this@MainActivity, if (isLast) 0f else 10f)
            }
        }
        parent.addView(et)
        return et
    }

    private fun createStyledEditText(
        value: String,
        hintText: String,
        numeric: Boolean,
        monospace: Boolean
    ): EditText = EditText(this).apply {
        setText(value)
        hint = hintText
        setTextColor(UiKit.TEXT_PRIMARY)
        setHintTextColor(UiKit.TEXT_MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (numeric) 14f else 12.5f)
        if (monospace) typeface = Typeface.MONOSPACE
        if (numeric) {
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER
        } else {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = true
        }
        val hPad = UiKit.dp(this@MainActivity, 10f)
        val vPad = UiKit.dp(this@MainActivity, 9f)
        setPadding(hPad, vPad, hPad, vPad)
        background = UiKit.roundedBg(this@MainActivity, UiKit.BG_INPUT, 9f, UiKit.BORDER_SUBTLE, 1f)
        setOnFocusChangeListener { v, hasFocus ->
            v.background = UiKit.roundedBg(
                this@MainActivity,
                if (hasFocus) UiKit.BG_INPUT_FOCUS else UiKit.BG_INPUT,
                9f,
                if (hasFocus) UiKit.ACCENT_CYAN else UiKit.BORDER_SUBTLE,
                1f
            )
        }
    }

    override fun onResume() {
        super.onResume()
        Config.load(this)
        if (::etPathToSell.isInitialized) etPathToSell.setText(Config.pathToSell)
        if (::etPathToSpot.isInitialized) etPathToSpot.setText(Config.pathToSpot)
        if (::tvStatusInfo.isInitialized) refreshStatusInfo()
    }

    private fun styleStatusBadge(tv: TextView, label: String, active: Boolean) {
        tv.text = label
        tv.setTextColor(if (active) UiKit.ACCENT_EMERALD else UiKit.ACCENT_CRIMSON)
        tv.background = UiKit.roundedBg(
            this,
            if (active) UiKit.ACCENT_EMERALD_BG else UiKit.ACCENT_CRIMSON_BG,
            6f,
            if (active) UiKit.ACCENT_EMERALD_BORDER else UiKit.ACCENT_CRIMSON_BORDER,
            1f
        )
    }

    private fun refreshStatusInfo() {
        val overlayOk = Settings.canDrawOverlays(this)
        val accOk = BotAccessibilityService.instance != null

        val (sw, sh) = Config.getRealScreenSize(this)
        val longSide = maxOf(sw, sh)
        val shortSide = minOf(sw, sh).coerceAtLeast(1)
        val aspect = longSide.toFloat() / shortSide.toFloat()

        tvAspectPill.text = String.format(Locale.US, "%dx%d (%.2f:1)", longSide, shortSide, aspect)
        tvLiveStatus.text = Bot.statusText
        val dotColor = when {
            Bot.running -> UiKit.ACCENT_EMERALD
            Bot.busyMacro -> UiKit.ACCENT_AMBER
            overlayOk && accOk -> UiKit.ACCENT_CYAN
            else -> UiKit.ACCENT_CRIMSON
        }
        statusDotView.background = UiKit.dotDrawable(this, dotColor, 7f)

        styleStatusBadge(tvOverlayChip, if (overlayOk) "OVERLAY: ON" else "OVERLAY: OFF", overlayOk)
        styleStatusBadge(tvAccChip, if (accOk) "ACCESSIBILITY: ON" else "ACCESSIBILITY: OFF", accOk)
        styleStatusBadge(tvOverlayBadge, if (overlayOk) "ON" else "OFF", overlayOk)
        styleStatusBadge(tvAccBadge, if (accOk) "ON" else "OFF", accOk)

        val raw = if (Bot.lastOcrRaw.isBlank()) "(none)" else "\"${Bot.lastOcrRaw}\""
        tvStatusInfo.text = String.format(
            Locale.US,
            "Biome: %s  |  Catches: %d\nLast OCR: %s",
            Bot.currentBiome,
            Bot.totalCatches,
            raw
        )
    }

    private fun saveSettings() {
        Config.reelTapMs = etReelTapMs.text.toString().trim().toLongOrNull()?.coerceIn(24L, 120L) ?: 34L
        Config.autoSell = swAutoSell.isChecked
        Config.sellAfterCatches = etSellAfter.text.toString().trim().toIntOrNull()?.coerceAtLeast(1) ?: 10
        Config.sellAllToggle = swSellAll.isChecked
        Config.sellLoopCount = etSellLoops.text.toString().trim().toIntOrNull()?.coerceIn(1, 60) ?: 6
        Config.vipGamepass = swVip.isChecked
        Config.resetBeforeSell = swResetBeforeSell.isChecked
        Config.resetAfterSell = swResetAfterSell.isChecked
        Config.pathToSell = etPathToSell.text.toString().trim()
        Config.pathToSpot = etPathToSpot.text.toString().trim()
        Config.fishingFailsafeSec = etFishFailsafe.text.toString().trim().toIntOrNull()?.coerceIn(10, 300) ?: 31
        Config.pathingFailsafeSec = etPathFailsafe.text.toString().trim().toIntOrNull()?.coerceIn(20, 600) ?: 61

        Config.webhook = etWebhook.text.toString().trim()
        Config.biomes = etBiomes.text.toString().trim()
        Config.biomeAlert = swAlert.isChecked
        Config.save(this)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                val svcIntent = Intent(this, ProjectionService::class.java)
                    .putExtra("code", resultCode)
                    .putExtra("data", data)
                if (Build.VERSION.SDK_INT >= 26) {
                    startForegroundService(svcIntent)
                } else {
                    startService(svcIntent)
                }
                toast("Started! Tap START on the floating bar.")
                try {
                    finishAndRemoveTask()
                } catch (_: Throwable) {
                    finish()
                }
            } else {
                toast("Screen share cancelled - tap Launch HUD again")
            }
        }
    }
}
