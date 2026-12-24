package com.fishbot

import kotlin.math.hypot
import kotlin.math.roundToLong

data class WalkStep(
    val dirName: String,
    val dx: Float,
    val dy: Float,
    val durationMs: Long,
    val isWait: Boolean = false,
    val jumpMs: Long = 0L
) {
    fun toToken(): String = "$dirName:$durationMs"
}

object MacroRunner {

    /**
     * Parses path strings like: "upleft:1500, jump+up:1200, jump+right:700, wait:300"
     * Prefix any direction with "jump+" or "j+" or "jump" to jump while moving!
     */
    fun parsePath(raw: String): List<WalkStep> {
        if (raw.isBlank()) return emptyList()
        val steps = mutableListOf<WalkStep>()
        for (part in raw.split(",", ";", "\n")) {
            val token = part.trim().lowercase()
            if (token.isEmpty()) continue
            val pieces = token.split(":", " ", "=").filter { it.isNotBlank() }
            if (pieces.size < 2) continue
            var dir = pieces[0].replace("_", "").replace("-", "")
            val ms = pieces[1].toLongOrNull()?.coerceIn(50L, 30000L) ?: continue

            var withJump = false
            when {
                dir.startsWith("jump+") -> { withJump = true; dir = dir.removePrefix("jump+") }
                dir.startsWith("j+") -> { withJump = true; dir = dir.removePrefix("j+") }
                dir.startsWith("jump") && dir.length > 4 -> { withJump = true; dir = dir.removePrefix("jump") }
                dir == "jump" || dir == "space" -> {
                    steps.add(WalkStep("jump", 0f, 0f, ms, jumpMs = ms))
                    continue
                }
            }
            val jumpMs = if (withJump) (ms * 0.85f).toLong().coerceAtLeast(100L) else 0L
            val prefix = if (withJump) "jump+" else ""

            val step = when (dir) {
                "up", "w", "u", "n", "forward", "fwd" -> WalkStep("${prefix}up", 0f, -1f, ms, jumpMs = jumpMs)
                "down", "s", "dn", "back", "backward" -> WalkStep("${prefix}down", 0f, 1f, ms, jumpMs = jumpMs)
                "left", "a", "l" -> WalkStep("${prefix}left", -1f, 0f, ms, jumpMs = jumpMs)
                "right", "d", "r" -> WalkStep("${prefix}right", 1f, 0f, ms, jumpMs = jumpMs)
                "upright", "rightup", "wd", "ne", "ur" -> WalkStep("${prefix}upright", 1f, -1f, ms, jumpMs = jumpMs)
                "upleft", "leftup", "wa", "nw", "ul" -> WalkStep("${prefix}upleft", -1f, -1f, ms, jumpMs = jumpMs)
                "downright", "rightdown", "sd", "se", "dr" -> WalkStep("${prefix}downright", 1f, 1f, ms, jumpMs = jumpMs)
                "downleft", "leftdown", "sa", "sw", "dl" -> WalkStep("${prefix}downleft", -1f, 1f, ms, jumpMs = jumpMs)
                "wait", "delay", "pause" -> WalkStep("wait", 0f, 0f, ms, isWait = true)
                else -> null
            }
            if (step != null) steps.add(step)
        }
        return steps
    }

    fun reversePath(steps: List<WalkStep>): List<WalkStep> =
        steps.reversed().map {
            if (it.isWait) it else WalkStep("rev", -it.dx, -it.dy, it.durationMs)
        }

    private fun sleepCheck(ms: Long, checkRunning: Boolean): Boolean {
        var left = ms
        while (left > 0) {
            if (checkRunning && !Bot.running) return false
            val chunk = minOf(left, 100L)
            try { Thread.sleep(chunk) } catch (_: InterruptedException) { return false }
            left -= chunk
        }
        return !checkRunning || Bot.running
    }

