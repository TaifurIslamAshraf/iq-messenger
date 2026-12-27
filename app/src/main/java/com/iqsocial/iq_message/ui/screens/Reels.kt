package com.iqsocial.iq_message.ui.screens

import com.iqsocial.iq_message.ui.theme.CallBlack
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.google.android.gms.ads.nativead.NativeAd
import com.iqsocial.iq_message.R
import com.iqsocial.iq_message.data.ads.ReelAds
import com.iqsocial.iq_message.data.Person
import com.iqsocial.iq_message.data.auth.SessionStore
import com.iqsocial.iq_message.data.media.RemoteImage
import com.iqsocial.iq_message.data.reels.ReelSession
import com.iqsocial.iq_message.data.reels.ReelsFeed
import com.iqsocial.iq_message.data.remote.Reel
import com.iqsocial.iq_message.ui.components.Avatar
import com.iqsocial.iq_message.ui.components.shimmer
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.Ink
import com.iqsocial.iq_message.ui.theme.IqTheme
import com.iqsocial.iq_message.ui.theme.SystemBarIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.snapshotFlow
import com.iqsocial.iq_message.data.chat.ChatRepository
import kotlinx.coroutines.launch

/* ========================================================================= */
/*  The strip, under the search on the chat list                             */
/* ========================================================================= */

/**
 * A row of reels across the top of the chat list.
 *
 * Thumbnails only. Nothing plays here: a list that starts videos while somebody is
 * looking for a conversation is a list fighting the thing it is for, and every
 * autoplaying card is data spent on a glance. Tapping one opens the viewer at that
 * reel, and that is where anything moves.
 *
 * Not drawn at all once the feed is known to be empty or would not load. It is an
 * extra on the chat list; a heading over nothing, or an error over somebody's
 * conversations, would be worse than its absence.
 */
@Composable
fun ReelsStrip(onOpen: (Int) -> Unit) {
    val d = IqTheme.dimens
    val context = LocalContext.current
    val token = remember { SessionStore(context).token }
    LaunchedEffect(token) {
        // Last time's reels, straight from the disk: no request while the app is
        // opening, when the chats are what is being waited for.
        ReelsFeed.restore(context)
        // The new ones once the app has settled - its chat list in, and a moment
        // after - so they never compete with it for the network. Not for ever: a
        // list that will not load is no reason for the reels never to.
        withTimeoutOrNull(SETTLE_WAIT_MS) {
            snapshotFlow { ChatRepository.loaded }.first { it }
        }
        delay(AFTER_SETTLE_MS)
        ReelsFeed.refresh(token)
    }

    val reels = ReelsFeed.reels
    if (ReelsFeed.loaded && reels.isEmpty()) return

    Column(Modifier.fillMaxWidth().padding(bottom = d.gapSm)) {
        Text(
            "Reels",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = Ink,
            modifier = Modifier.padding(horizontal = d.gutter, vertical = d.gapXs)
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = d.gutter),
            horizontalArrangement = Arrangement.spacedBy(d.gapSm)
        ) {
            if (reels.isEmpty()) {
                // First load: the cards' own shape, so the row does not jump when
                // they arrive.
                items(CARDS_WHILE_LOADING) {
                    Box(
                        Modifier
                            .size(CARD_WIDTH, CARD_HEIGHT)
                            .shimmer(RoundedCornerShape(d.radiusMd))
                    )
                }
            } else {
                // The feed, five at a time: the next page is asked for as the end
                // of what is loaded comes into view, so scrolling the strip keeps
                // going for as long as there are reels.
                itemsIndexed(reels, key = { _, reel -> reel.id }) { index, reel ->
                    ReelCard(reel) { onOpen(index) }
                    if (index >= reels.size - MORE_WHEN_WITHIN) {
                        LaunchedEffect(reels.size) { ReelsFeed.loadMore(token) }
                    }
                }
                // A card's worth of shimmer at the end while the next page loads.
                if (ReelsFeed.loading && reels.isNotEmpty()) {
                    item(key = "more") {
                        Box(
                            Modifier
                                .size(CARD_WIDTH, CARD_HEIGHT)
                                .shimmer(RoundedCornerShape(d.radiusMd))
                        )
                    }
                }
            }
        }
    }
}

