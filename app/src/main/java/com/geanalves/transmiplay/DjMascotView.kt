package com.geanalves.transmiplay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.sin
import kotlin.random.Random

/** O bonequinho do DJ da Festa: robozinho azul com fone de DJ. Mexe a boca quando [talking] está ligado. */
class DjMascotView(ctx: Context) : View(ctx) {
    var talking = false
        set(v) { field = v; invalidate() }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val r = RectF()
    private var open = 0f
    private var target = 0f
    private var lastFlap = 0L
    private val born = SystemClock.uptimeMillis()

    override fun onDraw(c: Canvas) {
        val s = minOf(width, height) / 400f
        if (s <= 0f) return
        val now = SystemClock.uptimeMillis()
        if (talking && now - lastFlap > 85) {
            target = if (Random.nextFloat() < 0.18f) 0f else 0.25f + Random.nextFloat() * 0.75f
            lastFlap = now
        }
        if (!talking) target = 0f
        open += (target - open) * 0.45f
        val bob = (sin((now - born) / 640.0) * 8).toFloat()

        c.save()
        c.translate((width - 400 * s) / 2f, (height - 400 * s) / 2f)
        c.scale(s, s)
        // sombra
        p.shader = null; p.style = Paint.Style.FILL; p.color = Color.argb(30, 15, 23, 42)
        r.set(104f, 354f, 296f, 378f); c.drawOval(r, p)
        c.translate(0f, bob)
        // corpo
        p.shader = LinearGradient(0f, 270f, 0f, 370f, 0xFF06B6D4.toInt(), 0xFF0891B2.toInt(), Shader.TileMode.CLAMP)
        path.reset(); path.moveTo(128f, 300f); path.quadTo(200f, 262f, 272f, 300f); path.lineTo(282f, 350f)
        path.quadTo(200f, 372f, 118f, 350f); path.close(); c.drawPath(path, p)
        p.shader = null; p.color = Color.argb(230, 255, 255, 255)
        r.set(150f, 306f, 250f, 328f); c.drawRoundRect(r, 11f, 11f, p)
        p.color = 0xFF1D4ED8.toInt(); p.textSize = 12f; p.textAlign = Paint.Align.CENTER; p.isFakeBoldText = true
        c.drawText("DJ DA FESTA", 200f, 322f, p)
        // antena
        p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.strokeCap = Paint.Cap.ROUND
        c.drawLine(200f, 64f, 200f, 96f, p)
        p.style = Paint.Style.FILL
        p.color = Color.argb((60 + open * 120).toInt(), 34, 211, 238); c.drawCircle(200f, 58f, 22f + open * 6f, p)
        p.color = 0xFF22D3EE.toInt(); c.drawCircle(200f, 58f, 12f, p)
        // arco do fone
        p.style = Paint.Style.STROKE; p.strokeWidth = 14f; p.color = 0xFF0F172A.toInt()
        path.reset(); path.moveTo(84f, 186f); path.quadTo(84f, 70f, 200f, 70f); path.quadTo(316f, 70f, 316f, 186f); c.drawPath(path, p)
        p.style = Paint.Style.FILL
        // cabeça
        p.shader = LinearGradient(86f, 92f, 314f, 288f, 0xFF3B82F6.toInt(), 0xFF1D4ED8.toInt(), Shader.TileMode.CLAMP)
        r.set(86f, 92f, 314f, 288f); c.drawRoundRect(r, 72f, 72f, p)
        p.shader = null
        // conchas do fone
        p.color = 0xFF0F172A.toInt()
        r.set(58f, 148f, 102f, 232f); c.drawRoundRect(r, 20f, 20f, p)
        r.set(298f, 148f, 342f, 232f); c.drawRoundRect(r, 20f, 20f, p)
        p.color = 0xFF06B6D4.toInt()
        r.set(66f, 160f, 82f, 220f); c.drawRoundRect(r, 8f, 8f, p)
        r.set(318f, 160f, 334f, 220f); c.drawRoundRect(r, 8f, 8f, p)
        // tela do rosto
        p.color = 0xFF0F1B3D.toInt()
        r.set(112f, 130f, 288f, 258f); c.drawRoundRect(r, 52f, 52f, p)
        // olhos (piscam)
        val blink = ((now - born) % 4200) in 3860..4020
        p.color = 0xFF67E8F9.toInt()
        val ey = if (blink) 3f else 18f
        r.set(146f, 180f - ey, 174f, 180f + ey); c.drawOval(r, p)
        r.set(226f, 180f - ey, 254f, 180f + ey); c.drawOval(r, p)
        if (!blink) { p.color = Color.WHITE; c.drawCircle(165f, 173f, 5f, p); c.drawCircle(245f, 173f, 5f, p) }
        // bochechas
        p.color = Color.argb(140, 251, 113, 133)
        r.set(120f, 207f, 144f, 221f); c.drawOval(r, p)
        r.set(256f, 207f, 280f, 221f); c.drawOval(r, p)
        // boca
        path.reset()
        if (open < 0.06f) {
            p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.color = 0xFF67E8F9.toInt()
            path.moveTo(180f, 222f); path.quadTo(200f, 236f, 220f, 222f); c.drawPath(path, p)
        } else {
            val w = 22f - open * 6f; val top = 220f - open * 6f; val bot = 222f + open * 26f
            path.moveTo(200f - w, top); path.quadTo(200f, top - 4f, 200f + w, top)
            path.quadTo(200f + w + 2f, bot - 6f, 200f, bot); path.quadTo(200f - w - 2f, bot - 6f, 200f - w, top); path.close()
            p.style = Paint.Style.FILL; p.color = 0xFF0E7490.toInt(); c.drawPath(path, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.color = 0xFF67E8F9.toInt(); c.drawPath(path, p)
        }
        p.style = Paint.Style.FILL
        c.restore()
        if (isShown) postInvalidateOnAnimation()
    }
}