    fun executeSingleStep(step: WalkStep, w: Int, h: Int): Boolean {
        if (w < 16 || h < 16) return false
        val acc = BotAccessibilityService.instance ?: return false
        acc.cancelPendingTaps()
        if (step.isWait) {
            try { Thread.sleep(step.durationMs) } catch (_: InterruptedException) { return false }
            return true
        }
        val cx = Config.joyX * w
        val cy = Config.joyY * h
        val radius = Config.joyRadius * minOf(w, h)
        val len = hypot(step.dx.toDouble(), step.dy.toDouble()).toFloat().coerceAtLeast(0.001f)
        val tx = (cx + (step.dx / len) * radius).coerceIn(5f, w - 5f)
        val ty = (cy + (step.dy / len) * radius).coerceIn(5f, h - 5f)
        return acc.joystickHold(
            centerX = cx, centerY = cy, targetX = tx, targetY = ty,
            holdMs = step.durationMs,
            withJump = step.jumpMs > 0L,
            jumpX = Config.jumpX * w, jumpY = Config.jumpY * h,
            jumpHoldMs = step.jumpMs
        )
    }

    fun executeWalk(
        steps: List<WalkStep>,
        w: Int,
        h: Int,
        checkRunning: Boolean
    ): Boolean {
        if (w < 16 || h < 16) return false
        val acc = BotAccessibilityService.instance ?: return false
        acc.cancelPendingTaps()
        val cx = Config.joyX * w
        val cy = Config.joyY * h
        val radius = Config.joyRadius * minOf(w, h)
        val speedMult = if (Config.vipGamepass) Config.VIP_SPEED_MULTIPLIER else 1.0f

        for (step in steps) {
            if (checkRunning && !Bot.running) return false
            if (step.isWait) {
                if (!sleepCheck(step.durationMs, checkRunning)) return false
                continue
            }
            val adjustedMs = (step.durationMs / speedMult).roundToLong().coerceAtLeast(50L)
            val len = hypot(step.dx.toDouble(), step.dy.toDouble()).toFloat().coerceAtLeast(0.001f)
            val tx = (cx + (step.dx / len) * radius).coerceIn(5f, w - 5f)
            val ty = (cy + (step.dy / len) * radius).coerceIn(5f, h - 5f)
            acc.joystickHold(
                centerX = cx, centerY = cy, targetX = tx, targetY = ty,
                holdMs = adjustedMs,
                withJump = step.jumpMs > 0L,
                jumpX = Config.jumpX * w, jumpY = Config.jumpY * h,
                jumpHoldMs = step.jumpMs
            )
            if (!sleepCheck(150L, checkRunning)) return false
        }
        return true
    }

    fun tapStartFish(w: Int, h: Int): Boolean {
        if (w < 16 || h < 16) return false
        val acc = BotAccessibilityService.instance ?: return false
        acc.cancelPendingTaps()
        return acc.tapBlocking(Config.startX * w, Config.startY * h, 100L)
    }

    /**
     * Respawn -> wait 4.5s -> Open Collection -> wait 3.2s to load -> Close [Exit] -> camera reset!
     */
    fun performResetAndCamera(
        w: Int,
        h: Int,
        checkRunning: Boolean,
        onStatus: (String) -> Unit
    ): Boolean {
        if (w < 16 || h < 16) return false
        val acc = BotAccessibilityService.instance ?: return false
        acc.cancelPendingTaps()
        val d = Config.actionDelayMs

        onStatus("Respawning...")
        acc.tapBlocking(Config.menuX * w, Config.menuY * h, 100L)
        if (!sleepCheck(d + 300L, checkRunning)) return false

        acc.tapBlocking(Config.resetBtnX * w, Config.resetBtnY * h, 100L)
        if (!sleepCheck(d, checkRunning)) return false

        acc.tapBlocking(Config.resetConfirmX * w, Config.resetConfirmY * h, 100L)
        onStatus("Waiting for respawn...")
        if (!sleepCheck(Config.respawnDelayMs, checkRunning)) return false

        // Open Collection -> wait 3.2 seconds for Aura Collections to finish loading -> tap [Exit]
        onStatus("Opening Collection (3.2s)...")
        acc.tapBlocking(Config.collectionBtnX * w, Config.collectionBtnY * h, 100L)
        if (!sleepCheck(Config.collectionLoadWaitMs, checkRunning)) return false

        onStatus("Closing Collection...")
        acc.tapBlocking(Config.collectionExitX * w, Config.collectionExitY * h, 100L)
        return sleepCheck(800L, checkRunning)
    }

