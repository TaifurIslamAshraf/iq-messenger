package com.iqsocial.iq_message.ui.components

import androidx.compose.runtime.Composable
import com.iqsocial.iq_message.chatheads.ChatHeadsTutorial
import com.iqsocial.iq_message.chatheads.ChatHeadsTutorialHost

/**
 * Asks to draw over other apps, which is what floating chat heads are.
 *
 * There is no runtime prompt for it - the only route is a Settings page - so the
 * tutorial ([ChatHeadsTutorial]) shows what to press there before sending anyone,
 * and says when it worked. Offered by itself at most once a day and five times in
 * all; the Chat heads row in Settings brings it back any time. Refusing costs
 * nothing: messages still arrive as notifications.
 */
@Composable
fun ChatHeadsGate() {
    ChatHeadsTutorialHost()
}
