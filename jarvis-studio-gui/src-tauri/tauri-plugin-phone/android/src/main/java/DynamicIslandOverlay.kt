package com.jarvis.phone

import android.animation.LayoutTransition
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Smooth, flicker-free cross-app floating Dynamic Island for ANSH.
 *
 * Updates existing attached TextViews / Drawables IN PLACE instead of removing and
 * re-adding the WindowManager surface on every streaming token, and coalesces rapid
 * transcript bursts at ~100 ms intervals so background voice output stays silky smooth.
 */
internal object DynamicIslandOverlay {
    private const val TAG = "AnshIsland"
    private const val AUTO_HIDE_MS = 5_000L
    private const val UPDATE_THROTTLE_MS = 70L

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var wanted = false
    @Volatile private var isActive = false
    @Volatile private var isExpanded = false
    @Volatile private var status = "idle"
    @Volatile private var title = ""
    @Volatile private var body = ""
    @Volatile private var lastRect: Rect? = null
    @Volatile private var lastRenderMs = 0L

    /** Optional hook invoked when the user taps Stop/Dismiss on the Dynamic Island so active voice stops too. */
    @Volatile var onStopRequested: (() -> Unit)? = null

    private var rootView: View? = null
    private var addedParams: WindowManager.LayoutParams? = null
    private var dragOffsetX: Int = 0
    private var dragOffsetY: Int? = null
    private var dotView: View? = null
    private var compactLabelView: TextView? = null
    private var titleView: TextView? = null
    private var bodyView: TextView? = null
    private var dismissBtnView: TextView? = null
    private var cardBgDrawable: GradientDrawable? = null

    private var addedWm: WindowManager? = null
    private var addedWithA11y = false
    private var addedExpanded = false
    private var appCtx: Context? = null
    private var renderPending = false

    private val autoHideRunnable = Runnable {
        if (!isActive) {
            wanted = false
            isExpanded = false
            status = "idle"
            removeOverlay()
        }
    }

    private val throttledRenderRunnable = Runnable {
        renderPending = false
        val ctx = appCtx ?: return@Runnable
        if (!wanted) {
            removeOverlay()
            return@Runnable
        }
        if (AppFront.inFront) {
            removeOverlay()
            return@Runnable
        }
        lastRenderMs = SystemClock.uptimeMillis()
        renderOrUpdateOverlay(ctx)
    }

    fun update(
        context: Context,
        visible: Boolean,
        active: Boolean,
        expanded: Boolean,
        status: String,
        title: String,
        body: String,
    ) {
        val ctx = context.applicationContext
        val nextWanted = visible || active
        val nextTitle = title.trim().take(200)
        val nextBody = body.trim().take(420)
        val modeChanged = this.wanted != nextWanted ||
            this.isActive != active ||
            this.isExpanded != expanded ||
            this.status != status
        val unchanged = !modeChanged && this.title == nextTitle && this.body == nextBody

        appCtx = ctx
        this.wanted = nextWanted
        this.isActive = active
        this.isExpanded = expanded
        this.status = status
        this.title = nextTitle
        this.body = nextBody

        if (unchanged && (!nextWanted || AppFront.inFront || rootView != null)) {
            return
        }

        main.post {
            main.removeCallbacks(autoHideRunnable)
            if (!this.wanted) {
                main.removeCallbacks(throttledRenderRunnable)
                renderPending = false
                removeOverlay()
                return@post
            }
            if (!this.isActive) {
                main.postDelayed(autoHideRunnable, AUTO_HIDE_MS)
            }
            if (AppFront.inFront) {
                main.removeCallbacks(throttledRenderRunnable)
                renderPending = false
                removeOverlay()
                return@post
            }
            val now = SystemClock.uptimeMillis()
            val elapsed = now - lastRenderMs
            // Instant update on state/expand toggle or attach; coalesce rapid token chunks.
            if (modeChanged || rootView == null || elapsed >= UPDATE_THROTTLE_MS) {
                main.removeCallbacks(throttledRenderRunnable)
                renderPending = false
                lastRenderMs = now
                renderOrUpdateOverlay(ctx)
            } else if (!renderPending) {
                renderPending = true
                main.postDelayed(throttledRenderRunnable, UPDATE_THROTTLE_MS - elapsed)
            }
        }
    }

