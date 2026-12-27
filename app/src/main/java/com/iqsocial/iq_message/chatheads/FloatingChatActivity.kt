package com.iqsocial.iq_message.chatheads

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iqsocial.iq_message.IqApp
import com.iqsocial.iq_message.MainActivity
import com.iqsocial.iq_message.R
import com.iqsocial.iq_message.data.AppStart
import com.iqsocial.iq_message.data.call.CallCenter
import com.iqsocial.iq_message.data.chat.ChatRepository
import com.iqsocial.iq_message.data.chat.KnownPeople
import com.iqsocial.iq_message.data.media.RemoteImage
import com.iqsocial.iq_message.data.remote.CallType
import com.iqsocial.iq_message.ui.screens.ChatScreen
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.IQMessageTheme
import com.iqsocial.iq_message.ui.theme.OnlineGreen
import com.iqsocial.iq_message.ui.theme.Paper

/**
 * Layer B: the chat a head opens, as a real activity over whatever app is in front.
 *
 * Translucent and dimmed, in its own task (`taskAffinity` of its own, kept out of
 * recents), so opening it never brings the main app forward and leaving it never
 * leaves a second copy of the app behind. Being an activity is the point: the
 * keyboard, the photo picker and the lifecycle all work as they do in the app,
 * which a window drawn by a service can never promise.
 *
 * It hosts the app's own [ChatScreen] and the whole app ([IqApp]) unchanged, under a bar of
 * the heads that are up. Tapping the dim, the active head or back closes it, and
 * the bubble comes back.
 */
class FloatingChatActivity : ComponentActivity() {

    /** The chat on show, or null for the list of chats. */
    private var openId by mutableStateOf<String?>(null)

    /** Whether the chat on show was picked from the list, so back returns there. */
    private var fromList by mutableStateOf(false)

    /** Where on screen the bubble was tapped: the open head flies from there. */
    private var flyFrom by mutableStateOf<Offset?>(null)

    /** Counts each opening from the bubble, so a window already up plays it again. */
    private var openings by mutableIntStateOf(0)

    /**
     * The chat open inside the app in the panel (the app's icon, then a chat). It
     * gets a head in the bar like any other - without one, the bar showed nothing
     * for the conversation on screen.
     */
    private var innerChat by mutableStateOf<String?>(null)

    /** Counts the app's icon asking the app in the panel for its chat list. */
    private var homeAsked by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        noWindowAnimation()

        // The socket, the profile and the settings: what the app sets up on its way
        // in, which this window never walks past.
        AppStart.ensure(applicationContext)

        openId = conversationOf(intent)
        flyFrom = flyFromOf(intent)

