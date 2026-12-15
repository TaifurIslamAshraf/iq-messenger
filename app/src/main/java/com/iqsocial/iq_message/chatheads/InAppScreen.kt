package com.iqsocial.iq_message.chatheads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Where inside the app the reader is, for the two places a head must not show
 * while the app is in front: the home tab (the chat list, which already shows
 * every new message) and the chat with that same person.
 *
 * Written by the app's navigation and by [com.iqsocial.iq_message.data.chat.OpenChat];
 * read by [ChatHeadHooks] and [ChatHeadService].
 */
object InAppScreen {

    private val _onHome = MutableStateFlow(false)

    /** The home tab (Chats) is the screen on top. */
    val onHome: StateFlow<Boolean> = _onHome.asStateFlow()

    private val _openChat = MutableStateFlow<String?>(null)

    /** The conversation open on screen, if any. */
    val openChat: StateFlow<String?> = _openChat.asStateFlow()

    fun setHome(onHome: Boolean) {
        _onHome.value = onHome
    }

    fun setOpenChat(conversationId: String?) {
        _openChat.value = conversationId
    }
}
