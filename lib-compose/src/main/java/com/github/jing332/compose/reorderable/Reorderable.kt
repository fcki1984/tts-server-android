package com.github.jing332.compose.reorderable

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

data class ItemPosition(
    val index: Int,
    val key: Any?,
)

@Stable
abstract class ReorderableState<T>(
    private val scope: CoroutineScope,
    private val maxScrollPerFrame: Float,
    private val onMove: (fromIndex: ItemPosition, toIndex: ItemPosition) -> Unit,
    private val canDragOver: ((draggedOver: ItemPosition, dragging: ItemPosition) -> Boolean)?,
    private val onDragEnd: ((startIndex: Int, endIndex: Int) -> Unit)?,
) {
    var draggingItemIndex by mutableStateOf<Int?>(null)
        protected set

    var draggingItemKey by mutableStateOf<Any?>(null)
        protected set

    private var draggingLayoutInfo: T? = null
    private var draggingDelta by mutableStateOf(Offset.Zero)
    private var draggingStartIndex: Int? = null

    internal val interactions = Channel<DragEvent>(Channel.UNLIMITED)
    internal var listWindowOffsetY by mutableFloatStateOf(0f)

    private var autoscrollJob: Job? = null

    val draggingItemTop: Float
        get() = draggingLayoutInfo?.let { info ->
            val currentOffset = findItemByKey(draggingItemKey)?.itemTop ?: info.itemTop
            (info.itemTop - currentOffset) + draggingDelta.y
        } ?: 0f

    val draggingItemLeft: Float
        get() = draggingLayoutInfo?.let { info ->
            val currentOffset = findItemByKey(draggingItemKey)?.itemLeft ?: info.itemLeft
            (info.itemLeft - currentOffset) + draggingDelta.x
        } ?: 0f

    abstract val isVerticalScroll: Boolean
    protected abstract val visibleItemsInfo: List<T>
    protected abstract val viewportStartOffset: Int
    protected abstract val viewportEndOffset: Int
    protected abstract val T.itemIndex: Int
    protected abstract val T.itemKey: Any
    protected abstract val T.itemTop: Int
    protected abstract val T.itemBottom: Int
    protected abstract val T.itemLeft: Int
    protected abstract val T.itemRight: Int
    protected abstract suspend fun scrollBy(delta: Float): Float

    private fun findItemByKey(key: Any?): T? =
        if (key == null) null else visibleItemsInfo.firstOrNull { it.itemKey == key }

    internal fun onDragStart(offsetX: Int, offsetY: Int): Boolean {
        val hit = visibleItemsInfo.firstOrNull { item ->
            if (isVerticalScroll) {
                offsetY in item.itemTop..item.itemBottom
            } else {
                offsetX in item.itemLeft..item.itemRight
            }
        } ?: return false

        draggingLayoutInfo = hit
        draggingItemIndex = hit.itemIndex
        draggingStartIndex = hit.itemIndex
        draggingItemKey = hit.itemKey
        draggingDelta = Offset.Zero
        return true
    }

    internal fun onDrag(offsetX: Int, offsetY: Int) {
        if (draggingItemKey == null) return
        draggingDelta = Offset(draggingDelta.x + offsetX, draggingDelta.y + offsetY)

        val currentItem = findItemByKey(draggingItemKey) ?: return
        val startOffsetY = draggingItemTop + currentItem.itemTop
        val endOffsetY = startOffsetY + (currentItem.itemBottom - currentItem.itemTop)
        val middleY = (startOffsetY + endOffsetY) / 2f

        val targetItem = visibleItemsInfo.firstOrNull { item ->
            item.itemKey != currentItem.itemKey &&
                middleY.toInt() in item.itemTop..item.itemBottom &&
                (canDragOver?.invoke(
                    ItemPosition(item.itemIndex, item.itemKey),
                    ItemPosition(currentItem.itemIndex, currentItem.itemKey)
                ) ?: true)
        }

        if (targetItem != null) {
            val fromPos = ItemPosition(currentItem.itemIndex, currentItem.itemKey)
            val toPos = ItemPosition(targetItem.itemIndex, targetItem.itemKey)
            onMove(fromPos, toPos)
            draggingItemIndex = targetItem.itemIndex
        }

        val overscroll = calcAutoScrollOffset(startOffsetY, endOffsetY)
        if (overscroll != 0f) {
            startAutoScroll()
        }
    }

    internal fun onDragCanceled() {
        val startIdx = draggingStartIndex
        val endIdx = draggingItemIndex
        autoscrollJob?.cancel()
        autoscrollJob = null
        draggingLayoutInfo = null
        draggingItemIndex = null
        draggingStartIndex = null
        draggingItemKey = null
        draggingDelta = Offset.Zero
        if (startIdx != null && endIdx != null) {
            onDragEnd?.invoke(startIdx, endIdx)
        }
    }

    private fun calcAutoScrollOffset(startOffset: Float, endOffset: Float): Float {
        val viewportSize = (viewportEndOffset - viewportStartOffset).coerceAtLeast(1)
        val threshold = (viewportSize * 0.15f).coerceAtLeast(64f)
        val topDist = startOffset - viewportStartOffset
        val bottomDist = viewportEndOffset - endOffset
        return when {
            topDist < threshold && draggingDelta.y < 0f -> {
                val factor = ((threshold - topDist) / threshold).coerceIn(0f, 1f)
                -maxScrollPerFrame * factor
            }

            bottomDist < threshold && draggingDelta.y > 0f -> {
                val factor = ((threshold - bottomDist) / threshold).coerceIn(0f, 1f)
                maxScrollPerFrame * factor
            }

            else -> 0f
        }
    }

    private fun startAutoScroll() {
        if (autoscrollJob?.isActive == true) return
        autoscrollJob = scope.launch {
            while (draggingItemKey != null) {
                val currentItem = findItemByKey(draggingItemKey) ?: break
                val startY = draggingItemTop + currentItem.itemTop
                val endY = startY + (currentItem.itemBottom - currentItem.itemTop)
                val scroll = calcAutoScrollOffset(startY, endY)
                if (abs(scroll) < 0.5f) break

                withFrameMillis { }
                val consumed = scrollBy(scroll)
                if (consumed == 0f || sign(consumed) != sign(scroll)) break
                draggingDelta = Offset(draggingDelta.x, draggingDelta.y + consumed)
            }
        }
    }

    internal sealed interface DragEvent {
        data class Start(val x: Int, val y: Int) : DragEvent
        data class Move(val dx: Int, val dy: Int) : DragEvent
        data object End : DragEvent
    }
}

