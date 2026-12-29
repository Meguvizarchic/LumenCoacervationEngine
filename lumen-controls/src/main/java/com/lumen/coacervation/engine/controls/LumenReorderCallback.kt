// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.controls

import android.animation.ValueAnimator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.PathInterpolator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import java.lang.ref.WeakReference
import kotlin.math.hypot
import kotlin.math.roundToLong

/**
 * 长按拖拽排序（适配标准 §12.5、§14.5）：长按拾起一行（轻触觉 + 1.03 放大 + 0.9 透明），拖动时其余行逐级补位，
 * 松手按拖动距离决定落位滑行时长，抬起时只提交一次。从来源工程「管理常用」面板抽出。
 *
 * 用法：`ItemTouchHelper(LumenReorderCallback(...)).attachToRecyclerView(list)`。
 *
 * 宿主必须遵守：**拖动中途不要向适配器提交新数据**——`ItemTouchHelper` 正持有被拖行的索引，外部提交会把顺序
 * 弹回去；拖动期间只在 [onMove] 里同步本地顺序，松手后在 [onDrop] 里一次性落库。另外建议关掉默认的 change
 * 交叉淡化（`SimpleItemAnimator.supportsChangeAnimations = false`），让行内状态自己渐变、不整行闪一下。
 *
 * @param canDrag 这一行能不能被拾起（例如过滤视图下顺序与存储顺序不同构时整体禁用）。
 * @param onMove 交换两行；返回 false 拒绝（例如越出可排序的前缀）。宿主在这里移动适配器数据并 `notifyItemMoved`。
 * @param onDrop 回位完成后异步通知：参数是被拖行清理时的位置（拿不到时为 -1）。
 *               等所有交叠拖拽结束后，每次完成的拖拽仅通知一次；宿主在这里提交排序。
 * @param directions 允许的拖动方向（`ItemTouchHelper.UP` 等的组合）；null 表示按布局自动判断（适配标准 §14.5）：
 *   网格与瀑布流四个方向，横向列表左右，竖向列表上下。
 * @param onVisualMovement 行被拖动、回位或还原期间的**每一帧**回调（适配标准 §4）。带引擎表面的行只靠
 *   `translationX/Y`、`scaleX/Y` 移动时不重录显示列表，玻璃采样会停在旧原点、放手后才突然对齐。宿主在这里
 *   调用 `LumenActivityDelegate.notifySurfaceTransformChanged(view)`（行自己被拖动，下面的内容没有滑动）。
 *   回调里的 View 只是窗口提示，引擎会刷新该窗口内所有原点过期的表面；同一帧多次回调不会重复工作。
 *   用 `ReorderDepthMotion` 接管外观时**必须**同时设它的 `onVisualMovement`：落地回弹比这里的尾帧窗口长。
 *   不传则不产生任何逐帧回调。
 */
