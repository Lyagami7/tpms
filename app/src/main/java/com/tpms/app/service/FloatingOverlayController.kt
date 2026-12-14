package com.tpms.app.service

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import com.tpms.app.R
import com.tpms.app.domain.model.OverlayPosition
import com.tpms.app.ui.main.MainActivity
import com.tpms.app.ui.widget.WidgetSnapshot
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FloatingOverlayController @Inject constructor() {

    private var overlayView: View? = null
    private var windowManager: WindowManager? = null
    private var position: OverlayPosition = OverlayPosition.DEFAULT

    /** What [overlayView] shows now: an unchanged snapshot is not bound again. */
    private var boundSnapshot: WidgetSnapshot? = null

    fun canDrawOverlays(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    fun showOrUpdate(context: Context, snapshot: WidgetSnapshot, position: OverlayPosition = this.position) {
        if (!canDrawOverlays(context)) return
        val appContext = context.applicationContext
        val wm = windowManager ?: appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm
        reposition(position)

        // The permission may be revoked between the check and the add: then nothing is shown.
        val view = overlayView ?: (createOverlayView(appContext, wm) ?: return).also {
            overlayView = it
            boundSnapshot = null
            it.setOnClickListener { appContext.startActivity(MainActivity.newIntent(appContext)) }
        }
        if (snapshot == boundSnapshot) return
        bindSnapshot(view, snapshot)
        boundSnapshot = snapshot
    }

    /** Moves the panel to [newPosition] at once if it is shown; remembered for the next show otherwise. */
    fun reposition(newPosition: OverlayPosition) {
        if (newPosition == position) return
        position = newPosition
        val wm = windowManager ?: return
        val view = overlayView ?: return
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        applyPosition(params, newPosition, view.resources.displayMetrics.density)
        runCatching { wm.updateViewLayout(view, params) }
    }

    fun hide(context: Context) {
        val wm = windowManager ?: return
        val view = overlayView ?: return
        runCatching { wm.removeView(view) }
        overlayView = null
        boundSnapshot = null
    }

    private fun createOverlayView(context: Context, wm: WindowManager): View? {
        val view = LayoutInflater.from(context).inflate(R.layout.overlay_tpms, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { applyPosition(this, position, context.resources.displayMetrics.density) }
        return view.takeIf { runCatching { wm.addView(it, params) }.isSuccess }
    }

    private fun applyPosition(params: WindowManager.LayoutParams, position: OverlayPosition, density: Float) {
        val layout = layoutFor(position)
        params.gravity = layout.gravity
        params.x = (layout.marginXDp * density).toInt()
        params.y = (layout.marginYDp * density).toInt()
    }

    private fun bindSnapshot(view: View, snapshot: WidgetSnapshot) {
        view.findViewById<android.widget.TextView>(R.id.overlay_status)?.text = snapshot.connectionStatus
        val labels = listOf(R.id.overlay_fl, R.id.overlay_fr, R.id.overlay_rl, R.id.overlay_rr)
        snapshot.tires.forEachIndexed { index, tire ->
            val id = labels.getOrNull(index) ?: return@forEachIndexed
            view.findViewById<android.widget.TextView>(id)?.text =
                "${tire.label} ${tire.pressureText.substringBefore(' ')}"
        }
    }

    /** Gravity and margins from the screen edges, in dp, of each [OverlayPosition]. */
    internal data class OverlayLayout(val gravity: Int, val marginXDp: Int, val marginYDp: Int)

    companion object {
        private const val EDGE_DP = 12
        private const val TOP_DP = 24

        internal fun layoutFor(position: OverlayPosition): OverlayLayout = when (position) {
            OverlayPosition.TOP_CENTER -> OverlayLayout(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, TOP_DP)
            OverlayPosition.TOP_LEFT -> OverlayLayout(Gravity.TOP or Gravity.START, EDGE_DP, TOP_DP)
            OverlayPosition.TOP_RIGHT -> OverlayLayout(Gravity.TOP or Gravity.END, EDGE_DP, TOP_DP)
            OverlayPosition.BOTTOM_LEFT -> OverlayLayout(Gravity.BOTTOM or Gravity.START, EDGE_DP, EDGE_DP)
            OverlayPosition.BOTTOM_RIGHT -> OverlayLayout(Gravity.BOTTOM or Gravity.END, EDGE_DP, EDGE_DP)
        }
    }
}