    fun onFrontChanged(context: Context, inFront: Boolean) {
        appCtx = context.applicationContext
        main.post {
            if (inFront) {
                main.removeCallbacks(throttledRenderRunnable)
                renderPending = false
                removeOverlay()
            } else if (wanted) {
                lastRenderMs = SystemClock.uptimeMillis()
                renderOrUpdateOverlay(context.applicationContext)
            }
        }
    }

    fun onServiceStopped() {
        main.post {
            if (addedWithA11y) {
                removeOverlay()
                val ctx = appCtx
                if (ctx != null && wanted && !AppFront.inFront) {
                    renderOrUpdateOverlay(ctx)
                }
            }
        }
    }

    fun destroy() {
        main.post {
            main.removeCallbacks(autoHideRunnable)
            main.removeCallbacks(throttledRenderRunnable)
            renderPending = false
            wanted = false
            isActive = false
            removeOverlay()
        }
    }

    fun rect(): Rect? = lastRect

    private fun dp(ctx: Context, v: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            v.toFloat(),
            ctx.resources.displayMetrics,
        ).toInt()

    private fun topInsetPx(ctx: Context): Int {
        val id = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        val sb = if (id > 0) ctx.resources.getDimensionPixelSize(id) else dp(ctx, 28)
        return (sb + dp(ctx, 6)).coerceAtLeast(dp(ctx, 14))
    }

