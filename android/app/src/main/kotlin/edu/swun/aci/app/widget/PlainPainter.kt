package edu.swun.aci.app.widget

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF

/**
 * 纯课表版：youwu `next_class` 的可变尺寸移植。
 *
 * 与签到版的分工：这里**不表达签到**，只回答「现在这节课是什么 / 还剩多久 / 今天还有什么」。
 * 宽高全部来自 launcher 传入的格，`W >= 200dp` 时自动切双栏（与 [WidgetSizing] 同一判定），
 * 没有任何一处写死尺寸。
 */
object PlainPainter {

    private enum class Tone { NEXT, SOON, ACTIVE, DONE, IDLE }

    private data class Style(val s: Int, val soft: Int, val badge: Int, val row: Int, val num: Int)

    private fun styleOf(tone: Tone): Style = when (tone) {
        Tone.NEXT -> Style(Kit.ORANGE, Kit.ORANGE_SOFT, Kit.ORANGE_BADGE, Kit.ORANGE_SOFT, Kit.ORANGE)
        Tone.SOON -> Style(Kit.BLUE, Kit.BLUE_SOFT, Kit.BLUE_BADGE, Kit.BLUE_SOFT, Kit.BLUE_NUM)
        Tone.ACTIVE -> Style(Kit.GREEN, Kit.GREEN_SOFT, Kit.GREEN_BADGE, Kit.GREEN_SOFT, Kit.GREEN)
        Tone.DONE -> Style(Kit.PURPLE, Kit.PURPLE_SOFT, Kit.PURPLE_BADGE, Kit.GREEN_SOFT, Kit.PURPLE)
        Tone.IDLE -> Style(Kit.GRAY, Kit.GRAY_SOFT, Kit.GRAY_BADGE, Kit.GREEN_SOFT, Kit.GRAY)
    }

    private data class State(
        val tone: Tone,
        val label: String,
        val big: String,
        val unit: String,
        val title: String,
        val place: String,
        val sub: String?,
        val cardLabel: String,
        val cardMain: String,
        val cardPost: String,
        val ring: Int,
        val empty: Boolean,
        val celebrate: Boolean,
        val header: String,
        val headerOrange: Boolean,
    )

    fun draw(c: Canvas, density: Float, wDp: Float, hDp: Float, snap: WidgetSnapshot, weather: WidgetWeather.Info?) {
        val d = density
        val rounded = Path().apply {
            addRoundRect(RectF(0f, 0f, wDp * d, hDp * d), 28f * d, 28f * d, Path.Direction.CW)
        }
        c.save()
        c.clipPath(rounded)
        c.drawColor(0xFFFFFFFF.toInt())

        val st = stateOf(snap)
        if (WidgetSizing.isMedium(wDp.toInt())) {
            drawMedium(c, d, wDp, hDp, snap, st, weather)
        } else {
            drawSmall(c, d, wDp, hDp, snap, st, weather)
        }
        c.restore()
    }

    // ── 2×2（自适应填格） ─────────────────────────────────────────────────
    private fun drawSmall(c: Canvas, d: Float, wDp: Float, hDp: Float, snap: WidgetSnapshot, st: State, wx: WidgetWeather.Info?) {
        drawLeft(c, d, 14f * d, 11f * d, wDp * d - 28f * d, hDp * d - 22f * d, st, wx, medium = false)
    }