public class LumenReorderCallback @JvmOverloads constructor(
    private val canDrag: (position: Int) -> Boolean,
    private val onMove: (from: Int, to: Int) -> Boolean,
    private val onDrop: (finalPosition: Int) -> Unit,
    private val directions: Int? = null,
    /** 拾起/放下的外观接管；为空时用内置的放大、降透明与回位动画。 */
    private val motion: ReorderMotion? = null,
    private val onVisualMovement: ((View) -> Unit)? = null
) : ReorderCleanupCallback() {

    /** 当前是否有行正被拖动（宿主据此暂停外部数据提交）。 */
    public var isDragging: Boolean = false
        private set

    private val drops = ReorderDropTracker<RecyclerView.ViewHolder>()
    private val main = Handler(Looper.getMainLooper())
    private var deliveryPosted = false
    private var disposed = false
    private val deliverDrops = Runnable {
        deliveryPosted = false
        if (disposed) return@Runnable
        // Take ownership before entering business code, which can detach the helper.
        while (!drops.isDragging) {
            val position = drops.poll() ?: break
            onDrop(position)
            if (disposed) break
        }
    }

    private var moved: WeakReference<View>? = null
    private var lastTx = Float.NaN
    private var lastTy = Float.NaN
    private var lastSx = Float.NaN
    private var lastSy = Float.NaN
    /** 行确实还在手上（拾起到松手之间）；松手后由 [notifyUntil] 兜住回位与还原动画的尾帧。 */
    private var held = false
    private var notifyUntil = 0L
    private var framesPosted = false
    private val frame = Choreographer.FrameCallback {
        framesPosted = false
        if (disposed) return@FrameCallback
        val view = moved?.get()
        // 只看"还在手上"与时间窗：clearView 若因为 helper 被拆、行被回收而永远不来，循环也一定会自己停。
        if (view == null || !view.isAttachedToWindow || (!held && SystemClock.uptimeMillis() >= notifyUntil)) {
            moved = null
            resetTrackedTransform()
            return@FrameCallback
        }
        if (transformChanged(view)) onVisualMovement?.invoke(view)
        postFrame()
    }

    private fun resetTrackedTransform() {
        lastTx = Float.NaN
        lastTy = Float.NaN
        lastSx = Float.NaN
        lastSy = Float.NaN
    }

    private fun transformChanged(view: View): Boolean {
        val tx = view.translationX
        val ty = view.translationY
        val sx = view.scaleX
        val sy = view.scaleY
        if (tx == lastTx && ty == lastTy && sx == lastSx && sy == lastSy) return false
        lastTx = tx
        lastTy = ty
        lastSx = sx
        lastSy = sy
        return true
    }

    private fun postFrame() {
        if (disposed || framesPosted || onVisualMovement == null) return
        framesPosted = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    /** Stops pending frame callbacks and drop deliveries on teardown. Idempotent. */
    public fun dispose() {
        if (disposed) return
        disposed = true
        if (framesPosted) {
            Choreographer.getInstance().removeFrameCallback(frame)
            framesPosted = false
        }
        val active = moved?.get()
        val wasActive = held || notifyUntil > 0L
        moved = null
        resetTrackedTransform()
        held = false
        notifyUntil = 0L
        if (active != null && wasActive) {
            val controller = motion
            if (controller != null) {
                controller.onCancel(active)
            } else {
                active.animate().cancel()
                active.scaleX = 1f
                active.scaleY = 1f
                active.alpha = 1f
            }
        }
        if (deliveryPosted) {
            main.removeCallbacks(deliverDrops)
            deliveryPosted = false
        }
        drops.clear()
        isDragging = false
    }

    override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
        val position = viewHolder.bindingAdapterPosition
        val flags = if (position >= 0 && canDrag(position)) directions ?: directionsFor(recyclerView.layoutManager) else 0
        return makeMovementFlags(flags, 0)
    }

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder
    ): Boolean {
        val from = viewHolder.bindingAdapterPosition
        val to = target.bindingAdapterPosition
        if (from < 0 || to < 0) return false
        return onMove(from, to)
    }

    override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
        super.onSelectedChanged(viewHolder, actionState)
        if (disposed) return
        if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
            drops.begin(viewHolder)
            isDragging = drops.isDragging
            viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            // 放大量按卡片尺寸封顶：大卡片（网格大方块、横幅）按比例放大 3% 会鼓出一大圈。
            val view = viewHolder.itemView
            val lift = liftScale(maxOf(view.width, view.height), view.resources.displayMetrics.density)
            val motion = motion
            if (motion != null) {
                motion.onLift(view, lift)
            } else {
                view.animate()
                    .scaleX(lift).scaleY(lift).alpha(LIFT_ALPHA)
                    .setInterpolator(settleEase)
                    .setDuration(LIFT_MS).start()
            }
            // 跟手拖动与回位都只改 translation，逐帧通知宿主刷新引擎采样原点。
            // 尾帧窗口不清零：新拖动只换掉窗口提示（引擎按窗口刷新），上一行的尾帧仍在同一窗口内被刷新。
            if (moved?.get() !== view) {
                moved = WeakReference(view)
                resetTrackedTransform()
            }
            held = true
            postFrame()
        } else {
            // 松手：回位滑行最长 DROP_SETTLE_MAX_MS，之后还有一次还原动画，随系统/动效缩放延长。
            held = false
            val windowMs = moved?.get()?.let { view ->
                tailWindowMs(
                    DROP_SETTLE_MAX_MS + DROP_RESTORE_MS,
                    systemDurationScale(view),
                    motion?.durationScale() ?: 1f
                )
            } ?: (DROP_SETTLE_MAX_MS + DROP_RESTORE_MS)
            notifyUntil = maxOf(notifyUntil, SystemClock.uptimeMillis() + windowMs)
            postFrame()
        }
    }

    /**
     * 松手回位滑行时长随距离走：默认实现只返回固定的 moveDuration，长拖后的落位在同样的时长里"撞回去"显得生硬；
     * 给长距离留足缓冲、短距离不拖沓。
     */
    override fun getAnimationDuration(
        recyclerView: RecyclerView,
        animationType: Int,
        animateDx: Float,
        animateDy: Float
    ): Long {
        if (animationType != ItemTouchHelper.ANIMATION_TYPE_DRAG) {
            return super.getAnimationDuration(recyclerView, animationType, animateDx, animateDy)
        }
        return dropSettleDurationMs(hypot(animateDx, animateDy))
    }

    override fun onCleared(viewHolder: RecyclerView.ViewHolder) {
        if (disposed) return
        val motion = motion
        if (motion != null) {
            motion.onDrop(viewHolder.itemView)
        } else {
            viewHolder.itemView.animate()
                .scaleX(1f).scaleY(1f).alpha(1f)
                .setInterpolator(settleEase)
                .setDuration(DROP_RESTORE_MS).start()
        }
        // 回位已经结束，但还原动画（或接管实现的下落弹簧）还要跑几帧：若变换有改动则通知并跟到结束。
        val windowMs = tailWindowMs(
            DROP_RESTORE_MS,
            systemDurationScale(viewHolder.itemView),
            motion?.durationScale() ?: 1f
        )
        notifyUntil = maxOf(notifyUntil, SystemClock.uptimeMillis() + windowMs)
        if (transformChanged(viewHolder.itemView)) onVisualMovement?.invoke(viewHolder.itemView)
        postFrame()
        if (!drops.finish(viewHolder, viewHolder.bindingAdapterPosition)) return
        isDragging = drops.isDragging
        if (!isDragging && drops.hasCompletedDrops && !deliveryPosted) {
            deliveryPosted = true
            main.post(deliverDrops)
        }
    }

    override fun isLongPressDragEnabled(): Boolean = true
    override fun isItemViewSwipeEnabled(): Boolean = false
    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int): Unit = Unit

    public companion object {
        /** 拾起/放下的缓出曲线：快起缓落，落位末尾是减速而不是匀速急停。 */
        private val settleEase by lazy(LazyThreadSafetyMode.NONE) { PathInterpolator(0.2f, 0f, 0f, 1f) }
        public const val LIFT_SCALE: Float = 1.03f
        /** 拾起时最多长大这么多（dp，按长边算）。 */
        public const val LIFT_GROWTH_CAP_DP: Float = 8f
        public const val LIFT_ALPHA: Float = 0.9f
        public const val LIFT_MS: Long = 140L
        public const val DROP_RESTORE_MS: Long = 220L
        /** 落位滑行：最短 220ms，随距离每像素 +0.16ms，封顶 420ms。 */
        public const val DROP_SETTLE_MIN_MS: Long = 220L
        public const val DROP_SETTLE_PER_PX_MS: Float = 0.16f
        public const val DROP_SETTLE_MAX_MS: Long = 420L

        /** 拾起时的放大倍率：一般行 1.03；长边超过约 267dp 的大卡片按"最多长大 8dp"封顶。 */
        @JvmStatic
        public fun liftScale(longSidePx: Int, density: Float): Float {
            if (longSidePx <= 0 || !density.isFinite() || density <= 0f) return LIFT_SCALE
            return minOf(LIFT_SCALE, 1f + LIFT_GROWTH_CAP_DP * density / longSidePx)
        }

        /** 按布局判断允许的拖动方向：网格/瀑布流（多列）四向，横向列表左右，其余上下。 */
        @JvmStatic
        public fun directionsFor(layoutManager: RecyclerView.LayoutManager?): Int = when {
            layoutManager is GridLayoutManager && layoutManager.spanCount > 1 -> ALL_DIRECTIONS
            layoutManager is StaggeredGridLayoutManager && layoutManager.spanCount > 1 -> ALL_DIRECTIONS
            layoutManager is LinearLayoutManager && layoutManager.orientation == RecyclerView.HORIZONTAL ->
                ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
            layoutManager is StaggeredGridLayoutManager && layoutManager.orientation == RecyclerView.HORIZONTAL ->
                ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
            else -> ItemTouchHelper.UP or ItemTouchHelper.DOWN
        }

        private const val ALL_DIRECTIONS =
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT

        /** 落位滑行时长（纯函数，便于测试）。 */
        @JvmStatic
        public fun dropSettleDurationMs(distancePx: Float): Long {
            if (!distancePx.isFinite() || distancePx <= 0f) return DROP_SETTLE_MIN_MS
            return (DROP_SETTLE_MIN_MS + (distancePx * DROP_SETTLE_PER_PX_MS).toLong())
                .coerceAtMost(DROP_SETTLE_MAX_MS)
        }

        internal fun tailWindowMs(nominalMs: Long, systemScale: Float, motionScale: Float = 1f): Long {
            val s = if (systemScale.isFinite() && systemScale >= 0f) systemScale else 1f
            val m = if (motionScale.isFinite() && motionScale >= 0f) motionScale else 1f
            if (s == 0f || m == 0f) return 0L
            return (nominalMs.coerceAtLeast(0L).toDouble() * s * m).roundToLong()
        }

        private fun systemDurationScale(view: View): Float {
            if (!ValueAnimator.areAnimatorsEnabled()) return 0f
            val raw = try {
                Settings.Global.getFloat(view.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            } catch (_: SecurityException) {
                1f
            }
            return if (raw.isFinite() && raw >= 0f) raw else 1f
        }
    }
}
