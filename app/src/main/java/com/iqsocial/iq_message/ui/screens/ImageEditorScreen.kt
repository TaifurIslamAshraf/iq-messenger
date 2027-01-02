package com.iqsocial.iq_message.ui.screens

import android.net.Uri
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import com.iqsocial.iq_message.data.media.BlurLayer
import com.iqsocial.iq_message.data.media.CropBox
import com.iqsocial.iq_message.data.media.DeviceGallery
import com.iqsocial.iq_message.data.media.EditHistory
import com.iqsocial.iq_message.data.media.EditMath
import com.iqsocial.iq_message.data.media.Frame
import com.iqsocial.iq_message.data.media.ImageEdit
import com.iqsocial.iq_message.data.media.ImageEditPainter
import com.iqsocial.iq_message.data.media.ImageEditorExporter
import com.iqsocial.iq_message.data.media.Layer
import com.iqsocial.iq_message.data.media.Movable
import com.iqsocial.iq_message.data.media.PenLayer
import com.iqsocial.iq_message.data.media.Placement
import com.iqsocial.iq_message.data.media.ShapeKind
import com.iqsocial.iq_message.data.media.ShapeLayer
import com.iqsocial.iq_message.data.media.Sticker
import com.iqsocial.iq_message.data.media.StickerArt
import com.iqsocial.iq_message.data.media.StickerLayer
import com.iqsocial.iq_message.data.media.Stickers
import com.iqsocial.iq_message.data.media.TextArt
import com.iqsocial.iq_message.data.media.TextBack
import com.iqsocial.iq_message.data.media.TextLayer
import com.iqsocial.iq_message.ui.icons.IqIcons
import com.iqsocial.iq_message.ui.theme.CallPanel
import com.iqsocial.iq_message.ui.theme.CallPanelSoft
import com.iqsocial.iq_message.ui.theme.Crimson
import com.iqsocial.iq_message.ui.theme.IqTheme
import kotlin.math.sqrt

/*
 * Drawing on a photo before it is sent.
 *
 * Not a screen of its own: it is what [VideoTrimScreen] shows for a photo, in the place
 * where it shows the handles for a video. The row of what was chosen and the button that
 * sends it are that screen's, and are the same ones whichever is being looked at.
 *
 * Four pieces, in the order they are stacked: the picture ([ImageEditor]), the tools over
 * the top of it ([ImageEditorTools]), what the tool in hand can be set to
 * ([ImageEditorOptions]), and what takes the whole screen for a moment
 * ([ImageEditorOverlay]). They share an [ImageEditorState].
 */

/**
 * What has been done to each photo, by its address.
 *
 * Belongs to whoever opened the screen, as the cuts of the videos do, so that going from
 * one photo to the next, or back to the tray for another, leaves all of it where it was.
 */
@Stable
class ImageEdits {
    private val all = mutableStateMapOf<Uri, EditHistory>()

    operator fun get(uri: Uri): EditHistory = all[uri] ?: EditHistory()

    /** Whether there is anything on it now. One undone back to nothing is sent as it is. */
    operator fun contains(uri: Uri): Boolean = !this[uri].now.isNone

    fun push(uri: Uri, next: ImageEdit) { all[uri] = this[uri].push(next) }
    fun undo(uri: Uri) { all[uri] = this[uri].undo() }
    fun redo(uri: Uri) { all[uri] = this[uri].redo() }
    fun clear() = all.clear()
}

enum class EditTool { None, Draw, Blur, Sticker, Text, Crop }

/** Null for the pen, which is a line and not a shape. */
private val MARKS: List<Triple<ShapeKind?, ImageVector, String>> = listOf(
    Triple(null, IqIcons.MarkPen, "Pen"),
    Triple(ShapeKind.Arrow, IqIcons.MarkArrow, "Arrow"),
    Triple(ShapeKind.Oval, IqIcons.MarkOval, "Circle"),
    Triple(ShapeKind.Box, IqIcons.MarkBox, "Rectangle")
)

private val COLOURS = listOf(
    Color(0xFFFF3B30) to "Red",
    Color(0xFFFFD60A) to "Yellow",
    Color(0xFF34C759) to "Green",
    Color(0xFF1E88FF) to "Blue",
    Color.White to "White",
    Color(0xFF121214) to "Black",
    Crimson to "Pink"
)

/** Against the longest edge of what is on the screen, so they feel the same after a crop. */
private val PEN_WIDTHS = listOf(0.005f, 0.009f, 0.015f, 0.026f)
private val BLUR_WIDTHS = listOf(0.03f, 0.055f, 0.09f, 0.14f)