    private fun canUseAppOverlay(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(ctx)

    private fun openMainApp(ctx: Context) {
        runCatching {
            val intent = Intent().apply {
                setClassName(ctx.packageName, "com.ansh.ai.NativeMainActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            ctx.startActivity(intent)
        }
    }

    private fun dismissAll(ctx: Context) {
        main.removeCallbacks(autoHideRunnable)
        main.removeCallbacks(throttledRenderRunnable)
        renderPending = false
        wanted = false
        isActive = false
        isExpanded = false
        status = "idle"
        JarvisAccessibilityService.stopTapSeq.incrementAndGet()
        AutonomySupervisorService.cancelActiveTask(ctx)
        onStopRequested?.invoke()
        removeOverlay()
    }

    private fun renderOrUpdateOverlay(ctx: Context) {
        val a11y = JarvisAccessibilityService.instance
        val useA11y = a11y != null
        val hostCtx: Context = when {
            a11y != null -> a11y
            canUseAppOverlay(ctx) -> ctx
            else -> return
        }

        // Fast in-place update path: NEVER remove/re-add the WindowManager surface for text changes!
        if (rootView != null && addedWithA11y == useA11y && addedExpanded == isExpanded) {
            updateViewsInPlace(hostCtx)
            return
        }

        val wm = hostCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val windowType = when {
            useA11y -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        }

        removeOverlay()

        val view = if (isExpanded) buildExpandedCard(hostCtx, ctx) else buildCompactPill(hostCtx, ctx)
        val widthPx = if (isExpanded) {
            (hostCtx.resources.displayMetrics.widthPixels - dp(hostCtx, 24)).coerceAtMost(dp(hostCtx, 396))
        } else {
            WindowManager.LayoutParams.WRAP_CONTENT
        }
        val dm = hostCtx.resources.displayMetrics
        val minY = dp(hostCtx, 12)
        val maxY = (dm.heightPixels - dp(hostCtx, 140)).coerceAtLeast(minY)
        val maxX = (dm.widthPixels / 2 - dp(hostCtx, 48)).coerceAtLeast(0)
        val params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = if (isExpanded) 0 else dragOffsetX.coerceIn(-maxX, maxX)
            y = (dragOffsetY ?: topInsetPx(hostCtx)).coerceIn(minY, maxY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        attachDragBehavior(hostCtx, view, wm, params) {
            if (!isExpanded) {
                isExpanded = true
                renderOrUpdateOverlay(ctx)
            }
        }

        view.alpha = 0f
        view.translationY = -dp(hostCtx, 10).toFloat()
        try {
            wm.addView(view, params)
            rootView = view
            addedWm = wm
            addedParams = params
            addedWithA11y = useA11y
            addedExpanded = isExpanded
            updateViewsInPlace(hostCtx)
            view.animate().alpha(1f).translationY(0f).setDuration(180L).start()
            view.post {
                if (rootView === view && view.width > 0 && view.height > 0) {
                    val loc = IntArray(2).also(view::getLocationOnScreen)
                    lastRect = Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "couldn't show island: ${e.message}")
            removeOverlay()
        }
    }

    private fun updateViewsInPlace(ctx: Context) {
        val amber = Color.parseColor("#F5A623")
        val white = Color.parseColor("#F2F3F5")
        val strokeColor = if (isActive) Color.parseColor("#99F5A623") else Color.parseColor("#2A2E38")
        cardBgDrawable?.setStroke(dp(ctx, 1), strokeColor)
        (dotView?.background as? GradientDrawable)?.setColor(if (isActive) amber else white)

        if (isExpanded) {
            val nextTitle = title.ifBlank { "ANSH" }
            if (titleView?.text?.toString() != nextTitle) {
                titleView?.text = nextTitle
            }
            // Show tail of long streaming text so user always reads the latest spoken words smoothly.
            val displayBody = formatSmoothBody(body.ifEmpty { shortStatus() })
            if (bodyView?.text?.toString() != displayBody) {
                bodyView?.text = displayBody
            }
            val btnLabel = if (isActive) "Stop" else "Dismiss"
            if (dismissBtnView?.text?.toString() != btnLabel) {
                dismissBtnView?.text = btnLabel
            }
        } else {
            val pillText = if (isActive) "ANSH · ${shortStatus()}" else "ANSH"
            if (compactLabelView?.text?.toString() != pillText) {
                compactLabelView?.text = pillText
            }
        }

        rootView?.post {
            val v = rootView ?: return@post
            if (v.width > 0 && v.height > 0) {
                val loc = IntArray(2).also(v::getLocationOnScreen)
                lastRect = Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
            }
        }
    }

    private fun formatSmoothBody(raw: String): String {
        val clean = raw.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= 165) return clean
        val tail = clean.takeLast(160)
        val cut = tail.indexOf(' ')
        return "…" + if (cut in 1..20) tail.substring(cut + 1) else tail
    }

    private fun attachDragBehavior(
        hostCtx: Context,
        view: View,
        wm: WindowManager,
        params: WindowManager.LayoutParams,
        onTap: () -> Unit,
    ) {
        val touchSlop = android.view.ViewConfiguration.get(hostCtx).scaledTouchSlop
        val dm = hostCtx.resources.displayMetrics
        val minY = dp(hostCtx, 12)
        val maxY = (dm.heightPixels - dp(hostCtx, 140)).coerceAtLeast(minY)
        val maxX = (dm.widthPixels / 2 - dp(hostCtx, 48)).coerceAtLeast(0)
        var startRawX = 0f
        var startRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - startRawX).toInt()
                    val dy = (event.rawY - startRawY).toInt()
                    if (!dragging && (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        params.x = if (isExpanded) 0 else (startX + dx).coerceIn(-maxX, maxX)
                        params.y = (startY + dy).coerceIn(minY, maxY)
                        dragOffsetX = params.x
                        dragOffsetY = params.y
                        runCatching { wm.updateViewLayout(view, params) }
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (!dragging) onTap()
                    true
                }
                else -> false
            }
        }
    }

    private fun removeOverlay() {
        val v = rootView ?: return
        val wm = addedWm
        rootView = null
        addedParams = null
        dotView = null
        compactLabelView = null
        titleView = null
        bodyView = null
        dismissBtnView = null
        cardBgDrawable = null
        addedWm = null
        addedWithA11y = false
        lastRect = null
        if (wm != null) {
            runCatching { v.animate().cancel() }
            runCatching { wm.removeView(v) }
        }
    }

    private fun buildCompactPill(hostCtx: Context, appContext: Context): View {
        val amber = Color.parseColor("#F5A623")
        val white = Color.parseColor("#F2F3F5")
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(hostCtx, 999).toFloat()
            setColor(Color.parseColor("#F2101114"))
            setStroke(dp(hostCtx, 1), if (isActive) Color.parseColor("#99F5A623") else Color.parseColor("#2A2E38"))
        }
        cardBgDrawable = bg

        val row = LinearLayout(hostCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(hostCtx, 14), dp(hostCtx, 8), dp(hostCtx, 14), dp(hostCtx, 8))
            elevation = dp(hostCtx, 12).toFloat()
            background = bg
        }
        val dot = View(hostCtx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(hostCtx, 7), dp(hostCtx, 7)).apply {
                marginEnd = dp(hostCtx, 8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (isActive) amber else white)
            }
        }
        dotView = dot

        val label = TextView(hostCtx).apply {
            setTextColor(white)
            textSize = 12f
            letterSpacing = 0.06f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        compactLabelView = label

        row.addView(dot)
        row.addView(label)
        return row
    }