    // ── 4×2（双栏） ───────────────────────────────────────────────────────
    private fun drawMedium(c: Canvas, d: Float, wDp: Float, hDp: Float, snap: WidgetSnapshot, st: State, wx: WidgetWeather.Info?) {
        val padL = 14f * d
        val padT = 11f * d
        val padB = 11f * d
        val innerW = wDp * d - padL * 2
        val leftW = innerW * 0.42857f
        drawLeft(c, d, padL, padT, leftW, hDp * d - padT - padB, st, wx, medium = true)

        // 空态只留左栏那句原因，右栏不画分隔和「今日课程 / 0 节」。
        if (st.empty) return

        val divX = padL + leftW + 9f * d
        c.drawRect(divX, padT + 3f * d, divX + 1f * d, hDp * d - padB - 3f * d, Kit.fill(Kit.DIVIDER))
        // 右栏
        var x = divX + 1f * d + 9f * d
        val rightW = wDp * d - padL - x
        var y = padT
        val headPaint = Kit.text(11f * d, if (st.headerOrange) Kit.ORANGE else Kit.TEXT2)
        Kit.line(c, st.header, x, y, 16f * d, headPaint)
        val countPaint = Kit.text(9f * d, Kit.TEXT3)
        val count = "${snap.today.size} 节"
        Kit.line(c, count, x + rightW - countPaint.measureText(count), y, 16f * d, countPaint)
        y += 16f * d + 5f * d

        val rowH = 34f * d
        val style = styleOf(st.tone)
        snap.today.take(4).forEachIndexed { i, row ->
            val top = y + (rowH + 5f * d) * i
            val hl = row.state == RowState.CURRENT
            val past = row.state == RowState.PAST
            if (hl) Kit.round(c, x, top, x + rightW, top + rowH, 12f * d, Kit.fill(style.row))

            // 标记槽 16dp
            val mx = x + 8f * d
            val mcy = top + rowH / 2f
            when {
                hl -> {
                    c.drawCircle(mx, mcy, 7f * d, Kit.fill(style.s))
                    Kit.play(c, mx, mcy, 8f * d, 0xFFFFFFFF.toInt())
                }
                past -> {
                    c.drawCircle(mx, mcy, 5.25f * d, Kit.stroke(Kit.CHECK_GRAY, 1.5f * d))
                    Kit.check(c, mx, mcy, 8f * d, Kit.CHECK_GRAY, 1.2f * d)
                }
                else -> Kit.dot(c, mx, mcy, 3.5f * d, Kit.DOTS[i % 4])
            }

            val tPaint = Kit.text(11f * d, if (hl) style.s else Kit.TEXT2, tnum = true)
            val tx = mx + 8f * d + 4f * d
            Kit.line(c, row.start, tx, top, rowH, tPaint)

            val nameMax = x + rightW - 8f * d - (tx + tPaint.measureText(row.start) + 5f * d)
            val namePaint = Kit.text(13f * d, if (hl) style.s else Kit.TEXT, medium = hl)
            val (text, sp) = WidgetText.fit(
                namePaint, row.nameShort ?: row.name, nameMax,
                if (hl) listOf(13f * d, 12f * d) else listOf(13f * d, 12f * d),
            )
            namePaint.textSize = sp
            Kit.line(c, text, tx + tPaint.measureText(row.start) + 5f * d, top, rowH, namePaint)
        }
    }

