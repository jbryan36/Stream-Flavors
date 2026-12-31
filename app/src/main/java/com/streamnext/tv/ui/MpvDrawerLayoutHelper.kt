package com.streamnext.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout

class MpvDrawerLayoutHelper(
    private val context: Context,
    val playerContainer: FrameLayout,
    private val drawerContainer: View
) {
    val rootView: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(Color.parseColor("#121316"))
    }

    private val roundedMaskOverlay = RoundedHoleOverlay(context).apply {
        visibility = View.GONE
    }

    init {
        drawerContainer.visibility = View.GONE
        // Añadimos la máscara de esquinas redondeadas encima del video dentro de playerContainer
        playerContainer.addView(
            roundedMaskOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        rootView.addView(
            playerContainer,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        )
        rootView.addView(
            drawerContainer,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.38f)
        )
    }

    fun applyDrawerState(open: Boolean, engine: MpvPlayerEngine?) {
        val lp = playerContainer.layoutParams as LinearLayout.LayoutParams
        if (open) {
            lp.width = 0
            lp.weight = 0.62f
            lp.setMargins(dp(28), dp(104), dp(22), dp(104))
            drawerContainer.visibility = View.VISIBLE
            roundedMaskOverlay.visibility = View.VISIBLE
            roundedMaskOverlay.bringToFront()
            engine?.setDrawerMode(true)
        } else {
            if (drawerContainer.visibility == View.VISIBLE) {
                drawerContainer.visibility = View.GONE
            }
            roundedMaskOverlay.visibility = View.GONE
            lp.width = 0
            lp.weight = 1f
            lp.setMargins(0, 0, 0, 0)
            engine?.setDrawerMode(false)
        }
        playerContainer.layoutParams = lp
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    /**
     * Pinta las 4 esquinas redondeadas del color del fondo (#121316) por encima del SurfaceView,
     * evitando usar clipToOutline en hardware y eliminando cualquier glitch visual en MPV.
     */
    private class RoundedHoleOverlay(context: Context) : View(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#121316")
            style = Paint.Style.FILL
        }
        private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#26FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1.5f, context.resources.displayMetrics)
        }
        private val rect = RectF()
        private val radius = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 22f, context.resources.displayMetrics)

        init {
            setLayerType(LAYER_TYPE_HARDWARE, null)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawRect(rect, bgPaint)
            canvas.drawRoundRect(rect, radius, radius, clearPaint)
            canvas.drawRoundRect(rect, radius, radius, borderPaint)
        }
    }
}