@Stable
class ReorderableLazyListState(
    val listState: LazyListState,
    scope: CoroutineScope,
    maxScrollPerFrame: Float,
    onMove: (fromIndex: ItemPosition, toIndex: ItemPosition) -> Unit,
    canDragOver: ((draggedOver: ItemPosition, dragging: ItemPosition) -> Boolean)? = null,
    onDragEnd: ((startIndex: Int, endIndex: Int) -> Unit)? = null,
) : ReorderableState<LazyListItemInfo>(
    scope = scope,
    maxScrollPerFrame = maxScrollPerFrame,
    onMove = onMove,
    canDragOver = canDragOver,
    onDragEnd = onDragEnd,
) {
    override val isVerticalScroll: Boolean = true
    override val visibleItemsInfo: List<LazyListItemInfo>
        get() = listState.layoutInfo.visibleItemsInfo
    override val viewportStartOffset: Int
        get() = listState.layoutInfo.viewportStartOffset
    override val viewportEndOffset: Int
        get() = listState.layoutInfo.viewportEndOffset

    override val LazyListItemInfo.itemIndex: Int get() = index
    override val LazyListItemInfo.itemKey: Any get() = key
    override val LazyListItemInfo.itemTop: Int get() = offset
    override val LazyListItemInfo.itemBottom: Int get() = offset + size
    override val LazyListItemInfo.itemLeft: Int get() = 0
    override val LazyListItemInfo.itemRight: Int get() = 0

    override suspend fun scrollBy(delta: Float): Float = listState.scrollBy(delta)
}

