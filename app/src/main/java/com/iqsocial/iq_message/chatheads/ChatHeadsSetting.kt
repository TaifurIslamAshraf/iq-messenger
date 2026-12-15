package com.iqsocial.iq_message.chatheads

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** The "Chat heads" switch in Settings: what it shows, and what pressing it does. */
class ChatHeadsSwitch internal constructor(
    val on: Boolean,
    val change: (Boolean) -> Unit
)

/**
 * The "Chat heads" switch, off until the reader turns it on.
 *
 * Turning it on without the overlay permission opens the tutorial, which walks the
 * reader to Android's page for it; coming back with it granted, the switch shows on.
 * Coming back to find the permission taken away turns it off, so the switch never
 * says on while nothing can float. Turning it off takes every head down and stops
 * the service at once.
 */
@Composable
fun rememberChatHeadsSwitch(): ChatHeadsSwitch {
    val context = LocalContext.current
    var on by remember { mutableStateOf(ChatHeadPrefs.canShow(context)) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event != Lifecycle.Event.ON_RESUME) return@LifecycleEventObserver
            on = ChatHeadPrefs.canShow(context)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // The tutorial moving on ("Chat heads are on") can turn it on without a resume.
    val stage = ChatHeadsTutorial.stage
    LaunchedEffect(stage) { on = ChatHeadPrefs.canShow(context) }

    return ChatHeadsSwitch(on) { want ->
        if (!want) {
            ChatHeadPrefs.setEnabled(context, false)
            turnOff(context)
            on = false
        } else if (OverlayPermission.canDraw(context)) {
            ChatHeadPrefs.setEnabled(context, true)
            on = true
        } else {
            ChatHeadsTutorial.open()
        }
    }
}

/** Every head down and the service stopped: the switch turned off. */
private fun turnOff(context: Context) {
    ChatHeadStateManager.clear()
    ChatHeadService.stop(context)
}
