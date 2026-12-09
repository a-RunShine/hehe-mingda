package edu.swun.aci.app.widget

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 签到版：2×2（单栏，focus 块当主角）与 4×2（左状态 + 右今日课程）。
 *
 * 尺寸不写死：`w`/`h` 是 launcher 实际给的格，排版按格弹性分布 ——
 * 只有「字号/内边距/圆角」是设计常量，宽高全部来自入参。
 */
object SignPainter {

    private const val RADIUS = 22f
    private const val GAP = 6f

    fun draw(c: Canvas, density: Float, wDp: Float, hDp: Float, snap: WidgetSnapshot, medium: Boolean) {
        val d = density
        val path = Path().apply {
            addRoundRect(RectF(0f, 0f, wDp * d, hDp * d), RADIUS * d, RADIUS * d, Path.Direction.CW)
        }
        c.save()
        c.clipPath(path)
        c.drawColor(Kit.CARD)

        if (medium) drawMedium(c, d, wDp, hDp, snap) else drawSmall(c, d, wDp, hDp, snap)

        c.restore()
        // 1dp 描边压在边上（内描边，不撑大卡）
        val border = Kit.stroke(Kit.CARD_STROKE, 1f * d)
        c.drawRoundRect(
            RectF(0.5f * d, 0.5f * d, wDp * d - 0.5f * d, hDp * d - 0.5f * d),
            RADIUS * d, RADIUS * d, border,
        )
    }

    // ── 2×2 ──────────────────────────────────────────────────────────────
    private fun drawSmall(c: Canvas, d: Float, wDp: Float, hDp: Float, snap: WidgetSnapshot) {
        val padL = 12f * d
        val padR = 12f * d
        val padT = 11f * d
        val padB = 10f * d
        val contentW = wDp * d - padL - padR
        var y = padT

        y = head(c, d, padL, contentW, y, 16f * d, snap, showCount = false)

        val status = snap.status
        if (snap.today.isEmpty() || status.isEmpty) {
            emptyBlock(c, d, padL, y + GAP * d, contentW, hDp * d - padB - y - GAP * d, status)
            return
        }

        y += GAP * d
        val idx = SnapshotBuilder.focusIndex(snap)
        val focus = snap.today[idx]
        val rest = snap.today.filterIndexed { i, _ -> i != idx }

        val focusH = focusBlock(c, d, padL, y, contentW, focus, medium = false)
        y += focusH + 3f * d

        val avail = hDp * d - padB - y
        if (rest.isEmpty() || avail <= 0f) return
        val rowH = (avail / rest.size).coerceIn(13f * d, 16f * d)
        rest.forEachIndexed { i, row ->
            restRow(c, d, padL, y + rowH * i, contentW, rowH, row, first = i == 0, medium = false)
        }
    }