/** The tool in hand, and what is being done with it. Nothing here is part of the photo yet. */
@Stable
class ImageEditorState {
    /** The photo on the screen, once it has been read. Without it there is no editing. */
    var painter by mutableStateOf<ImageEditPainter?>(null)
        internal set

    var tool by mutableStateOf(EditTool.None)
        internal set
    internal var mark by mutableStateOf<ShapeKind?>(null)
    internal var colour by mutableStateOf(COLOURS.first().first)
    internal var penWidth by mutableIntStateOf(1)
    internal var blurWidth by mutableIntStateOf(1)

    internal var textColour by mutableStateOf(Color.White)
    internal var textBack by mutableStateOf(TextBack.None)

    /** The mark under the finger. */
    internal var live by mutableStateOf<Layer?>(null)

    /** The sticker or the words last touched, which two fingers anywhere will turn. */
    internal var selected by mutableStateOf<Long?>(null)

    /** The same while it is being carried. */
    var held by mutableStateOf<Movable?>(null)
        internal set
    internal var overTrash by mutableStateOf(false)

    /**
     * Something is under a finger, and not on the photo until that is lifted. Send pressed
     * with another one just then would send the photo without it.
     *
     * Derived, as is [carrying], so that what asks is told when it begins and when it ends
     * and not at every step of the finger in between.
     */
    val busy by derivedStateOf { live != null || held != null }
    val carrying by derivedStateOf { held != null }
    internal var trash by mutableStateOf(Offset.Unspecified)

    /** The words being written, and where they will go. */
    internal var typing by mutableStateOf<TextLayer?>(null)

    /** Whether words are being written, which takes the whole screen. */
    val writing by derivedStateOf { typing != null }

    internal fun pick(next: EditTool) {
        tool = if (tool == next) EditTool.None else next
        selected = null
    }

    /** One step back out. False when there is nothing open, and the screen itself is next. */
    fun back(): Boolean {
        if (tool == EditTool.None && selected == null) return false
        tool = EditTool.None
        selected = null
        typing = null
        return true
    }

    /** Another photo, or a video. A brush stays in the hand; what was half done does not. */
    internal fun leave() {
        live = null
        held = null
        overTrash = false
        selected = null
        typing = null
        if (tool != EditTool.Draw && tool != EditTool.Blur) tool = EditTool.None
        // Off the screen first. What is being drawn right now keeps a hold of its own.
        val old = painter
        painter = null
        old?.photo?.recycle()
    }

    internal fun write(uri: Uri, edits: ImageEdits, existing: TextLayer? = null) {
        val photo = painter?.photo ?: return
        val now = edits[uri].now
        if (existing != null) {
            textColour = Color(existing.color)
            textBack = existing.back
        }
        selected = null
        typing = existing ?: TextLayer(
            id = now.nextId,
            text = "",
            color = textColour.toArgb(),
            back = textBack,
            center = now.frame.toPhoto(Offset(0.5f, 0.42f)),
            // A full line of it is a little narrower than the picture.
            size = now.frame.size(photo.size).width / (TextArt.WRAP + 2f) / Placement.unit(photo.size),
            degrees = upright(now.frame)
        )
        tool = EditTool.Text
    }

    internal fun written(uri: Uri, edits: ImageEdits, text: String) {
        val layer = typing ?: return
        val now = edits[uri].now
        val words = text.trim()
        typing = null
        tool = EditTool.None
        if (words.isEmpty()) {
            edits.push(uri, now.without(layer.id))
            return
        }
        edits.push(uri, now.with(layer.copy(text = words, color = textColour.toArgb(), back = textBack)))
        selected = layer.id
    }

    internal fun stick(uri: Uri, edits: ImageEdits, sticker: Sticker) {
        val photo = painter?.photo ?: return
        val now = edits[uri].now
        val zoom = Placement(now.frame, photo.size, Frame.FULL).zoom
        // A step aside for each, so that a second one is not lost on top of the first.
        val aside = 0.05f * (now.layers.count { it is StickerLayer } % 5)
        val layer = StickerLayer(
            id = now.nextId,
            sticker = sticker,
            center = now.frame.toPhoto(Offset(0.45f + aside, 0.4f + aside)),
            size = 0.2f * zoom / sqrt(StickerArt.aspect(sticker)),
            degrees = upright(now.frame)
        )
        edits.push(uri, now.with(layer))
        tool = EditTool.None
        selected = layer.id
    }

    /** Which way is up on the screen, for a photo that has been turned under it. */
    private fun upright(frame: Frame): Float = EditMath.settle(-90f * frame.turns)
}