        setContent {
            IQMessageTheme {
                FloatingChat(
                    openId = openId,
                    fromList = fromList,
                    flyFrom = flyFrom,
                    openings = openings,
                    innerChat = innerChat,
                    homeAsked = homeAsked,
                    onChatShown = { showInner(it) },
                    onAskHome = { homeAsked++ },
                    onOpen = { id, picked -> open(id, picked) },
                    onClose = { finish() },
                    onCall = { peer, type -> handOverForCall(peer, type) },
                    onOpenApp = { openApp() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        conversationOf(intent)?.let { open(it, picked = false) }
        flyFromOf(intent)?.let {
            flyFrom = it
            openings++
        }
    }

    override fun onStart() {
        super.onStart()
        ChatHeadStateManager.setActive(openId ?: innerChat)
    }

    override fun onStop() {
        super.onStop()
        ChatHeadStateManager.setActive(null)
    }

    private fun open(conversationId: String?, picked: Boolean) {
        if (conversationId != null && picked) ensureHead(conversationId)
        fromList = conversationId != null && picked
        openId = conversationId
        ChatHeadStateManager.setActive(conversationId)
    }

    /** The app in the panel opened a chat, or left one. */
    private fun showInner(conversationId: String?) {
        if (conversationId == innerChat) return
        innerChat = conversationId
        if (conversationId != null) ensureHead(conversationId)
        ChatHeadStateManager.setActive(openId ?: conversationId)
    }

    private fun ensureHead(conversationId: String) {
        val conversation = ChatRepository.conversations.firstOrNull { it.id == conversationId }
        // A chat reached from search or People may not be in the list yet.
        val peer = conversation?.peer ?: KnownPeople.of(conversationId)
        ChatHeadStateManager.ensure(
            conversationId = conversationId,
            title = peer?.fullname?.takeIf { it.isNotBlank() } ?: "Chat",
            avatarUrl = peer?.profilePicture?.takeIf { it.isNotBlank() }
        )
    }

    /**
     * A call wants the whole screen: it is started the way the app starts one and
     * the app is brought forward, whose own effect opens the call screen.
     */
    private fun handOverForCall(peerId: String, type: CallType) {
        runCatching { CallCenter.start(applicationContext, peerId, type) }
        openApp()
    }

    private fun openApp() {
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
            )
        }
        finish()
    }

    override fun finish() {
        super.finish()
        noWindowAnimation()
    }

    /**
     * The panel grows out of its head and shrinks back into it by itself, so the
     * system's own slide or fade on top of that would be a second animation.
     */
    @Suppress("DEPRECATION")
    private fun noWindowAnimation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            overridePendingTransition(0, 0)
        }
    }

    private fun conversationOf(intent: Intent?): String? =
        intent?.getStringExtra(EXTRA_CONVERSATION)?.takeIf { it.isNotBlank() }

    private fun flyFromOf(intent: Intent?): Offset? {
        val x = intent?.getIntExtra(EXTRA_FROM_X, -1) ?: -1
        val y = intent?.getIntExtra(EXTRA_FROM_Y, -1) ?: -1
        return if (x < 0 || y < 0) null else Offset(x.toFloat(), y.toFloat())
    }

    companion object {
        private const val EXTRA_CONVERSATION = "floating_conversation"
        private const val EXTRA_FROM_X = "floating_from_x"
        private const val EXTRA_FROM_Y = "floating_from_y"

        /** [fromX] and [fromY]: the bubble's centre on screen, where the head flies from. */
        fun intentFor(
            context: Context,
            conversationId: String?,
            fromX: Int = -1,
            fromY: Int = -1
        ): Intent =
            Intent(context, FloatingChatActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                if (conversationId != null) putExtra(EXTRA_CONVERSATION, conversationId)
                putExtra(EXTRA_FROM_X, fromX)
                putExtra(EXTRA_FROM_Y, fromY)
            }
    }
}