    // ── 4×2 ──────────────────────────────────────────────────────────────
    private fun drawMedium(c: Canvas, d: Float, wDp: Float, hDp: Float, snap: WidgetSnapshot) {
        val padL = 13f * d
        val padT = 11f * d
        val padB = 11f * d
        val innerW = wDp * d - padL * 2
        val leftW = innerW * 0.43f
        val gapW = 9f * d
        val rightX = padL + leftW + gapW + 1f * d + gapW
        val rightW = wDp * d - padL - rightX
        val status = snap.status

        // 左栏
        var y = padT
        if (snap.today.isEmpty() || status.isEmpty) {
            emptyBlock(c, d, padL, y, leftW, hDp * d - padT - padB, status)
        } else {
            val (bg, strong) = colors(status.tone)
            // 徽章 + 环
            val lh = 30f * d
            val chipH = 18f * d
            val dotR = 2.25f * d
            val chipPaint = Kit.text(9f * d, strong, medium = true)
            val chipW = (chipPaint.measureText(status.label) + (7f + 4f + 4.5f + 7f) * d).coerceAtMost(leftW - lh - 4f * d)
            Kit.round(c, padL, y + (lh - chipH) / 2, padL + chipW, y + (lh + chipH) / 2, chipH / 2, Kit.fill(bg))
            Kit.dot(c, padL + 7f * d + dotR, y + lh / 2, dotR, strong)
            Kit.line(c, status.label, padL + (7f + 4.5f + 4f) * d, y, lh, chipPaint)

            val cx = padL + leftW - lh / 2
            Kit.ring(c, cx, y + lh / 2, lh, status.ringProgress, strong)
            val capPaint = Kit.mono(9f * d, strong, medium = true, spacing = -0.03f)
            val cap = snap.ringCaption
            Kit.line(c, cap, cx - capPaint.measureText(cap) / 2, y, lh, capPaint)
            y += lh + 2f * d

            // 大数字
            val bigH = 38f * d
            val numPaint = Kit.mono(28f * d, strong, medium = true, spacing = -0.05f)
            val prePaint = Kit.text(8.5f * d, Kit.INK4)
            val unitPaint = Kit.text(9f * d, Kit.INK4)
            val base = y + bigH - 2f * d
            var x = padL
            if (!status.prefix.isNullOrBlank()) {
                c.drawText(status.prefix, x, base - 6f * d, prePaint)
                x += prePaint.measureText(status.prefix) + 2f * d
            }
            val num = Kit.ellipsize(status.bigNumber, numPaint, leftW - (x - padL) - 10f * d)
            c.drawText(num, x, base, numPaint)
            x += numPaint.measureText(num) + 2f * d
            if (status.unit.isNotBlank()) c.drawText(status.unit, x, base - 5f * d, unitPaint)
            y += bigH

            // 课名 / 副行
            val namePaint = Kit.text(13f * d, Kit.INK, medium = true, spacing = -0.01f)
            Kit.line(c, Kit.ellipsize(status.title, namePaint, leftW), padL, y, 17f * d, namePaint)
            y += 17f * d
            val metaPaint = Kit.text(9f * d, Kit.INK4)
            val meta = listOf(status.room, status.period).filter { it.isNotBlank() }.joinToString(" · ")
            Kit.line(c, Kit.ellipsize(meta, metaPaint, leftW), padL, y + 2f * d, 12f * d, metaPaint)
        }

        // 空态左栏已经说明原因，不再画分隔和「今日课程 / 0 节」空表头。
        if (snap.today.isEmpty() || status.isEmpty) return

        // 中分隔
        c.drawRect(
            padL + leftW + gapW, padT + 1f * d,
            padL + leftW + gapW + 1f * d, hDp * d - padB - 1f * d, Kit.fill(Kit.ROWLINE),
        )
        var ry = padT
        val hPaint = Kit.text(10.5f * d, Kit.INK2, medium = true)
        val cPaint = Kit.text(9f * d, Kit.INK4)
        Kit.line(c, snap.rightHeader.ifBlank { "今日课程" }, rightX, ry, 15f * d, hPaint)
        val count = "${snap.today.size} 节"
        Kit.line(c, count, rightX + rightW - cPaint.measureText(count), ry, 15f * d, cPaint)
        ry += 15f * d + 4f * d

        val rowH = 22f * d
        snap.today.take(4).forEachIndexed { i, row ->
            val top = ry + (rowH + 2f * d) * i
            val rs = rowScheme(row)
            val hl = rs == Scheme.NOW
            if (hl) {
                Kit.round(c, rightX, top, rightX + rightW, top + rowH, 7f * d, Kit.fill(Kit.LIVE_BG))
            }
            val color = when (rs) {
                Scheme.NOW -> Kit.LIVE
                Scheme.MISS -> Kit.BAD
                else -> Kit.INK
            }
            val glyphColor = when (rs) {
                Scheme.NOW -> Kit.LIVE
                Scheme.MISS -> Kit.BAD
                else -> Kit.INK4
            }
            val gx = rightX + 7f * d
            marker(c, d, gx, top, rowH, rs, glyphColor)

            val tPaint = Kit.mono(10f * d, if (rs == Scheme.NOW) Kit.LIVE else Kit.INK3, rs == Scheme.NOW, -0.03f)
            val tX = rightX + 14f * d + 5f * d
            Kit.line(c, row.start, tX, top, rowH, tPaint)

            val nPaint = Kit.text(10.5f * d, color, hl)
            val nX = tX + tPaint.measureText(row.start) + 5f * d
            Kit.line(
                c, Kit.ellipsize(row.name, nPaint, rightX + rightW - 4f * d - nX),
                nX, top, rowH, nPaint,
            )
        }
    }

