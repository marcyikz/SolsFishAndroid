package com.fishbot

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import kotlin.math.min

/**
 * Preprocesses the biome crop for ML Kit OCR and matches Sol's RNG biome names
 * with typo tolerance for glowing/stylized fonts and word-boundary protection.
 */
object BiomeMatcher {

    private val KNOWN_BIOMES = listOf(
        "normal", "windy", "snowy", "rainy", "sand storm", "sandstorm",
        "hell", "starfall", "corruption", "null", "glitched", "dreamspace",
        "cyberspace", "graveyard", "pumpkin moon", "blazing sun", "aurora", "heaven"
    )

    /** Upscales small crops and boosts contrast to improve OCR accuracy on Roblox text. */
    fun preprocessForOcr(crop: Bitmap): Bitmap {
        val scale = when {
            crop.width < 260 || crop.height < 60 -> 2.5f
            crop.width < 500 -> 1.8f
            else -> 1.0f
        }
        val tw = (crop.width * scale).toInt().coerceIn(32, 1280)
        val th = (crop.height * scale).toInt().coerceIn(32, 640)
        val out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val contrast = 1.45f
        val translate = (-0.5f * contrast + 0.5f) * 255f
        val cm = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.drawBitmap(crop, null, android.graphics.Rect(0, 0, tw, th), paint)
        return out
    }

    fun matchBiome(rawText: String, targetBiomesCsv: String, allowAnyKnown: Boolean = false): String? {
        if (rawText.isBlank()) return null

        val targets = targetBiomesCsv.split(",")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

        val candidates = if (allowAnyKnown) (targets + KNOWN_BIOMES).distinct() else targets
        if (candidates.isEmpty()) return null

        val cleaned = normalizeOcrText(rawText)
        if (cleaned.isBlank()) return null

        val words = cleaned.split(" ").filter { it.isNotBlank() }
        val compact = cleaned.replace(" ", "")

        // 1. Exact word / phrase match first
        for (biome in candidates) {
            val bNorm = normalizeOcrText(biome)
            val bCompact = bNorm.replace(" ", "")
            if (bNorm.contains(" ")) {
                if (cleaned.contains(bNorm) || compact.contains(bCompact)) return biome
            } else {
                if (words.any { it == bNorm }) return biome
                if (bNorm.length >= 6 && compact.contains(bNorm)) return biome
            }
        }

        // 2. Fuzzy match (Levenshtein) for longer biome names (>= 5 chars)
        var bestBiome: String? = null
        var bestDist = Int.MAX_VALUE
        for (biome in candidates) {
            val bNorm = normalizeOcrText(biome).replace(" ", "")
            if (bNorm.length < 5) continue
            val maxDist = if (bNorm.length >= 8) 2 else 1

            val chunks = mutableListOf<String>()
            chunks.addAll(words)
            for (i in 0 until words.size - 1) {
                chunks.add(words[i] + words[i + 1])
            }
            for (chunk in chunks) {
                if (kotlin.math.abs(chunk.length - bNorm.length) > maxDist) continue
                val d = levenshtein(chunk, bNorm)
                if (d <= maxDist && d < bestDist) {
                    bestDist = d
                    bestBiome = biome
                }
            }
        }
        return bestBiome
    }

    private fun normalizeOcrText(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s.lowercase()) {
            val mapped = when (ch) {
                '0' -> 'o'
                '1', '|', '!' -> 'i'
                '5', '$' -> 's'
                '3' -> 'e'
                '4' -> 'a'
                '7' -> 't'
                '8' -> 'b'
                in 'a'..'z' -> ch
                else -> ' '
            }
            sb.append(mapped)
        }
        return sb.toString().trim().replace(Regex("\\s+"), " ")
    }

    private fun levenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[n]
    }
}