    /** Fishing Failsafe: close stuck popups/shop and re-tap Fish. */
    fun runFishingFailsafe(w: Int, h: Int, onStatus: (String) -> Unit) {
        if (w < 16 || h < 16) return
        val acc = BotAccessibilityService.instance ?: return
        acc.cancelPendingTaps()
        onStatus("Fishing failsafe...")
        acc.tapBlocking(Config.popupCloseX * w, Config.popupCloseY * h, 100L)
        if (!sleepCheck(350L, checkRunning = true)) return
        acc.tapBlocking(Config.closeShopX * w, Config.closeShopY * h, 100L)
        if (!sleepCheck(350L, checkRunning = true)) return
        tapStartFish(w, h)
        if (Config.webhook.isNotBlank()) {
            sendDiscord(Config.webhook, "FishBot: Fishing failsafe triggered.")
        }
        onStatus("Resumed")
    }

    /**
     * Full Auto-Sell & Return routine.
     * NEVER taps Roll when Captain Flarg's dialog isn't open!
     */
    fun runSellAndReturn(
        w: Int,
        h: Int,
        forceManual: Boolean,
        exitFishingFirst: Boolean = false,
        onStatus: (String) -> Unit
    ) {
        if (w < 16 || h < 16) return
        val acc = BotAccessibilityService.instance
        if (acc == null) {
            onStatus("Accessibility OFF")
            return
        }
        acc.cancelPendingTaps()
        val checkRunning = !forceManual
        val d = Config.actionDelayMs

        try {
            if (exitFishingFirst) {
                onStatus("Exiting fishing...")
                tapStartFish(w, h)
                if (!sleepCheck(d, checkRunning)) return
            }

            // 1. Optional Reset + Collection(3.2s)->Exit before walking to Sell NPC
            if (Config.resetBeforeSell) {
                if (!performResetAndCamera(w, h, checkRunning, onStatus)) return
            }

            // 2. Walk to Captain Flarg using recorded/custom path
            val toSellSteps = parsePath(Config.pathToSell)
            if (toSellSteps.isNotEmpty()) {
                onStatus("Walking to Captain Flarg...")
                if (!executeWalk(toSellSteps, w, h, checkRunning)) return
                if (!sleepCheck(450L, checkRunning)) return
            }

            // 3. Interact with Captain Flarg: Talk (center screen) -> verify blue [Sell Fish] -> sell loop!
            val sold = performCaptainFlargSell(acc, w, h, checkRunning, onStatus)

            // 4. Return to fishing spot
            if (Config.resetAfterSell) {
                if (!performResetAndCamera(w, h, checkRunning, onStatus)) return
            }
            val customBack = parsePath(Config.pathToSpot)
            val backSteps = when {
                customBack.isNotEmpty() -> customBack
                !Config.resetBeforeSell && !Config.resetAfterSell && toSellSteps.isNotEmpty() -> reversePath(toSellSteps)
                else -> emptyList()
            }
            if (backSteps.isNotEmpty()) {
                onStatus("Walking back to fishing spot...")
                if (!executeWalk(backSteps, w, h, checkRunning)) return
            }

            if (!sleepCheck(450L, checkRunning)) return
            onStatus(if (!sold) "NPC Talk not found - check Path" else if (Bot.running) "Ready to fish" else "Sold OK!")
        } catch (_: Exception) {
            onStatus("Sell macro error")
        }
    }

    private fun waitForSellConfirm(wantVisible: Boolean, timeoutMs: Long, checkRunning: Boolean): Boolean {
        var elapsed = 0L
        while (elapsed <= timeoutMs) {
            if (checkRunning && !Bot.running) return false
            if (Bot.sellConfirmVisible == wantVisible) return true
            val step = minOf(60L, timeoutMs - elapsed)
            if (step <= 0L) break
            if (!sleepCheck(step, checkRunning)) return false
            elapsed += step
        }
        return Bot.sellConfirmVisible == wantVisible
    }