@Composable
fun rememberReorderableLazyListState(
    onMove: (ItemPosition, ItemPosition) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    canDragOver: ((draggedOver: ItemPosition, dragging: ItemPosition) -> Boolean)? = null,
    onDragEnd: ((startIndex: Int, endIndex: Int) -> Unit)? = null,
    maxScrollPerFrame: Dp = 20.dp,
): ReorderableLazyListState {
    val maxScroll = with(LocalDensity.current) { maxScrollPerFrame.toPx() }
    val scope = rememberCoroutineScope()
    val state = remember(listState) {
        ReorderableLazyListState(
            listState = listState,
            scope = scope,
            maxScrollPerFrame = maxScroll,
            onMove = onMove,
            canDragOver = canDragOver,
            onDragEnd = onDragEnd,
        )
    }

    LaunchedEffect(state) {
        for (event in state.interactions) {
            when (event) {
                is ReorderableState.DragEvent.Start -> state.onDragStart(event.x, event.y)
                is ReorderableState.DragEvent.Move -> state.onDrag(event.dx, event.dy)
                ReorderableState.DragEvent.End -> state.onDragCanceled()
            }
        }
    }

    return state
}

fun Modifier.reorderable(state: ReorderableState<*>): Modifier =
    this.onGloballyPositioned { coords ->
        state.listWindowOffsetY = coords.positionInWindow().y
    }

fun Modifier.detectReorder(state: ReorderableState<*>): Modifier {
    var itemWindowY = 0f
    return this
        .onGloballyPositioned { coords ->
            itemWindowY = coords.positionInWindow().y
        }
        .pointerInput(state) {
            detectDragGestures(
                onDragStart = { offset ->
                    val localY = (itemWindowY - state.listWindowOffsetY + offset.y).toInt()
                    state.interactions.trySend(
                        ReorderableState.DragEvent.Start(offset.x.toInt(), localY)
                    )
                },
                onDragEnd = {
                    state.interactions.trySend(ReorderableState.DragEvent.End)
                },
                onDragCancel = {
                    state.interactions.trySend(ReorderableState.DragEvent.End)
                },
                onDrag = { change, dragAmount ->
                    change.consume()
                    state.interactions.trySend(
                        ReorderableState.DragEvent.Move(
                            dragAmount.x.toInt(),
                            dragAmount.y.toInt()
                        )
                    )
                }
            )
        }
}

fun Modifier.detectReorderAfterLongPress(state: ReorderableState<*>): Modifier {
    var itemWindowY = 0f
    return this
        .onGloballyPositioned { coords ->
            itemWindowY = coords.positionInWindow().y
        }
        .pointerInput(state) {
            detectDragGesturesAfterLongPress(
                onDragStart = { offset ->
                    val listRelativeY = (itemWindowY - state.listWindowOffsetY + offset.y).toInt()
                    state.interactions.trySend(
                        ReorderableState.DragEvent.Start(offset.x.toInt(), listRelativeY)
                    )
                },
                onDragEnd = {
                    state.interactions.trySend(ReorderableState.DragEvent.End)
                },
                onDragCancel = {
                    state.interactions.trySend(ReorderableState.DragEvent.End)
                },
                onDrag = { change, dragAmount ->
                    change.consume()
                    state.interactions.trySend(
                        ReorderableState.DragEvent.Move(
                            dragAmount.x.toInt(),
                            dragAmount.y.toInt()
                        )
                    )
                }
            )
        }
}

@Composable
fun LazyItemScope.ReorderableItem(
    reorderableState: ReorderableState<*>,
    key: Any?,
    modifier: Modifier = Modifier,
    index: Int? = null,
    orientationLocked: Boolean = true,
    content: @Composable BoxScope.(isDragging: Boolean) -> Unit,
) {
    val isDragging = if (index != null) {
        index == reorderableState.draggingItemIndex
    } else {
        key != null && key == reorderableState.draggingItemKey
    }

    val draggingModifier = if (isDragging) {
        Modifier
            .zIndex(1f)
            .graphicsLayer {
                translationX = if (!orientationLocked || !reorderableState.isVerticalScroll) {
                    reorderableState.draggingItemLeft
                } else {
                    0f
                }
                translationY = if (!orientationLocked || reorderableState.isVerticalScroll) {
                    reorderableState.draggingItemTop
                } else {
                    0f
                }
            }
    } else {
        Modifier.animateItem()
    }

    Box(modifier = modifier.then(draggingModifier)) {
        content(isDragging)
    }
}
