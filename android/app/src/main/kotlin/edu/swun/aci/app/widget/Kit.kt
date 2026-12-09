package edu.swun.aci.app.widget

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface

/**
 * 绘制底座：色板 + 字体 + 形状工具。
 *
 * 这里只放**与版式无关**的东西：颜色、dp 换算、文字测量/省略、几何标记 path、环形进度。
 * 两种卡（签到版 / 纯课表版）各自在自己的 Painter 里排版，颜色一律取这里的常量，
 * 不在排版代码里写死十六进制 —— 改色只改一处。
 */
object Kit {

    // ── 文字（youwu m3 色板，逐值对齐，不另起一套） ──────────────────────────
    const val TEXT = 0xFF1C1B1F.toInt()
    const val TEXT2 = 0xFF49454F.toInt()
    const val TEXT3 = 0xFF8A8F99.toInt()
    const val TEXT4 = 0xFFA3ABBA.toInt()
    const val WHITE = Color.WHITE

    // ── 面 ────────────────────────────────────────────────────────────────
    const val CARD = 0xFFFDFDFE.toInt()
    const val CARD_STROKE = 0xFFE9EDF3.toInt()
    const val DIVIDER = 0xFFF0F1F4.toInt()
    const val WEATHER = 0xFF55B1F3.toInt()
    const val CHECK_GRAY = 0xFF9AA0A6.toInt()

    // ── 语义色：strong = 主色（数字/标记/进度），soft = 浅底，badge = 徽章底 ──
    const val GREEN = 0xFF2EA049.toInt()
    const val GREEN_BADGE = 0xFFE4F4E7.toInt()
    const val GREEN_SOFT = 0xFFF2FAF3.toInt()

    const val BLUE = 0xFF2E6BE6.toInt()
    const val BLUE_NUM = 0xFF245CC5.toInt()
    const val BLUE_BADGE = 0xFFDEE9FD.toInt()
    const val BLUE_SOFT = 0xFFF2F7FE.toInt()

    const val ORANGE = 0xFFFB8A00.toInt()
    const val ORANGE_BADGE = 0xFFFDEBD4.toInt()
    const val ORANGE_SOFT = 0xFFFFF6EB.toInt()

    const val PURPLE = 0xFF7C6BD6.toInt()
    const val PURPLE_BADGE = 0xFFECE9FB.toInt()
    const val PURPLE_SOFT = 0xFFF6F2FE.toInt()

    const val GRAY = 0xFF8A8F99.toInt()
    const val GRAY_BADGE = 0xFFEFF0F3.toInt()
    const val GRAY_SOFT = 0xFFF6F7F9.toInt()

    // ── 签到版色组（preview :root，逐值对齐） ────────────────────────────────
    const val INK = 0xFF11161D.toInt()
    const val INK2 = 0xFF3D4552.toInt()
    const val INK3 = 0xFF69737F.toInt()
    const val INK4 = 0xFF95A0AD.toInt()
    const val OK = 0xFF0E6B4F.toInt()
    const val OK_BG = 0xFFE7F2EC.toInt()
    const val LIVE = 0xFF1D55BD.toInt()
    const val LIVE_BG = 0xFFEAF0FD.toInt()
    const val WARN = 0xFF8A5B04.toInt()
    const val WARN_BG = 0xFFFCF3E2.toInt()
    const val BAD = 0xFFA13127.toInt()
    const val BAD_BG = 0xFFFBECEA.toInt()
    const val ROWLINE = 0xFFEEF1F5.toInt()
    const val TODO_BG = 0xFFF2F4F8.toInt()
    const val TODO_BAR = 0xFFAAB4C2.toInt()

    /** youwu 四个分类圆点。 */
    val DOTS = intArrayOf(GREEN, 0xFF3B82F6.toInt(), 0xFFFD9713.toInt(), 0xFF7E57C2.toInt())

    private val REG: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val MED: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val MONO: Typeface = Typeface.MONOSPACE