/* -- the picture ----------------------------------------------------------- */

/**
 * The photo with everything on it, between the tools and the row underneath.
 *
 * It keeps clear of both, where a video goes under them: the corner of a photo is as
 * likely as anywhere to be what has to be marked.
 */
@Composable
internal fun BoxScope.ImageEditor(
    uri: Uri,
    edits: ImageEdits,
    state: ImageEditorState,
    enabled: Boolean,
    /** How much of the top and of the bottom is taken, in pixels, bars of the phone and all. */
    top: Int,
    bottom: Int
) {
    val context = LocalContext.current
    var broken by remember { mutableStateOf(false) }
    var room by remember { mutableStateOf(IntSize.Zero) }

    DisposableEffect(uri) { onDispose { state.leave() } }
    LaunchedEffect(uri) {
        val photo = ImageEditorExporter.open(context, uri)
        if (photo == null) broken = true else state.painter = ImageEditPainter(photo)
        // What the bubble opens on, when this goes as it is.
        DeviceGallery.preview(context, uri)
    }

    val haptics = LocalHapticFeedback.current
    LaunchedEffect(state.overTrash) {
        if (state.overTrash) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    val place: () -> Placement? = place@{
        val photo = state.painter?.photo ?: return@place null
        val area = Rect(0f, top.toFloat(), room.width.toFloat(), (room.height - bottom).toFloat())
        val frame = edits[uri].now.frame
        Placement(frame, photo.size, Placement.fit(frame.size(photo.size), area))
            .takeIf { it.view.width >= 1f && it.view.height >= 1f }
    }
    val where by rememberUpdatedState(place)

    if (state.painter == null) {
        val density = LocalDensity.current
        Box(
            Modifier
                .fillMaxSize()
                .padding(with(density) { PaddingValues(top = top.toDp(), bottom = bottom.toDp()) })
        ) { Waiting(uri, broken) }
    }

    Canvas(
        Modifier
            .fillMaxSize()
            .onSizeChanged { room = it }
            .semantics { contentDescription = "Photo" }
            .pointerInput(uri, state.tool, enabled) {
                if (!enabled) return@pointerInput
                val slop = viewConfiguration.touchSlop
                val slack = 10f * density
                val near = 52f * density
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val painter = state.painter ?: return@awaitEachGesture
                    val at = where() ?: return@awaitEachGesture
                    when (state.tool) {
                        EditTool.Draw, EditTool.Blur -> drawMark(down, uri, edits, state, at)
                        EditTool.None -> carry(down, uri, edits, state, painter, at, slop, slack, near)
                        // Past the tray is out of it.
                        else -> state.back()
                    }
                }
            }
    ) {
        val painter = state.painter ?: return@Canvas
        val at = place() ?: return@Canvas
        var shown = edits[uri].now
        state.live?.let { shown = shown.with(it) }
        // Being written over again, in the box over the top of this.
        state.typing?.let { shown = shown.without(it.id) }
        painter.draw(drawContext.canvas.nativeCanvas, at, shown, state.held)
        val chosen = state.held ?: shown.movable(state.selected)
        if (chosen != null) outline(painter, at, chosen, state.overTrash)
    }
}

/** What the tray had of it, until it has been read, or for good when it cannot be. */
@Composable
private fun Waiting(uri: Uri, broken: Boolean) {
    val context = LocalContext.current
    val picture by produceState(DeviceGallery.peek(uri), uri, broken) {
        if (value == null) value = DeviceGallery.thumbnail(context, uri)
        if (broken) DeviceGallery.preview(context, uri)?.let { value = it }
    }
    picture?.let {
        Image(
            bitmap = it,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize()
        )
    }
}

private fun DrawScope.outline(painter: ImageEditPainter, at: Placement, layer: Movable, going: Boolean) {
    val size = painter.sizeOf(layer) * at.scale
    val gap = 6f * density
    val middle = at.toView(layer.center)
    val box = Size(size.width + 2 * gap, size.height + 2 * gap)
    val corner = Offset(middle.x - box.width / 2f, middle.y - box.height / 2f)
    rotate(layer.degrees + 90f * at.frame.turns, middle) {
        // Dark under light, to be seen on anything.
        drawRoundRect(
            Color.Black.copy(alpha = 0.35f), corner, box, CornerRadius(gap), Stroke(3f * density)
        )
        drawRoundRect(
            if (going) Crimson else Color.White, corner, box, CornerRadius(gap), Stroke(1.5f * density)
        )
    }
}