@Composable
private fun FloatingChat(
    openId: String?,
    fromList: Boolean,
    flyFrom: Offset?,
    openings: Int,
    innerChat: String?,
    homeAsked: Int,
    onChatShown: (String?) -> Unit,
    onAskHome: () -> Unit,
    onOpen: (String?, Boolean) -> Unit,
    onClose: () -> Unit,
    onCall: (String, CallType) -> Unit,
    onOpenApp: () -> Unit
) {
    val heads by ChatHeadStateManager.heads.collectAsState()
    val noRipple = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()

    // 0 closed, 1 open. On the way in the open head flies from where the bubble
    // was to its place in the bar and the panel grows out of it; on the way out
    // the panel shrinks back into the head and the head flies back to where the
    // bubble will be. The dim follows both.
    val shown = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(openings) {
        closing = false
        if (openings > 0) shown.snapTo(0f)
        shown.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow))
    }
    val close: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                shown.animateTo(0f, tween(durationMillis = 260, easing = FastOutSlowInEasing))
                // The bubble left behind is the head that just flew back.
                (openId ?: innerChat)?.let(ChatHeadStateManager::bringToFront)
                onClose()
            }
        }
    }

    // Where the open head sits in the bar: the point the panel grows from, and
    // where the head flies to.
    var rootWidth by remember { mutableFloatStateOf(1f) }
    var activeAt by remember { mutableStateOf<Offset?>(null) }
    val pivotX = activeAt?.let { (it.x / rootWidth).coerceIn(0f, 1f) } ?: 0.92f

    // A chat picked from the list goes back to the list; anything else closes.
    BackHandler(enabled = openId != null && fromList) { onOpen(null, false) }
    BackHandler(enabled = !(openId != null && fromList)) { close() }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { rootWidth = it.width.toFloat().coerceAtLeast(1f) }
            .clickable(interactionSource = noRipple, indication = null, onClick = close)
    ) {
        // The dim, drawn here rather than by the window so it can fade with the panel.
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = shown.value.coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = 0.5f))
        )
        Column(
            Modifier
                .fillMaxSize()
                // Clear of the status bar at the top. At the bottom the panel runs down
                // to the navigation bar - or, with the keyboard up, to the keyboard. Consumed here, so ChatScreen's
                // own keyboard padding inside the panel adds nothing a second time:
                // that double padding was an empty gap above the keyboard.
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(
                    WindowInsets.navigationBars
                        .union(WindowInsets.ime)
                        .only(WindowInsetsSides.Bottom)
                )
                .padding(top = 8.dp)
        ) {
            // The head shown as open: the panel's own chat, or one opened inside the app.
            val activeId = openId ?: innerChat
            HeadBar(
                heads = heads,
                openId = activeId,
                onSelect = { id ->
                    if (id == activeId) close() else onOpen(id, false)
                },
                onRemove = { id ->
                    ChatHeadStateManager.remove(id)
                    val next = ChatHeadStateManager.heads.value.firstOrNull()
                    when {
                        next == null -> close()
                        id == openId -> onOpen(next.conversationId, false)
                        id == innerChat -> onAskHome()
                    }
                },
                onList = {
                    when {
                        openId != null -> onOpen(null, false)
                        // In a chat inside the app: back to the app's list.
                        innerChat != null -> onAskHome()
                        else -> close()
                    }
                },
                onActiveAt = { activeAt = it },
                progress = { shown.value },
                flyFrom = flyFrom,
                activeAt = { activeAt }
            )
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .graphicsLayer {
                        val v = shown.value
                        scaleX = 0.2f + 0.8f * v
                        scaleY = 0.2f + 0.8f * v
                        alpha = v.coerceIn(0f, 1f)
                        transformOrigin = TransformOrigin(pivotX, 0f)
                    }
                    // Full width and square at the foot, where it meets the navigation
                    // bar; rounded only at the top, under the heads.
                    .shadow(12.dp, PanelShape)
                    .clip(PanelShape)
                    .background(Paper)
                    // Taps inside the panel are its own, not the dim's.
                    .clickable(interactionSource = noRipple, indication = null) {}
            ) {
                if (openId == null) {
                    // The whole app, tabs and all, rather than the chat list alone.
                    // Back inside it is its own; at its root the panel closes.
                    IqApp(
                        floating = true,
                        onHandOff = onOpenApp,
                        onChatShown = onChatShown,
                        homeAsked = homeAsked
                    )
                } else {
                    key(openId) {
                        ChatScreen(
                            conversationId = openId,
                            onBack = { if (fromList) onOpen(null, false) else close() },
                            onAudioCall = { onCall(it, CallType.AUDIO) },
                            onVideoCall = { onCall(it, CallType.VIDEO) }
                        )
                    }
                }
            }
        }
    }
}

private val PanelShape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)

/** The heads that are up, newest at the right, and the list of chats after them. */
@Composable
private fun HeadBar(
    heads: List<ChatHead>,
    openId: String?,
    onSelect: (String) -> Unit,
    onRemove: (String) -> Unit,
    onList: () -> Unit,
    onActiveAt: (Offset) -> Unit,
    /** 0 closed to 1 open, read only while drawing. */
    progress: () -> Float,
    flyFrom: Offset?,
    activeAt: () -> Offset?
) {
    // The open head: where it is reported from its untouched place (so the report
    // is not moved by the flight), and the flight drawn inside that.
    val headModifier: (Boolean) -> Modifier = { active ->
        if (active) {
            Modifier
                .onGloballyPositioned { onActiveAt(it.boundsInRoot().center) }
                .graphicsLayer {
                    val from = flyFrom
                    val to = activeAt()
                    if (from != null && to != null) {
                        val rest = 1f - progress()
                        translationX = (from.x - to.x) * rest
                        translationY = (from.y - to.y) * rest
                    } else {
                        alpha = progress().coerceIn(0f, 1f)
                    }
                }
        } else {
            // Every other head, and the caret, simply fade with the window.
            Modifier.graphicsLayer { alpha = progress().coerceIn(0f, 1f) }
        }
    }
    val fade = Modifier.graphicsLayer { alpha = progress().coerceIn(0f, 1f) }
    // Every head and the list always fit in one line, with no scrolling: with
    // many heads each one is a little smaller instead. A scrolling bar started at
    // the far left, hid the newest heads and the list off the right edge, and
    // moved the open head out from under its caret and the panel's corner.
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
    ) {
        val count = heads.size + 1
        val slot = ((maxWidth - HEAD_GAP * (count - 1)) / count).coerceAtMost(HEAD_SLOT)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(HEAD_GAP, Alignment.End),
            verticalAlignment = Alignment.Top
        ) {
            heads.asReversed().forEach { head ->
                key(head.conversationId) {
                    val active = head.conversationId == openId
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(headModifier(active)) {
                            HeadChip(
                                head = head,
                                active = active,
                                slot = slot,
                                onClick = { onSelect(head.conversationId) },
                                onLongClick = { onRemove(head.conversationId) }
                            )
                        }
                        Box(fade) { Caret(active) }
                    }
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                // The list has no bubble to fly from: it only fades, but still says
                // where it is for the panel to grow from.
                Box(
                    Modifier
                        .then(
                            if (openId == null) {
                                Modifier.onGloballyPositioned { onActiveAt(it.boundsInRoot().center) }
                            } else {
                                Modifier
                            }
                        )
                        .then(fade)
                        .size(slot),
                    contentAlignment = Alignment.Center
                ) {
                    AppChip(active = openId == null, size = slot * FACE_PART, onClick = onList)
                }
                Box(fade) { Caret(openId == null) }
            }
        }
    }
}

