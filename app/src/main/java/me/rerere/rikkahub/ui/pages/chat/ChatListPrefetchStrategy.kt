@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package me.rerere.rikkahub.ui.pages.chat

import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListPrefetchScope
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.layout.LazyLayoutPrefetchState.PrefetchHandle
import androidx.compose.foundation.lazy.layout.NestedPrefetchScope
import androidx.compose.foundation.lazy.layout.PrefetchRequest
import androidx.compose.foundation.lazy.layout.PrefetchRequestScope
import androidx.compose.foundation.lazy.layout.PrefetchScheduler

// 消息都很短时，凑不够一屏也最多预取这么多条
private const val MaxPrefetchItems = 6

// 滚动时每帧从开始算起最多用到这个时间点，按 120Hz 的一帧算
private const val FrameBudgetNanos = 8_000_000L

// 没在滚动时，不管这一帧忙不忙，至少给预取这么多时间
private const val MinQuietBudgetNanos = 4_000_000L

// 停止滚动这么久之后才算空闲，避开连续滑动的间隙；刚打开页面时也先等这么久，避开页面切换和侧栏收起的动画
private const val QuietDelayNanos = 300_000_000L

// 执行一次用时比这还短，说明时间不够，什么都没做
private const val StalledNanos = 1_000_000L

/**
 * 聊天列表的预取策略：视口上方一屏以内的消息始终提前组合、测量好，不等用户开始滚动。
 *
 * 一条消息是一个完整的列表项，长回复第一次组合和测量要几十毫秒，落在滚动的那一帧里就会卡一下。
 * LazyColumn 默认的 cacheWindow 在这里不够用：它静止时不预取，打开会话后第一次上滑总会碰上；
 * 打开 isNonScrollCachingEnabled 也只会往下预取，而会话停在底部，下面没有内容。
 * 生成时跟随输出用的 requestScrollToItem 还会清空它缓存的项，所以每次从底部上滑都会卡。
 *
 * 视口下方只在往下滚时预取，免得往上翻的时候，正在生成的消息在屏幕外继续组合。
 *
 * 这些接口已标记弃用，等 cacheWindow 能在静止时往上预取、默认调度器修好（见 [ChatListPrefetchScheduler]），就可以换回去。
 */
internal class ChatListPrefetchStrategy : LazyListPrefetchStrategy {
    private val scheduler = ChatListPrefetchScheduler()
    override val prefetchScheduler: PrefetchScheduler get() = scheduler

    // 句柄不取消，预取好的内容就一直留着
    private val handles = mutableMapOf<Int, PrefetchHandle>()

    // 显示过或预取过的项的高度，用来算预取了多远
    private val itemSizes = mutableMapOf<Int, Int>()
    private var itemCount = 0
    private var viewportSize = 0
    private var scrollingForward = false

    // 最近两次测量时的可见范围
    private var visibleRange = IntRange.EMPTY
    private var previousVisibleRange = IntRange.EMPTY

    override fun LazyListPrefetchScope.onScroll(delta: Float, layoutInfo: LazyListLayoutInfo) {
        scheduler.onScroll()
        val forward = delta < 0
        if (delta != 0f && forward != scrollingForward) {
            scrollingForward = forward
            updateHandles()
        }

        // 按当前速度下一帧就会露出来的项，不等空闲，尽快准备
        val items = layoutInfo.visibleItemsInfo
        if (items.isEmpty()) return
        if (scrollingForward) {
            val last = items.last()
            val distance = last.offset + last.size + layoutInfo.mainAxisItemSpacing - layoutInfo.viewportEndOffset
            if (distance < -delta) handles[last.index + 1]?.markAsUrgent()
        } else {
            val first = items.first()
            val distance = layoutInfo.viewportStartOffset - first.offset
            if (distance < delta) handles[first.index - 1]?.markAsUrgent()
        }
    }

    override fun LazyListPrefetchScope.onVisibleItemsUpdated(layoutInfo: LazyListLayoutInfo) {
        // 增删消息后下标对应的内容可能变了，全部重来
        if (layoutInfo.totalItemsCount != itemCount) {
            itemCount = layoutInfo.totalItemsCount
            itemSizes.clear()
            cancelHandles { true }
        }
        val items = layoutInfo.visibleItemsInfo
        for (item in items) itemSizes[item.index] = item.size
        viewportSize = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
        previousVisibleRange = visibleRange
        visibleRange = if (items.isEmpty()) IntRange.EMPTY else items.first().index..items.last().index
        updateHandles()
    }

