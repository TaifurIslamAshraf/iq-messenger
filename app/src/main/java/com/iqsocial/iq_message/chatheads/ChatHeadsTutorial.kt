package com.iqsocial.iq_message.chatheads

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.iqsocial.iq_message.R
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.CrimsonBright
import com.iqsocial.iq_message.ui.theme.CrimsonDeep
import com.iqsocial.iq_message.ui.theme.CrimsonTint
import com.iqsocial.iq_message.ui.theme.Ink
import com.iqsocial.iq_message.ui.theme.InkMuted
import com.iqsocial.iq_message.ui.theme.Paper

/**
 * The chat heads tutorial: how to give the app "Display over other apps", and
 * then that it worked.
 *
 * Shown by itself while chat heads are not on, at most once a day and five times in
 * all, and whenever the Chat heads row in Settings is pressed. Its state lives here rather than in
 * a composable, because the reader leaves the app for Android's settings page in
 * the middle of it - and the dialog is not composed while they are away.
 */
object ChatHeadsTutorial {

    enum class Stage { Hidden, Steps, Done }

    /** What the sheet shows now. */
    var stage by mutableStateOf(Stage.Hidden)
        private set

    /** Sent to the settings page and not back yet. */
    private var waiting = false

    /** Opens the tutorial, as the Settings item does. */
    fun open() {
        stage = Stage.Steps
    }

    internal fun dismiss(context: Context) {
        ChatHeadPrefs.setAsked(context)
        stage = Stage.Hidden
    }

    /**
     * "Settings": the switch goes on now, so the heads work as soon as the
     * permission is granted however the reader gets back. Android's page opens with
     * [OverlayGuideActivity]'s card over it, saying what to find there and press.
     */
    internal fun goToSettings(context: Context) {
        ChatHeadPrefs.setAsked(context)
        ChatHeadPrefs.setEnabled(context, true)
        if (OverlayPermission.canDraw(context)) {
            stage = Stage.Done
            return
        }
        waiting = true
        stage = Stage.Hidden
        if (!OverlayPermission.openWithGuide(context)) {
            waiting = false
            runCatching {
                Toast.makeText(
                    context.applicationContext,
                    "Open Settings › Apps › IQ Message › Display over other apps",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /**
     * Back in the app. Granted: the "you're set" sheet. Not granted: the steps
     * again, for another go or a "Not now".
     */
    internal fun checkReturn(context: Context) {
        if (!waiting) return
        waiting = false
        stage = if (OverlayPermission.canDraw(context)) Stage.Done else Stage.Steps
    }

    /**
     * Offered by itself while chat heads cannot show: at most once a day, and at
     * most [MAX_OFFERS] times ever. After that only Settings opens it.
     */
    internal fun offerOnce(context: Context) {
        if (stage != Stage.Hidden || waiting) return
        if (ChatHeadPrefs.canShow(context)) return
        val (count, last) = ChatHeadPrefs.offers(context)
        val now = System.currentTimeMillis()
        if (count >= MAX_OFFERS) return
        // A clock set back counts as a day gone, rather than never again.
        if (last in 1..now && now - last < OFFER_EVERY_MS) return
        ChatHeadPrefs.recordOffer(context, now)
        stage = Stage.Steps
    }

    private const val MAX_OFFERS = 5
    private const val OFFER_EVERY_MS = 24L * 60 * 60 * 1000
}

/** Mounted at the root of the app while it is in front; draws whichever dialog is due. */
@Composable
fun ChatHeadsTutorialHost() {
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        ChatHeadsTutorial.checkReturn(context)
        ChatHeadsTutorial.offerOnce(context)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) ChatHeadsTutorial.checkReturn(context)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val stage = ChatHeadsTutorial.stage
    if (stage == ChatHeadsTutorial.Stage.Hidden) return

    Dialog(
        onDismissRequest = { ChatHeadsTutorial.dismiss(context) },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            Modifier
                .padding(horizontal = 28.dp)
                .widthIn(max = 380.dp)
                .fillMaxWidth()
                .shadow(18.dp, RoundedCornerShape(24.dp))
                .clip(RoundedCornerShape(24.dp))
                .background(Paper)
        ) {
            if (stage == ChatHeadsTutorial.Stage.Steps) {
                PhonePicture(text = "Hello")
                DialogText(
                    title = "Chat heads",
                    body = "Allow IQ Message to display over other apps to see new messages as floating heads on any screen."
                )
                DialogButtons {
                    DialogButton("Cancel", InkMuted) { ChatHeadsTutorial.dismiss(context) }
                    DialogButton("Settings", Crimson) { ChatHeadsTutorial.goToSettings(context) }
                }
            } else {
                PhonePicture(text = "You're all set")
                DialogText(
                    title = "Chat heads are on",
                    body = "New messages float as a head over any app. Tap it to reply, drag it to the X to put it away. Change this any time in Settings › Chat heads."
                )
                DialogButtons {
                    DialogButton("Got it", Crimson) { ChatHeadsTutorial.dismiss(context) }
                }
            }
        }
    }
}

@Composable
private fun DialogText(title: String, body: String) {
    Column(
        Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(body, color = InkMuted, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable
private fun DialogButtons(content: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)
    ) { content() }
}

@Composable
private fun DialogButton(label: String, color: Color, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(label, color = color, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * The top of a phone on a soft backdrop: the clock, a few app icons, and a chat
 * head with a message beside it - what chat heads look like over a home screen.
 */
@Composable
private fun PhonePicture(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(178.dp)
            .background(
                Brush.verticalGradient(listOf(CrimsonTint, Paper))
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        // A pale circle behind the phone, for depth.
        Box(
            Modifier
                .align(Alignment.TopStart)
                .offset(x = (-40).dp, y = 60.dp)
                .size(180.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.45f))
        )
        Box(
            Modifier
                .width(176.dp)
                .height(158.dp)
                .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                .background(Color.White)
                .padding(start = 5.dp, end = 5.dp, top = 5.dp)
                .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                .background(Brush.verticalGradient(listOf(CrimsonDeep, Crimson, CrimsonBright)))
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(top = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("20:56", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MiniHead()
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .shadow(2.dp, RoundedCornerShape(12.dp))
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    ) {
                        Text("\uD83D\uDC4B $text", color = Color(0xFF121214), fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    repeat(4) {
                        Box(
                            Modifier
                                .size(26.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(Color.White.copy(alpha = 0.35f))
                        )
                    }
                }
            }
        }
    }
}

/** A chat head, as small as it sits in [PhonePicture]. */
@Composable
private fun MiniHead() {
    Box(
        Modifier
            .size(34.dp)
            .clip(CircleShape)
            .border(2.dp, Color.White, CircleShape)
            .background(Color(0xFF8E24AA)),
        contentAlignment = Alignment.Center
    ) {
        Icon(IqIcons.Person, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}

/** The launcher icon's two layers, as the launcher draws them. */
@Composable
internal fun AppIcon(sizeDp: Int) {
    Box(
        Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape((sizeDp * 0.28f).dp))
    ) {
        Image(
            painterResource(R.mipmap.ic_launcher_background),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Image(
            painterResource(R.mipmap.ic_launcher_foreground),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}