    // ── 共用块 ───────────────────────────────────────────────────────────
    private fun head(
        c: Canvas,
        d: Float,
        x: Float,
        contentW: Float,
        y: Float,
        h: Float,
        snap: WidgetSnapshot,
        showCount: Boolean,
    ): Float {
        val hd = Kit.text(10f * d, Kit.INK, medium = true, spacing = -0.01f)
        Kit.line(c, "今日课程", x, y, h, hd)
        val hw = Kit.text(9f * d, Kit.INK4)
        val date = dateLabel(snap.updatedAt)
        Kit.line(c, date, x + hd.measureText("今日课程") + 6f * d, y, h, hw)
        return y + h
    }

    private fun focusBlock(
        c: Canvas,
        d: Float,
        x: Float,
        y: Float,
        contentW: Float,
        row: WidgetCourse,
        medium: Boolean,
    ): Float {
        val scheme = rowScheme(row)
        val (bg, strong) = when (scheme) {
            Scheme.NOW -> Kit.LIVE_BG to Kit.LIVE
            Scheme.DONE -> Kit.OK_BG to Kit.OK
            Scheme.MISS -> Kit.BAD_BG to Kit.BAD
            else -> Kit.TODO_BG to 0xFF5A6472.toInt()
        }
        val padT = 7f * d
        val padB = 6f * d
        val padX = if (medium) 11f * d else 9f * d
        val ftH = 14f * d
        val fnH = if (medium) 16f * d else 15f * d
        val fmH = if (medium) 12f * d else 11f * d
        val total = padT + ftH + 2f * d + fnH + 1f * d + fmH + padB

        Kit.round(c, x, y, x + contentW, y + total, 11f * d, Kit.fill(bg))
        // 左侧竖条（顶/底各缩 6dp）
        Kit.round(
            c, x, y + 6f * d, x + 2.5f * d, y + total - 6f * d, 1.25f * d,
            Kit.fill(if (scheme == Scheme.TODO) Kit.TODO_BAR else strong),
        )

        val tx = x + padX
        var cy = y + padT
        val tagPaint = Kit.text(8.5f * d, strong, medium = true)
        val timePaint = Kit.mono(11f * d, strong, medium = true, spacing = -0.03f)
        val stPaint = Kit.text(8.5f * d, strong, medium = true)
        val tag = when (scheme) {
            Scheme.NOW -> "正在上"
            Scheme.DONE -> "这一节"
            Scheme.MISS -> "漏了这节"
            else -> "下一节"
        }
        val word = when (scheme) {
            Scheme.NOW -> "进行中"
            Scheme.DONE -> "已签"
            Scheme.MISS -> "漏签"
            else -> "待签"
        }
        Kit.line(c, tag, tx, cy, ftH, tagPaint)
        val tx2 = tx + tagPaint.measureText(tag) + 5f * d
        Kit.line(c, row.start, tx2, cy, ftH, timePaint)
        Kit.line(c, word, x + contentW - padX - stPaint.measureText(word), cy, ftH, stPaint)
        cy += ftH + 2f * d

        val fnPaint = Kit.text(if (medium) 13f * d else 11.5f * d, Kit.INK, medium = true, spacing = -0.015f)
        Kit.line(c, Kit.ellipsize(row.name, fnPaint, contentW - padX * 2), tx, cy, fnH, fnPaint)
        cy += fnH + 1f * d

        val fmPaint = Kit.text(if (medium) 9f * d else 8.5f * d, Kit.INK3)
        val fm = listOf(row.room, periodOf(row)).filter { it.isNotBlank() }.joinToString(" · ")
        Kit.line(c, Kit.ellipsize(fm, fmPaint, contentW - padX * 2), tx, cy, fmH, fmPaint)

        return total
    }