    // ── 左栏（两种版式共用，字号按 medium 降档） ───────────────────────────
    private fun drawLeft(
        c: Canvas,
        d: Float,
        x0: Float,
        y0: Float,
        contentW: Float,
        contentH: Float,
        st: State,
        wx: WidgetWeather.Info?,
        medium: Boolean,
    ) {
        val style = styleOf(st.tone)
        var y = y0

        // 徽章行（20dp）
        val barH = 20f * d
        val chipPaint = Kit.text(if (medium) 9f * d else 10f * d, style.s)
        val padH = (if (medium) 7f else 8f) * d
        val chipW = chipPaint.measureText(st.label) + padH * 2
        val chipH = 18f * d
        Kit.round(c, x0, y + (barH - chipH) / 2, x0 + chipW, y + (barH + chipH) / 2, 9f * d, Kit.fill(style.badge))
        Kit.line(c, st.label, x0 + padH, y, barH, chipPaint)

        // 天气：拉不到就整块不画
        if (wx != null) {
            val icon = if (medium) 13f else 14f
            val wtPaint = Kit.text((if (medium) 10f else 11f) * d, Kit.TEXT2)
            val text = "${wx.temp}°"
            val tw = wtPaint.measureText(text)
            val ix = x0 + contentW - tw - 3f * d - icon * d
            Kit.weatherIcon(c, ix + icon * d / 2, y + barH / 2, icon * d, Kit.WEATHER)
            Kit.line(c, text, ix + icon * d + 3f * d, y, barH, wtPaint)
        }
        y += barH

        if (st.empty) {
            val availH = y0 + contentH - y
            val title = st.title.ifBlank { st.label }
            val sub = st.sub?.takeIf { it.isNotBlank() } ?: ""
            val titlePaint = Kit.text((if (medium) 13f else 14f) * d, Kit.TEXT, medium = true)
            val subPaint = Kit.text((if (medium) 10f else 12f) * d, Kit.TEXT3)
            val blockH = titlePaint.textSize + if (sub.isEmpty()) 0f else subPaint.textSize + 6f * d
            var ty = y + (availH - blockH) / 2f
            Kit.line(c, title, x0 + (contentW - titlePaint.measureText(title)) / 2f, ty, titlePaint.textSize * 1.3f, titlePaint)
            if (sub.isNotEmpty()) {
                ty += titlePaint.textSize * 1.3f + 4f * d
                Kit.line(c, sub, x0 + (contentW - subPaint.measureText(sub)) / 2f, ty, subPaint.textSize * 1.3f, subPaint)
            }
            return
        }

        // 大数字（倒计时）
        if (st.big.isNotEmpty()) {
            y += (if (medium) 5f else 6f) * d
            val size = when {
                st.big.length <= 2 -> (if (medium) 32f else 36f) * d
                st.big.length == 3 -> (if (medium) 27f else 30f) * d
                else -> (if (medium) 24f else 27f) * d
            }
            val bigPaint = Kit.mono(size, style.num, medium = true)
            val unitPaint = Kit.text(11f * d, Kit.TEXT3)
            val base = y + size * 0.92f + (if (medium) 0f else 2f * d)
            c.drawText(st.big, x0, base, bigPaint)
            val ux = x0 + bigPaint.measureText(st.big) + 4f * d
            c.drawText(st.unit, ux, base - (if (medium) 4f else 3f) * d, unitPaint)
            y = base + 2f * d
        }

        // 课名（测量阶梯）
        val countdown = st.tone == Tone.NEXT || st.tone == Tone.SOON
        val nameAvail = if (medium) contentW * 0.93f else contentW
        y += (if (medium) 5f else 4f) * d
        val namePaint = Kit.text(16f * d, Kit.TEXT, medium = true)
        val sizes = if (countdown) {
            if (medium) listOf(15f, 13f) else listOf(17f, 16f, 15f, 13f)
        } else {
            if (medium) listOf(15f, 14f, 13f) else listOf(16f, 14f, 13f)
        }.map { it * d }
        val (nText, nSp) = WidgetText.fit(namePaint, st.title, nameAvail, sizes)
        namePaint.textSize = nSp
        val nameH = nSp * 1.28f
        Kit.line(c, nText, x0, y, nameH, namePaint)
        y += nameH

        if (st.place.isNotBlank()) {
            y += 2f * d
            val roomPaint = Kit.text(11f * d, Kit.TEXT3)
            Kit.line(c, Kit.ellipsize(st.place, roomPaint, contentW), x0, y, 15f * d, roomPaint)
            y += 15f * d
        }
        if (!st.sub.isNullOrBlank()) {
            y += 2f * d
            val subPaint = Kit.text(12f * d, Kit.TEXT, medium = true)
            Kit.line(c, Kit.ellipsize(st.sub, subPaint, contentW), x0, y, 17f * d, subPaint)
            y += 17f * d
        }

        // 底部胶囊：ACTIVE 才有（源码 hideCard = NEXT / SOON / DONE）
        if (st.tone == Tone.ACTIVE) {
            val cardH = (if (medium) 56f else 50f) * d
            val top = y0 + contentH - cardH
            Kit.round(c, x0, top, x0 + contentW, top + cardH, 20f * d, Kit.fill(style.soft))
            val ringSize = (if (medium) 34f else 40f) * d
            val rx = x0 + contentW - (if (medium) 7f else 8f) * d - ringSize / 2
            Kit.ring(c, rx, top + cardH / 2f, ringSize, st.ring, style.s)
            bookIcon(c, rx, top + cardH / 2f, ringSize * 0.36f, style.s)

            val textX = x0 + 10f * d
            val textW = x0 + contentW - ringSize - 16f * d - textX
            val lbPaint = Kit.text(9f * d, Kit.TEXT3)
            Kit.line(c, st.cardLabel, textX, top + 5f * d, 12f * d, lbPaint)
            val mainPaint = Kit.text((if (medium) 12f else 14f) * d, style.s, medium = true)
            val postPaint = Kit.text(9f * d, Kit.TEXT3)
            val mainY = top + 5f * d + 12f * d + 1f * d
            val mainText = Kit.ellipsize(st.cardMain, mainPaint, textW)
            c.drawText(mainText, textX, mainY + mainPaint.textSize * 0.92f, mainPaint)
            if (st.cardPost.isNotBlank()) {
                val px = textX + mainPaint.measureText(mainText) + 3f * d
                c.drawText(st.cardPost, px, mainY + mainPaint.textSize * 0.92f, postPaint)
            }
        }
    }

