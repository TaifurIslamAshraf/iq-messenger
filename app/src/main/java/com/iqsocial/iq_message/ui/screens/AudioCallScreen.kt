package com.iqsocial.iq_message.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.iqsocial.iq_message.data.Person
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.data.call.CallAudio
import com.iqsocial.iq_message.data.profile.SettingsRepository
import com.iqsocial.iq_message.data.call.CallCenter
import com.iqsocial.iq_message.data.call.CallEngine
import com.iqsocial.iq_message.data.call.CallNetworkStatus
import com.iqsocial.iq_message.data.profile.MeRepository
import com.iqsocial.iq_message.data.remote.CallStatus
import com.iqsocial.iq_message.ui.components.Avatar
import com.iqsocial.iq_message.ui.components.CircleIconButton
import com.iqsocial.iq_message.ui.components.EdgeCutShape
import com.iqsocial.iq_message.ui.components.rememberCameraToggle
import com.iqsocial.iq_message.ui.components.rememberScreenShareToggle
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.CallBlack
import com.iqsocial.iq_message.ui.theme.CallPanel
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.CrimsonBright
import com.iqsocial.iq_message.ui.components.SecureScreen
import com.iqsocial.iq_message.ui.components.peerAllowsScreenshot
import com.iqsocial.iq_message.ui.components.watchForScreenshotGesture
import com.iqsocial.iq_message.ui.theme.IqTheme
import com.iqsocial.iq_message.ui.theme.OnlineGreen
import com.iqsocial.iq_message.ui.theme.SystemBarIcons
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
@Composable
fun AudioCallScreen(
    onMinimize: () -> Unit,
    onEnd: () -> Unit
) {
    SystemBarIcons(darkIcons = false)
    val d = IqTheme.dimens
    val call = CallCenter.call
    val person = remember(call?.peer) { callerOf(call) }

    // A call is as private as the chat it came from, and the same rule decides it:
    // the person on the other end says whether they may be screenshotted, and this
    // phone obeys. This account's own setting is not read here - it is enforced on
    // their phone, where this account is the peer. Theirs is read off the server,
    // since nothing in a call's own payload carries it.
    val peerAllows = peerAllowsScreenshot(call?.peer?.uid)
    SecureScreen(!peerAllows)
    val toggleCamera = rememberCameraToggle()
    val toggleShare = rememberScreenShareToggle()
    // What the call is actually doing, rather than the assumption that it is up.
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    val standing = standingOf(
        call,
        joined = CallEngine.connected,
        reconnecting = CallEngine.reconnecting,
        // Between two people the pill below says which side is weak; this line could
        // only say that somebody is.
        poor = CallEngine.poorConnection && CallEngine.remoteFeeds.size > 1,
        peerLost = CallEngine.peerLost
    )

    // There is a line at each end to speak of - see CallNetworkStatus.
    val lineUp = CallEngine.connected && call?.status == CallStatus.ONGOING

    /**
     * Counted from when it was **answered**, not from when the screen opened.
     *
     * The two differ by however long it rang, and by the whole call if this screen
     * was reached from the notification half way through one.
     */
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(call?.answeredAt) {
        val from = call?.answeredAt ?: 0L
        while (true) {
            seconds =
                if (from > 0L) ((System.currentTimeMillis() - from) / 1000).toInt() else 0
            delay(1000)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(CallBlack)
            // Only while the call is one the system is blocking; see
            // [watchForScreenshotGesture].
            .watchForScreenshotGesture(active = !peerAllows)
    ) {
        // crimson glow bleeding in from the top-right, as in the mockup
        Canvas(Modifier.fillMaxSize()) {
            val centre = Offset(size.width * 1.02f, size.height * 0.12f)
            val r = size.width * 0.72f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Crimson.copy(alpha = 0.55f), Color.Transparent),
                    center = centre, radius = r
                ),
                radius = r, center = centre
            )
        }

        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = d.gapMd, vertical = d.gapSm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircleIconButton(
                    icon = IqIcons.ChevronDown,
                    contentDescription = "Minimize",
                    onClick = onMinimize,
                    size = d.iconButtonLg,
                    iconSize = d.iconLg,
                    background = Color.White.copy(alpha = 0.10f),
                    tint = Color.White
                )
                Spacer(Modifier.width(d.gapSm))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Audio Call",
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color.White,
                        maxLines = 1
                    )
                    // Only when it is. See the same guard on the video screen: this
                    // build encrypts no call, so the shield was telling every
                    // caller their audio was private while it went through the
                    // server in the clear.
                    if (call?.e2ee == true) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                IqIcons.Shield, null,
                                Modifier.size(d.iconXs), tint = Color.White.copy(alpha = 0.6f)
                            )
                            Spacer(Modifier.width(d.gapXs))
                            Text(
                                "Encrypted",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.68f),
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            val feeds = CallEngine.remoteFeeds
            if (feeds.size > 1) {
                // A group: everyone as a 9:16 tile, you among them - a voice call
                // has no floating self-view to put you in instead. One caller's
                // big face would say the call was with them alone.
                GroupCallLine(seconds, standing, Modifier.padding(horizontal = d.gutter))
                if (lineUp) {
                    Spacer(Modifier.height(d.gapXs))
                    LinePill(
                        you = CallNetworkStatus.you,
                        other = null,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                }
                val profile = MeRepository.profile
                val me = remember(profile) {
                    Person(
                        id = profile?.uid.orEmpty().ifBlank { "me" },
                        name = profile?.fullname.orEmpty().ifBlank { "You" },
                        handle = "",
                        photo = profile?.profilePicture.orEmpty()
                    )
                }
                CallGrid(
                    feeds = feeds,
                    me = me,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = d.gutter, vertical = d.gapSm)
                )
            } else {
            // Once the call is up the caller moves up, and the room it leaves goes to
            // the banner below. Split 1:2 as before, that room came out a little
            // short of a 300x250 on an ordinary phone, so the banner never showed.
            val callerRoom by animateFloatAsState(
                // Less over the caller once the line's pill is under them, so the
                // banner has the room it had without it.
                targetValue = if (lineUp) 0.03f else if (CallEngine.connected) 0.08f else 0.5f,
                animationSpec = tween(450),
                label = "callerRoom"
            )
            Spacer(Modifier.weight(callerRoom))

            /* -- caller ---------------------------------------------------- */
            BoxWithConstraints(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = d.gutter)
            ) {
                // Side-by-side only when there is genuinely room for it; otherwise
                // the avatar and name stack, which is what saves narrow screens.
                //
                // Once the call is up the banner needs the room below, so the caller
                // goes compact: a smaller face with the name beside it, whatever
                // the width. Stacked, a small phone had no 300x250 left anywhere.
                val compact = CallEngine.connected
                val sideBySide = compact || maxWidth >= 340.dp
                val ringTarget = when {
                    compact -> (maxWidth * 0.36f).coerceAtMost(132.dp)
                    sideBySide -> (maxWidth * 0.48f).coerceAtMost(240.dp)
                    else -> (maxWidth * 0.60f).coerceAtMost(240.dp)
                }
                val ring by animateDpAsState(ringTarget, tween(450), label = "callerRing")
                val avatar = ring * 0.76f

                if (sideBySide) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(contentAlignment = Alignment.Center) {
                            ConnectionArc(Modifier.size(ring))
                            Avatar(person = person, size = avatar)
                        }
                        Spacer(Modifier.width(d.gapMd))
                        CallerText(person, seconds, standing, Modifier.weight(1f))
                    }
                } else {
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            ConnectionArc(Modifier.size(ring))
                            Avatar(person = person, size = avatar)
                        }
                        Spacer(Modifier.height(d.gapLg))
                        CallerText(
                            person, seconds, standing,
                            Modifier.fillMaxWidth(),
                            centered = true
                        )
                    }
                }
            }

            if (lineUp) {
                Spacer(Modifier.height(d.gapSm))
                LinePill(
                    you = CallNetworkStatus.you,
                    other = CallNetworkStatus.other.takeIf { call?.isGroup != true },
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(horizontal = d.gutter)
                )
            } else {
                Spacer(Modifier.height(d.gapXl))
            }
            // Hidden until it has an ad to show: its View button led nowhere.
            if (SPONSORED_CARD_SHOWN) SponsoredCard(Modifier.padding(horizontal = d.gutter))

            // The room between the caller and the controls, with a 300x250 ad in it
            // once the call is up - and only where the whole of it fits with a
            // clear gap above the end button, so a thumb going for the button
            // cannot land on the ad. Otherwise the room stays empty, as before.
            BoxWithConstraints(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                val fits = maxHeight >= CALL_BANNER_HEIGHT + d.gapMd * 2 &&
                    maxWidth >= CALL_BANNER_WIDTH
                if (fits && CallEngine.connected) CallBanner()
                if (!fits && CallEngine.connected) {
                    LaunchedEffect(maxWidth, maxHeight) {
                        android.util.Log.i("CallBanner", "No room for the banner: $maxWidth x $maxHeight")
                    }
                }
            }
            }

            /*
             * The end-call button straddles the panel's top edge, so the panel is
             * scooped out beneath it rather than simply sitting behind it.
             */
            val endBtn = d.callEnd
            val notchRadius = endBtn / 2 + d.scaled(6)
            val endOverhang = endBtn / 2 - d.scaled(4)   // button centre sits 4dp inside
            val panelShape = EdgeCutShape(
                corner = d.radiusXl,
                circleRadius = notchRadius,
                circleCenterY = d.scaled(4),
                union = false
            )

            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = d.gutter, end = d.gutter, bottom = d.gapXl)
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .widthIn(max = d.contentMaxWidth)
                        .padding(top = endOverhang)
                        .clip(panelShape)
                        .background(CallPanel.copy(alpha = 0.92f), panelShape)
                        .border(1.dp, Color.White.copy(alpha = 0.08f), panelShape)
                        .padding(top = notchRadius + d.gapMd, bottom = d.gapMd),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = d.gapMd),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        AudioControl(
                            icon = if (!CallEngine.micOn) IqIcons.MicOff else IqIcons.Mic,
                            label = "Mute",
                            active = false,
                            onClick = { CallEngine.toggleMic() },
                            modifier = Modifier.weight(1f)
                        )
                        // Three ways out, not two, once something is plugged in
                        // or worn. A headset used to win and stay won, so there was
                        // no way back to the phone without taking it off.
                        AudioControl(
                            icon = CallAudio.route.icon,
                            label = CallAudio.route.label,
                            active = CallAudio.route != CallAudio.Route.EARPIECE,
                            onClick = { CallEngine.cycleRoute() },
                            modifier = Modifier.weight(1f)
                        )
                        // A voice call that grows a picture, which is how
                        // Messenger does it and what there was no way to do here:
                        // once a call started without video the only route to it was
                        // hanging up and calling again.
                        //
                        // The camera is turned on and the screen follows - the call
                        // object does not change type, because the server decides
                        // that, and the picture is real either way.
                        AudioControl(
                            icon = IqIcons.Videocam,
                            label = "Video",
                            active = CallEngine.cameraOn,
                            onClick = toggleCamera,
                            modifier = Modifier.weight(1f)
                        )
                        // Sharing makes this a video call first - see the toggle.
                        AudioControl(
                            icon = IqIcons.ScreenShare,
                            label = "Share",
                            active = CallEngine.screenSharing,
                            onClick = toggleShare,
                            modifier = Modifier.weight(1f)
                        )
                        AudioControl(
                            icon = IqIcons.PersonAdd,
                            label = "Add Call",
                            active = false,
                            onClick = { adding = true },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    // No "End Call" line under the row. The red button above the
                    // panel is the same action, says it in the one shape everybody
                    // already reads as hanging up, and sits where the thumb is -
                    // a second way to do it, in words, only asks which one is real.
                }

                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .size(endBtn)
                        .clip(CircleShape)
                        .background(Crimson)
                        .clickable(onClick = onEnd),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        IqIcons.CallEnd, "End call",
                        Modifier
                            .size(d.iconXl)
                            .rotate(133f),
                        tint = Color.White
                    )
                }
            }
        }

        LowCallVolumeHint(Modifier.align(Alignment.TopCenter))
    }

    if (adding) {
        AddToCallSheet(
            token = remember { SessionStore(context).token },
            // Whoever is already on it, so the list does not offer them again.
            exclude = buildSet {
                call?.peer?.uid?.let { add(it) }
                call?.participants?.forEach { add(it.uid) }
            },
            onAdd = { uids -> CallCenter.invite(context, uids) },
            onDismiss = { adding = false }
        )
    }
}