/** One stroke, shape or streak of mosaic, from the finger going down to it coming up. */
private suspend fun AwaitPointerEventScope.drawMark(
    down: PointerInputChange,
    uri: Uri,
    edits: ImageEdits,
    state: ImageEditorState,
    at: Placement
) {
    val now = edits[uri].now
    val id = now.nextId
    val start = at.toPhoto(down.position)
    val colour = state.colour.toArgb()
    val blur = state.tool == EditTool.Blur
    val kind = state.mark
    val width = at.zoom * if (blur) BLUR_WIDTHS[state.blurWidth] else PEN_WIDTHS[state.penWidth]

    fun layer(points: List<Offset>, end: Offset): Layer = when {
        blur -> BlurLayer(id, points, width)
        kind == null -> PenLayer(id, points, colour, width)
        else -> ShapeLayer(id, kind, start, end, colour, width)
    }

    var points = listOf(start)
    var last = down.position
    var far = 0f
    down.consume()
    try {
        if (blur || kind == null) state.live = layer(points, start)
        while (true) {
            val event = awaitPointerEvent()
            // A second finger is not drawing, and neither was the first.
            if (event.changes.count { it.pressed } > 1) return
            val change = event.changes.firstOrNull { it.id == down.id } ?: return
            val fresh = (change.historical.map { it.position } + change.position)
                .filter { p -> ((p - last).getDistance() >= MIN_STEP).also { if (it) last = p } }
            far = maxOf(far, (change.position - down.position).getDistance())
            change.consume()
            if (fresh.isNotEmpty()) {
                points = points + fresh.map(at::toPhoto)
                state.live = layer(points, points.last())
            }
            if (!change.pressed) break
        }
        val made = layer(points, points.last())
        // A tap leaves a dot of the pen, but there is no such thing as a dot of an arrow.
        val meant = made !is ShapeLayer || far > MIN_SHAPE * density
        if (meant && EditMath.shows(made, now.frame.crop)) edits.push(uri, now.with(made))
    } finally {
        state.live = null
    }
}

/** Picks up a sticker or words: one finger carries, two turn and stretch, the bin takes. */
private suspend fun AwaitPointerEventScope.carry(
    down: PointerInputChange,
    uri: Uri,
    edits: ImageEdits,
    state: ImageEditorState,
    painter: ImageEditPainter,
    at: Placement,
    slop: Float,
    slack: Float,
    near: Float
) {
    val now = edits[uri].now
    val hit = painter.at(now, at.toPhoto(down.position), slack / at.scale)
    val before = state.selected
    // Two fingers rarely both fit on a small sticker, so beside the chosen one will do.
    var item: Movable = hit ?: now.movable(before) ?: run {
        state.selected = null
        return
    }
    state.selected = item.id
    down.consume()

    val limits = if (item is TextLayer) 0.012f..0.5f else 0.04f..1.6f
    var gone = Offset.Zero
    var moving = false
    try {
        while (true) {
            val event = awaitPointerEvent()
            val fingers = event.changes.filter { it.pressed }
            if (fingers.isEmpty()) break
            val pan = event.calculatePan()
            gone += pan
            val was = moving
            if (fingers.size > 1 || (hit != null && gone.getDistance() > slop)) moving = true
            if (moving) {
                // What it took to be sure it was a drag is not lost from it.
                val by = if (was) pan else gone
                item = item.placed(
                    at.toPhoto(at.toView(item.center) + by),
                    (item.size * event.calculateZoom())
                        .coerceIn(limits.start * at.zoom, limits.endInclusive * at.zoom),
                    item.degrees + event.calculateRotation()
                )
                state.held = item
                state.overTrash = fingers.size == 1 && state.trash != Offset.Unspecified &&
                    (fingers.first().position - state.trash).getDistance() < near
            }
            event.changes.forEach { it.consume() }
        }
        when {
            moving && state.overTrash -> {
                edits.push(uri, now.without(item.id))
                state.selected = null
            }

            moving -> edits.push(
                uri,
                now.with(
                    item.placed(
                        EditMath.inside(item.center, now.frame.crop), item.size, EditMath.settle(item.degrees)
                    )
                )
            )

            hit == null -> state.selected = null
            hit is TextLayer && before == hit.id -> state.write(uri, edits, hit)
        }
    } finally {
        state.held = null
        state.overTrash = false
    }
}

/** How far a finger goes before it is a new point of a line, in pixels. */
private const val MIN_STEP = 2f

/** And how far before a shape was meant, in dp. */
private const val MIN_SHAPE = 8f

/* -- the tools ------------------------------------------------------------- */