/** The room each head has at most, the gap between them, and the face's share of it. */
private val HEAD_SLOT = 58.dp
private val HEAD_GAP = 2.dp
private const val FACE_PART = 52f / 58f

/**
 * The point under the head that is open, joining it to the panel below - so it
 * is plain at a glance whose chat this is. The same colour as the panel, and the
 * same height under every head so they all stay in line.
 */
@Composable
private fun Caret(shown: Boolean) {
    val colour = Paper
    Canvas(Modifier.padding(top = 2.dp).size(width = 20.dp, height = 10.dp)) {
        if (!shown) return@Canvas
        val tip = Path().apply {
            moveTo(size.width / 2f, 0f)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(tip, colour)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HeadChip(
    head: ChatHead,
    active: Boolean,
    slot: Dp,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val url = head.avatarUrl.orEmpty()
    val face by produceState<ImageBitmap?>(RemoteImage.peek(url), url) {
        if (value == null && url.isNotBlank()) value = runCatching { RemoteImage.load(url) }.getOrNull()
    }
    Box(Modifier.size(slot), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(slot * FACE_PART)
                .then(if (active) Modifier.border(2.5.dp, Crimson, CircleShape) else Modifier)
                .padding(if (active) 4.dp else 0.dp)
                .clip(CircleShape)
                .background(colourFor(head.title))
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
            contentAlignment = Alignment.Center
        ) {
            val picture = face
            if (picture != null) {
                Image(
                    picture,
                    contentDescription = head.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    head.title.trim().firstOrNull()?.uppercase() ?: "?",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        // Online: the green dot on the lower right, ringed in white.
        if (ChatHeadPresence.isOnline(head)) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = (-3).dp, y = (-3).dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .padding(2.5.dp)
                    .clip(CircleShape)
                    .background(OnlineGreen)
            )
        }
        if (head.unread > 0) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 2.dp, y = (-2).dp)
                    .widthIn(min = 20.dp)
                    .height(20.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(Crimson)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (head.unread > 99) "99+" else head.unread.toString(),
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

/** The app's own icon: opens the list of chats. */
@Composable
private fun AppChip(active: Boolean, size: Dp, onClick: () -> Unit) {
    Box(
        Modifier
            .size(size)
            .then(if (active) Modifier.border(2.5.dp, Crimson, CircleShape) else Modifier)
            .padding(if (active) 4.dp else 0.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        // The launcher icon's two layers, drawn as the launcher draws them. The
        // icon itself is an adaptive-icon XML, which painterResource cannot read.
        Image(
            painterResource(R.mipmap.ic_launcher_background),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Image(
            painterResource(R.mipmap.ic_launcher_foreground),
            contentDescription = "All chats",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}

private fun colourFor(name: String): Color {
    val palette = listOf(
        0xFFE53935, 0xFF8E24AA, 0xFF3949AB, 0xFF039BE5,
        0xFF00897B, 0xFF7CB342, 0xFFF4511E, 0xFF6D4C41
    )
    return Color(palette[name.hashCode().mod(palette.size)])
}