    override fun NestedPrefetchScope.onNestedPrefetch(firstVisibleItemIndex: Int) = Unit

    private fun LazyListPrefetchScope.updateHandles() {
        // 离视口近的排在前面，先准备
        val wanted = if (visibleRange.isEmpty()) {
            emptyList()
        } else {
            val before = itemsWithinViewport(visibleRange.first - 1 downTo 0)
            if (scrollingForward) before + itemsWithinViewport(visibleRange.last + 1 until itemCount) else before
        }
        // 已经显示出来的项由列表接管，取消句柄不影响它
        cancelHandles { it !in wanted }
        for (index in wanted) {
            // 刚滚出视口的项在这次测量里还被列表占着，现在预取不会生效，下次测量它又会被释放；
            // 等下次测量再预取，在那之前它一直是组合好的
            if (index in handles || index in previousVisibleRange) continue
            handles[index] = schedulePrefetch(index) {
                // 知道这一项多高了，不够一屏就接着预取下一项
                itemSizes[index] = mainAxisSize
                updateHandles()
            }
        }
    }

    /** 从 [indices] 开头往后取，直到凑够一屏；遇到还不知道高度的项就停在它那里，等它预取完再继续 */
    private fun itemsWithinViewport(indices: IntProgression): List<Int> {
        val result = mutableListOf<Int>()
        var size = 0
        for (index in indices) {
            if (size >= viewportSize || result.size >= MaxPrefetchItems) break
            result += index
            size += itemSizes[index] ?: break
        }
        return result
    }

    private inline fun cancelHandles(predicate: (Int) -> Boolean) {
        val iterator = handles.iterator()
        while (iterator.hasNext()) {
            val (index, handle) = iterator.next()
            if (predicate(index)) {
                iterator.remove()
                handle.cancel()
            }
        }
    }
}

/**
 * 在每帧画完之后执行预取。
 *
 * 默认的调度器按 Choreographer 给的帧时间算还剩多少时间。Android 16 起，系统从卡顿中恢复时会把帧时间提前一帧，
 * 动画不停就一直如此，算出来每帧都没有剩余时间；生成时界面又一直在刷新，等不到空闲，预取就一直排队不执行。
 * 这里自己记录每帧开始的时间。测量一条长消息没法拆开，一帧放不下，等停止滚动后再一次做完。
 */
private class ChatListPrefetchScheduler : PrefetchScheduler, PrefetchRequestScope, Choreographer.FrameCallback {
    private val handler = Handler(Looper.getMainLooper())
    private val requests = ArrayDeque<PrefetchRequest>()
    private var scheduled = false
    private var frameStartNanos = 0L
    private var deadlineNanos = 0L
    private val createdNanos = System.nanoTime()
    private var lastScrollNanos = createdNanos

    // 上一次执行因为时间不够什么都没做
    private var stalled = false

    fun onScroll() {
        lastScrollNanos = System.nanoTime()
    }

    override fun schedulePrefetch(prefetchRequest: PrefetchRequest) {
        requests.addLast(prefetchRequest)
        scheduleNextFrame()
    }

    override fun availableTimeNanos(): Long = (deadlineNanos - System.nanoTime()).coerceAtLeast(0)

    override fun doFrame(frameTimeNanos: Long) {
        frameStartNanos = System.nanoTime()
        // 排到这一帧的布局和绘制之后
        handler.post(::runRequests)
    }

    private fun scheduleNextFrame() {
        if (scheduled) return
        scheduled = true
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun runRequests() {
        scheduled = false
        val now = System.nanoTime()
        if (now - createdNanos < QuietDelayNanos) {
            scheduleNextFrame()
            return
        }
        val quiet = now - lastScrollNanos > QuietDelayNanos
        deadlineNanos = when {
            quiet && stalled -> Long.MAX_VALUE
            quiet -> maxOf(frameStartNanos + FrameBudgetNanos, now + MinQuietBudgetNanos)
            else -> frameStartNanos + FrameBudgetNanos
        }
        while (requests.isNotEmpty() && availableTimeNanos() > 0) {
            val start = System.nanoTime()
            val hasMoreWork = with(requests.first()) { execute() }
            if (hasMoreWork) {
                stalled = System.nanoTime() - start < StalledNanos
                break
            }
            requests.removeFirst()
            // 不限时间时一帧只做完一项
            if (stalled) {
                stalled = false
                break
            }
        }
        if (requests.isNotEmpty()) scheduleNextFrame()
    }
}