/** The row over the top of the photo, beside the button that closes it. */
@Composable
internal fun RowScope.ImageEditorTools(
    uri: Uri,
    edits: ImageEdits,
    state: ImageEditorState,
    enabled: Boolean
) {
    val history = edits[uri]
    val ready = enabled && state.painter != null

    ToolButton(IqIcons.Undo, "Undo", ready && history.canUndo) {
        state.selected = null
        edits.undo(uri)
    }
    ToolButton(IqIcons.Redo, "Redo", ready && history.canRedo) {
        state.selected = null
        edits.redo(uri)
    }
    ToolButton(IqIcons.Crop, "Crop and rotate", ready) { state.pick(EditTool.Crop) }
    ToolButton(IqIcons.Mosaic, "Blur", ready, state.tool == EditTool.Blur) { state.pick(EditTool.Blur) }
    ToolButton(IqIcons.Edit, "Draw", ready, state.tool == EditTool.Draw) { state.pick(EditTool.Draw) }
    ToolButton(IqIcons.Sticker, "Stickers", ready, state.tool == EditTool.Sticker) {
        state.pick(EditTool.Sticker)
    }
    ToolButton(IqIcons.Letters, "Text", ready) { state.write(uri, edits) }
}

@Composable
private fun RowScope.ToolButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    on: Boolean = false,
    onClick: () -> Unit
) {
    val d = IqTheme.dimens
    // Shared out rather than a size each: there are eight across, on the narrowest phone too.
    Box(
        Modifier
            .weight(1f)
            .height(d.touchTarget)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label; selected = on },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(d.scaled(38))
                .clip(CircleShape)
                .background(if (on) Crimson else Glass),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon, null, Modifier.size(d.icon),
                tint = Color.White.copy(alpha = if (enabled) 1f else 0.35f)
            )
        }
    }
}

/** What the brush in hand can be set to. Over the row of what was chosen. */
@Composable
internal fun ImageEditorOptions(state: ImageEditorState, enabled: Boolean) {
    val d = IqTheme.dimens
    if (state.painter == null || (state.tool != EditTool.Draw && state.tool != EditTool.Blur)) return
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = d.gutterTight)
            .padding(bottom = d.gapMd)
            .clip(RoundedCornerShape(d.radiusLg))
            .background(CallPanel)
            // Between two buttons is not the picture.
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(horizontal = d.gapSm, vertical = d.gapXs)
    ) {
        if (state.tool == EditTool.Draw) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                MARKS.forEach { (kind, icon, label) ->
                    val on = state.mark == kind
                    Cell(label, on, enabled, { state.mark = kind }) {
                        Box(
                            Modifier
                                .size(d.scaled(34))
                                .clip(CircleShape)
                                .background(if (on) Crimson else Color.Transparent),
                            contentAlignment = Alignment.Center
                        ) { Icon(icon, null, Modifier.size(d.icon), tint = Color.White) }
                    }
                }
                Divider()
                Widths(state.penWidth, enabled, state.colour) { state.penWidth = it }
            }
            Colours(state.colour, enabled) { state.colour = it }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    IqIcons.Mosaic, null,
                    Modifier.padding(horizontal = d.gapSm).size(d.icon), tint = Color.White
                )
                Text(
                    "Paint over what to hide",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    maxLines = 1,
                    modifier = Modifier.weight(4f)
                )
                Widths(state.blurWidth, enabled, Color.White) { state.blurWidth = it }
            }
        }
    }
}

@Composable
private fun Divider() {
    val d = IqTheme.dimens
    Box(
        Modifier
            .padding(horizontal = d.gapXs)
            .width(d.scaled(1))
            .height(d.iconSm)
            .background(Color.White.copy(alpha = 0.2f))
    )
}

@Composable
private fun RowScope.Cell(
    label: String,
    on: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        Modifier
            .weight(1f)
            .height(IqTheme.dimens.scaled(42))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .semantics { contentDescription = label; selected = on },
        contentAlignment = Alignment.Center,
        content = content
    )
}

@Composable
private fun RowScope.Widths(at: Int, enabled: Boolean, colour: Color, onPick: (Int) -> Unit) {
    val d = IqTheme.dimens
    listOf(6, 10, 15, 21).forEachIndexed { i, dot ->
        Cell("Thickness ${i + 1}", i == at, enabled, { onPick(i) }) {
            Box(
                Modifier
                    .size(d.scaled(31))
                    .clip(CircleShape)
                    .then(
                        if (i == at) Modifier.border(d.scaled(2), Crimson, CircleShape) else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .size(d.scaled(dot))
                        .clip(CircleShape)
                        .background(colour)
                        .border(d.scaled(1), Color.White.copy(alpha = 0.5f), CircleShape)
                )
            }
        }
    }
}

