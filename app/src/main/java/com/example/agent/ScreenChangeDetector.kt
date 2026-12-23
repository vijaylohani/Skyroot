package com.example.agent

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.get
import androidx.core.graphics.scale
import com.example.model.UiTreeSnapshot
import kotlin.math.abs

/**
 * Freefall-style change-gated frame & UI tree detector:
 * computes a fast 32x32 luminance signature and XML tree hash
 * so redundant cloud calls are skipped when the screen hasn't changed.
 */
class ScreenChangeDetector {
    private var lastTreeHash: Int = 0
    private var lastLumaGrid: IntArray? = null

    fun reset() {
        lastTreeHash = 0
        lastLumaGrid = null
    }

    fun hasUiChanged(snapshot: UiTreeSnapshot, bitmap: Bitmap?): Boolean {
        val treeHash = snapshot.toPromptPayload(maxNodes = 60).hashCode()
        if (snapshot.nodes.isNotEmpty() && treeHash != lastTreeHash) {
            lastTreeHash = treeHash
            if (bitmap != null) {
                lastLumaGrid = computeLumaGrid(bitmap)
            }
            return true
        }

        if (bitmap != null) {
            val newGrid = computeLumaGrid(bitmap)
            val prev = lastLumaGrid
            lastLumaGrid = newGrid
            if (prev == null) return true
            var diffPixels = 0
            for (i in newGrid.indices) {
                if (abs(newGrid[i] - prev[i]) > 14) {
                    diffPixels++
                }
            }
            val pct = diffPixels.toFloat() / newGrid.size.toFloat()
            return pct >= 0.025f
        }

        return snapshot.nodes.isEmpty() || treeHash != lastTreeHash
    }

    private fun computeLumaGrid(bitmap: Bitmap): IntArray {
        val scaled = bitmap.scale(32, 32, false)
        val out = IntArray(32 * 32)
        var idx = 0
        for (y in 0 until 32) {
            for (x in 0 until 32) {
                val px = scaled[x, y]
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                out[idx++] = (r * 3 + g * 6 + b) / 10
            }
        }
        if (scaled !== bitmap) scaled.recycle()
        return out
    }
}
