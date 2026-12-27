package com.iqsocial.iq_message.chatheads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.content.ContextCompat
import com.iqsocial.iq_message.MainActivity
import com.iqsocial.iq_message.R
import com.iqsocial.iq_message.data.media.RemoteImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Holds the process up while a head is floating.
 *
 * A window drawn over other apps does not keep a process alive by itself: without a
 * foreground service Android kills the app as empty and the head goes with it. The
 * quiet notification is the price every app with floating heads pays.
 *
 * It draws the bubble ([BubbleOverlay]) and nothing else, hides it while the app
 * or the floating window is in front, and runs only while the switch is on, the
 * overlay permission is granted and at least one head is up - stopping itself the
 * moment any of those stops being true.
 *
 * Nothing here may take the app down. A refused foreground promotion stops the
 * service instead of leaving it running - a service started with
 * `startForegroundService` that never becomes foreground is one Android kills the
 * whole app for, calls included.
 */
class ChatHeadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching = false
    private var overlay: BubbleOverlay? = null

    /** Faces already fetched, by URL. Small: at most [ChatHeadStateManager.MAX_HEADS]. */
    private val faces = mutableMapOf<String, Bitmap>()
    private val fetching = mutableSetOf<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Foreground first, always: the system's clock started when this was asked
        // for, and stopping without promoting is also a crash on some versions.
        if (!promote()) return START_NOT_STICKY

        if (!ChatHeadPrefs.canShow(this)) {
            finish()
            return START_NOT_STICKY
        }

        if (!watching) {
            watching = true
            scope.launch {
                combine(
                    ChatHeadStateManager.heads,
                    AppVisibility.mainInFront,
                    AppVisibility.floatingInFront,
                    InAppScreen.onHome,
                    InAppScreen.openChat
                ) { heads, main, floating, home, chat ->
                    heads to hiddenFor(heads, main, floating, home, chat)
                }.collect { (heads, hidden) ->
                    runCatching { render(heads, hidden) }
                        .onFailure { Log.w(TAG, "Could not draw the bubble", it) }
                }
            }
            // Who is online, asked of the server as the heads' people change, and
            // again now and then while they float.
            scope.launch {
                var asked = emptySet<String>()
                var askedAt = 0L
                ChatHeadStateManager.heads.collect { heads ->
                    val ids = heads.map { it.conversationId }.toSet()
                    val now = System.currentTimeMillis()
                    if (ids != asked || now - askedAt > PRESENCE_ASK_MS) {
                        asked = ids
                        askedAt = now
                        ChatHeadPresence.refresh(this@ChatHeadService, heads)
                    }
                }
            }
            // And the dot kept true: the socket changes presence in the background,
            // and the bubble is a plain view with nothing to tell it, so it looks.
            scope.launch {
                while (true) {
                    delay(PRESENCE_LOOK_MS)
                    val top = ChatHeadStateManager.heads.value.firstOrNull() ?: continue
                    if (ChatHeadPresence.isOnline(top) != shownOnline) {
                        runCatching { render(ChatHeadStateManager.heads.value, hidden = hiddenNow()) }
                    }
                }
            }
            scope.launch {
                while (true) {
                    delay(PRESENCE_ASK_MS)
                    ChatHeadPresence.refresh(this@ChatHeadService, ChatHeadStateManager.heads.value)
                }
            }
            // A new message: what it said, beside the head.
            scope.launch {
                ChatHeadStateManager.lastArrival.collect {
                    runCatching { maybePreview() }
                }
            }
        }
        // Not sticky: brought back by the system with no heads in memory, it would
        // be a notification about nothing.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { overlay?.destroy() }
        overlay = null
        super.onDestroy()
    }

    /**
     * Hidden over the floating window (its own bar shows the heads), and inside the
     * app on the home tab or in the chat the bubble is for. Anywhere else in the
     * app, and over every other app, it shows.
     */
    private fun hiddenFor(
        heads: List<ChatHead>,
        main: Boolean,
        floating: Boolean,
        home: Boolean,
        chat: String?
    ): Boolean {
        if (floating) return true
        if (!main) return false
        return home || (chat != null && chat == heads.firstOrNull()?.conversationId)
    }

    private fun hiddenNow(): Boolean = hiddenFor(
        ChatHeadStateManager.heads.value,
        AppVisibility.mainInFront.value,
        AppVisibility.floatingInFront.value,
        InAppScreen.onHome.value,
        InAppScreen.openChat.value
    )

    private fun render(heads: List<ChatHead>, hidden: Boolean) {
        if (heads.isEmpty() || !ChatHeadPrefs.canShow(this)) {
            finish()
            return
        }
        if (hidden) {
            overlay?.hide()
            return
        }
        val top = heads.first()
        val bubble = overlay ?: BubbleOverlay(
            context = this,
            onTap = { x, y -> openWindow(x, y) },
            onDismiss = { ChatHeadStateManager.clear() }
        ).also { overlay = it }
        val url = top.avatarUrl.orEmpty()
        val online = ChatHeadPresence.isOnline(top)
        shownOnline = online
        bubble.show(
            head = top,
            face = faces[url] ?: fetchFace(url),
            unreadTotal = heads.sumOf { it.unread },
            stacked = heads.size,
            online = online
        )
        // The message that brought the bubble up is shown as soon as it is up.
        maybePreview()
    }

    /** Whether the bubble was last drawn with the online dot. */
    private var shownOnline = false

    /** When the newest message was last shown beside the head, so it shows once. */
    private var previewedAt = 0L

    /**
     * Shows the newest message beside the head: once, only while it is fresh,
     * only while the bubble is on screen and is that conversation's.
     */
    private fun maybePreview() {
        val arrival = ChatHeadStateManager.lastArrival.value ?: return
        if (arrival.at <= previewedAt) return
        if (System.currentTimeMillis() - arrival.at > PREVIEW_FRESH_MS) return
        if (hiddenNow()) return
        val top = ChatHeadStateManager.heads.value.firstOrNull() ?: return
        if (top.conversationId != arrival.conversationId) return
        val bubble = overlay ?: return
        previewedAt = arrival.at
        bubble.preview(arrival.text)
    }

    /**
     * The face from the image cache if it is there, else fetched once and the bubble
     * drawn again when it lands. The initial stands in meanwhile.
     */
    private fun fetchFace(url: String): Bitmap? {
        if (url.isBlank()) return null
        RemoteImage.peek(url)?.let { cached ->
            return runCatching { cached.asAndroidBitmap() }.getOrNull()?.also { faces[url] = it }
        }
        if (!fetching.add(url)) return null
        scope.launch {
            val loaded = runCatching { RemoteImage.load(url)?.asAndroidBitmap() }.getOrNull()
            fetching.remove(url)
            if (loaded != null) {
                faces[url] = loaded
                // Only the faces still floating are kept.
                val wanted = ChatHeadStateManager.heads.value.mapNotNull { it.avatarUrl }.toSet()
                faces.keys.retainAll(wanted)
                render(ChatHeadStateManager.heads.value, hidden = hiddenNow())
            }
        }
        return null
    }

    private fun openWindow(x: Int, y: Int) {
        val top = ChatHeadStateManager.heads.value.firstOrNull() ?: return
        runCatching {
            startActivity(FloatingChatActivity.intentFor(this, top.conversationId, x, y))
        }.onFailure { Log.w(TAG, "Could not open the floating chat", it) }
    }

    private fun promote(): Boolean {
        val failed = runCatching {
            ensureChannel(this)
            // The same call the old heads service made on this device: the type is
            // the manifest's own, which every version from Q accepts as declared.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification())
            }
        }.exceptionOrNull() ?: return true

        Log.e(TAG, "Foreground promotion refused; stopping", failed)
        runCatching { stopSelf() }
        return false
    }

    private fun finish() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        runCatching { stopSelf() }
    }

    private fun notification(): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Chat heads are on")
            .setContentText("Tap to open IQ Message")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openApp())
            .build()

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(
            this,
            OPEN_REQUEST,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    companion object {
        /** How often the server is asked again who is online. */
        private const val PRESENCE_ASK_MS = 60_000L

        /** How often the bubble looks whether its dot is still right. */
        private const val PRESENCE_LOOK_MS = 2_000L


        private const val TAG = "ChatHeadService"

        /** A message older than this is not news any more: no preview for it. */
        private const val PREVIEW_FRESH_MS = 6_000L

        /** Its own channel, so no existing channel is touched. */
        private const val CHANNEL = "chat_heads_running"
        private const val NOTIFICATION_ID = 0x4348 // "CH"
        private const val OPEN_REQUEST = 0x4349

        /**
         * Starts the service if heads may be shown and one is up. Quietly does
         * nothing otherwise, and never throws: a background-start refusal on a
         * newer Android is logged and the head simply lives as long as the app.
         */
        fun start(context: Context) {
            val app = context.applicationContext
            if (!ChatHeadPrefs.canShow(app) || ChatHeadStateManager.isEmpty) return
            runCatching {
                ContextCompat.startForegroundService(app, Intent(app, ChatHeadService::class.java))
            }.onFailure { Log.w(TAG, "Could not start the chat heads service", it) }
        }

        /** Stops it, whether or not it was running. */
        fun stop(context: Context) {
            val app = context.applicationContext
            runCatching { app.stopService(Intent(app, ChatHeadService::class.java)) }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL) != null) return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Chat heads", NotificationManager.IMPORTANCE_MIN)
                    .apply {
                        description = "Shown while a chat head is on screen"
                        setShowBadge(false)
                    }
            )
        }
    }
}