    // ── 状态折算 ─────────────────────────────────────────────────────────
    private fun stateOf(snap: WidgetSnapshot): State {
        val st = snap.status
        if (snap.today.isEmpty() || st.isEmpty) {
            return State(
                tone = Tone.IDLE,
                label = st.label.ifBlank { "今天无课" },
                big = "",
                unit = "",
                title = st.title.ifBlank { st.label },
                place = "",
                sub = st.subTitle,
                cardLabel = "",
                cardMain = "",
                cardPost = "",
                ring = 0,
                empty = true,
                celebrate = false,
                header = snap.rightHeader.ifBlank { "今日课程" },
                headerOrange = false,
            )
        }
        val focus = snap.today.getOrNull(SnapshotBuilder.focusIndex(snap)) ?: snap.today.first()
        return when (st.kind) {
            WidgetKind.IN_WINDOW -> State(
                tone = Tone.ACTIVE, label = "正在上课", big = "", unit = "",
                title = st.title.ifBlank { focus.name }, place = st.room.ifBlank { focus.room }, sub = null,
                cardLabel = "还剩", cardMain = st.bigNumber, cardPost = st.unit.ifBlank { "分钟" },
                ring = st.ringProgress, empty = false, celebrate = false,
                header = snap.rightHeader.ifBlank { "今日课程" }, headerOrange = false,
            )

            WidgetKind.BEFORE_WINDOW -> {
                val mins = st.bigNumber.toIntOrNull() ?: 0
                val soon = mins <= 60
                State(
                    tone = if (soon) Tone.SOON else Tone.NEXT,
                    label = if (soon) "即将上课" else "下一节课",
                    big = st.bigNumber, unit = "分钟后",
                    title = st.title.ifBlank { focus.name }, place = st.room.ifBlank { focus.room }, sub = null,
                    cardLabel = "", cardMain = "", cardPost = "", ring = 0,
                    empty = false, celebrate = false,
                    header = snap.rightHeader.ifBlank { "今日课程" }, headerOrange = false,
                )
            }

            WidgetKind.SIGNED -> State(
                tone = Tone.DONE, label = "已下课", big = "", unit = "",
                title = st.title.ifBlank { focus.name }, place = st.room.ifBlank { focus.room }, sub = null,
                cardLabel = "", cardMain = "", cardPost = "", ring = 0,
                empty = false, celebrate = false,
                header = snap.rightHeader.ifBlank { "今日课程" }, headerOrange = false,
            )

            else -> State(
                tone = Tone.NEXT, label = "课程已结束", big = "", unit = "",
                title = "今天课程已结束", place = "", sub = "辛苦啦！",
                cardLabel = "", cardMain = "", cardPost = "", ring = 0,
                empty = false, celebrate = true,
                header = snap.rightHeader.ifBlank { "今日课程" }, headerOrange = true,
            )
        }
    }

    // ── 装饰小图（几何绘制，不用字体图标） ────────────────────────────────
    private fun bookIcon(c: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        val p = Kit.stroke(color, size * 0.1f)
        val half = size / 2
        c.drawLine(cx, cy - half, cx, cy + half, p)
        c.drawRoundRect(RectF(cx - half, cy - half, cx - size * 0.06f, cy + half), size * 0.1f, size * 0.1f, p)
        c.drawRoundRect(RectF(cx + size * 0.06f, cy - half, cx + half, cy + half), size * 0.1f, size * 0.1f, p)
    }
}
