package com.kuroshield.browser.reader

import android.content.Context
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

/**
 * Smooth pinch-to-zoom & double-tap zoom ImageView for paged manga reading.
 * Properly releases parent ViewPager2 touch interception when zoomed out,
 * and traps horizontal panning when zoomed in.
 */
class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private val matrixValues = FloatArray(9)
    private val imgMatrix = Matrix()

    private var minScale = 1f
    private var maxScale = 4f
    private var currentScale = 1f

    private var baseWidth = 0f
    private var baseHeight = 0f

    private val lastTouch = PointF()
    private var isDragging = false

    var onSingleTapListener: ((xFraction: Float) -> Unit)? = null

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                var factor = detector.scaleFactor
                val orig = currentScale
                currentScale = (currentScale * factor).coerceIn(minScale, maxScale)
                factor = currentScale / orig
                imgMatrix.postScale(factor, factor, detector.focusX, detector.focusY)
                fixTranslation()
                imageMatrix = imgMatrix
                parent?.requestDisallowInterceptTouchEvent(currentScale > 1.02f)
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val frac = if (width > 0) e.x / width.toFloat() else 0.5f
                onSingleTapListener?.invoke(frac)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (currentScale > 1.2f) {
                    resetZoom()
                } else {
                    val target = 2.4f
                    val factor = target / currentScale
                    currentScale = target
                    imgMatrix.postScale(factor, factor, e.x, e.y)
                    fixTranslation()
                    imageMatrix = imgMatrix
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return true
            }
        }
    )

    init {
        scaleType = ScaleType.MATRIX
        imageMatrix = imgMatrix
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        post { fitImage() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitImage()
    }

    fun resetZoom() {
        fitImage()
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    private fun fitImage() {
        val d = drawable ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (vw <= 0f || vh <= 0f || dw <= 0f || dh <= 0f) return

        val scaleX = vw / dw
        val scaleY = vh / dh
        val scale = minOf(scaleX, scaleY)
        imgMatrix.reset()
        imgMatrix.setScale(scale, scale)
        baseWidth = dw * scale
        baseHeight = dh * scale
        val tx = (vw - baseWidth) / 2f
        val ty = (vh - baseHeight) / 2f
        imgMatrix.postTranslate(tx, ty)
        imageMatrix = imgMatrix
        currentScale = 1f
        minScale = 1f
    }

    private fun fixTranslation() {
        imgMatrix.getValues(matrixValues)
        val transX = matrixValues[Matrix.MTRANS_X]
        val transY = matrixValues[Matrix.MTRANS_Y]
        val scaledW = baseWidth * currentScale
        val scaledH = baseHeight * currentScale
        val vw = width.toFloat()
        val vh = height.toFloat()

        val dx = when {
            scaledW <= vw -> (vw - scaledW) / 2f - transX
            transX > 0f -> -transX
            transX < vw - scaledW -> (vw - scaledW) - transX
            else -> 0f
        }
        val dy = when {
            scaledH <= vh -> (vh - scaledH) / 2f - transY
            transY > 0f -> -transY
            transY < vh - scaledH -> (vh - scaledH) - transY
            else -> 0f
        }
        if (dx != 0f || dy != 0f) {
            imgMatrix.postTranslate(dx, dy)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouch.set(event.x, event.y)
                isDragging = true
                if (currentScale > 1.02f) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging && currentScale > 1.02f && !scaleDetector.isInProgress) {
                    val dx = event.x - lastTouch.x
                    val dy = event.y - lastTouch.y
                    imgMatrix.postTranslate(dx, dy)
                    fixTranslation()
                    imageMatrix = imgMatrix
                    lastTouch.set(event.x, event.y)
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                if (currentScale <= 1.02f) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
        }
        return true
    }
}