/**
 * A group call's one line of status, over the grid: where it stands, and for how
 * long. The names are on the tiles, so it does not repeat them.
 */
@Composable
private fun GroupCallLine(seconds: Int, standing: CallStanding, modifier: Modifier = Modifier) {
    val d = IqTheme.dimens
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(d.scaled(9))
                .clip(CircleShape)
                .background(if (standing.connected) OnlineGreen else Color.White.copy(alpha = 0.45f))
        )
        Spacer(Modifier.width(d.gapSm))
        Text(
            if (seconds > 0) standing.label + " · " + formatDuration(seconds) else standing.label,
            style = MaterialTheme.typography.titleSmall,
            color = Color.White.copy(alpha = 0.8f),
            maxLines = 1
        )
    }
}

@Composable
private fun CallerText(
    person: Person,
    seconds: Int,
    standing: CallStanding,
    modifier: Modifier = Modifier,
    centered: Boolean = false
) {
    val d = IqTheme.dimens
    val align = if (centered) Alignment.CenterHorizontally else Alignment.Start
    Column(modifier, horizontalAlignment = align) {
        Text(
            person.name,
            style = MaterialTheme.typography.displaySmall,
            color = Color.White,
            textAlign = if (centered) TextAlign.Center else TextAlign.Start,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(d.gapSm))
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Green means there is a room with somebody in it. While it rings, or
            // while this end is still joining, it is not that - and a green dot
            // saying so was the screen's only answer to "did it get through?".
            Box(
                Modifier
                    .size(d.scaled(11))
                    .clip(CircleShape)
                    .background(
                        if (standing.connected) OnlineGreen
                        else Color.White.copy(alpha = 0.45f)
                    )
            )
            Spacer(Modifier.width(d.gapSm))
            Text(
                standing.label,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White.copy(alpha = 0.75f),
                fontWeight = FontWeight.Normal,
                maxLines = 1
            )
        }
        // Only once there is something to count. A timer reading 0:00 beside a
        // ringing phone says the call has been up for no time, which is the one
        // thing it has not been.
        if (seconds > 0) {
            Spacer(Modifier.height(d.gapSm))
            Text(
                formatDuration(seconds),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1
            )
        }
    }
}