@Composable
private fun Colours(at: Color, enabled: Boolean, onPick: (Color) -> Unit) {
    val d = IqTheme.dimens
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        COLOURS.forEach { (colour, name) ->
            val on = colour == at
            Cell(name, on, enabled, { onPick(colour) }) {
                Box(
                    Modifier
                        .size(d.scaled(if (on) 32 else 26))
                        .clip(CircleShape)
                        .background(Color.White)
                        .padding(d.scaled(if (on) 3 else 2))
                        .clip(CircleShape)
                        .background(colour)
                )
            }
        }
    }
}

/* -- over the whole of it -------------------------------------------------- */

/** Last in the stack: the bin, and the tools that need the whole screen. */
@Composable
internal fun BoxScope.ImageEditorOverlay(uri: Uri, edits: ImageEdits, state: ImageEditorState) {
    val painter = state.painter ?: return
    if (state.carrying) Trash(state)
    when (state.tool) {
        EditTool.Crop -> CropSheet(uri, edits, state, painter)
        EditTool.Sticker -> StickerTray { state.stick(uri, edits, it) }
        EditTool.Text -> state.typing?.let { TextSheet(it, state) { words -> state.written(uri, edits, words) } }
        else -> Unit
    }
}

@Composable
private fun BoxScope.Trash(state: ImageEditorState) {
    val d = IqTheme.dimens
    Box(
        Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(bottom = d.gapXl)
            .onGloballyPositioned { state.trash = it.boundsInRoot().center }
            .size(d.scaled(if (state.overTrash) 72 else 58))
            .clip(CircleShape)
            .background(if (state.overTrash) Color(0xFFFF3B30) else Color(0xFFFF3B30).copy(alpha = 0.6f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(IqIcons.Trash, "Drag here to delete", Modifier.size(d.iconLg), tint = Color.White)
    }
}

@Composable
private fun BoxScope.StickerTray(onPick: (Sticker) -> Unit) {
    val d = IqTheme.dimens
    var tab by remember { mutableIntStateOf(0) }
    val groups = remember {
        Stickers.groups.map { it.label to it.stickers.filter(StickerArt::canDraw) }
    }
    // Clear of the button that closes the tray: that is the picture above it, and Back.
    Column(
        Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = d.sheetRadius, topEnd = d.sheetRadius))
            .background(CallPanel)
            .pointerInput(Unit) { detectTapGestures { } }
            .navigationBarsPadding()
            .padding(top = d.gapMd)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = d.gapSm),
            horizontalArrangement = Arrangement.spacedBy(d.gapXs)
        ) {
            groups.forEachIndexed { i, (label, _) ->
                Text(
                    label,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(if (i == tab) Crimson else Color.Transparent)
                        .clickable { tab = i }
                        .padding(vertical = d.gapSm)
                )
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(6),
            modifier = Modifier.fillMaxWidth().height(d.scaled(250)),
            contentPadding = PaddingValues(d.gapMd),
            horizontalArrangement = Arrangement.spacedBy(d.gapXs),
            verticalArrangement = Arrangement.spacedBy(d.gapXs)
        ) {
            items(groups[tab].second) { sticker ->
                Box(
                    Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(d.radiusSm))
                        .clickable { onPick(sticker) },
                    contentAlignment = Alignment.Center
                ) {
                    when (sticker) {
                        is Sticker.Emoji -> Text(sticker.text, fontSize = 32.sp)
                        is Sticker.Drawn -> Canvas(
                            Modifier.fillMaxSize().semantics { contentDescription = sticker.art.label }
                        ) {
                            val canvas = drawContext.canvas.nativeCanvas
                            canvas.save()
                            canvas.translate(size.width / 2f, size.height / 2f)
                            StickerArt.draw(canvas, sticker, size.width * 0.74f / StickerArt.aspect(sticker))
                            canvas.restore()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TextSheet(layer: TextLayer, state: ImageEditorState, onDone: (String) -> Unit) {
    val d = IqTheme.dimens
    var value by remember { mutableStateOf(TextFieldValue(layer.text, TextRange(layer.text.length))) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val view = LocalView.current
    LaunchedEffect(Unit) {
        // Or the keyboard's height is not told to a window that draws under the bars.
        (view.parent as? DialogWindowProvider)?.window
            ?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        focus.requestFocus()
        keyboard?.show()
    }

    val back = when (state.textBack) {
        TextBack.None -> Color.Transparent
        TextBack.Solid -> state.textColour
        TextBack.Soft -> Color.Black.copy(alpha = 0.55f)
    }
    val ink = if (state.textBack == TextBack.Solid) Color(TextArt.on(state.textColour.toArgb()))
    else state.textColour

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.75f))
            .pointerInput(Unit) { detectTapGestures { onDone(value.text) } }
            .statusBarsPadding()
            .displayCutoutPadding()
    ) {
        Row(
            Modifier.fillMaxWidth().height(topRow(d)).padding(horizontal = d.gapSm),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Shows what it is set to, and goes on to the next.
            Box(
                Modifier
                    .size(d.touchTarget)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) {
                        val all = TextBack.entries
                        state.textBack = all[(state.textBack.ordinal + 1) % all.size]
                    }
                    .semantics { contentDescription = "Text background: ${state.textBack.name}" },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "A",
                    style = MaterialTheme.typography.titleMedium,
                    color = when (state.textBack) {
                        TextBack.Solid -> Color.Black
                        else -> Color.White
                    },
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .width(d.scaled(32))
                        .clip(RoundedCornerShape(d.scaled(8)))
                        .background(
                            when (state.textBack) {
                                TextBack.None -> Color.Transparent
                                TextBack.Solid -> Color.White
                                TextBack.Soft -> Color.White.copy(alpha = 0.3f)
                            }
                        )
                        .border(d.scaled(2), Color.White, RoundedCornerShape(d.scaled(8)))
                        .padding(vertical = d.gapXs)
                )
            }
            Text(
                "Done",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Crimson)
                    .clickable { onDone(value.text) }
                    .padding(horizontal = d.gapLg, vertical = d.gapSm)
            )
        }

        Box(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = d.gutter),
            contentAlignment = Alignment.Center
        ) {
            BasicTextField(
                value = value,
                onValueChange = { if (it.text.length <= MAX_TEXT) value = it },
                textStyle = TextStyle(
                    color = ink,
                    fontSize = 28.sp,
                    lineHeight = 34.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                ),
                cursorBrush = SolidColor(if (state.textBack == TextBack.Solid) ink else Crimson),
                modifier = Modifier
                    .focusRequester(focus)
                    .clip(RoundedCornerShape(d.radiusSm))
                    .background(back)
                    .padding(horizontal = d.gapMd, vertical = d.gapSm)
                    .semantics { contentDescription = "Text to put on the photo" }
            )
        }

        // Stands on the keyboard, or on the phone's own bar while there is none.
        Box(
            Modifier
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = d.gutterTight, vertical = d.gapSm)
                .clip(RoundedCornerShape(d.radiusLg))
                .background(CallPanel)
                // Between two colours is not the photo, where a tap is Done.
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = d.gapSm, vertical = d.gapXs)
        ) {
            Colours(state.textColour, enabled = true) { state.textColour = it }
        }
    }
}

