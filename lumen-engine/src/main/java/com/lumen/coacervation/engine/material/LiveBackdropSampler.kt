// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.material

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withMatrix
import com.lumen.coacervation.engine.geometry.ViewSamplingMatrix
import com.lumen.coacervation.engine.host.LumenSurfaceTarget
import com.lumen.coacervation.engine.host.ViewSurfaceTarget
import com.lumen.coacervation.engine.host.LumenSurfaceSampling
import com.lumen.coacervation.engine.host.LumenSurfacePolicy
import com.lumen.coacervation.engine.host.LumenSurfaceFadeDirection
import com.lumen.coacervation.engine.runtime.LumenGraphicsCounters
import com.lumen.coacervation.engine.runtime.LumenThermalPolicy
import com.lumen.coacervation.engine.runtime.rethrowIfFatal
import java.util.WeakHashMap
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import com.lumen.coacervation.engine.geometry.LocalViewDrawing

/** Raw padded input for direct shader stages. Filtered siblings share one capture. */
internal data class LumenRawSampleProfile(val haloDp: Float,val weakBlurDp: Float=0f,val strongBlurDp: Float=0f)
internal interface LumenSampleEvents {
    val sourceEpoch: Long
    val contentVersion: Long
    fun onCompleted(epoch: Long,version: Long,started: Long,finished: Long,published: Boolean)
}

/**
 * 悬浮表面的实时"玻璃透镜"底图：把同一窗口里位于表面**下方**的内容层（由宿主 [bindSource]
 * 指定，通常是滚动页容器）在每次 pre-draw 时按低分辨率软件绘制到一小块位图，经预乘模糊与
 * [LensRefractionPolicy.remap] 透镜重采样后，作为 BitmapShader 供表面一笔画出。
 *
 * 只采样内容层自身（表面是它的兄弟，不在其中），因此没有反馈回路；采样区域被软件 Canvas
 * 的位图边界裁到表面外沿之内，内容层里落在外面的子 View 会被 quickReject 掉，开销与表面
 * 面积成正比而与页面复杂度无关。任何一次采样抛异常即永久退回静态磨砂（不再尝试），
 * 表面外观退化为原先的样子而不是崩溃。
 *
 * **UI 线程只录制，所有逐像素工作都在后台线程**（2026-09-23 真机打点）：一次采样要处理 5 个
 * 表面（顶栏胶囊、底栏胶囊、三个圆按钮），模糊 360–900µs、透镜重映射 250–1060µs，合计
 * **7–10.7ms 全压在 UI 线程**，就是手风琴动画帧上那根尖刺。挪走这两步后仍剩底栏 3–4.4ms：
 * 那是内容层**软件光栅化的填充率**——底栏下方叠着 5 层几乎全覆盖采样区的半透明卡片表面，
 * 与动画无关，展开态静止滚动时同样要付。所以主线程只把内容层的绘制指令录进 [Picture]，
 * 回放（画像素）、取像素、模糊、重映射整批交给 [worker]，回主线程只剩一次 `setPixels`。
 * 步骤与旧实现逐一对应，只是晚一两帧落到纹理上。
 *
 * 因此显式动画期**不再冻结采样**：旧方案为躲尖刺在手风琴动画期整段不采、静默 96ms 后补采，
 * 用户看到的是"顶栏/底栏透出的背景等动画播完才瞬间跳变"。
 */