/** Rotating progress arc plus tick marks around the caller's avatar. */
@Composable
private fun ConnectionArc(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "arc")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing)),
        label = "sweep"
    )
    Canvas(modifier) {
        val strokeW = size.minDimension * 0.017f
        val inset = strokeW * 2
        val diameter = size.minDimension - inset * 2
        val radius = diameter / 2
        val centre = Offset(size.width / 2, size.height / 2)

        drawArc(
            color = Crimson,
            startAngle = angle - 150f,
            sweepAngle = 190f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = androidx.compose.ui.geometry.Size(diameter, diameter),
            style = Stroke(width = strokeW, cap = StrokeCap.Round)
        )
        val headRad = Math.toRadians((angle + 40f).toDouble())
        drawCircle(
            color = CrimsonBright,
            radius = strokeW * 2f,
            center = Offset(
                centre.x + radius * cos(headRad).toFloat(),
                centre.y + radius * sin(headRad).toFloat()
            )
        )
        repeat(18) { i ->
            val a = Math.toRadians((angle + 150f + i * 3.6f).toDouble())
            val inner = radius - size.minDimension * 0.075f
            drawLine(
                color = CrimsonBright.copy(alpha = 0.85f),
                start = Offset(
                    centre.x + inner * cos(a).toFloat(),
                    centre.y + inner * sin(a).toFloat()
                ),
                end = Offset(
                    centre.x + radius * cos(a).toFloat(),
                    centre.y + radius * sin(a).toFloat()
                ),
                strokeWidth = strokeW * 0.7f,
                cap = StrokeCap.Round
            )
        }
    }
}

