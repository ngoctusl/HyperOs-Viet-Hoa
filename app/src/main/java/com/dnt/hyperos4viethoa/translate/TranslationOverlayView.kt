package com.dnt.hyperos4viethoa.translate

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import kotlin.math.max
import kotlin.math.min

data class TranslatedPatch(
    val bounds: Rect,
    val translatedText: String
)

class TranslationOverlayView(context: Context) : View(context) {

    private var patches: List<TranslatedPatch> = emptyList()
    private var bgAlpha: Int = 242

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }

    private val rectF = RectF()
    private val cornerRadius = 10f * resources.displayMetrics.density
    private val padH = 6f * resources.displayMetrics.density

    fun updatePatches(newPatches: List<TranslatedPatch>, alpha: Int) {
        this.patches = newPatches
        this.bgAlpha = alpha.coerceIn(190, 255)
        invalidate()
    }

    fun clearPatches() {
        if (patches.isNotEmpty()) {
            patches = emptyList()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (patches.isEmpty()) return

        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        // Match HyperOS 4 Light / Dark settings surface cleanly
        if (isNight) {
            bgPaint.color = Color.argb(bgAlpha, 22, 24, 29)
            borderPaint.color = Color.argb(60, 120, 160, 255)
            textPaint.color = Color.rgb(242, 245, 250)
        } else {
            bgPaint.color = Color.argb(bgAlpha, 248, 249, 252)
            borderPaint.color = Color.argb(55, 30, 90, 210)
            textPaint.color = Color.rgb(20, 24, 31)
        }

        val density = resources.displayMetrics.density
        val minTextPx = 11f * density
        val maxTextPx = 18f * density

        for (patch in patches) {
            val b = patch.bounds
            if (b.width() < 24 || b.height() < 18) continue

            rectF.set(
                (b.left - 3f).coerceAtLeast(0f),
                (b.top - 2f).coerceAtLeast(0f),
                (b.right + 3f).coerceAtMost(width.toFloat()),
                (b.bottom + 2f).coerceAtMost(height.toFloat())
            )

            canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, bgPaint)
            canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, borderPaint)

            // Auto-fit font size to box height & width
            var size = (b.height() * 0.56f).coerceIn(minTextPx, maxTextPx)
            textPaint.textSize = size

            val availW = max(20f, rectF.width() - padH * 2)
            var measuredW = textPaint.measureText(patch.translatedText)
            if (measuredW > availW && size > minTextPx) {
                size = max(minTextPx, size * (availW / measuredW))
                textPaint.textSize = size
                measuredW = textPaint.measureText(patch.translatedText)
            }

            val displayText = if (measuredW > availW) {
                ellipsize(patch.translatedText, availW)
            } else {
                patch.translatedText
            }

            val fm = textPaint.fontMetrics
            val textY = rectF.centerY() - (fm.ascent + fm.descent) / 2f
            val textX = if (b.width() < 220 * density && measuredW < availW * 0.85f) {
                // Keep left-aligned for settings rows, center only for short buttons
                rectF.left + padH
            } else {
                rectF.left + padH
            }

            canvas.drawText(displayText, textX, textY, textPaint)
        }
    }

    private fun ellipsize(text: String, maxWidth: Float): String {
        val ellipsis = "…"
        val ellW = textPaint.measureText(ellipsis)
        if (maxWidth <= ellW) return ellipsis
        var end = text.length
        while (end > 1 && textPaint.measureText(text, 0, end) + ellW > maxWidth) {
            end--
        }
        return text.substring(0, min(end, text.length)) + ellipsis
    }
}
