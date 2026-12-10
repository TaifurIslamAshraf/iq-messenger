package com.iqsocial.iq_message.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.iqsocial.iq_message.data.Person
import com.iqsocial.iq_message.data.call.CallCenter
import com.iqsocial.iq_message.data.call.CallEngine
import com.iqsocial.iq_message.data.remote.ChatPerson
import com.iqsocial.iq_message.ui.components.Avatar
import com.iqsocial.iq_message.ui.components.CallVideo
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.IqTheme

/**
 * Whether you are drawn as one of the tiles on a video call, rather than as the
 * small floating view.
 *
 * On any group call, which is two other people up - the same point at which a voice
 * call becomes a grid with you in it. The two have to agree: turning your camera on
 * in a voice call moves you to the video screen, and your picture belongs in the
 * tile you were already in, not in a corner somewhere else.
 */
fun selfInGrid(others: Int): Boolean = others >= SELF_TILE_FROM

/** How many other people it takes before you become a tile - see [selfInGrid]. */
private const val SELF_TILE_FROM = 2

/** Tiles are portrait, 9:16 - the shape of a phone held upright, and of a face. */
private const val TILE_RATIO = 9f / 16f

/**
 * Everyone on a group call, two to a row, every tile 9:16.
 *
 * The same shape for everybody, whatever the count, because that is what makes a
 * grid read as a grid: two people get two tiles side by side, four get two-by-two,
 * and an odd one out sits alone in the middle of the last row at the size of the
 * rest rather than stretched across it.
 *
 * Everybody is always on screen. Each row added shrinks every tile to make room for
 * it - keeping its shape - so nobody is cut off at the bottom or found only by
 * scrolling. A call holds eight people at most, which is four rows. What is left
 * over goes around the grid, which sits in the middle of it.
 *
 * A camera that is off is still a tile - their face instead of their picture.
 * Dropping it would make somebody vanish from the call by covering their lens.
 */
@Composable
fun CallGrid(
    feeds: List<CallEngine.RemoteFeed>,
    /** You, when you are one of the tiles; null while you are drawn elsewhere. */
    me: Person?,
    modifier: Modifier = Modifier
) {
    val d = IqTheme.dimens
    val tiles: List<GridTile> = feeds.map { GridTile.Them(it) } +
        listOfNotNull(me?.let { GridTile.Me(it) })
    val rows = tiles.chunked(2)
    val gap = d.gapXs

    BoxWithConstraints(modifier) {
        // As wide as two columns allow - but never so tall that the rows there are
        // will not all fit, in which case the height decides and the width follows.
        val count = rows.size.coerceAtLeast(1)
        val byWidth = (maxWidth - gap) / 2
        val byHeight = (maxHeight - gap * (count - 1)) / count
        val tileHeight: Dp = min(byWidth / TILE_RATIO, byHeight)
        val tileWidth: Dp = tileHeight * TILE_RATIO

        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically)
        ) {
            rows.forEach { row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally)
                ) {
                    row.forEach { tile ->
                        TileFor(tile, Modifier.size(tileWidth, tileHeight))
                    }
                }
            }
        }
    }
}

/** One place in the grid: somebody else, or you. */
private sealed interface GridTile {
    data class Them(val feed: CallEngine.RemoteFeed) : GridTile
    data class Me(val person: Person) : GridTile
}

@Composable
private fun TileFor(tile: GridTile, modifier: Modifier) {
    when (tile) {
        is GridTile.Them -> CallTile(
            uid = tile.feed.uid,
            name = nameOf(tile.feed),
            modifier = modifier
        ) {
            val video = tile.feed.video
            if (video != null) {
                // A shared screen is shown whole, not cropped to the tile.
                CallVideo(track = video, modifier = Modifier.fillMaxSize(), fill = !tile.feed.screen)
            } else {
                Avatar(
                    person = Person(
                        id = tile.feed.uid,
                        name = nameOf(tile.feed).ifBlank { "?" },
                        handle = "",
                        photo = photoOf(tile.feed.uid)
                    ),
                    size = IqTheme.dimens.avatarLg
                )
            }
        }

        is GridTile.Me -> CallTile(uid = tile.person.id, name = "You", modifier = modifier) {
            val video = CallEngine.localVideo
            if (CallEngine.cameraOn && video != null) {
                Box(Modifier.fillMaxSize()) {
                    // Mirrored on the front lens only, as the floating view is.
                    CallVideo(
                        track = video,
                        modifier = Modifier.fillMaxSize(),
                        mirror = CallEngine.frontCamera
                    )
                    FlipButton(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = IqTheme.dimens.gapSm)
                    )
                }
            } else {
                Avatar(person = tile.person, size = IqTheme.dimens.avatarLg)
            }
        }
    }
}

/**
 * Front camera to back and round again, on your own tile.
 *
 * The floating view carries the same button, and there is none once you are a tile.
 * Always there while the camera is on, rather than coming and going with the other
 * controls: those cover the foot of the grid when they are up.
 */
@Composable
private fun FlipButton(modifier: Modifier = Modifier) {
    val d = IqTheme.dimens
    Box(
        modifier
            .size(d.scaled(38))
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable { CallEngine.flipCamera() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            IqIcons.FlipCamera, "Switch camera",
            Modifier.size(d.iconSm), tint = Color.White
        )
    }
}

/**
 * Their picture, from what the call already says about who is on it.
 *
 * The room knows identities and names, not faces; the call object carries the
 * people, so a voice call's tiles show faces rather than a column of initials.
 */
private fun photoOf(uid: String): String = personOf(uid)?.profilePicture.orEmpty()

/** Their name, from the room or, where the room was given none, from the call. */
private fun nameOf(feed: CallEngine.RemoteFeed): String =
    feed.name.ifBlank { personOf(feed.uid)?.fullname.orEmpty() }

private fun personOf(uid: String): ChatPerson? {
    val call = CallCenter.call ?: return null
    return (call.participants.mapNotNull { it.person } + listOfNotNull(call.peer))
        .firstOrNull { it.uid == uid }
}

/** One person: their picture, their name, and a ring while they talk. */
@Composable
private fun CallTile(
    uid: String,
    name: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val d = IqTheme.dimens
    val speaking = uid in CallEngine.speaking

    Box(
        modifier
            .clip(RoundedCornerShape(d.radiusLg))
            .background(Color.Black)
            // Who is talking, which in a grid is the one thing a still picture
            // cannot say. A ring rather than a highlight, so it reads at a glance
            // without changing what the tile shows.
            .then(
                if (speaking) {
                    Modifier.border(2.dp, Crimson, RoundedCornerShape(d.radiusLg))
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        content()

        if (name.isNotBlank()) {
            Text(
                name,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(d.gapXs)
                    .clip(RoundedCornerShape(d.radiusSm))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = d.gapXs)
            )
        }
    }
}