    private fun restRow(
        c: Canvas,
        d: Float,
        x: Float,
        y: Float,
        contentW: Float,
        h: Float,
        row: WidgetCourse,
        first: Boolean,
        medium: Boolean,
    ) {
        if (!first) {
            c.drawRect(x + 2f * d, y, x + contentW - 2f * d, y + 1f * d, Kit.fill(Kit.ROWLINE))
        }
        val scheme = rowScheme(row)
        val dtPaint = Kit.mono(9f * d, Kit.INK4, spacing = -0.03f)
        val dnPaint = Kit.text(9.5f * d, if (scheme == Scheme.DONE) Kit.INK3 else Kit.INK2, spacing = -0.01f)
        val dsPaint = Kit.text(8.5f * d, when (scheme) {
            Scheme.DONE -> Kit.OK
            Scheme.MISS -> Kit.BAD
            else -> Kit.INK4
        }, medium)
        val word = when (scheme) {
            Scheme.DONE -> "已签"
            Scheme.MISS -> "漏签"
            else -> "待签"
        }
        val leftPad = x + 2f * d
        Kit.line(c, row.start, leftPad, y, h, dtPaint)
        val dsW = dsPaint.measureText(word)
        val nX = leftPad + dtPaint.measureText(row.start) + 5f * d
        val nMax = x + contentW - 2f * d - dsW - 5f * d - nX
        Kit.line(c, Kit.ellipsize(row.name, dnPaint, nMax), nX, y, h, dnPaint)
        Kit.line(c, word, x + contentW - 2f * d - dsW, y, h, dsPaint)
    }

    private fun emptyBlock(c: Canvas, d: Float, x: Float, y: Float, w: Float, h: Float, status: WidgetStatus) {
        if (h <= 0f) return
        val bPaint = Kit.text(13f * d, Kit.INK, medium = true, spacing = -0.01f)
        val sPaint = Kit.text(9.5f * d, Kit.INK4)
        val title = status.title.ifBlank { "今天没有课" }
        val sub = status.subTitle ?: "好好休息一下吧"
        val baseY = y + h / 2f
        Kit.line(c, title, x + (w - bPaint.measureText(title)) / 2f, baseY - 11f * d, 16f * d, bPaint)
        Kit.line(c, sub, x + (w - sPaint.measureText(sub)) / 2f, baseY + 4f * d, 13f * d, sPaint)
    }

    private fun marker(c: Canvas, d: Float, x: Float, top: Float, h: Float, scheme: Scheme, color: Int) {
        val size = 10f * d
        val cx = x + 7f * d
        val cy = top + h / 2f
        when (scheme) {
            Scheme.NOW -> Kit.play(c, cx, cy, size, color)
            Scheme.DONE -> Kit.check(c, cx, cy, size, color, 1.5f * d)
            Scheme.MISS -> Kit.cross(c, cx, cy, size, color, 1.5f * d)
            else -> Kit.dot(c, cx, cy, 1.46f * d, color)
        }
    }

    // ── 小工具 ───────────────────────────────────────────────────────────
    private enum class Scheme { NOW, DONE, MISS, TODO }

    private fun rowScheme(row: WidgetCourse): Scheme = when {
        row.state == RowState.CURRENT -> Scheme.NOW
        row.state == RowState.PAST && row.signed -> Scheme.DONE
        row.state == RowState.PAST -> Scheme.MISS
        else -> Scheme.TODO
    }

    private fun colors(tone: WidgetTone): Pair<Int, Int> = when (tone) {
        WidgetTone.OK -> Kit.OK_BG to Kit.OK
        WidgetTone.LIVE -> Kit.LIVE_BG to Kit.LIVE
        WidgetTone.WARN -> Kit.WARN_BG to Kit.WARN
        WidgetTone.BAD -> Kit.BAD_BG to Kit.BAD
        WidgetTone.IDLE -> Kit.TODO_BG to Kit.INK3
    }

    private fun periodOf(row: WidgetCourse): String {
        val raw = row.period.trim()
        if (raw.isEmpty()) return ""
        if (raw.contains(" 节")) return raw
        return raw.replace("第", "第 ").replace("节", " 节")
    }

    private fun dateLabel(at: Long): String {
        val date = if (at > 0) {
            Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
        } else {
            LocalDate.now()
        }
        val wd = "周" + "一二三四五六日"[date.dayOfWeek.value - 1]
        return "$wd · ${date.monthValue}/${date.dayOfMonth}"
    }
}