/** More than this would not be read off a photo. */
private const val MAX_TEXT = 300

/* -- crop and turn --------------------------------------------------------- */

private enum class CropShape(val label: String) { Free("Free"), Original("Original"), Square("1:1") }

/**
 * The whole photo with a box on it, whatever was cropped off before.
 *
 * Nothing is thrown away by a crop until the photo is sent, so the box can always be
 * pulled out again to what it left out.
 */
@Composable
private fun CropSheet(uri: Uri, edits: ImageEdits, state: ImageEditorState, painter: ImageEditPainter) {
    val d = IqTheme.dimens
    val began = remember { edits[uri].now }
    val first = remember { Frame(turns = began.frame.turns).fromPhoto(began.frame.crop) }
    var turns by remember { mutableIntStateOf(began.frame.turns) }
    var box by remember { mutableStateOf(first) }
    var shape by remember { mutableStateOf(CropShape.Free) }
    var room by remember { mutableStateOf(IntSize.Zero) }

    fun whole() = Frame(turns = turns)
    fun shown() = whole().size(painter.photo.size)
    fun ratio(): Float? = when (shape) {
        CropShape.Free -> null
        CropShape.Original -> 1f
        CropShape.Square -> CropBox.ratioFor(1f, shown())
    }
    fun view() = Placement.fit(shown(), Rect(0f, 0f, room.width.toFloat(), room.height.toFloat()))

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { } }
            .statusBarsPadding()
            .displayCutoutPadding()
            .navigationBarsPadding()
    ) {
        Canvas(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(d.gapXl)
                .onSizeChanged { room = it }
                // The corners start where the back gesture does.
                .systemGestureExclusion()
                .semantics { contentDescription = "Crop, drag the corners" }
                .pointerInput(Unit) {
                    val reach = 36f * density
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val area = view()
                        if (area.width < 1f || area.height < 1f) return@awaitEachGesture
                        val from = box
                        fun spot(c: CropBox.Corner) = Offset(
                            area.left + (if (c.left) from.left else from.right) * area.width,
                            area.top + (if (c.top) from.top else from.bottom) * area.height
                        )
                        val corner = CropBox.Corner.entries
                            .minBy { (spot(it) - down.position).getDistance() }
                            .takeIf { (spot(it) - down.position).getDistance() < reach }
                        val on = Offset(
                            (down.position.x - area.left) / area.width,
                            (down.position.y - area.top) / area.height
                        )
                        if (corner == null && !from.contains(on)) return@awaitEachGesture
                        down.consume()
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            // From where it began and not from the last step, so a corner
                            // that was stopped by the edge is under the finger again when
                            // the finger comes back.
                            val by = change.position - down.position
                            val part = Offset(by.x / area.width, by.y / area.height)
                            box = if (corner != null) CropBox.resize(from, corner, part, ratio())
                            else CropBox.move(from, part)
                            change.consume()
                            if (!change.pressed) break
                        }
                    }
                }
        ) {
            val area = view()
            if (area.width < 1f || area.height < 1f) return@Canvas
            painter.draw(
                drawContext.canvas.nativeCanvas,
                Placement(whole(), painter.photo.size, area),
                began
            )
            cropBox(
                area,
                Rect(
                    area.left + box.left * area.width, area.top + box.top * area.height,
                    area.left + box.right * area.width, area.top + box.bottom * area.height
                )
            )
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = d.gutterTight),
            horizontalArrangement = Arrangement.spacedBy(d.gapSm, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(d.touchTarget)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) {
                        turns = (turns + 1) % 4
                        box = CropBox.turned(box)
                    }
                    .semantics { contentDescription = "Rotate" },
                contentAlignment = Alignment.Center
            ) { Icon(IqIcons.RotateRight, null, Modifier.size(d.iconLg), tint = Color.White) }
            CropShape.entries.forEach { s ->
                Text(
                    s.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (s == shape) Crimson else CallPanelSoft)
                        .clickable {
                            shape = s
                            ratio()?.let { box = CropBox.largest(it) }
                        }
                        .padding(horizontal = d.gapLg, vertical = d.gapSm)
                )
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = d.gutterTight, vertical = d.gapMd),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Cancel",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable { state.back() }
                    .padding(horizontal = d.gapLg, vertical = d.gapSm)
            )
            Text(
                "Done",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Crimson)
                    .clickable {
                        if (box != first || turns != began.frame.turns) {
                            val crop = whole().toPhoto(CropBox.snapped(box))
                            edits.push(uri, began.copy(frame = Frame.of(crop, turns)))
                        }
                        state.back()
                    }
                    .padding(horizontal = d.gapLg, vertical = d.gapSm)
            )
        }
    }
}

