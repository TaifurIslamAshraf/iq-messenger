package com.iqsocial.iq_message.chatheads

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.os.Build
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.iqsocial.iq_message.R
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Layer A: the floating bubble and the X it is dropped on. Nothing else.
 *
 * Plain views in [WindowManager] windows. No chat is ever drawn here - a tap opens
 * [FloatingChatActivity], a real activity with a keyboard, a lifecycle and the
 * app's own screens in it.
 *
 * Every call must be on the main thread; [ChatHeadService] collects on it.
 */
internal class BubbleOverlay(
    private val context: Context,
    /** Tapped; given the centre of the bubble on screen, for the window to fly from. */
    private val onTap: (Int, Int) -> Unit,
    private val onDismiss: () -> Unit
) {

    private val manager = context.getSystemService(WindowManager::class.java)
    private val bubble = BubbleView(context)
    private val target = DismissTargetView(context)

    private val bubbleSize = context.dp(BUBBLE_DP + BADGE_ROOM_DP * 2)
    private val targetSize = context.dp(TARGET_DP)
    private val targetLift = context.dp(TARGET_LIFT_DP)
    private val magnet = context.dp(MAGNET_DP)

    private val bubbleParams = WindowManager.LayoutParams(
        bubbleSize,
        bubbleSize,
        overlayType(),
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = lastX ?: 0
        y = lastY ?: context.dp(START_Y_DP)
    }

    private val targetParams = WindowManager.LayoutParams(
        targetSize,
        targetSize,
        overlayType(),
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        y = targetLift
    }

    private var bubbleAdded = false
    private var targetAdded = false
    private var snap: ValueAnimator? = null

    /** What the newest message said, beside the head, for a few seconds. */
    private val preview = TextView(context).apply {
        setTextColor(0xFF121214.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = context.dp(PREVIEW_MAX_DP)
        // The bubble's shadow is drawn only in software.
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    }
    private val previewParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        overlayType(),
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            // A message's own words, over any app: kept out of screenshots and
            // recordings, since it shows whoever sent it without asking them.
            WindowManager.LayoutParams.FLAG_SECURE,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }
    private var previewAdded = false
    private val hidePreviewLater = Runnable { hidePreview() }

    init {
        bubble.setOnTouchListener(Dragger())
        // The head sits against the screen's edge, which is exactly where gesture
        // navigation listens for "back". A drag that started there was taken by the
        // system part-way - the head got a cancel and snapped back to the edge it
        // came from - most of all with a call's picture-in-picture up. Claimed as
        // the head's own, the system leaves the drag alone.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            bubble.systemGestureExclusionRects = listOf(Rect(0, 0, bubbleSize, bubbleSize))
        }
        preview.setOnClickListener {
            hidePreview()
            onTap(bubbleParams.x + bubbleSize / 2, bubbleParams.y + bubbleSize / 2)
        }
    }

    /**
     * The newest message's words in a speech bubble beside the head, its tail
     * pointing at it, on whichever side faces into the screen. Gone after a few
     * seconds, on a tap (which opens the chat) or once the head is moved.
     */
    fun preview(text: String) {
        if (!bubbleAdded || bubble.visibility != View.VISIBLE || text.isBlank()) return
        val onRight = bubbleParams.x + bubbleSize / 2 > screenWidth() / 2
        val tail = context.dp(TailBubble.TAIL_DP)
        val shade = context.dp(TailBubble.SHADE_DP)
        val side = context.dp(14) + shade
        val upDown = context.dp(10) + shade
        preview.text = text
        preview.background = TailBubble(context, tailOnRight = onRight)
        preview.setPadding(
            side + if (onRight) 0 else tail,
            upDown,
            side + if (onRight) tail else 0,
            upDown
        )
        preview.measure(
            View.MeasureSpec.makeMeasureSpec(context.dp(PREVIEW_MAX_DP), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val w = preview.measuredWidth
        val h = preview.measuredHeight
        val room = context.dp(BADGE_ROOM_DP)
        previewParams.width = w
        previewParams.height = h
        previewParams.x = if (onRight) bubbleParams.x + room - w else bubbleParams.x + bubbleSize - room
        previewParams.y = bubbleParams.y + bubbleSize / 2 - h / 2

        previewAdded = if (previewAdded) {
            runCatching { manager.updateViewLayout(preview, previewParams) }.isSuccess
        } else {
            runCatching { manager.addView(preview, previewParams) }
                .onFailure { Log.w(TAG, "Could not show the preview", it) }
                .isSuccess
        }
        if (!previewAdded) return
        // In from the head's side.
        preview.alpha = 0f
        preview.translationX = context.dp(12).toFloat() * if (onRight) 1 else -1
        preview.animate().alpha(1f).translationX(0f).setDuration(180).start()
        preview.removeCallbacks(hidePreviewLater)
        preview.postDelayed(hidePreviewLater, PREVIEW_MS)
    }

    private fun hidePreview() {
        preview.removeCallbacks(hidePreviewLater)
        if (!previewAdded) return
        runCatching { manager.removeViewImmediate(preview) }
        previewAdded = false
    }

    /** What the bubble shows: the newest head, the unread total and the stack size. */
    fun show(head: ChatHead, face: Bitmap?, unreadTotal: Int, stacked: Int, online: Boolean) {
        bubble.bind(head.title, face, unreadTotal, stacked, online)
        if (bubbleAdded) {
            if (bubble.visibility != View.VISIBLE) {
                if (lastX == null) placeAtStart()
                bubble.visibility = View.VISIBLE
            }
            return
        }
        bubbleAdded = runCatching { manager.addView(bubble, bubbleParams) }
            .onFailure { Log.w(TAG, "Could not add the bubble", it) }
            .isSuccess
        if (bubbleAdded && lastX == null) placeAtStart()
    }

    /**
     * Where a head first comes up: high on the right edge. Also where the next one
     * comes up after the heads were dropped on the X, rather than down by the X.
     */
    private fun placeAtStart() {
        bubbleParams.x = screenWidth() - bubbleSize
        bubbleParams.y = context.dp(START_Y_DP)
        move()
    }

    /** Dropped on the X: the place it was dragged to is not kept. */
    private fun forgetPlace() {
        lastX = null
        lastY = null
    }

    /** Hidden but kept, so its place on screen is not forgotten. */
    fun hide() {
        snap?.cancel()
        hideTarget()
        hidePreview()
        if (bubbleAdded) bubble.visibility = View.GONE
    }

    fun destroy() {
        snap?.cancel()
        hideTarget()
        hidePreview()
        if (bubbleAdded) runCatching { manager.removeViewImmediate(bubble) }
        bubbleAdded = false
    }

    private fun move() {
        if (!bubbleAdded) return
        runCatching { manager.updateViewLayout(bubble, bubbleParams) }
        lastX = bubbleParams.x
        lastY = bubbleParams.y
    }

    private fun showTarget() {
        if (targetAdded) return
        target.lit = false
        targetAdded = runCatching { manager.addView(target, targetParams) }.isSuccess
    }

    private fun hideTarget() {
        if (!targetAdded) return
        runCatching { manager.removeViewImmediate(target) }
        targetAdded = false
    }

    private fun screenWidth(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            manager.currentWindowMetrics.bounds.width()
        } else {
            context.resources.displayMetrics.widthPixels
        }

    private fun screenHeight(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            manager.currentWindowMetrics.bounds.height()
        } else {
            context.resources.displayMetrics.heightPixels
        }

    /** Off to whichever side is nearer, and inside the screen top to bottom. */
    private fun snapToEdge() {
        val width = screenWidth()
        val toX = if (bubbleParams.x + bubbleSize / 2 < width / 2) 0 else width - bubbleSize
        val toY = bubbleParams.y.coerceIn(0, (screenHeight() - bubbleSize * 2).coerceAtLeast(0))
        val fromX = bubbleParams.x
        val fromY = bubbleParams.y
        snap?.cancel()
        snap = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SNAP_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                bubbleParams.x = (fromX + (toX - fromX) * f).toInt()
                bubbleParams.y = (fromY + (toY - fromY) * f).toInt()
                move()
            }
            start()
        }
    }

    /** Drag, drop on the X, or tap. */
    private inner class Dragger : View.OnTouchListener {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false
        private var overTarget = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snap?.cancel()
                    downX = event.rawX
                    downY = event.rawY
                    startX = bubbleParams.x
                    startY = bubbleParams.y
                    dragging = false
                    overTarget = false
                    bubble.pressed(true)
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && hypot(dx, dy) > slop) {
                        dragging = true
                        hidePreview()
                        showTarget()
                    }
                    if (dragging) follow(view, startX + dx.toInt(), startY + dy.toInt(), event)
                }

                MotionEvent.ACTION_UP -> {
                    bubble.pressed(false)
                    if (!dragging) {
                        view.performClick()
                        hidePreview()
                        val at = IntArray(2)
                        bubble.getLocationOnScreen(at)
                        onTap(at[0] + bubbleSize / 2, at[1] + bubbleSize / 2)
                        return true
                    }
                    hideTarget()
                    if (overTarget) {
                        forgetPlace()
                        onDismiss()
                    } else {
                        snapToEdge()
                    }
                }

                MotionEvent.ACTION_CANCEL -> {
                    // Somebody else took the touch: worth knowing if it ever happens again.
                    if (dragging) Log.d(TAG, "Drag cancelled by the system at ${bubbleParams.x},${bubbleParams.y}")
                    bubble.pressed(false)
                    hideTarget()
                    if (dragging) snapToEdge()
                }
            }
            return true
        }

        /** Follows the finger, or sticks to the X while the finger is near it. */
        private fun follow(view: View, x: Int, y: Int, event: MotionEvent) {
            val near = targetAdded && target.isAttachedToWindow && run {
                val at = IntArray(2)
                target.getLocationOnScreen(at)
                val cx = at[0] + targetSize / 2f
                val cy = at[1] + targetSize / 2f
                hypot(event.rawX - cx, event.rawY - cy) < magnet
            }
            if (near != overTarget) {
                overTarget = near
                target.lit = near
                if (near) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            }
            if (near) {
                // Centred on the X: where the bubble sits now on screen, against
                // where the window says it is, gives the offset between the two.
                val me = IntArray(2)
                bubble.getLocationOnScreen(me)
                val offsetX = me[0] - bubbleParams.x
                val offsetY = me[1] - bubbleParams.y
                val at = IntArray(2)
                target.getLocationOnScreen(at)
                val goX = at[0] + (targetSize - bubbleSize) / 2 - offsetX
                val goY = at[1] + (targetSize - bubbleSize) / 2 - offsetY
                if (abs(goX - bubbleParams.x) > 1 || abs(goY - bubbleParams.y) > 1) {
                    bubbleParams.x = goX
                    bubbleParams.y = goY
                    move()
                }
            } else {
                bubbleParams.x = x
                bubbleParams.y = y
                move()
            }
        }
    }

    /** The head itself: a face (or initial), a badge, and a second edge when stacked. */
    private class BubbleView(context: Context) : View(context) {
        private val room = context.dp(BADGE_ROOM_DP).toFloat()
        private val radius = context.dp(BUBBLE_DP) / 2f
        private val accent = ContextCompat.getColor(context, R.color.notification_accent)

        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            setShadowLayer(context.dp(4).toFloat(), 0f, context.dp(1).toFloat(), 0x55000000)
        }
        private val behind = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE4E6EB.toInt() }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val face = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val letters = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = radius * 0.8f
            isFakeBoldText = true
        }
        private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
        private val onlineDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ONLINE_GREEN }
        private val badgeEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val counter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = context.dp(11).toFloat()
            isFakeBoldText = true
        }

        private var name = ""
        private var bitmap: Bitmap? = null
        private var unread = 0
        private var stacked = 1
        private var online = false
        private var down = false

        init {
            // The shadow layer is drawn only in software.
            setLayerType(LAYER_TYPE_SOFTWARE, null)
            contentDescription = "Chat head"
        }

        fun bind(name: String, bitmap: Bitmap?, unread: Int, stacked: Int, online: Boolean) {
            this.name = name
            this.unread = unread
            this.stacked = stacked
            this.online = online
            if (this.bitmap !== bitmap) {
                this.bitmap = bitmap
                face.shader = bitmap?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            }
            fill.color = colourFor(name)
            contentDescription = if (unread > 0) "$name, $unread unread" else name
            invalidate()
        }

        fun pressed(now: Boolean) {
            if (down == now) return
            down = now
            animate().scaleX(if (now) 0.92f else 1f).scaleY(if (now) 0.92f else 1f)
                .setDuration(90).start()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = room + radius
            val cy = room + radius
            if (stacked > 1) canvas.drawCircle(cx, cy + context.dp(4), radius, behind)
            canvas.drawCircle(cx, cy, radius, shadow)

            val shader = face.shader
            val picture = bitmap
            if (shader != null && picture != null) {
                val scale = (radius * 2) / minOf(picture.width, picture.height)
                val matrix = Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(
                        cx - picture.width * scale / 2f,
                        cy - picture.height * scale / 2f
                    )
                }
                shader.setLocalMatrix(matrix)
                canvas.drawCircle(cx, cy, radius - 1f, face)
            } else {
                canvas.drawCircle(cx, cy, radius - 1f, fill)
                val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
                val baseline = cy - (letters.descent() + letters.ascent()) / 2f
                canvas.drawText(initial, cx, baseline, letters)
            }

            // Online: a green dot on the face's lower right, ringed in white, as in
            // the chat list.
            if (online) {
                val dot = context.dp(8).toFloat()
                val at = radius * 0.7071f
                canvas.drawCircle(cx + at, cy + at, dot + context.dp(2), badgeEdge)
                canvas.drawCircle(cx + at, cy + at, dot, onlineDot)
            }

            if (unread > 0) {
                val text = if (unread > 99) "99+" else unread.toString()
                val r = context.dp(10).toFloat()
                val w = maxOf(r * 2, counter.measureText(text) + context.dp(10))
                val right = cx + radius + room * 0.6f
                val top = cy - radius - room * 0.4f
                val left = right - w
                val edge = context.dp(2).toFloat()
                canvas.drawRoundRect(left - edge, top - edge, right + edge, top + r * 2 + edge, r + edge, r + edge, badgeEdge)
                canvas.drawRoundRect(left, top, right, top + r * 2, r, r, badge)
                val baseline = top + r - (counter.descent() + counter.ascent()) / 2f
                canvas.drawText(text, (left + right) / 2f, baseline, counter)
            }
        }

        private fun colourFor(name: String): Int {
            val palette = intArrayOf(
                0xFFE53935.toInt(), 0xFF8E24AA.toInt(), 0xFF3949AB.toInt(),
                0xFF039BE5.toInt(), 0xFF00897B.toInt(), 0xFF7CB342.toInt(),
                0xFFF4511E.toInt(), 0xFF6D4C41.toInt()
            )
            return palette[name.hashCode().mod(palette.size)]
        }
    }

    /**
     * White, rounded, softly shadowed, with a small tail at the middle of one side
     * pointing at the head.
     */
    private class TailBubble(context: Context, private val tailOnRight: Boolean) : Drawable() {
        private val tail = context.dp(TAIL_DP).toFloat()
        private val shade = context.dp(SHADE_DP).toFloat()
        private val radius = context.dp(16).toFloat()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            setShadowLayer(shade * 0.9f, 0f, shade * 0.35f, 0x40000000)
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val left = b.left + shade + if (tailOnRight) 0f else tail
            val right = b.right - shade - if (tailOnRight) tail else 0f
            val top = b.top + shade
            val bottom = b.bottom - shade
            val cy = (top + bottom) / 2f
            val shape = Path().apply {
                addRoundRect(left, top, right, bottom, radius, radius, Path.Direction.CW)
            }
            val point = Path().apply {
                if (tailOnRight) {
                    moveTo(right - 1f, cy - tail)
                    lineTo(right + tail, cy)
                    lineTo(right - 1f, cy + tail)
                } else {
                    moveTo(left + 1f, cy - tail)
                    lineTo(left - tail, cy)
                    lineTo(left + 1f, cy + tail)
                }
                close()
            }
            shape.op(point, Path.Op.UNION)
            canvas.drawPath(shape, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        companion object {
            const val TAIL_DP = 8
            const val SHADE_DP = 4
        }
    }

    /** The X at the bottom, up only while the bubble is being dragged. */
    private class DismissTargetView(context: Context) : View(context) {
        private val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99000000.toInt() }
        private val litCircle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6E53935.toInt() }
        private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = context.dp(3).toFloat()
            strokeCap = Paint.Cap.ROUND
        }

        var lit = false
            set(value) {
                if (field == value) return
                field = value
                animate().scaleX(if (value) 1.2f else 1f).scaleY(if (value) 1.2f else 1f)
                    .setDuration(120).start()
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            val c = width / 2f
            val r = c * 0.8f
            canvas.drawCircle(c, c, r, if (lit) litCircle else circle)
            val arm = r * 0.35f
            canvas.drawLine(c - arm, c - arm, c + arm, c + arm, cross)
            canvas.drawLine(c - arm, c + arm, c + arm, c - arm, cross)
        }
    }

    companion object {
        private const val TAG = "ChatHeadBubble"
        private const val BUBBLE_DP = 66
        private const val BADGE_ROOM_DP = 6
        private const val TARGET_DP = 72
        private const val TARGET_LIFT_DP = 56
        private const val MAGNET_DP = 90
        private const val START_Y_DP = 160
        private const val ONLINE_GREEN = 0xFF17C24A.toInt()
        private const val SNAP_MS = 250L
        private const val PREVIEW_MS = 4_000L
        private const val PREVIEW_MAX_DP = 240

        /** Where it was left, kept while the process lives. */
        private var lastX: Int? = null
        private var lastY: Int? = null

        @Suppress("DEPRECATION")
        private fun overlayType(): Int =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_PHONE
            }
    }
}

private fun Context.dp(value: Int): Int = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_DIP,
    value.toFloat(),
    resources.displayMetrics
).toInt()