/**
 * One reel in the strip: a fixed upright card, with the picture inside it at its
 * own shape.
 *
 * The cards are all one size, so the row reads as a row. The picture inside fills
 * the card's width and takes whatever height its own ratio gives it, centred, with
 * the card's dark ground above and below where it is shorter - so a square reel
 * shows as a square inside the card rather than having its sides cut away. Cropping
 * every thumbnail to fill the card made anything not upright lose most of itself.
 *
 * An upright 9:16 reel - nearly all of them - fills the card exactly, as before.
 */
@Composable
private fun ReelCard(reel: Reel, onClick: () -> Unit) {
    val d = IqTheme.dimens
    val thumb by rememberThumbnail(reel.thumbnailUrl)
    Box(
        Modifier
            .size(CARD_WIDTH, CARD_HEIGHT)
            .clip(RoundedCornerShape(d.radiusMd))
            .background(CallBlack)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        thumb?.let {
            // Width first, height from the picture's own ratio - and softened, so
            // the card reads as "a reel, tap to watch" rather than as a still
            // photograph. The edges stay square under the blur: the card already
            // rounds them, and an unbounded blur would fade the picture into a halo
            // inside its own frame.
            //
            // The blur exists from Android 12. Below that the picture stays sharp,
            // and the play mark still says what the card is.
            Image(
                it,
                null,
                Modifier
                    .fillMaxSize()
                    .blur(CARD_BLUR, BlurredEdgeTreatment.Rectangle),
                contentScale = ContentScale.FillWidth
            )
        }
        // What a tap does, in the middle where a thumb lands.
        Box(
            Modifier
                .size(PLAY_MARK)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.35f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                IqIcons.PlayArrow,
                "Play",
                Modifier.size(PLAY_MARK * 0.55f),
                tint = Color.White
            )
        }
        // A wash at the bottom, so the name reads over a bright frame.
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.55f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.7f)
                    )
                )
        )
        reel.person?.let { who ->
            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(d.gapSm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Avatar(
                    person = Person(
                        id = who.uid,
                        name = who.fullname,
                        handle = "",
                        photo = who.profilePicture
                    ),
                    size = d.scaled(22)
                )
                Spacer(Modifier.width(d.gapXs))
                Text(
                    who.fullname.substringBefore(' ').ifBlank { who.fullname },
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/* ========================================================================= */
/*  The viewer                                                               */
/* ========================================================================= */

/**
 * The reels, full screen, one at a time, swiped upward.
 *
 * Opened at the reel that was tapped. One player plays whichever page has settled;
 * the pages either side show their thumbnails, so a swipe never reveals a black
 * page while the next video starts. The reels ahead are already loading by then -
 * see [ReelSession] for how far ahead, and why that depends on the network.
 */
@OptIn(UnstableApi::class)
@Composable
fun ReelsScreen(
    start: Int,
    onBack: () -> Unit,
    onOpenPerson: (uid: String, name: String, photo: String) -> Unit
) {
    SystemBarIcons(darkIcons = false)
    val d = IqTheme.dimens
    val context = LocalContext.current
    val token = remember { SessionStore(context).token }

    val reels = ReelsFeed.reels
    if (reels.isEmpty()) {
        // Nothing to show - a process restarted onto this screen with the feed
        // gone. Back to where the feed is loaded, rather than a black page.
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val session = remember { ReelSession(context) }
    DisposableEffect(session) { onDispose { session.release() } }

    // Opened onto reels kept from last time, or a feed gone stale: the current
    // ones are asked for now, and put after what is here rather than in its place.
    DisposableEffect(Unit) {
        ReelsFeed.viewerOpened()
        onDispose { ReelsFeed.viewerClosed() }
    }
    LaunchedEffect(token) { ReelsFeed.refresh(token) }

    // The ads between reels: which reel each one follows, and the reel the next one
    // will follow - counted from the one that was opened, so it is always five reels
    // watched and then an ad, wherever in the feed the watching began.
    val ads = remember { ReelAds(context) }
    DisposableEffect(ads) { onDispose { ads.release() } }
    val opened = remember { start.coerceIn(0, reels.lastIndex) }
    val placed = remember { mutableStateMapOf<String, NativeAd>() }
    var nextAdAfter by remember { mutableIntStateOf(opened + REELS_PER_AD - 1) }

    // What is swiped through. An ad has a page only once it has loaded, so there is
    // never a blank one waiting for it - and it is only ever put in ahead of where
    // the reader is, so nothing already on screen moves.
    val pages by remember {
        derivedStateOf {
            buildList<FeedPage> {
                ReelsFeed.reels.forEachIndexed { index, reel ->
                    add(FeedPage.Video(index, reel))
                    placed[reel.id]?.let { add(FeedPage.Sponsored(index, reel.id, it)) }
                }
            }
        }
    }

    val pager = rememberPagerState(initialPage = opened) { pages.size }
    var paused by remember { mutableStateOf(false) }
    // The page that plays: the one a swipe is going to, from the moment the
    // finger lets go, and otherwise the one at rest. It used to wait for the page
    // to finish sliding in - a few hundred milliseconds of a still picture after
    // every swipe, where other apps are already playing. While the finger is still
    // down nothing changes, so a swipe let go of halfway and sprung back starts
    // nothing.
    //
    // Only the start itself happens then, which is one word to a player already
    // holding its first frame. Everything else a new page sets off - handing
    // players to the reels around it, the preloading, more reels, an ad - waits
    // for [settled]: done while the page was still sliding, it was work on the
    // main thread in the middle of the animation, and the swipe stuttered.
    val dragged by pager.interactionSource.collectIsDraggedAsState()
    val goingTo = if (pager.isScrollInProgress && !dragged) pager.targetPage else pager.settledPage
    val here = pages.getOrNull(goingTo)
    val settled = pages.getOrNull(pager.settledPage)
    val onAd by rememberUpdatedState(here is FeedPage.Sponsored)

    // Every reel known to the preload manager, including each page as it arrives.
    LaunchedEffect(reels) { session.sync(reels) }

    // The page being gone to is the one that plays - see [goingTo]. Not the
    // current page: that changes the moment a swipe passes halfway, and starting a
    // video for a page that is then let go of and springs back would start and stop
    // it for nothing.
    LaunchedEffect(here?.key) {
        val page = here ?: return@LaunchedEffect
        paused = false
        when (page) {
            is FeedPage.Video -> session.startNow(page.index, reels)
            // The reel before an ad goes quiet under it.
            is FeedPage.Sponsored -> session.pause()
        }
    }

    // And once it is at rest, the players and the preloading around it.
    LaunchedEffect(settled?.key) {
        val page = settled as? FeedPage.Video ?: return@LaunchedEffect
        session.playAt(page.index, reels)
    }

    // More reels while the end is near, and again until they come.
    //
    // It used to ask once, as a page settled. If another load was going on at that
    // moment the ask was dropped, and so was one that failed for want of signal -
    // and with nothing left to settle on there was no second ask: the feed stopped
    // at the reel the reader was on. Now it keeps asking, a few seconds apart,
    // until there are reels enough ahead or the server says it has no more.
    LaunchedEffect(settled?.index) {
        val at = settled?.index ?: return@LaunchedEffect
        while (at >= ReelsFeed.reels.size - LOAD_WHEN_WITHIN && !ReelsFeed.ended) {
            ReelsFeed.loadMore(token)
            if (at >= ReelsFeed.reels.size - LOAD_WHEN_WITHIN) delay(LOAD_RETRY_MS)
        }
    }

    // The next ad, asked for a few reels before it is due: late enough to be fresh
    // when it is seen, early enough to be there by then.
    LaunchedEffect(settled?.key) {
        val at = settled?.index ?: return@LaunchedEffect
        if (at >= nextAdAfter - ASK_AHEAD) ads.load()
    }

    // And given its place once it arrives, while nothing is moving - a page put in
    // under a swipe would change what the finger was bringing up. One that comes
    // late goes after the reel being watched rather than nowhere.
    LaunchedEffect(settled?.key, ads.ready, pager.isScrollInProgress, reels.size) {
        if (settled !is FeedPage.Video || ads.ready == null) return@LaunchedEffect
        if (pager.isScrollInProgress) return@LaunchedEffect
        val after = maxOf(nextAdAfter, settled.index)
        val reel = reels.getOrNull(after) ?: return@LaunchedEffect
        ads.take()?.let {
            placed[reel.id] = it
            nextAdAfter = after + REELS_PER_AD
        }
    }

    // Quiet when the app is not on screen, and back where it was when it returns.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val watch = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> session.pause()
                Lifecycle.Event.ON_RESUME -> if (!paused && !onAd) session.resume()
                else -> Unit
            }
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch) }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        VerticalPager(
            state = pager,
            key = { pages[it].key },
            // The next page is composed before it is scrolled to - its frame laid
            // out and its thumbnail on it - so the first pixels of a swipe are a
            // picture rather than a page being built.
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val shown = pages[page]
            if (shown !is FeedPage.Video) {
                if (shown is FeedPage.Sponsored) ReelAdPage(shown.ad)
                return@VerticalPager
            }
            val reel = shown.reel
            val playing = page == pager.settledPage
            ReelPage(
                reel = reel,
                // The decoder's word once it has spoken for this reel, the
                // server's until then - never another reel's.
                ratio = session.ratios[reel.id] ?: reel.shape,
                // Every page within reach has a player of its own, prepared and
                // showing its first frame - so the page slides in with its picture
                // already on it, and starts the moment it settles.
                player = session.players[reel.id],
                videoReady = session.ready[reel.id] == true,
                paused = playing && paused,
                onTap = {
                    paused = !paused
                    if (paused) session.pause() else session.resume()
                },
                onOpenPerson = onOpenPerson
            )
        }

        Box(
            Modifier
                .statusBarsPadding()
                .padding(d.gapSm)
                .size(d.iconButtonLg)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.3f))
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center
        ) {
            Icon(IqIcons.ArrowBack, "Back", Modifier.size(d.icon), tint = Color.White)
        }
    }
}