/** The ad card under the caller. Off while there is no ad behind it. */
private const val SPONSORED_CARD_SHOWN = false

@Composable
private fun SponsoredCard(modifier: Modifier = Modifier) {
    val d = IqTheme.dimens
    Row(
        modifier
            .fillMaxWidth()
            .widthIn(max = d.contentMaxWidth)
            .clip(RoundedCornerShape(d.radiusLg))
            .background(Color.White.copy(alpha = 0.06f))
            .border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(d.radiusLg))
            .padding(d.gapMd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(d.scaled(74))
                .clip(RoundedCornerShape(d.radiusMd))
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF3A0A22), Color(0xFF8E1246), Color(0xFF2A0716))
                    )
                )
        )
        Spacer(Modifier.width(d.gapMd))
        Column(Modifier.weight(1f)) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(d.scaled(6)))
                    .background(Color.White.copy(alpha = 0.16f))
                    .padding(horizontal = d.gapSm, vertical = d.gapXs / 2)
            ) {
                Text(
                    "Ad",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.9f)
                )
            }
            Spacer(Modifier.height(d.gapXs))
            Text(
                "Explore more",
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "Recommended",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.55f),
                maxLines = 1
            )
        }
        Spacer(Modifier.width(d.gapSm))
        Box(
            Modifier
                .clip(CircleShape)
                .background(Crimson)
                .clickable { }
                .padding(horizontal = d.gapLg, vertical = d.gapSm + 2.dp)
        ) {
            Text(
                "View",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun AudioControl(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val d = IqTheme.dimens
    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .size(d.callControlLg)
                .clip(CircleShape)
                .background(
                    if (active) Crimson.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.07f)
                )
                .border(
                    1.dp,
                    if (active) Crimson.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.14f),
                    CircleShape
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon, label,
                Modifier.size(d.iconLg),
                tint = if (active) CrimsonBright else Color.White
            )
        }
        Spacer(Modifier.height(d.gapSm))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.8f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