@MainThread
internal class LiveBackdropSampler(
    private var density: Float,
    /** 与渲染器共用：采集期间开启祖先备忘，录制里的静态磨砂映射与本类的表面矩阵共享祖先链。 */
    private val samplingMatrices: ViewSamplingMatrix,
    private val byteBudget: Int = Int.MAX_VALUE,
    private val recordContent: ((Canvas) -> Unit)? = null,
    private val sharedBudget: LumenSampleBudget? = null,
    private val counters: LumenGraphicsCounters? = null,
    private val events: LumenSampleEvents? = null,
    private val observeSourceDirty: Boolean = true
) {
    private class Entry(val budget: LumenSampleBudget?) {
        /** 透镜重映射的行列表：只在处理本表面的透镜线程上使用（单飞保证同一时刻至多一个作业）。 */
        val remapTables = LensRemapTables()
        var profile: LumenSurfaceSampling? = null
        var preserveBackdropColors = false
        var raw: LumenRawSampleProfile? = null
        var pressure: Float = 0f
        val cadence = LumenSampleCadence()
        var allocatedBytes = 0L
        var scale = 0
        var margin = 0
        var sampleWidth = 0
        var sampleHeight = 0
        var outWidth = 0
        var outHeight = 0
        /** 后台回放的目标位图：只在作业里被写，所以释放时**不** recycle，交给 GC（见 [release]）。 */
        var sample: Bitmap? = null
        var sampleCanvas: Canvas? = null
        var pixels: IntArray? = null
        /** 模糊的第二块缓冲：逐帧复用，避免每次采样都分配两份采样图大小的数组。 */
        var scratch: IntArray? = null
        var out: IntArray? = null
        var texture: Bitmap? = null
        var shader: BitmapShader? = null
        var weakPixels: IntArray? = null
        var strongPixels: IntArray? = null
        var weakTexture: Bitmap? = null
        var strongTexture: Bitmap? = null
        var weakShader: BitmapShader? = null
        var strongShader: BitmapShader? = null
        var valid = false
        /** 缓冲每重建/释放一次递增；后台结果按它认领，旧缓冲上算出的结果直接丢弃。 */
        var generation = 0

        /**
         * 已发布纹理的输入回放，与 [sample] 交替使用：本批回放与它逐像素相同、且模糊与重映射参数
         * 也相同，输出就必然与已发布纹理相同，于是跳过取像素、模糊、重映射、`setPixels` 与重绘
         * （2026-10-25）。只在 [ModernMaterialPolicy.LIVE_SAMPLE_MEMO_BYTES] 的独立预算内分配，
         * 不参与必需缓冲的准入，因此不会挤掉任何原本放得下的表面。
         */
        var reference: Bitmap? = null
        var referenceCanvas: Canvas? = null
        var memoBytes = 0L
        var hasPublishedInput = false
        var publishedScale = 0
        var publishedMargin = 0
        var publishedRadius = 0
        var publishedWeakRadius = 0
        var publishedStrongRadius = 0
        /** Material opacity: fraction of the blur radius requested, and the one the published texture carries. */
        var blurScale = 1f
        var publishedBlurScale = 1f
        /** Only the blur scale changed: re-blur the published input replay instead of recording the content again. */
        var reblurPending = false

        fun publishedWith(scale: Int, margin: Int, radius: Int, weakRadius: Int, strongRadius: Int): Boolean =
            hasPublishedInput && publishedScale == scale && publishedMargin == margin && publishedRadius == radius &&
                publishedWeakRadius == weakRadius && publishedStrongRadius == strongRadius

        // 以下几项主线程在采集时写、后台回放时读；单飞保证读写不交叠。
        /** 内容局部坐标 → 目标局部坐标。 */
        val sourceToTarget = Matrix()
        /** 多成员组的回放变换；单成员组录制时已带完整变换，回放不再变换（见 [LensJob.replay]）。 */
        val replay = Matrix()
        /** 本表面采样区（含外沿）在内容坐标下的包围盒，用来把重叠的表面合并成一次录制。 */
        val contentBounds = RectF()
        val recordedBounds = RectF()
        var contentBoundsValid = false

        fun release() {
            generation++
            cadence.reset()
            valid = false
            shader = null
            texture = null // A previous hardware display list may still hold this bitmap.
            weakPixels=null;strongPixels=null;weakTexture=null;strongTexture=null;weakShader=null;strongShader=null
            // 内存压力下的 releaseAll 可能正赶上后台在往 sample 里回放：recycle 会立刻释放
            // 原生像素，正在写的那一趟就是释放后使用。只断引用，在飞作业自己持有它直到结束。
            sample = null
            sampleCanvas = null
            reference = null
            referenceCanvas = null
            memoBytes = 0L
            hasPublishedInput = false
            pixels = null
            scratch = null
            out = null
            sampleWidth = 0; sampleHeight = 0; outWidth = 0; outHeight = 0
            budget?.release(allocatedBytes)
            allocatedBytes = 0L
        }
    }

    /** Weak identity keys keep surfaces distinct even when their window anchor or equals is shared. */
    private class TargetEntries {
        private class Key(target: LumenSurfaceTarget, queue: ReferenceQueue<LumenSurfaceTarget>) :
            WeakReference<LumenSurfaceTarget>(target, queue) {
            private val identityHash = System.identityHashCode(target)
            override fun hashCode(): Int = identityHash
            override fun equals(other: Any?): Boolean = this === other ||
                get()?.let { it === (other as? Key)?.get() } == true
        }
        private class Lookup {
            var target: LumenSurfaceTarget? = null
            override fun hashCode(): Int = System.identityHashCode(target)
            override fun equals(other: Any?): Boolean = target != null && target === (other as? Key)?.get()
        }
        private val queue = ReferenceQueue<LumenSurfaceTarget>()
        private val lookup = Lookup()
        private val data = HashMap<Any, Entry>()
        private var traversalDepth = 0
        /**
         * 条目集合的结构版本 + 按下标遍历用的快照：pre-draw 每帧都要走一遍全部条目，
         * 取 `HashMap.values/entries` 的迭代器就是每帧一次分配。快照只在集合真的变了
         * （登记/摘掉/被回收队列清掉）之后重建一次，重建时按 HashMap **当前**的遍历顺序写，
         * 顺序与原来的迭代器逐位相同；遍历期间（[beginTraversal] 之后）快照冻结，
         * 等价于旧迭代器"遍历中改集合即失败"的语义，遍历中摘掉的条目不会让下标错位。
         */
        private var structureVersion = 0
        private var snapshotVersion = -1
        private val order = ArrayList<Entry>()
        private val orderKeys = ArrayList<Any>()

        fun beginTraversal() { drain(); syncOrder(); traversalDepth++ }
        fun endTraversal() { traversalDepth--; drain() }

        private fun drain() {
            if (traversalDepth > 0) return
            while (true) {
                val key = queue.poll() ?: return
                val removed = data.remove(key) ?: continue
                structureVersion++
                removed.release()
            }
        }

        private fun syncOrder(): Int {
            if (snapshotVersion != structureVersion && traversalDepth == 0) {
                order.clear()
                orderKeys.clear()
                for (mapEntry in data.entries) {
                    orderKeys += mapEntry.key
                    order += mapEntry.value
                }
                snapshotVersion = structureVersion
            }
            return order.size
        }

        /** 快照里的条目数（结构变了先重建一次）；遍历期间保持冻结。 */
        val orderSize: Int get() { drain(); return syncOrder() }
        fun orderEntry(index: Int): Entry = order[index]
        fun orderKey(index: Int): Any = orderKeys[index]

        val size: Int get() { drain(); return data.size }
        fun isEmpty(): Boolean { drain(); return data.isEmpty() }
        operator fun get(target: LumenSurfaceTarget): Entry? {
            drain()
            lookup.target = target
            return try { data[lookup] } finally { lookup.target = null }
        }
        operator fun set(target: LumenSurfaceTarget, entry: Entry) {
            drain()
            data[Key(target, queue)] = entry
            structureVersion++
        }
        fun remove(target: LumenSurfaceTarget): Entry? {
            drain()
            lookup.target = target
            return try {
                data.remove(lookup)?.also { structureVersion++ }
            } finally { lookup.target = null }
        }
        /** 按快照里的键原样摘掉一条（键是弱引用，目标可能已经没了）。 */
        fun removeKey(key: Any) {
            drain()
            if (data.remove(key) != null) structureVersion++
        }
        fun target(key: Any): LumenSurfaceTarget? = (key as Key).get()
        fun anyTarget(predicate: (LumenSurfaceTarget) -> Boolean): Boolean {
            val count = orderSize
            for (index in 0 until count) if (target(orderKey(index))?.let(predicate) == true) return true
            return false
        }
        fun forEachTarget(action: (LumenSurfaceTarget) -> Unit) {
            val count = orderSize
            for (index in 0 until count) target(orderKey(index))?.let(action)
        }
        fun clear() { data.clear(); structureVersion++; drain() }
    }

    /**
     * 一个表面的一次后台透镜作业。主线程录好绘制指令后交出；作业在飞期间主线程不碰
     * 这里的录制、位图与缓冲（[inFlight] 单飞保证），后台也不碰任何 View 或纹理。
     */
    private class LensJob(
        view: LumenSurfaceTarget,
        val entry: Entry,
        val generation: Int,
        val picture: Picture,
        /** null：录制时已带完整变换，原样回放；否则先套上这个变换再回放组录制。 */
        val replay: Matrix?,
        val sample: Bitmap,
        val sampleCanvas: Canvas,
        /** 已发布纹理的输入；参数不同或尚无发布结果时为 null，本批照常全量处理。 */
        val reference: Bitmap?,
        val scale: Int,
        val pixels: IntArray,
        val scratch: IntArray,
        val out: IntArray,
        val sampleWidth: Int,
        val sampleHeight: Int,
        val margin: Int,
        val outWidth: Int,
        val outHeight: Int,
        val blurRadius: Int,
        val blurScale: Float,
        val profile: LumenSurfaceSampling?,
        val preserveBackdropColors: Boolean,
        val raw: LumenRawSampleProfile?,
        val weakPixels: IntArray?,val strongPixels: IntArray?,
        val weakRadius: Int,val strongRadius: Int,
        val sourceEpoch: Long,val contentVersion: Long,val started: Long,
        /** Published input replay to re-blur (blur-scale change only); null = replay [picture] as usual. */
        val reuse: Bitmap? = null,
        val remapTables: LensRemapTables = LensRemapTables()
    ) {
        private val target = WeakReference(view)
        val view: LumenSurfaceTarget? get() = target.get()
        var processingNanos = 0L
        /** 后台写、主线程在批次回来后读：本批回放与已发布输入逐像素相同。 */
        var unchanged = false
    }

    private var source: View? = null
    private val entries = TargetEntries()
    /** 每批采集在主线程上的临时列表：只在一次 [collectJobs] / [onPreDraw] 调用内使用，批与批之间复用。 */
    private val planScratch = ArrayList<Entry>()
    private val planViewScratch = ArrayList<LumenSurfaceTarget>()
    private val splitGroups = ArrayList<Any>()
    private var splitCosts = LongArray(8)
    /** 拆分后两半的作业列表：批次单飞（[inFlight]）保证下一批不会在它们还在后台时改写。 */
    private val secondJobsScratch = ArrayList<LensJob>(4)
    private val firstJobsScratch = ArrayList<LensJob>(4)
    /**
     * 分组用的重叠判定。读的就是 [planScratch]（[capture] 的 `plans` 恒为它），所以提成字段：
     * 写成内联闭包每批都要为捕获的 `plans` 分配一个函数对象。
     */
    private val planOverlaps = { a: Int, b: Int ->
        val first = planScratch[a]
        val second = planScratch[b]
        first.contentBoundsValid && second.contentBoundsValid &&
            RectF.intersects(first.contentBounds, second.contentBounds)
    }
    private class RootObserver(
        val observer: WeakReference<ViewTreeObserver>,
        val listener: ViewTreeObserver.OnPreDrawListener
    )
    private val viewTargets = WeakHashMap<View, ViewSurfaceTarget>()
    private val roots = WeakHashMap<View, RootObserver>()
    /** 内容层的全局矩阵，每批只取一次，所有表面共用。 */
    private val contentGlobal = FloatArray(9)
    private val inverseScratch = Matrix()
    /** 组录制的复用池：第 k 组用第 k 个。单飞保证后台回放期间主线程不会重录。 */
    private val pictures = ArrayList<Picture>()
    private val shaderMatrix = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var dirty = true
    private var suspended = false
    private var failed = false
    private var closed = false

    private var trailingPosted = false
    private var trailingDeadlineNanos = 0L
    private val trailingSample = Runnable {
        trailingPosted = false
        if (!isActive) return@Runnable
        // Wake pending surfaces without marking every surface stale again.
        if (entries.anyTarget { isInside(it, source) }) ignoreSelfInflictedDirty = true
        entries.forEachTarget(LumenSurfaceTarget::invalidate)
    }

    /** 同一时刻至多一批作业在后台；在飞期间的新位移只记 dirty，批次回来后续采。 */
    private var inFlight = false

    /**
     * 本次内容层"脏"是我们自己造成的：批次回来时失效了位于内容层**内部**的宿主（如「管理常用」
     * 按钮），整条祖先链连同内容层都被标脏，下一帧 pre-draw 又据此重采样、再失效宿主——
     * 每帧一次的自激循环。2026-09-24 实测：柔光皮肤静止时持续 ~62fps 重绘（5 秒 310 帧），
     * 调用栈全部来自 onBatchDone → 宿主 invalidate。已提交版本同样存在。
     * 置位后下一次 pre-draw 若没有显式内容变化（[dirty]）就跳过；真实位移走 [invalidate]
     * 显式置 dirty，持续动画会连续多帧弄脏内容层，都不受影响。
     */
    private var ignoreSelfInflictedDirty = false
    /** 释放/关闭时递增，让已经在飞的批次回来时自知过期。 */
    private var batchToken = 0
    private val worker: ExecutorService get() = sharedPool
    private val secondWorker: ExecutorService get() = sharedPool
    private val mainHandler = Handler(Looper.getMainLooper())

    val hasFailed: Boolean get() = failed
    var budgetRejected: Boolean = false
        private set
    var recordings: Long = 0
        private set
    val allocatedBytes: Long
        get() {
            var total = 0L
            for (index in 0 until entries.orderSize) total += entries.orderEntry(index).allocatedBytes
            return total
        }

    val isActive: Boolean get() = !closed && !failed && !suspended && source != null
    val hasEntries: Boolean get() = !entries.isEmpty()

    fun bindSource(view: View) {
        if (closed) return
        source = view
        dirty = true
    }

    /** 表面 draw 时登记；同窗口首个表面顺带装上 pre-draw 采样钩子。 */
    fun register(view: View, profile: LumenSurfaceSampling? = null) {
        register(viewTarget(view), profile)
    }
    fun registerRaw(view: View,profile: LumenSurfaceSampling,raw: LumenRawSampleProfile) = registerRaw(viewTarget(view),profile,raw)
    fun register(view: LumenSurfaceTarget, profile: LumenSurfaceSampling? = null) = registerSample(view,profile,null)
    fun register(view: LumenSurfaceTarget, profile: LumenSurfaceSampling?,
        preserveBackdropColors: Boolean) = registerSample(view,profile,null,preserveBackdropColors)
    fun registerRaw(view: LumenSurfaceTarget,profile: LumenSurfaceSampling,raw: LumenRawSampleProfile) = registerSample(view,profile,raw)
    private fun viewTarget(view: View): ViewSurfaceTarget = viewTargets[view] ?: ViewSurfaceTarget(view,samplingMatrices).also { viewTargets[view] = it }
    private fun registerSample(view: LumenSurfaceTarget,profile: LumenSurfaceSampling?,raw: LumenRawSampleProfile?,
        preserveBackdropColors: Boolean = false) {
        if (!isActive || !view.isAttachedToWindow) return
        var changed = false
        var entry = entries[view]
        if (entry == null) {
            entry = Entry(sharedBudget).apply {
                this.profile = profile; this.raw = raw; this.preserveBackdropColors = preserveBackdropColors
            }
            entries[view] = entry
            dirty = true
            changed = true
        } else if (entry.profile != profile || entry.raw != raw || entry.preserveBackdropColors != preserveBackdropColors) {
            entry.release()
            entry.profile = profile
            entry.preserveBackdropColors = preserveBackdropColors
            entry.raw = raw
            dirty = true
            changed = true
        }
        val root = view.coordinateView.rootView ?: return
        val observer = root.viewTreeObserver
        val existingRoot = roots[root]
        if (existingRoot == null || existingRoot.observer.get() !== observer || !observer.isAlive) {
            existingRoot?.let { removeRootObserver(root, it) }
            if (observer.isAlive) {
                val listener = ViewTreeObserver.OnPreDrawListener { onPreDraw(); true }
                observer.addOnPreDrawListener(listener)
                roots[root] = RootObserver(WeakReference(observer), listener)
            } else {
                roots.remove(root)
            }
        }
        // Registration happens in draw, after this traversal's pre-draw. A static source needs one bootstrap frame.
        if(changed)scheduleTrailingSample(0L)
    }

    /**
     * 表面改走内容节点玻璃（C 期，`FrostedChromeGlassApi31`）：摘掉它的条目，后续批次不再为它录制。
     *
     * 只断引用、不 recycle 纹理：宿主上一份 display list 可能还引用着它，交给 GC。
     * 在飞批次回来时按 generation 认领，已摘掉的条目结果直接丢弃。
     */
    fun unregister(view: View) {
        val target = viewTargets.remove(view) ?: return
        val entry = entries.remove(target) ?: return
        entry.release()
        if (entries.isEmpty()) clearRoots()
    }
    fun unregister(view: LumenSurfaceTarget) {
        val entry = entries.remove(view) ?: return
        entry.release()
        if (entries.isEmpty()) clearRoots()
    }

    private fun removeRootObserver(root: View, state: RootObserver) {
        val recorded = state.observer.get()
        if (recorded != null && recorded.isAlive) recorded.removeOnPreDrawListener(state.listener)
        val current = root.viewTreeObserver
        if (current !== recorded && current.isAlive) current.removeOnPreDrawListener(state.listener)
    }

    private fun clearRoots() {
        roots.forEach(::removeRootObserver)
        roots.clear()
    }

    fun setBlurScale(view: View, scale: Float) { viewTargets[view]?.let { setBlurScale(it, scale) } }

    /**
     * Material opacity (MATERIAL_OPACITY.md §13): resample [view] once with its blur radius scaled by [scale].
     * Keeps the buffers and the published texture, which stays on screen until the new one is published.
     */
    fun setBlurScale(view: LumenSurfaceTarget, scale: Float) {
        val entry = entries[view] ?: return
        val next = if (scale.isNaN()) 1f else scale.coerceIn(0f, 1f)
        if (next == entry.blurScale) return
        entry.blurScale = next
        if (canReblur(entry)) {
            // The content has not changed: re-blur the published input off the main thread (no recording).
            entry.reblurPending = true
            scheduleReblur()
            return
        }
        // No published input to reuse: this surface alone resamples (other surfaces stay as they are).
        entry.cadence.invalidate()
        scheduleTrailingSample(0L)
    }

    private var reblurPosted = false
    private var reusePicture: Picture? = null
    private val reblur = Runnable {
        reblurPosted = false
        if (!isActive || inFlight) return@Runnable
        var jobs: ArrayList<LensJob>? = null
        entries.beginTraversal()
        try {
            val count = entries.orderSize
            for (index in 0 until count) {
                val entry = entries.orderEntry(index)
                if (!entry.reblurPending) continue
                entry.reblurPending = false
                val view = entries.target(entries.orderKey(index)) ?: continue
                val reference = entry.reference
                if (!view.isAttachedToWindow || reference == null || !canReblur(entry)) {
                    entry.cadence.invalidate(); continue
                }
                val picture = reusePicture ?: Picture().also { reusePicture = it }
                (jobs ?: ArrayList<LensJob>(2).also { jobs = it }) += job(view, entry, picture, replay = null,
                    started = System.nanoTime(), reuse = reference)
            }
        } finally { entries.endTraversal() }
        val batch = jobs
        if (batch == null) { schedulePendingSample(System.nanoTime()); return@Runnable }
        inFlight = true
        val token = batchToken
        val measure = counters?.timingEnabled == true
        try {
            worker.execute {
                val ok = try {
                    for (i in 0 until batch.size) process(batch[i], measure)
                    true
                } catch (error: Throwable) {
                    rethrowIfFatal(error, allowOom = true)
                    false
                }
                mainHandler.post { onBatchDone(token, batch, ok) }
            }
        } catch (_: RejectedExecutionException) {
            inFlight = false
        }
    }

    /** The published input replay matches the current sampling geometry, so it can be re-blurred as is. */
    private fun canReblur(entry: Entry): Boolean {
        val reference = entry.reference ?: return false
        return entry.valid && entry.hasPublishedInput && entry.publishedScale == entry.scale &&
            entry.publishedMargin == entry.margin && reference.width == entry.sampleWidth && reference.height == entry.sampleHeight
    }

    private fun scheduleReblur() {
        if (reblurPosted) return
        reblurPosted = true
        mainHandler.post(reblur)
    }

    fun publishedBlurScale(view: View): Float = viewTargets[view]?.let(::publishedBlurScale) ?: 1f

    /** Blur scale of the texture on screen (1 until a scaled sample has been published). */
    fun publishedBlurScale(view: LumenSurfaceTarget): Float {
        val entry = entries[view] ?: return 1f
        return if (entry.valid) entry.publishedBlurScale else 1f
    }

    /**
     * 内容位移（滚动、手风琴、翻页等一切来源）：下一帧 pre-draw 重采样，节奏由
     * `LIVE_SAMPLE_MIN_INTERVAL_MS` 与后台单飞共同控制。
     */
    fun invalidate() {
        dirty = true
    }

    private fun onPreDraw() {
        // 所有悬浮表面都交给 GPU 后，不再为一个空批次计算内容矩阵或安排收尾采样。
        if (!isActive || entries.isEmpty()) return
        val content = source ?: return
        if (!content.isAttachedToWindow || content.width <= 0 || content.height <= 0) return
        val selfInflicted = ignoreSelfInflictedDirty
        ignoreSelfInflictedDirty = false
        val contentChanged = dirty || !selfInflicted && content.isDirty && observeSourceDirty
        if (contentChanged) {
            val count = entries.orderSize
            for (index in 0 until count) entries.orderEntry(index).cadence.invalidate()
        }
        dirty = false
        val count = entries.orderSize
        var pending = false
        for (index in 0 until count) {
            if (entries.orderEntry(index).cadence.pending) { pending = true; break }
        }
        if (!pending) return
        // 上一批还在后台：保持 dirty，批次回来时会拉起下一趟 traversal 续采。
        if (inFlight) return
        // Each surface owns its interval. A 0ms surface must not speed up a 1000ms one.
        // Slow surfaces stay pending so the final frame is sampled after motion stops.
        val now = System.nanoTime()
        // 采集期间视图树静止：开启祖先备忘，5 个表面与录制里的每张卡片共享同一条祖先链。
        val jobs = samplingMatrices.withAncestorMemo { collectJobs(content, now) } ?: run {
            fail()
            return
        }
        if(!isActive)return
        if (jobs.isEmpty()) { schedulePendingSample(now); return }
        inFlight = true
        val token = batchToken
        val measure = counters?.timingEnabled == true
        splitGroups.clear()
        if (splitCosts.size < jobs.size) splitCosts = LongArray(jobs.size)
        for (index in 0 until jobs.size) {
            val job = jobs[index]
            splitGroups += job.picture
            splitCosts[index] = job.sampleWidth.toLong() * job.sampleHeight
        }
        val split = LensBatchSplit.secondHalf(splitGroups, splitCosts, LensBatchSplit.deviceProcessors)
        splitGroups.clear()
        if (!split) {
            try {
                worker.execute {
                    val ok = try {
                        for (i in 0 until jobs.size) process(jobs[i], measure)
                        true
                    } catch (error: Throwable) {
                        rethrowIfFatal(error, allowOom = true)
                        false
                    }
                    mainHandler.post { onBatchDone(token, jobs, ok) }
                }
            } catch (_: RejectedExecutionException) {
                inFlight = false
                return
            }
        } else {
            // 两半各自按下标从同一份 jobs 里取：离载下标已升序，不再为每批分配列表或装箱下标。
            val secondJobs = secondJobsScratch.apply { clear() }
            val firstJobs = firstJobsScratch.apply { clear() }
            var next = 0
            val offloadedCount = LensBatchSplit.offloadedCount
            for (index in 0 until jobs.size) {
                if (next < offloadedCount && LensBatchSplit.offloadedIndex(next) == index) {
                    secondJobs += jobs[index]
                    next++
                } else firstJobs += jobs[index]
            }
            val remaining = AtomicInteger(2)
            val failed = AtomicBoolean(false)
            val half = { part: List<LensJob> ->
                try {
                    for (i in 0 until part.size) process(part[i], measure)
                } catch (error: Throwable) {
                    rethrowIfFatal(error, allowOom = true)
                    failed.set(true)
                }
                if (remaining.decrementAndGet() == 0) mainHandler.post { onBatchDone(token, jobs, !failed.get()) }
            }
            // 线程对象在主线程上取得（启动标志由 close() 在主线程读取），转交则由第一条透镜线程完成：
            // 主线程每批只付一次 execute 的唤醒开销（2026-10-25 实测约 18µs/次），与拆分前相同。
            val secondExecutor = secondWorker
            try {
                worker.execute {
                    val offloaded = try {
                        secondExecutor.execute { half(secondJobs) }; true
                    } catch (_: RejectedExecutionException) { false }
                    // 第二条线程不可用（例如已随 close() 关闭）：整批照旧串行，只等这一半。
                    if (!offloaded) remaining.set(1)
                    half(if (offloaded) firstJobs else jobs)
                }
            } catch (_: RejectedExecutionException) {
                inFlight = false
                secondJobsScratch.clear()
                firstJobsScratch.clear()
                return
            }
        }
        repeat(jobs.size) { counters?.softwareRequested() }
    }

    /** 一批采集的主线程部分：逐表面准备几何，再按组录制。返回 null 表示失败（调用方永久退回静态磨砂）。 */
    private fun collectJobs(content: View, now: Long): List<LensJob>? {
        // 5 个表面共用同一个内容层：它到屏幕的矩阵每批只算一次（每次都是十几层的 JNI 链）。
        val contentGlobalValid = samplingMatrices.localToScreen(content, contentGlobal)
        val plans = planScratch.apply { clear() }
        val planViews = planViewScratch.apply { clear() }
        entries.beginTraversal()
        try {
            // 按下标遍历冻结的条目快照（次序与 HashMap 迭代器逐位相同），遍历中摘掉的条目不影响下标。
            val count = entries.orderSize
            for (index in 0 until count) {
                val entry = entries.orderEntry(index)
                val view = entries.target(entries.orderKey(index))
                if (view == null || !view.isAttachedToWindow) { entry.release(); entries.removeKey(entries.orderKey(index)); continue }
                if (!view.isShown || view.coordinateView.rootView !== content.rootView) { entry.valid = false; entry.cadence.discardPending(); continue }
                if (entry.cadence.remainingMs(now, effectiveMinIntervalMs(entry)) > 0L) continue
                val prepared = try { prepare(view, entry, contentGlobalValid) } catch (error: Throwable) {
                    rethrowIfFatal(error, allowOom = true)
                    return null
                }
                if (prepared) {
                    plans += entry
                    planViews += view
                } else entry.cadence.discardPending()
            }
        } finally { entries.endTraversal() }
        if (plans.isEmpty()) return emptyList()
        val started=if(counters?.timingEnabled==true)System.nanoTime()else 0L
        val result = try {
            capture(content, plans, planViews)
        } catch (error: Throwable) {
            rethrowIfFatal(error, allowOom = true)
            null
        }
        if(started!=0L)counters?.recordingTimed(System.nanoTime()-started)
        if (result != null) for (index in plans.indices) plans[index].cadence.sampled(now)
        // 不跨批持有表面或 View：作业已各自带走所需的引用。
        plans.clear(); planViews.clear()
        return result
    }

    private fun effectiveMinIntervalMs(entry: Entry): Long =
        LumenThermalPolicy.adjustedMinIntervalMs(
            entry.profile?.minIntervalMs ?: ModernMaterialPolicy.LIVE_SAMPLE_MIN_INTERVAL_MS,
            entry.pressure
        )

    fun setQualityPressure(view: LumenSurfaceTarget, pressure: Float) {
        val entry = entries[view] ?: return
        entry.pressure = LumenThermalPolicy.clampPressure(pressure)
    }

    fun updateDensity(nextDensity: Float) {
        if (!nextDensity.isFinite() || nextDensity <= 0f || nextDensity == density) return
        density = nextDensity
        val count = entries.orderSize
        for (index in 0 until count) entries.orderEntry(index).release()
        dirty = true
    }

    /** 仅释放可重建的输入备忘位图与空闲 Picture 池，保留当前屏幕正在显示的活跃纹理。 */
    fun trimCaches() {
        val count = entries.orderSize
        for (index in 0 until count) {
            val entry = entries.orderEntry(index)
            entry.reference = null
            entry.referenceCanvas = null
            entry.memoBytes = 0L
            entry.hasPublishedInput = false
        }
        if (!inFlight) pictures.clear()
    }

    private fun schedulePendingSample(now: Long) {
        if (!isActive || inFlight) return
        var delay = if (dirty) 0L else Long.MAX_VALUE
        val count = entries.orderSize
        for (index in 0 until count) {
            val entry = entries.orderEntry(index)
            delay = minOf(delay, entry.cadence.remainingMs(now, effectiveMinIntervalMs(entry)))
        }
        if (delay != Long.MAX_VALUE) scheduleTrailingSample(delay)
    }

    /**
     * 投递一次收尾补采：节流跳过的那一帧必须有人补上，否则滚动停止时纹理停在滞后态。
     * 只投一次（[trailingPosted] 自守），到点把表面设脏拉起一次 traversal 即可。
     */
    private fun scheduleTrailingSample(delayMs: Long) {
        if (!entries.anyTarget { it.isAttachedToWindow }) return
        val delay = delayMs.coerceAtLeast(1L)
        val deadline = System.nanoTime() + delay * NANOS_PER_MILLISECOND
        if (trailingPosted && deadline - trailingDeadlineNanos >= 0L) return
        mainHandler.removeCallbacks(trailingSample)
        trailingPosted = true
        trailingDeadlineNanos = deadline
        mainHandler.postDelayed(trailingSample, delay)
    }

    /** 主线程：算本表面的采样几何并备好缓冲。返回 false 表示本批跳过它。 */
    private fun prepare(view: LumenSurfaceTarget, entry: Entry, contentGlobalValid: Boolean): Boolean {
        val width = view.width
        val height = view.height
        if (width <= 0 || height <= 0) { entry.valid = false; return false }
        if (!contentGlobalValid ||
            !samplingMatrices.sourceToTarget(contentGlobal, view, entry.sourceToTarget)
        ) {
            entry.valid = false
            return false
        }
        val profile = entry.profile
        val marginPx = if(entry.raw!=null)ceil(entry.raw!!.haloDp*density).toInt().coerceAtLeast(1) else if (profile == null) LensRefractionPolicy.marginPx(density) else
            kotlin.math.ceil(maxOf(if (profile.refractionEnabled) LensRefractionPolicy.MARGIN_DP * profile.refractionStrength else 0f, if (profile.blurEnabled) profile.blurRadiusDp * 1.8f else 0f) * density).toInt().coerceAtLeast(1)
        val scale = if (profile == null) LensRefractionPolicy.sampleScale(width + 2 * marginPx, height + 2 * marginPx) else
            LumenSurfacePolicy.softwareDivisor(
                width,
                height,
                profile.softwareScale,
                LumenThermalPolicy.adjustedSoftwarePixelBudget(profile.maxSoftwarePixels, entry.pressure),
                marginPx
            )
        val margin = ((marginPx.toLong() + scale - 1) / scale).toInt().coerceAtLeast(1)
        val outWidth = ((width.toLong() + scale - 1) / scale).toInt().coerceAtLeast(1)
        val outHeight = ((height.toLong() + scale - 1) / scale).toInt().coerceAtLeast(1)
        val sampleWidth = outWidth + 2 * margin
        val sampleHeight = outHeight + 2 * margin
        if (entry.sampleWidth != sampleWidth || entry.sampleHeight != sampleHeight ||
            entry.outWidth != outWidth || entry.outHeight != outHeight) {
            val raw=entry.raw
            val rawLayers=(if(raw?.weakBlurDp!=null&&raw.weakBlurDp>0f)1 else 0)+(if(raw?.strongBlurDp!=null&&raw.strongBlurDp>0f)1 else 0)
            val bytes = if(raw!=null)sampleWidth.toLong()*sampleHeight*(20L+8L*rawLayers) else
                sampleWidth.toLong() * sampleHeight * 12L + outWidth.toLong() * outHeight * 8L
            if (allocatedBytes - entry.allocatedBytes + bytes > byteBudget) {
                budgetRejected = true
                entry.release()
                return false
            }
            budgetRejected = false
            entry.release()
            if (sharedBudget?.reserve(bytes) == false) { budgetRejected = true; return false }
            entry.allocatedBytes = bytes
            entry.sample = createBitmap(sampleWidth, sampleHeight, Bitmap.Config.ARGB_8888)
            entry.sampleCanvas = Canvas(entry.sample!!)
            entry.pixels = IntArray(sampleWidth * sampleHeight)
            entry.scratch = IntArray(sampleWidth * sampleHeight)
            val tw=if(raw!=null)sampleWidth else outWidth;val th=if(raw!=null)sampleHeight else outHeight
            entry.out = IntArray(tw * th)
            entry.texture = createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            entry.shader = BitmapShader(entry.texture!!, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            if(raw!=null&&raw.weakBlurDp>0f){
                entry.weakPixels=IntArray(tw*th);entry.weakTexture=createBitmap(tw,th,Bitmap.Config.ARGB_8888)
                entry.weakShader=BitmapShader(entry.weakTexture!!,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP)
            }
            if(raw!=null&&raw.strongBlurDp>0f){
                entry.strongPixels=IntArray(tw*th);entry.strongTexture=createBitmap(tw,th,Bitmap.Config.ARGB_8888)
                entry.strongShader=BitmapShader(entry.strongTexture!!,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP)
            }
            val memoBytes = sampleWidth.toLong() * sampleHeight * 4L
            var memoInUse = 0L
            for (index in 0 until entries.orderSize) memoInUse += entries.orderEntry(index).memoBytes
            if (memoInUse + memoBytes <= ModernMaterialPolicy.LIVE_SAMPLE_MEMO_BYTES) {
                try {
                    val created = createBitmap(sampleWidth, sampleHeight, Bitmap.Config.ARGB_8888)
                    entry.reference = created
                    entry.referenceCanvas = Canvas(created)
                    entry.memoBytes = memoBytes
                } catch (error: Throwable) {
                    rethrowIfFatal(error, allowOom = true)
                    entry.reference = null
                    entry.referenceCanvas = null
                    entry.memoBytes = 0L
                }
            }
            entry.sampleWidth = sampleWidth; entry.sampleHeight = sampleHeight
            entry.outWidth = outWidth; entry.outHeight = outHeight
        }
        entry.scale = scale
        entry.margin = margin
        // 采样区（目标局部坐标，含外沿）反变换回内容坐标，得到它在内容层上的包围盒。
        val reach = (margin * scale).toFloat()
        entry.contentBounds.set(-reach, -reach, outWidth * scale + reach, outHeight * scale + reach)
        entry.contentBoundsValid = entry.sourceToTarget.invert(inverseScratch)
        if (entry.contentBoundsValid) {
            inverseScratch.mapRect(entry.contentBounds)
            if (!entry.contentBounds.left.isFinite() || !entry.contentBounds.top.isFinite() ||
                !entry.contentBounds.right.isFinite() || !entry.contentBounds.bottom.isFinite()
            ) {
                entry.contentBoundsValid = false
            }
        }
        return entry.sample != null && entry.sampleCanvas != null && entry.pixels != null &&
            entry.scratch != null && entry.out != null
    }

    /**
     * 主线程：把内容层的绘制指令录进 [Picture]。View 只能在 UI 线程遍历，只有这一步必须留下。
     *
     * 只**录制**、不光栅化：内容层的软件光栅化是填充率开销，与叠在采样区里的半透明卡片层数成正比
     * ——底栏下方叠着页面卡/进阶卡/分类卡共 5 层，实测 3–4.4ms，而录制只是遍历一遍视图树。
     * 回放（真正画像素）交给后台，见 [process]。录制画布与位图画布同为软件画布
     * （isHardwareAccelerated=false），View 的绘制分支不变。
     *
     * **采样区重叠的表面合并成一次录制**：顶栏胶囊和它上面的三个圆按钮落在同一条带里，原来是
     * 4 次完整的视图树遍历（2026-09-23 打点：顶栏 ~160µs、每个圆按钮 ~90µs）。
     * - 单成员组：录制时直接带上完整变换，回放不再变换——与合并前逐字节相同。
     * - 多成员组：按组包围盒在内容坐标下录一次，每个表面回放时各自套上 缩放·外沿平移·源到目标，
     *   再平移回组原点。录制区是每个成员采样区的超集（外扩 [CLUSTER_PAD_PX]），不会少录任何东西。
     */
    private fun capture(content: View, plans: List<Entry>, views: List<LumenSurfaceTarget>): List<LensJob> {
        // plans 恒为 planScratch：重叠判定读的就是它（见 [planOverlaps]），不每批为闭包分配。
        check(plans === planScratch) { "capture expects the reused plan scratch; overlap detection reads it directly" }
        val groups = LensCaptureGrouping.group(plans.size, planOverlaps)
        val jobs = ArrayList<LensJob>(plans.size)
        for (index in 0 until groups) {
            while (pictures.size <= index) pictures += Picture()
            val picture = pictures[index]
            val requested=System.nanoTime()
            val memberCount = LensCaptureGrouping.groupSize(index)
            if (memberCount == 1) {
                val member = LensCaptureGrouping.member(index, 0)
                val entry = plans[member]
                val scale = entry.scale
                val margin = entry.margin
                val recording = picture.beginRecording(entry.sampleWidth, entry.sampleHeight)
                try {
                    // 位图像素 = (目标局部坐标 + 外沿) / scale；目标局部坐标 = M · 内容局部坐标。
                    recording.scale(1f / scale, 1f / scale)
                    recording.translate((margin * scale).toFloat(), (margin * scale).toFloat())
                    recording.concat(entry.sourceToTarget)
                    if (recordContent == null) LocalViewDrawing.draw(content, recording) else recordContent.invoke(recording)
                    recordings++
                    counters?.contentRecorded()
                } finally {
                    picture.endRecording()
                }
                entry.recordedBounds.set(entry.contentBounds)
                jobs += job(views[member], entry, picture, replay = null,started=requested)
                continue
            }
            var left = Float.POSITIVE_INFINITY
            var top = Float.POSITIVE_INFINITY
            var right = Float.NEGATIVE_INFINITY
            var bottom = Float.NEGATIVE_INFINITY
            for (position in 0 until memberCount) {
                val bounds = plans[LensCaptureGrouping.member(index, position)].contentBounds
                left = minOf(left, bounds.left); top = minOf(top, bounds.top)
                right = maxOf(right, bounds.right); bottom = maxOf(bottom, bounds.bottom)
            }
            if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) continue
            val minBound = Int.MIN_VALUE.toDouble()
            val maxBound = Int.MAX_VALUE.toDouble()
            val originXLong = floor(left.toDouble()).coerceIn(minBound, maxBound).toLong() - CLUSTER_PAD_PX
            val originYLong = floor(top.toDouble()).coerceIn(minBound, maxBound).toLong() - CLUSTER_PAD_PX
            val rightLong = ceil(right.toDouble()).coerceIn(minBound, maxBound).toLong() + CLUSTER_PAD_PX
            val bottomLong = ceil(bottom.toDouble()).coerceIn(minBound, maxBound).toLong() + CLUSTER_PAD_PX
            val widthLong = (rightLong - originXLong).coerceIn(1L, Int.MAX_VALUE.toLong())
            val heightLong = (bottomLong - originYLong).coerceIn(1L, Int.MAX_VALUE.toLong())
            val originX = originXLong.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
            val originY = originYLong.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
            val recordWidth = widthLong.toInt()
            val recordHeight = heightLong.toInt()
            val recording = picture.beginRecording(recordWidth, recordHeight)
            try {
                recording.translate(-originX.toFloat(), -originY.toFloat())
                if (recordContent == null) LocalViewDrawing.draw(content, recording) else recordContent.invoke(recording)
                recordings++
                counters?.contentRecorded()
            } finally {
                picture.endRecording()
            }
            for (position in 0 until memberCount) {
                val member = LensCaptureGrouping.member(index, position)
                val entry = plans[member]
                val reach = (entry.margin * entry.scale).toFloat()
                // 与单成员录制相同的变换次序（scale → translate → concat），最后平移回组原点。
                entry.replay.setScale(1f / entry.scale, 1f / entry.scale)
                entry.replay.preTranslate(reach, reach)
                entry.replay.preConcat(entry.sourceToTarget)
                entry.replay.preTranslate(originX.toFloat(), originY.toFloat())
                entry.recordedBounds.set(originX.toFloat(),originY.toFloat(),(originX+recordWidth).toFloat(),(originY+recordHeight).toFloat())
                jobs += job(views[member], entry, picture, replay = entry.replay,started=requested)
            }
        }
        return jobs
    }

    private fun job(view: LumenSurfaceTarget, entry: Entry, picture: Picture, replay: Matrix?,started: Long,
        reuse: Bitmap? = null): LensJob {
        val scaleBlur = entry.blurScale
        val blurRadius = entry.profile?.let {
            val radius = if (it.blurEnabled) (it.softwareBlurRadiusDp ?: it.blurRadiusDp) * density / entry.scale * scaleBlur else 0f
            (if (it.softwareBlurRadiusDp != null || scaleBlur < 1f) radius.roundToInt() else radius.toInt()).coerceIn(0, 32)
        }
            ?: LensRefractionPolicy.blurRadius(entry.scale, density).let {
                if (scaleBlur < 1f) (it * scaleBlur).roundToInt().coerceIn(0, 32) else it
            }
        val weakRadius = ((entry.raw?.weakBlurDp?:0f)*density/entry.scale).toInt().coerceIn(0,32)
        val strongRadius = ((entry.raw?.strongBlurDp?:0f)*density/entry.scale).toInt().coerceIn(0,32)
        val reference = if (reuse != null) null else entry.reference?.takeIf {
            entry.valid && entry.publishedWith(entry.scale, entry.margin, blurRadius, weakRadius, strongRadius)
        }
        return LensJob(
            view = view,
            entry = entry,
            generation = entry.generation,
            picture = picture,
            replay = replay,
            sample = entry.sample!!,
            sampleCanvas = entry.sampleCanvas!!,
            reference = reference,
            scale = entry.scale,
            pixels = entry.pixels!!,
            scratch = entry.scratch!!,
            out = entry.out!!,
            sampleWidth = entry.sampleWidth,
            sampleHeight = entry.sampleHeight,
            margin = entry.margin,
            outWidth = entry.outWidth,
            outHeight = entry.outHeight,
            blurRadius = blurRadius,
            blurScale = scaleBlur,
            profile = entry.profile,
            preserveBackdropColors = entry.preserveBackdropColors,
            raw=entry.raw,weakPixels=entry.weakPixels,strongPixels=entry.strongPixels,
            weakRadius=weakRadius,
            strongRadius=strongRadius,
            sourceEpoch=events?.sourceEpoch?:0L,contentVersion=events?.contentVersion?:0L,started=started,
            reuse = reuse,
            remapTables = entry.remapTables
        )
    }

    /** 批次回到主线程：把后台结果写进纹理。过期的批次/缓冲一律丢弃。 */
    private fun onBatchDone(token: Int, jobs: List<LensJob>, ok: Boolean) {
        inFlight = false
        // 批次结束就放掉拆分缓冲：LensJob 强持位图与像素数组，留着会钉住一整批内存。
        secondJobsScratch.clear()
        firstJobsScratch.clear()
        jobs.forEach { counters?.softwareCompleted(it.processingNanos, token != batchToken || !isActive || !canPublish(it)) }
        val finished=System.nanoTime()
        jobs.forEach {events?.onCompleted(it.sourceEpoch,it.contentVersion,it.started,finished,
            ok&&token==batchToken&&isActive&&canPublish(it))}
        if (token != batchToken || !isActive) {
            // release/resume may have invalidated a traversal while the old batch was still running.
            if (isActive) schedulePendingSample(System.nanoTime())
            return
        }
        if (!ok) {
            if (jobs.any(::canPublish)) fail() else schedulePendingSample(System.nanoTime())
            return
        }
        for (job in jobs) {
            val entry = job.entry
            if (entry.generation != job.generation) continue
            val target = job.view ?: continue
            if (!target.isAttachedToWindow || entries[target] !== entry) continue
            val texture = entry.texture ?: continue
            if (texture.isRecycled) continue
            // 输入与已发布的那次逐像素相同：纹理里已经是本批的结果，不重传、不重绘。
            // Same pixels at the same rounded radius: the texture already carries this scale.
            if (job.unchanged && entry.valid) { entry.publishedBlurScale = job.blurScale; continue }
            val tw=if(job.raw!=null)job.sampleWidth else job.outWidth;val th=if(job.raw!=null)job.sampleHeight else job.outHeight
            texture.setPixels(job.out, 0, tw, 0, 0, tw, th)
            job.weakPixels?.let {entry.weakTexture?.setPixels(it,0,tw,0,0,tw,th)}
            job.strongPixels?.let {entry.strongTexture?.setPixels(it,0,tw,0,0,tw,th)}
            entry.valid = true
            entry.publishedBlurScale = job.blurScale
            // A re-blur keeps the same published input; only its radius changed.
            if (job.reuse != null) entry.publishedRadius = job.blurRadius else rememberPublishedInput(entry, job)
            target.invalidate()
            if (!dirty && isInside(job.view, source)) ignoreSelfInflictedDirty = true
        }
        // 批次在飞期间又有位移：上面的 invalidate 通常已经拉起下一趟 pre-draw；这里兜底，
        // 保证即使本批结果全被丢弃，停下来的那一帧也一定会被补采。
        schedulePendingSample(System.nanoTime())
        val count = entries.orderSize
        for (index in 0 until count) {
            if (entries.orderEntry(index).reblurPending) { scheduleReblur(); break }
        }
    }

    /** 刚发布的这次回放成为下一批的比对基准：两块采样位图交换，下一批回放写进另一块。 */
    private fun rememberPublishedInput(entry: Entry, job: LensJob) {
        val reference = entry.reference ?: return
        val referenceCanvas = entry.referenceCanvas ?: return
        if (job.sample !== entry.sample) return
        entry.reference = job.sample
        entry.referenceCanvas = entry.sampleCanvas
        entry.sample = reference
        entry.sampleCanvas = referenceCanvas
        entry.hasPublishedInput = true
        entry.publishedScale = job.scale
        entry.publishedMargin = job.margin
        entry.publishedRadius = job.blurRadius
        entry.publishedWeakRadius = job.weakRadius
        entry.publishedStrongRadius = job.strongRadius
    }

    private fun isInside(view: LumenSurfaceTarget?, ancestor: View?): Boolean {
        if (view == null || ancestor == null || !view.isAttachedToWindow) return false
        val anchor = view.coordinateView
        if (anchor === ancestor) return true
        var parent = anchor.parent
        while (parent is View) {
            if (parent === ancestor) return true
            parent = parent.parent
        }
        return false
    }

    private fun fail() {
        failed = true
        releaseAll()
        entries.forEachTarget(LumenSurfaceTarget::invalidate)
    }

    private fun canPublish(job: LensJob): Boolean {
        val target = job.view ?: return false
        return target.isAttachedToWindow && entries[target] === job.entry && job.entry.generation == job.generation
    }

    /** 已有有效纹理才画；否则返回 false，表面退回静态磨砂。 */
    fun draw(canvas: Canvas, bounds: RectF, radius: Float, view: View, alpha: Int): Boolean {
        val target = viewTargets[view] ?: return false
        return draw(canvas,bounds,radius,target,alpha)
    }
    fun draw(canvas: Canvas, bounds: RectF, radius: Float, view: LumenSurfaceTarget, alpha: Int): Boolean {
        if (!isActive) return false
        val entry = entries[view] ?: return false
        if (!entry.valid) return false
        val shader = entry.shader ?: return false
        shaderMatrix.setScale(bounds.width() / entry.outWidth, bounds.height() / entry.outHeight)
        shaderMatrix.postTranslate(bounds.left, bounds.top)
        shader.setLocalMatrix(shaderMatrix)
        paint.shader = shader
        paint.alpha = alpha
        canvas.drawRoundRect(bounds, radius, radius, paint)
        return true
    }

    internal class RawSampleSnapshot {
        var clear: Shader? = null
        var weak: Shader? = null
        var strong: Shader? = null
        var scale: Float = 1f
        var margin: Float = 0f
        var width: Float = 0f
        var height: Float = 0f

        fun clear() {
            clear = null
            weak = null
            strong = null
            scale = 1f
            margin = 0f
            width = 0f
            height = 0f
        }
    }

    /** Reads raw shaders and geometry in a single map lookup without per-draw allocations. */
    fun readRaw(view: LumenSurfaceTarget, out: RawSampleSnapshot): Boolean {
        if (!isActive) return false
        val entry = entries[view] ?: return false
        if (!entry.valid || entry.raw == null) return false
        val clear = entry.shader ?: return false
        clear.setLocalMatrix(null)
        val weak = entry.weakShader?.also { it.setLocalMatrix(null) } ?: clear
        val strong = entry.strongShader?.also { it.setLocalMatrix(null) } ?: clear
        out.clear = clear
        out.weak = weak
        out.strong = strong
        out.scale = entry.scale.toFloat()
        out.margin = (entry.margin * entry.scale).toFloat()
        out.width = entry.sampleWidth.toFloat()
        out.height = entry.sampleHeight.toFloat()
        return true
    }

    /** Last allocated/recorded bounds, written into caller-owned buffers without allocating on draw. */
    fun samplingBounds(view: LumenSurfaceTarget,recorded: RectF,materialized: RectF): Boolean {
        val entry=entries[view]?:return false
        if(!entry.valid||entry.sampleWidth==0)return false
        recorded.set(entry.recordedBounds)
        materialized.set(0f,0f,if(entry.raw!=null)entry.sampleWidth.toFloat()else entry.outWidth.toFloat(),if(entry.raw!=null)entry.sampleHeight.toFloat()else entry.outHeight.toFloat())
        return true
    }
    fun rawScale(view: LumenSurfaceTarget): Float = entries[view]?.scale?.toFloat()?:1f
    fun rawMargin(view: LumenSurfaceTarget): Float = entries[view]?.let {(it.margin*it.scale).toFloat()}?:0f

    /** 内存压力/后台：丢掉全部位图，恢复后首帧重采样。在飞的批次回来时按令牌作废。 */
    fun releaseAll() {
        batchToken++
        mainHandler.removeCallbacks(trailingSample)
        trailingPosted = false
        mainHandler.removeCallbacks(reblur)
        reblurPosted = false
        // 不得在主线程清空 firstJobsScratch/secondJobsScratch：在飞批次的后台线程可能正在遍历它们，
        // onBatchDone 回到主线程时会统一清空并释放 LensJob 引用。
        val count = entries.orderSize
        for (index in 0 until count) entries.orderEntry(index).release()
        // 在飞作业各自持有它引用的录制，清池不影响它们。
        pictures.clear()
        paint.shader = null
        dirty = true
    }

    fun suspend() {
        suspended = true
        releaseAll()
    }

    fun resume() {
        if (closed) return
        suspended = false
        dirty = true
    }

    private companion object {
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val SHARED_POOL_THREADS = 2
        const val SHARED_POOL_QUEUE_CAPACITY = 64
        const val SHARED_POOL_KEEP_ALIVE_SECONDS = 30L

        /**
         * 组录制区相对成员采样区包围盒的外扩（内容像素）。包围盒由浮点反变换得到，外扩两像素
         * 保证录制时的 quickReject 不会因舍入剔掉某个成员采样区边缘的 View。
         */
        const val CLUSTER_PAD_PX = 2

        val sharedThreadIndex = AtomicInteger(1)
        val sharedPool: ThreadPoolExecutor by lazy {
            ThreadPoolExecutor(
                SHARED_POOL_THREADS,
                SHARED_POOL_THREADS,
                SHARED_POOL_KEEP_ALIVE_SECONDS,
                TimeUnit.SECONDS,
                LinkedBlockingQueue(SHARED_POOL_QUEUE_CAPACITY),
                { task ->
                    val id = sharedThreadIndex.getAndIncrement()
                    val name = if (id == 1) "Lumen-LiveLens" else "Lumen-LiveLens-$id"
                    Thread(task, name).apply { isDaemon = true }
                },
                ThreadPoolExecutor.AbortPolicy()
            ).apply { allowCoreThreadTimeOut(true) }
        }

        /** 后台线程复用的渐隐行权缓冲（每条透镜线程一份，避免逐帧分配）。 */
        val fadeRowScratch = ThreadLocal<FloatArray>()

        /**
         * 后台部分：回放录制、取像素、模糊与透镜重映射。只碰作业自带的对象，不碰实例状态、
         * View 或纹理。步骤与旧的主线程实现逐一对应（清空 → 按同一变换画内容 → 取像素 →
         * 预乘 → 模糊 → 融合重映射/提亮/解预乘/渐隐），输出与分趟实现逐位相同。
         */
        @WorkerThread
        fun process(job: LensJob, measure: Boolean) {
            val start = if (measure) System.nanoTime() else 0L
            process(job)
            if (measure) job.processingNanos = System.nanoTime() - start
        }

        @WorkerThread
        fun process(job: LensJob) {
            if(Thread.currentThread().isInterrupted)throw InterruptedException("Sampler closed")
            val reuse = job.reuse
            if (reuse != null) {
                // Blur-scale change: the published input replay is still current (single flight keeps it unchanged).
                reuse.getPixels(job.pixels, 0, job.sampleWidth, 0, 0, job.sampleWidth, job.sampleHeight)
            } else {
                job.sample.eraseColor(0)
                val replay = job.replay
                if (replay == null) {
                    job.sampleCanvas.drawPicture(job.picture)
                } else {
                    job.sampleCanvas.withMatrix(replay) { drawPicture(job.picture) }
                }
                // 原生逐字节比较（292×62 约 1.4µs）；相同则输出必然与已发布纹理相同。
                val reference = job.reference
                if (reference != null && job.sample.sameAs(reference)) {
                    job.unchanged = true
                    return
                }
                job.sample.getPixels(job.pixels, 0, job.sampleWidth, 0, 0, job.sampleWidth, job.sampleHeight)
            }
            if(job.raw!=null){
                job.pixels.copyInto(job.out)
                val weakDst = job.weakPixels
                val strongDst = job.strongPixels
                if (weakDst != null || strongDst != null) {
                    val allOpaque = LensRefractionPolicy.premultiply(job.pixels)
                    if (weakDst != null && strongDst != null) {
                        // 用 strongDst 暂存已预乘输入，避免第二档重复拷贝 + 重复 premultiply。
                        job.pixels.copyInto(strongDst)
                        if(Thread.currentThread().isInterrupted)throw InterruptedException("Sampler closed")
                        val weakRes = if (job.weakRadius == 0) job.pixels
                            else ModernBackdropBlur.blurInto(job.pixels, job.scratch, job.sampleWidth, job.sampleHeight, job.weakRadius)
                        weakRes.copyInto(weakDst)
                        if (!allOpaque) LensRefractionPolicy.unpremultiply(weakDst)
                        strongDst.copyInto(job.pixels)
                        if(Thread.currentThread().isInterrupted)throw InterruptedException("Sampler closed")
                        val strongRes = if (job.strongRadius == 0) job.pixels
                            else ModernBackdropBlur.blurInto(job.pixels, job.scratch, job.sampleWidth, job.sampleHeight, job.strongRadius)
                        strongRes.copyInto(strongDst)
                        if (!allOpaque) LensRefractionPolicy.unpremultiply(strongDst)
                    } else if (weakDst != null) {
                        if(Thread.currentThread().isInterrupted)throw InterruptedException("Sampler closed")
                        val weakRes = if (job.weakRadius == 0) job.pixels
                            else ModernBackdropBlur.blurInto(job.pixels, job.scratch, job.sampleWidth, job.sampleHeight, job.weakRadius)
                        weakRes.copyInto(weakDst)
                        if (!allOpaque) LensRefractionPolicy.unpremultiply(weakDst)
                    } else if (strongDst != null) {
                        if(Thread.currentThread().isInterrupted)throw InterruptedException("Sampler closed")
                        val strongRes = if (job.strongRadius == 0) job.pixels
                            else ModernBackdropBlur.blurInto(job.pixels, job.scratch, job.sampleWidth, job.sampleHeight, job.strongRadius)
                        strongRes.copyInto(strongDst)
                        if (!allOpaque) LensRefractionPolicy.unpremultiply(strongDst)
                    }
                }
                return
            }
            val allOpaque = LensRefractionPolicy.premultiply(job.pixels)
            val blurred = if (job.blurRadius == 0) job.pixels else ModernBackdropBlur.blurInto(
                job.pixels, job.scratch, job.sampleWidth, job.sampleHeight, job.blurRadius
            )
            val profile = job.profile
            val fadeRowWeights = if (profile?.fadeEnabled == true) {
                val reverse = profile.fadeDirection == LumenSurfaceFadeDirection.BOTTOM_TO_TOP
                val existing = fadeRowScratch.get()
                val weights = if (existing != null && existing.size >= job.outHeight) existing
                    else FloatArray(job.outHeight).also(fadeRowScratch::set)
                for (y in 0 until job.outHeight) {
                    weights[y] = LumenSurfacePolicy.fade((y + 0.5f) / job.outHeight, profile.fadeHold, profile.fadeEnd, reverse, profile.fadeCurve)
                }
                weights
            } else null
            LensRefractionPolicy.remapIlluminateUnpremultiplyFade(
                blurred, job.sampleWidth, job.sampleHeight, job.margin,
                job.out, job.outWidth, job.outHeight,
                if (profile?.refractionEnabled == false) 0f else profile?.refractionStrength ?: 1f,
                job.remapTables,
                illuminate = !job.preserveBackdropColors,
                allOpaque = allOpaque,
                fadeRowWeights = fadeRowWeights
            )
        }
    }

    fun close() {
        if (closed) return
        closed = true
        mainHandler.removeCallbacksAndMessages(null)
        trailingPosted = false
        reblurPosted = false
        releaseAll()
        clearRoots()
        entries.clear()
        viewTargets.clear()
        source = null
    }
}
