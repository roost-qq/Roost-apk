package io.github.roostqq.mobile

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.widget.FrameLayout
import kotlin.math.min

/** Resolution-independent Roost landscape. Copy goes on the left, the perch is anchored at right. */
internal class GroveView @JvmOverloads constructor(context: Context,
    private val night: Boolean = false, private val compact: Boolean = false) : FrameLayout(context) {
    init { setWillNotDraw(false) }
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()
    private val frame = RectF()
    private val trees = listOf(-163f to 19f, -151f to 28f, -15f to 39f, -30f to 27f, -2f to 26f)
    private var scale = 1f
    private var sky: LinearGradient? = null
    private var mist: LinearGradient? = null
    private val bird = context.getDrawable(R.drawable.bird)!!.mutate()
    private fun tone(day: String, dark: String) = Color.parseColor(if (night) dark else day)
    private fun paint(c: Int) {
        brush.style = Paint.Style.FILL
        brush.shader = null
        brush.color = c
    }
    private fun path(canvas: Canvas, color: Int, draw: Path.() -> Unit) {
        paint(color)
        shape.reset()
        shape.draw()
        canvas.drawPath(shape, brush)
    }
    private fun line(canvas: Canvas, color: Int, thickness: Float, draw: Path.() -> Unit) {
        paint(color)
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = thickness
        brush.strokeCap = Paint.Cap.ROUND
        shape.reset()
        shape.draw()
        canvas.drawPath(shape, brush)
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width <= 0 || height <= 0) return
        val h = height.toFloat()
        val w = width.toFloat()
        frame.set(0f, 0f, w, h)
        scale = min(w / 328f, h / (if (compact) 119f else 157f))
        sky = LinearGradient(0f, 0f, w, h, tone("#E8F1DE", "#17352F"),
            tone("#C4E4D9", "#204941"), Shader.TileMode.CLAMP)
        val left = tone("#E6F1E1", "#183A32")
        mist = LinearGradient(-w / scale, 0f, -110f, 0f, intArrayOf(left, left, left and 0xffffff),
            floatArrayOf(0f, .51f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val h = height.toFloat()
        val w = width.toFloat()
        val s = scale
        val radius = 23f * resources.displayMetrics.density
        shape.reset()
        shape.addRoundRect(frame, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(shape)
        paint(Color.WHITE)
        brush.shader = sky
        canvas.drawRect(frame, brush)
        canvas.translate(w, h)
        canvas.scale(s, s)
        val skyTop = if (compact) -91f else -124f
        paint(tone("#59FFF4B6", "#2239D9A6"))
        canvas.drawCircle(-47f, skyTop + 12, 34f, brush)
        paint(tone("#FFFFD273", "#FFF9E6BF"))
        canvas.drawCircle(-47f, skyTop + 12, 24f, brush)
        if (night) {
            paint(0xff24483f.toInt())
            canvas.drawCircle(-37f, skyTop + 4, 21f, brush)
        }
        line(canvas, tone("#85B3A8", "#7CABA0"), 1.6f) {
            moveTo(-144f, skyTop + 3); quadTo(-139f, skyTop + 2, -134f, skyTop + 7)
            quadTo(-131f, skyTop, -125f, skyTop - 1)
            moveTo(-120f, skyTop - 10); quadTo(-116f, skyTop - 10, -113f, skyTop - 7)
            quadTo(-111f, skyTop - 11, -107f, skyTop - 12)
        }

        path(canvas, tone("#AED2BA", "#325D51")) {
            moveTo(-330f, -10f); lineTo(-229f, -33f); lineTo(-206f, -26f)
            lineTo(-143f, -67f); lineTo(-108f, -46f); lineTo(-48f, -79f)
            lineTo(-33f, -72f); lineTo(0f, -87f); lineTo(0f, 0f); lineTo(-330f, 0f)
        }
        path(canvas, tone("#84B49C", "#397562")) {
            moveTo(-344f, -30f); quadTo(-240f, -52f, -178f, -29f)
            cubicTo(-116f, -7f, -94f, -77f, 0f, -57f); lineTo(0f, 0f); lineTo(-344f, 0f)
        }
        for ((x, size) in trees) {
            val base = if (x < -100f) -16f else -33f
            path(canvas, tone("#558B76", "#2B534A")) {
                moveTo(x, base - size)
                lineTo(x - size * .29f, base - size * .33f)
                lineTo(x - size * .17f, base - size * .33f)
                lineTo(x - size * .39f, base)
                lineTo(x + size * .39f, base)
                lineTo(x + size * .17f, base - size * .33f)
                lineTo(x + size * .29f, base - size * .33f)
                close()
            }
        }
        path(canvas, tone("#518D78", "#295447")) {
            moveTo(-355f, -18f); cubicTo(-230f, -50f, -190f, -6f, -105f, -29f)
            quadTo(-50f, -50f, 0f, -42f); lineTo(0f, 3f); lineTo(-355f, 3f)
        }
        path(canvas, tone("#2E6B58", "#193B32")) {
            moveTo(-450f, -8f); cubicTo(-330f, -23f, -260f, 6f, -130f, -12f)
            quadTo(-34f, -33f, 0f, -29f); lineTo(0f, 3f); lineTo(-450f, 3f)
        }
        // A left-to-right mist keeps the type legible even on a narrow phone.
        paint(Color.WHITE)
        brush.shader = mist
        canvas.drawRect(-w / s, -h / s, 0f, 0f, brush)

        val twig = tone("#164636", "#112E27")
        val perch = if (compact) -24f else -34f
        canvas.translate(-83f, perch)
        line(canvas, twig, 3.7f) {
            moveTo(-53f, 8f); cubicTo(-10f, -10f, 40f, 12f, 90f, -9f)
        }
        path(canvas, tone("#24644B", "#83B591")) {
            moveTo(32f, 2f); quadTo(36f, -13f, 51f, -14f); quadTo(47f, -2f, 32f, 2f)
            moveTo(48f, 0f); quadTo(66f, -6f, 74f, 9f); quadTo(55f, 12f, 48f, 0f)
            moveTo(-34f, 2f); quadTo(-46f, -14f, -58f, -9f); quadTo(-48f, 5f, -34f, 2f)
            moveTo(-25f, 2f); quadTo(-33f, 17f, -45f, 17f); quadTo(-39f, 4f, -25f, 2f)
        }
        line(canvas, twig, 2.5f) { moveTo(-12f, -11f); lineTo(-15f, 0f); moveTo(-3f, -11f); lineTo(-1f, 0f) }
        canvas.translate(1f, -7f)
        if (compact) canvas.scale(.84f, .84f)
        // Body and wing use the desktop app's silhouette with a deeper outline at the perch.
        path(canvas, 0xff134a3d.toInt()) {
            moveTo(-28f,-36f); cubicTo(-28f,-69f,7f,-71f,16f,-43f)
            quadTo(22f,-27f,39f,-19f); lineTo(52f,-9f); lineTo(31f,-10f)
            cubicTo(12f,7f,-31f,10f,-28f,-36f)
        }
        bird.setBounds(-46,-76,52,22)
        bird.draw(canvas)
        canvas.restore()
    }
}