/** One page of the viewer: a reel, or an ad between two of them. */
private sealed interface FeedPage {
    /** Its reel's place in the feed - for an ad, the reel it follows. */
    val index: Int

    /** What the pager knows it by, whatever is put in around it. */
    val key: String

    data class Video(override val index: Int, val reel: Reel) : FeedPage {
        override val key get() = reel.id
    }

    data class Sponsored(
        override val index: Int,
        val after: String,
        val ad: NativeAd
    ) : FeedPage {
        override val key get() = "ad after $after"
    }
}

/** An ad after every this many reels. */
private const val REELS_PER_AD = 5

/** How many reels before it is due the next ad is asked for. */
private const val ASK_AHEAD = 3

/** The next reels are fetched once the reader is this close to the last one. */
private const val LOAD_WHEN_WITHIN = 4

/** The wait before asking again, when asking did not bring more reels. */
private const val LOAD_RETRY_MS = 3_000L

@OptIn(UnstableApi::class)
@Composable
private fun ReelPage(
    reel: Reel,
    /** Width over height of this reel's video. */
    ratio: Float,
    player: Player?,
    /** This reel's own first frame has been drawn; until then, its thumbnail. */
    videoReady: Boolean,
    paused: Boolean,
    onTap: () -> Unit,
    onOpenPerson: (uid: String, name: String, photo: String) -> Unit
) {
    val d = IqTheme.dimens
    Box(
        Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTap
            )
    ) {
        // The video's own frame: the screen's width and the height its ratio gives
        // it, centred - or, for a video taller than the screen, the screen's height
        // and the width that gives. Laid out here from the reel's known shape, not
        // left to the player view, which learns a new video's shape only after the
        // video has started and meanwhile goes on using the last one's.
        //
        // The thumbnail and the video share this one frame. The thumbnail is
        // cropped into it rather than drawn at its own shape: Cloudflare's
        // thumbnails are not always the video's shape, and the gap between the two
        // was a picture that sat as a short wide band for a second and then
        // jumped to a tall one. Now the frame is the right shape from the first
        // moment, the thumbnail fills it without being stretched, and the first
        // video frame lands exactly on top of it.
        Box(
            Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .aspectRatio(ratio.coerceIn(0.3f, 3f))
        ) {
            // No thumbnail under the video: the frame stays black until this reel's
            // own first frame is drawn, and then the video simply appears.
            if (player != null) {
                AndroidView(
                    factory = { ctx ->
                        LayoutInflater.from(ctx).inflate(R.layout.reel_player, null) as PlayerView
                    },
                    // Attached at once, so the surface is ready, but not seen until
                    // the frame on it belongs to this reel - see ReelSession.shown.
                    // On the view itself rather than a Compose layer: a TextureView
                    // honours its own alpha without a second layer around it.
                    update = { view ->
                        view.player = player
                        view.alpha = if (videoReady) 1f else 0f
                    },
                    // Let go of the player as the page leaves, so the player can be
                    // handed to another page without two views drawing one video.
                    onRelease = { view -> view.player = null },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // A soft shade down the right edge, under the counters. White icons on a
        // white video - a wall, a sky, a screen recording - all but vanished,
        // and a shadow alone cannot rescue a white icon on a white field. Faded
        // in from the middle of the screen, so there is no visible edge to it.
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(RIGHT_SHADE)
                .background(
                    Brush.horizontalGradient(
                        0f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.4f)
                    )
                )
        )

        AnimatedVisibility(
            visible = paused,
            enter = fadeIn() + scaleIn(initialScale = 0.8f),
            exit = fadeOut() + scaleOut(targetScale = 0.8f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                Modifier
                    .size(d.scaled(72))
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.4f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(IqIcons.PlayArrow, "Play", Modifier.size(d.scaled(36)), tint = Color.White)
            }
        }

        // How it has been received: down the right side, centred top to bottom,
        // where a thumb holding the phone rests. Numbers and not buttons - liking
        // and commenting are not in the API yet, and a heart that does nothing
        // when pressed is worse than one that is not offered.
        Column(
            Modifier
                .align(Alignment.CenterEnd)
                .padding(end = d.gapSm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(d.gapLg)
        ) {
            Counter(IqIcons.Favorite, reel.likes, if (reel.liked) Color(0xFFFF2D63) else Color.White)
            Counter(IqIcons.ChatFilled, reel.comments, Color.White)
            Counter(IqIcons.EyeFilled, reel.views, Color.White)
        }

        // Who, and what they said, along the bottom, on a black wash that rises
        // from the bottom edge to just above the name.
        //
        // The wash belongs to the words rather than to the screen: it is drawn
        // behind this column, so it is exactly as tall as what it has to carry - a
        // name alone, or a name and three lines of caption - and never darkens
        // more of the video than the words need. Drawn before the paddings, so it
        // runs to the screen's edges and under the gesture bar, with the extra top
        // padding as the stretch where it fades in.
        //
        // The text keeps clear of the lane the counters run down, so a long
        // caption never slides under them; the wash does not need to.
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(
                    // Clear at the top of the rise, already well into black by
                    // the time it reaches the name, and nearly solid at the
                    // bottom edge - so the name sits on dark whatever the video
                    // has behind it, subtitles included.
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.3f to Color.Black.copy(alpha = 0.6f),
                        0.6f to Color.Black.copy(alpha = 0.8f),
                        1f to Color.Black.copy(alpha = 0.9f)
                    )
                )
                .navigationBarsPadding()
                .padding(
                    start = d.gutter,
                    end = COUNTER_SIZE + d.gapSm * 2,
                    top = WASH_RISE,
                    bottom = d.gapXl
                )
        ) {
            Column {
                reel.person?.let { who ->
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(d.radiusMd))
                            .clickable {
                                onOpenPerson(who.uid, who.fullname, who.profilePicture)
                            }
                            .padding(vertical = d.gapXs),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Avatar(
                            person = Person(
                                id = who.uid,
                                name = who.fullname,
                                handle = "",
                                photo = who.profilePicture
                            ),
                            size = AVATAR_SIZE
                        )
                        Spacer(Modifier.width(d.gapSm))
                        Text(
                            who.fullname,
                            style = MaterialTheme.typography.titleMedium.copy(shadow = TextShade),
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (reel.text.isNotBlank()) {
                    Spacer(Modifier.height(d.gapXs))
                    Text(
                        reel.text,
                        style = MaterialTheme.typography.bodyMedium.copy(shadow = TextShade),
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * One count on the right of a reel: its icon and its number, both shadowed.
 *
 * The shadow is what keeps white legible over a video that is white itself - a
 * sky, a wall, a shirt. Light on purpose: it should read as the icon standing off
 * the picture, not as a dark smudge around it.
 *
 * An icon has no shadow of its own to switch on, so it gets a copy of itself
 * underneath, dark, a little lower, and blurred. The blur exists from Android 12;
 * below that the copy is drawn sharp, which is still a shadow and still does the
 * job.
 */
@Composable
private fun Counter(icon: ImageVector, count: Int, tint: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Icon(
                icon,
                null,
                Modifier
                    .size(COUNTER_SIZE)
                    .offset(y = SHADOW_DROP)
                    .blur(SHADOW_BLUR),
                tint = Color.Black.copy(alpha = 0.55f)
            )
            Icon(icon, null, Modifier.size(COUNTER_SIZE), tint = tint)
        }
        Text(
            compact(count),
            style = MaterialTheme.typography.labelMedium.copy(shadow = TextShade),
            fontWeight = FontWeight.Bold,
            color = Color.White
        )
    }
}

/** The same light shadow under every word drawn over a reel. */
private val TextShade = Shadow(
    color = Color.Black.copy(alpha = 0.6f),
    offset = Offset(0f, 2f),
    blurRadius = 6f
)

/**
 * 950, 1.2K, 3.4M - the way every counter on every reel has always read.
 *
 * Never below zero. The feed has been seen sending a like count of -6, which can
 * only be a fault in how the server keeps the tally; a minus sign under a heart
 * says nothing anyone can use, so it is shown as none rather than as a number.
 */
private fun compact(count: Int): String {
    val n = count.coerceAtLeast(0)
    return when {
        n >= 1_000_000 -> "%.1fM".format(n / 1_000_000f).replace(".0M", "M")
        n >= 1_000 -> "%.1fK".format(n / 1_000f).replace(".0K", "K")
        else -> n.toString()
    }
}

/**
 * A reel's thumbnail, keyed by its address.
 *
 * `produceState` restarts its loader when the key changes but keeps the *value*
 * - it is remembered without a key. A page or card reused for a different reel
 * therefore went on holding the previous reel's picture, and the loader, seeing a
 * picture already there, never fetched the new one. Remembered against the URL,
 * a new reel starts from its own picture or from nothing, never from somebody
 * else's.
 */
@Composable
private fun rememberThumbnail(url: String): State<ImageBitmap?> {
    val picture = remember(url) { mutableStateOf(RemoteImage.peek(url, RemoteImage.PREVIEW_PX)) }
    LaunchedEffect(url) {
        if (picture.value == null && url.isNotBlank()) {
            picture.value = RemoteImage.load(url, targetPx = RemoteImage.PREVIEW_PX)
        }
    }
    return picture
}

/** Every card's width: with [CARD_HEIGHT], an upright 9:16 card. */
private val CARD_WIDTH = androidx.compose.ui.unit.Dp(96f)

/** Every card's height. */
private val CARD_HEIGHT = androidx.compose.ui.unit.Dp(170f)

/** How soft the pictures in the strip are: about half way to unreadable. */
private val CARD_BLUR = androidx.compose.ui.unit.Dp(6f)

/** The circle and arrow over each card in the strip. */
private val PLAY_MARK = androidx.compose.ui.unit.Dp(36f)

/** Where the wash under a reel's name starts to fade in, above the name. */
private val WASH_RISE = androidx.compose.ui.unit.Dp(48f)

/** The like, comment and view icons on the viewer. */
private val COUNTER_SIZE = androidx.compose.ui.unit.Dp(40f)

/** The poster's picture beside their name on the viewer. */
private val AVATAR_SIZE = androidx.compose.ui.unit.Dp(35f)

/** How far below the icon its shadow falls, and how soft it is. */
private val SHADOW_DROP = androidx.compose.ui.unit.Dp(1.5f)
private val SHADOW_BLUR = androidx.compose.ui.unit.Dp(4f)

/** How far in from the right edge the shade behind the counters reaches. */
private val RIGHT_SHADE = androidx.compose.ui.unit.Dp(120f)

/**
 * A reel's shape as the server describes it: its own width and height when both
 * came, the `ratio` field otherwise. The pair is the measurement; the ratio is a
 * number somebody computed from it, and may have been rounded or defaulted.
 */
private val Reel.shape: Float
    get() = if (width > 0 && height > 0) width.toFloat() / height else ratio
private const val CARDS_WHILE_LOADING = 5

/** How long the strip waits for the chat list before asking for new reels anyway. */
private const val SETTLE_WAIT_MS = 10_000L

/** And how long after the chat list is in. */
private const val AFTER_SETTLE_MS = 2_000L

/** How close to the end of the strip the next page is asked for. */
private const val MORE_WHEN_WITHIN = 2