    /**
     * Exact Captain Flarg sell sequence:
     * 1) Tap Talk (0.509, 0.479) -> check blue [Sell Fish] dialog (prevents ever clicking Roll!)
     * 2) Tap [Sell Fish] (0.500, 0.873)
     * 3) Up to sellLoopCount safety cap: Select first fish -> Sell All (or Sell) -> poll vision for
     *    Sell Confirm modal (stop cleanly when no fish remain) -> tap green Confirm Sell until closed
     * 4) Tap Shop Close 'X' (0.743, 0.243)
     */
    private fun performCaptainFlargSell(
        acc: BotAccessibilityService,
        w: Int,
        h: Int,
        checkRunning: Boolean,
        onStatus: (String) -> Unit
    ): Boolean {
        val d = Config.actionDelayMs

        // Try tapping Talk at center screen up to 2 times, verifying blue [Sell Fish] dialog actually opened!
        var dialogOpened = false
        for (attempt in 1..2) {
            if (checkRunning && !Bot.running) return false
            onStatus("Tapping Talk ($attempt/2)...")
            acc.tapBlocking(Config.interactX * w, Config.interactY * h, 120L)
            if (!sleepCheck(900L, checkRunning)) return false
            if (Bot.captainDialogVisible) {
                dialogOpened = true
                break
            }
        }

        if (!dialogOpened) {
            // Abort safely instead of tapping (0.500, 0.873) which would click Roll!
            onStatus("No Captain Flarg dialog (avoided Roll)")
            return false
        }

        // Tap blue "[ Sell Fish ]" button
        onStatus("Tapping [Sell Fish]...")
        acc.tapBlocking(Config.sellDialogX * w, Config.sellDialogY * h, 120L)
        if (!sleepCheck(d + 500L, checkRunning)) return false

        // Vision-verified repeat loop up to sellLoopCount max safety cap
        val sellX = if (Config.sellAllToggle) Config.sellBtnX else Config.sellSingleBtnX
        val sellY = if (Config.sellAllToggle) Config.sellBtnY else Config.sellSingleBtnY
        val loops = Config.sellLoopCount.coerceIn(1, 60)

        for (round in 1..loops) {
            if (checkRunning && !Bot.running) return false
            onStatus("Selling ($round/$loops)...")

            // 1) Select first fish in grid
            acc.tapBlocking(Config.firstFishSlotX * w, Config.firstFishSlotY * h, 100L)
            if (!sleepCheck(280L, checkRunning)) return false

            // 2) Tap Sell All (or Sell) and wait for green Sell Confirm dialog (retry Sell All once)
            var confirmSeen = false
            for (sellAttempt in 1..2) {
                if (checkRunning && !Bot.running) return false
                acc.tapBlocking(sellX * w, sellY * h, 100L)
                val pollMs = if (sellAttempt == 1) 900L else 600L
                if (waitForSellConfirm(wantVisible = true, timeoutMs = pollMs, checkRunning = checkRunning)) {
                    confirmSeen = true
                    break
                }
                if (checkRunning && !Bot.running) return false
            }

            if (!confirmSeen) {
                onStatus("No more fish to sell")
                break
            }

            // 3) Tap green Sell confirm button and wait until dialog closes (retry tap once if still visible)
            for (confirmAttempt in 1..2) {
                if (checkRunning && !Bot.running) return false
                acc.tapBlocking(Config.sellConfirmX * w, Config.sellConfirmY * h, 100L)
                if (waitForSellConfirm(wantVisible = false, timeoutMs = 600L, checkRunning = checkRunning)) {
                    break
                }
                if (checkRunning && !Bot.running) return false
            }
            if (!sleepCheck(200L, checkRunning)) return false
        }

        // Close Fishing Shop ('X' top-right)
        onStatus("Closing shop...")
        acc.tapBlocking(Config.closeShopX * w, Config.closeShopY * h, 120L)
        if (!sleepCheck(d, checkRunning)) return false

        val soldCount = Bot.catchCount
        Bot.catchCount = 0
        if (Config.webhook.isNotBlank()) {
            sendDiscord(Config.webhook, "FishBot: Sold fish ($soldCount caught | Total: ${Bot.totalCatches})")
        }
        return true
    }
}