    private fun buildExpandedCard(hostCtx: Context, appContext: Context): View {
        val amber = Color.parseColor("#F5A623")
        val white = Color.parseColor("#F2F3F5")
        val muted = Color.parseColor("#A8ADB8")
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(hostCtx, 26).toFloat()
            setColor(Color.parseColor("#F514161B"))
            setStroke(dp(hostCtx, 1), if (isActive) Color.parseColor("#99F5A623") else Color.parseColor("#2A2E38"))
        }
        cardBgDrawable = bg

        val card = LinearLayout(hostCtx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(hostCtx, 16), dp(hostCtx, 13), dp(hostCtx, 16), dp(hostCtx, 14))
            elevation = dp(hostCtx, 16).toFloat()
            background = bg
        }

        val hdr = LinearLayout(hostCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(hostCtx, 8) }
        }
        val dot = View(hostCtx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(hostCtx, 7), dp(hostCtx, 7)).apply {
                marginEnd = dp(hostCtx, 8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (isActive) amber else white)
            }
        }
        dotView = dot

        val brand = TextView(hostCtx).apply {
            text = "ANSH"
            setTextColor(amber)
            textSize = 11.5f
            letterSpacing = 0.14f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val collapse = TextView(hostCtx).apply {
            text = "⌃"
            setTextColor(white)
            textSize = 15f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(hostCtx, 28), dp(hostCtx, 28))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#14FFFFFF"))
            }
            setOnClickListener {
                isExpanded = false
                renderOrUpdateOverlay(appContext)
            }
        }
        hdr.addView(dot)
        hdr.addView(brand)
        hdr.addView(collapse)
        card.addView(hdr)

        val tView = TextView(hostCtx).apply {
            setTextColor(muted)
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(hostCtx, 4) }
        }
        titleView = tView
        card.addView(tView)

        val bView = TextView(hostCtx).apply {
            setTextColor(white)
            textSize = 14f
            minLines = 2
            maxLines = 3
            setLineSpacing(dp(hostCtx, 2).toFloat(), 1f)
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(hostCtx, 10) }
        }
        bodyView = bView
        card.addView(bView)

        // Sleek Amber activity accent track matching `15 · Dynamic Island · Expanded.png`
        val track = LinearLayout(hostCtx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(hostCtx, 3),
            ).apply { bottomMargin = dp(hostCtx, 12) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(hostCtx, 999).toFloat()
                setColor(Color.parseColor("#292C33"))
            }
        }
        val fill = View(hostCtx).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(hostCtx, 3), if (isActive) 0.55f else 0.15f)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(hostCtx, 999).toFloat()
                setColor(amber)
            }
        }
        track.addView(fill)
        track.addView(View(hostCtx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, if (isActive) 0.45f else 0.85f) })
        card.addView(track)

        val actions = LinearLayout(hostCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val dismissBtn = TextView(hostCtx).apply {
            setTextColor(Color.parseColor("#F2F3F5"))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(hostCtx, 14), dp(hostCtx, 10), dp(hostCtx, 14), dp(hostCtx, 10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(hostCtx, 6)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(hostCtx, 999).toFloat()
                setColor(Color.parseColor("#23262E"))
                setStroke(dp(hostCtx, 1), Color.parseColor("#353841"))
            }
            setOnClickListener { dismissAll(appContext) }
        }
        dismissBtnView = dismissBtn

        val openBtn = TextView(hostCtx).apply {
            text = "Open ANSH"
            setTextColor(amber)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(hostCtx, 14), dp(hostCtx, 10), dp(hostCtx, 14), dp(hostCtx, 10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(hostCtx, 6)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(hostCtx, 999).toFloat()
                setColor(Color.parseColor("#3A2B11"))
                setStroke(dp(hostCtx, 1), Color.parseColor("#6B4C16"))
            }
            setOnClickListener {
                openMainApp(appContext)
                removeOverlay()
            }
        }
        actions.addView(dismissBtn)
        actions.addView(openBtn)
        card.addView(actions)

        return card
    }

    private fun shortStatus(): String = when (status) {
        "connecting", "reconnecting", "interrupted", "listening" -> "Listening…"
        "error" -> "Voice error"
        "thinking", "processing" -> "Thinking…"
        "working" -> "Working…"
        "speaking" -> "Speaking…"
        else -> "Ready"
    }
}