private fun DrawScope.cropBox(area: Rect, box: Rect) {
    val dim = Color.Black.copy(alpha = 0.6f)
    drawRect(dim, area.topLeft, Size(area.width, box.top - area.top))
    drawRect(dim, Offset(area.left, box.bottom), Size(area.width, area.bottom - box.bottom))
    drawRect(dim, Offset(area.left, box.top), Size(box.left - area.left, box.height))
    drawRect(dim, Offset(box.right, box.top), Size(area.right - box.right, box.height))

    val thin = Color.White.copy(alpha = 0.4f)
    for (i in 1..2) {
        val x = box.left + box.width * i / 3f
        val y = box.top + box.height * i / 3f
        drawLine(thin, Offset(x, box.top), Offset(x, box.bottom), density)
        drawLine(thin, Offset(box.left, y), Offset(box.right, y), density)
    }
    drawRect(Color.White, box.topLeft, box.size, style = Stroke(1.5f * density))

    val arm = minOf(22f * density, box.width / 2f, box.height / 2f)
    CropBox.Corner.entries.forEach { c ->
        val at = Offset(if (c.left) box.left else box.right, if (c.top) box.top else box.bottom)
        val x = if (c.left) arm else -arm
        val y = if (c.top) arm else -arm
        drawLine(Color.White, at, Offset(at.x + x, at.y), 5f * density, StrokeCap.Round)
        drawLine(Color.White, at, Offset(at.x, at.y + y), 5f * density, StrokeCap.Round)
    }
}