    fun mono(sizeDp: Float, color: Int, medium: Boolean = false, spacing: Float = 0f): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = sizeDp
            this.color = color
            typeface = MONO
            if (medium) isFakeBoldText = true
            fontFeatureSettings = "tnum"
            letterSpacing = spacing
        }

    fun text(
        sizeDp: Float,
        color: Int,
        medium: Boolean = false,
        tnum: Boolean = false,
        spacing: Float = 0f,
    ): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = sizeDp
            this.color = color
            typeface = if (medium) MED else REG
            if (tnum) fontFeatureSettings = "tnum"
            letterSpacing = spacing
        }

    fun fill(color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }

    fun stroke(color: Int, widthDp: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = widthDp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** 在 [top, top+h] 区间里垂直居中的基线。 */
    fun baseline(p: Paint, top: Float, h: Float): Float {
        val fm = p.fontMetrics
        return top + h / 2f - (fm.ascent + fm.descent) / 2f
    }

    /** 按 [h] 为一行的行盒画单行文字，垂直居中。 */
    fun line(c: Canvas, t: String, x: Float, top: Float, h: Float, p: Paint) {
        if (t.isEmpty()) return
        c.drawText(t, x, baseline(p, top, h), p)
    }

    /** 超宽就省略号截断（逐字符退，最坏 O(n²)，但卡上的串都 < 20 字）。 */
    fun ellipsize(t: String, p: Paint, maxWidth: Float): String {
        if (t.isEmpty() || p.measureText(t) <= maxWidth) return t
        val ell = "…"
        var end = t.length
        while (end > 0 && p.measureText(t.substring(0, end) + ell) > maxWidth) end--
        return if (end <= 0) ell else t.substring(0, end) + ell
    }

    fun round(c: Canvas, l: Float, t: Float, r: Float, b: Float, radius: Float, p: Paint) {
        if (r <= l || b <= t) return
        c.drawRoundRect(RectF(l, t, r, b), radius, radius, p)
    }

    // ── 几何标记：12×12 网格，线宽统一 1.5dp 细线（不加粗） ──────────────────

    /** 勾：与预览页同一条 path。 */
    fun check(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, widthDp: Float = 1.5f) {
        val k = size / 12f
        val p = Path().apply {
            moveTo(cx - 6 * k + 2.9f * k, cy - 6 * k + 6.45f * k)
            lineTo(cx - 6 * k + 5.05f * k, cy - 6 * k + 8.55f * k)
            lineTo(cx - 6 * k + 9.2f * k, cy - 6 * k + 3.4f * k)
        }
        c.drawPath(p, stroke(color, widthDp))
    }

    /** 播放三角（实心）。 */
    fun play(c: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        val k = size / 12f
        val p = Path().apply {
            moveTo(cx - 6 * k + 4.6f * k, cy - 6 * k + 3.5f * k)
            lineTo(cx - 6 * k + 9f * k, cy - 6 * k + 6f * k)
            lineTo(cx - 6 * k + 4.6f * k, cy - 6 * k + 8.5f * k)
            close()
        }
        c.drawPath(p, fill(color))
    }

    fun cross(c: Canvas, cx: Float, cy: Float, size: Float, color: Int, widthDp: Float = 1.5f) {
        val k = size / 12f
        val p = Path().apply {
            moveTo(cx - 6 * k + 4 * k, cy - 6 * k + 4 * k)
            lineTo(cx - 6 * k + 8 * k, cy - 6 * k + 8 * k)
            moveTo(cx - 6 * k + 8 * k, cy - 6 * k + 4 * k)
            lineTo(cx - 6 * k + 4 * k, cy - 6 * k + 8 * k)
        }
        c.drawPath(p, stroke(color, widthDp))
    }

    fun dot(c: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        c.drawCircle(cx, cy, r, fill(color))
    }

    /**
     * 环形进度（youwu 原参数）：描边 = size×7/46、起角 165°、扫角 = progress×300°、圆头。
     * progress ≥ 100 时**首尾闭合**：画整圆并去掉圆头，否则圆头会在接缝处叠一个鼓包。
     */
    fun ring(c: Canvas, cx: Float, cy: Float, sizeDp: Float, progress: Int, color: Int) {
        val width = sizeDp * 7f / 46f
        val pad = width / 2f + sizeDp * 0.01f
        val box = RectF(cx - sizeDp / 2f + pad, cy - sizeDp / 2f + pad, cx + sizeDp / 2f - pad, cy + sizeDp / 2f - pad)
        val track = stroke(color, width).apply { alpha = 31 } // 12%
        c.drawOval(box, track)
        val arc = stroke(color, width)
        if (progress >= 100) {
            arc.strokeCap = Paint.Cap.BUTT
            c.drawArc(box, 165f, 359.9f, false, arc)
        } else if (progress > 0) {
            c.drawArc(box, 165f, 300f * (progress / 100f), false, arc)
        }
    }

    /** 天气图标：雨 → 云 → 晴 三档，够用且不用拉一套矢量资源。 */
    fun weatherIcon(c: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        when {
            size <= 0f -> return
            else -> {
                val p = stroke(color, size * 0.11f)
                val r = size * 0.22f
                // 云：三个圆 + 一条底线，纯粹用几何拼，避免字体图标
                c.drawCircle(cx - r * 1.1f, cy - r * 0.2f, r, p)
                c.drawCircle(cx + r * 0.1f, cy - r * 0.6f, r * 1.15f, p)
                c.drawCircle(cx + r * 1.25f, cy - r * 0.1f, r * 0.9f, p)
                val base = cy + r * 0.85f
                c.drawLine(cx - r * 1.9f, base, cx + r * 2.0f, base, p)
            }
        }
    }
}
