// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.host

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.annotation.MainThread
import androidx.core.graphics.ColorUtils
import com.lumen.coacervation.engine.glow.GlowEngine
import com.lumen.coacervation.engine.material.ControlShadowDrawable
import com.lumen.coacervation.engine.material.ModernMaterialDrawables
import com.lumen.coacervation.engine.model.LumenEffectTuning
import com.lumen.coacervation.engine.model.LumenPalette
import com.lumen.coacervation.engine.model.SkinId
import com.lumen.coacervation.engine.model.SurfaceRole
import com.lumen.coacervation.engine.runtime.ActivitySkinSession
import com.lumen.coacervation.engine.runtime.SkinSessionDiagnostics
import java.lang.ref.WeakReference

/**
 * 一个 Activity 接入凝光视效引擎的全部入口（适配标准 §2）。
 *
 * 用组合而不是继承：任何 Activity 基类（`Activity`、`AppCompatActivity`、`ComponentActivity`、BetterAndroid 的
 * `AppViewsActivity`……）都能持有一个委托，并把下列生命周期与输入事件转发给它：
 *
 * | Activity 回调 | 委托方法 |
 * |---|---|
 * | `dispatchTouchEvent` | [onDispatchTouchEvent]（在 `super` 之前） |
 * | `onStart` / `onStop` | [onStart] / [onStop] |
 * | `onTrimMemory` / `onLowMemory` | [onTrimMemory] / [onLowMemory] |
 * | `onDestroy` | [onDestroy]（在 `super` 之前） |
 *
 * 不想手写转发可以直接继承 [LumenActivity]。
 *
 * 委托**不接管** `onCreate`、Window、contentView、系统栏、语言或重建时机；会话只在宿主显式调用 [prepare] 后创建，
 * 因此宿主的隐私授权门、早退分支都保持原样（未授权分支不得调用 [prepare]）。
 *
 * 线程：全部在主线程调用。
 *
 * @param paletteProvider 首次需要配色时调用一次，结果在本 Activity 生命周期内缓存。
 * @param controlShadowProvider 首次需要控件阴影配置时调用一次并缓存；默认 [LumenControlShadowOptions.DISABLED]。
 *   开启后 [surface] 一族背景外包一层软阴影（含未准备会话的静态路径），见 [LumenControlShadow]。
 * @param effectTuningProvider 首次需要视效调参时调用一次，结果在本 Activity 生命周期内缓存；改动后重建 Activity 生效。
 *   默认 [LumenEffectTuning.DEFAULT]（引擎原样）。保持在末位参数，既有尾随 lambda 写法不变。
 */
@MainThread
public class LumenActivityDelegate @JvmOverloads constructor(
    private val activity: Activity,
    private val paletteProvider: () -> LumenPalette,
    private val controlShadowProvider: () -> LumenControlShadowOptions = { LumenControlShadowOptions.DISABLED },
    private val effectTuningProvider: () -> LumenEffectTuning = { LumenEffectTuning.DEFAULT }
) {
    private var session: ActivitySkinSession? = null
    private var paletteOrNull: LumenPalette? = null
    private var effectTuningOrNull: LumenEffectTuning? = null
    private var controlShadowOrNull: LumenControlShadowOptions? = null
    private var lifecycleEnded = false
    private class ShadowEntry(val ref: WeakReference<ControlShadowDrawable>, val role: SurfaceRole)

    /** Material opacity per [SurfaceRole], kept across [prepare] so values set before the session still apply. */
    private val materialOpacities = FloatArray(SurfaceRole.entries.size) { 1f }
    /** Weakly tracked shadow wrappers from [surface] so role opacity updates also scale cast/contact shadows. */
    private val shadows = ArrayList<ShadowEntry>()
    private val density: Float get() = activity.resources.displayMetrics.density

    /** 本 Activity 使用的配色；未准备会话时也可用（授权前的界面同样需要中性配色）。 */
    public val palette: LumenPalette
        get() = paletteOrNull ?: paletteProvider().also { paletteOrNull = it }

    /**
     * 本 Activity 使用的视效调参（边缘高光、长按拖动光晕）。与 [palette] 一样首次读取后缓存，
     * 会话、未准备时的静态表面、`LumenElasticInteraction` 的默认值都读它。
     */
    public val effectTuning: LumenEffectTuning
        get() = effectTuningOrNull ?: effectTuningProvider().also { effectTuningOrNull = it }

    /** 本 Activity 的控件阴影配置；首次读取后缓存，改动后重建 Activity 生效。 */
    public val controlShadow: LumenControlShadowOptions
        get() = controlShadowOrNull ?: controlShadowProvider().also { controlShadowOrNull = it }

    /** 是否已准备会话。 */
    public val isPrepared: Boolean get() = session != null && !lifecycleEnded

    // ---------------- 会话 ----------------

    /**
     * 创建本 Activity 的视效会话：读取材质选择，申请高级材质渲染权，失败时准备柔光回退。幂等。
     * 只能在宿主自己的授权门、早退检查都通过之后调用。
     */
    public fun prepare() {
        if (lifecycleEnded || session != null) return
        val created = ActivitySkinSession.create(activity, palette, effectTuning)
        session = created
        for (role in SurfaceRole.entries) {
            val value = materialOpacities[role.ordinal]
            if (value < 1f) created.setMaterialOpacity(role, value)
        }
    }

    /**
     * 材质浓度（MATERIAL_OPACITY.md）：0 接近清玻璃（只剩轮廓），1 为默认外观。作用于 [role] 的全部引擎表面，
     * 已创建的背景立即生效；文字与 `View.alpha` 不受影响。逐帧可调（不分配、不重建着色器）。
     * 卡片、弹窗、栏与按钮等承载文字的角色有可读性下限；超出 0..1 截断，NaN 忽略。
     */
    public fun setMaterialOpacity(role: SurfaceRole, value: Float) {
        if (lifecycleEnded || !value.isFinite()) return
        val next = value.coerceIn(0f, 1f)
        if (materialOpacities[role.ordinal] == next) return
        materialOpacities[role.ordinal] = next
        session?.setMaterialOpacity(role, next)
        syncShadowMaterialOpacity(role, next)
    }

    /** 对全部角色设置同一个材质浓度，见 [setMaterialOpacity]。 */
    public fun setMaterialOpacity(value: Float) {
        if (lifecycleEnded || !value.isFinite()) return
        val next = value.coerceIn(0f, 1f)
        var changed = false
        for (i in materialOpacities.indices) if (materialOpacities[i] != next) { materialOpacities[i] = next; changed = true }
        // One pass over the surfaces for all roles, instead of one per role.
        if (changed) {
            session?.setMaterialOpacities(materialOpacities)
            syncShadowMaterialOpacity(null, next)
        }
    }

    private fun syncShadowMaterialOpacity(role: SurfaceRole?, value: Float) {
        for (i in shadows.size - 1 downTo 0) {
            val entry = shadows[i]
            val shadow = entry.ref.get()
            if (shadow == null) shadows.removeAt(i)
            else if (role == null || entry.role == role) shadow.setRoleMaterialOpacity(value)
        }
    }

    /** 最近一次为 [role] 请求的材质浓度。 */
    public fun materialOpacity(role: SurfaceRole): Float = materialOpacities[role.ordinal]

    /**
     * 把会话绑定到可见的内容根 View（通常在 `setContentView` 之后）。
     *
     * @param onFailure 只在**整个**高级材质渲染器失败并已持久化回退时回调一次，且总在当前调用栈之外；
     *   宿主通常在这里提示并 `recreate()`。后端的正常降级（REFRACTION → BLUR → TRANSLUCENT）不会回调。
     * @return 未准备或 Activity 已结束返回 false。
     */
    public fun bindRoot(root: View, onFailure: (() -> Unit)? = null): Boolean {
        if (lifecycleEnded) return false
        return session?.bindRoot(root, onFailure) ?: false
    }

    /**
     * 当前在画的引擎，供 [com.lumen.coacervation.engine.glow.GlowFloatingChrome] 等组件现取现用。
     * 生命周期结束或未准备时为 null。**不得缓存**：高级材质中途失败后会换成柔光。
     */
    public val engine: GlowEngine?
        get() = if (lifecycleEnded) null else session?.engine

    // ---------------- 通知（适配标准 §4） ----------------

    /**
     * 在 Activity 的 `dispatchTouchEvent` 里、调用 `super` **之前**转发。
     * 高级材质据此把"抑制解除"这类重同步挪出手指按住的时段，避免新手势头几帧迟滞。
     */
    public fun onDispatchTouchEvent(event: MotionEvent) {
        if (lifecycleEnded) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> session?.notifyGestureActive(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> session?.notifyGestureActive(false)
        }
    }

    /**
     * 显式位移通知：用 `translationX/Y`、`scale`、属性动画移动了带引擎表面的 View 时，**每一帧**都要调用。
     * 属性动画不触发滚动回调、也不重录子 View 的显示列表；不通知的话玻璃采样会停在动画中途的位置。
     * 滚动位置的同步通知使用 [notifyScrollPositionChanged]，不提前消费本方法合并的动画批次。
     */
    public fun notifyPositionChanged() {
        if (!lifecycleEnded) session?.notifyPositionChanged()
    }

    /** Optional window hint; unscoped notification remains the compatibility fallback. */
    public fun notifyPositionChanged(changedView: View) {
        if (!lifecycleEnded) session?.notifyPositionChanged(changedView)
    }

    /**
     * 只是这个表面自己被变换（长按拖动排序的行、抬起时的缩放），它下面的内容并没有滑动。
     * 引擎照常按新原点重录，但**不**因此把整窗切到稳定底图并降级着色——排序时顶/底栏的玻璃因此
     * 不会整组换源闪一下。内容真的在表面下方滑动时仍然用 [notifyPositionChanged] / [notifyScrollPositionChanged]。
     */
    public fun notifySurfaceTransformChanged(changedView: View) {
        if (!lifecycleEnded) session?.notifySurfaceTransformChanged(changedView)
    }

    /**
     * 在滚动容器实际更新 scrollX/Y 后调用，包含拖动、惯性和程序滚动。
     * 只同步刷新该容器后代中采样原点已过期的可见表面；零位移时不调用。
     * ViewTreeObserver 的窗口滚动监听仍作保底，调用方负责解绑自己的滚动回调。
     */
    public fun notifyScrollPositionChanged(scrollHost: View) {
        if (!lifecycleEnded) session?.notifyScrollPositionChanged(scrollHost)
    }

    /** 悬浮表面下方的内容层（必须是悬浮表面的兄弟而不是祖先），供柔光的软件透镜采样。 */
    public fun bindContentSource(view: View) {
        if (!lifecycleEnded) session?.bindContentSource(view)
    }

    // ---------------- 表面（适配标准 §5） ----------------

    /** 按语义角色取表面背景。未准备会话时返回等价的静态材质，调用方无需判断。
     *  控件阴影开启时（[controlShadow]）外包一层软阴影；阴影在边界外绘制，宿主需保证祖先不裁剪。 */
    public fun surface(color: Int, radiusDp: Float, role: SurfaceRole): Drawable {
        val safeRadiusDp = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(0f) else 0f
        val base = session?.surfaceBackground(color, safeRadiusDp, role)
            ?: ModernMaterialDrawables.fallback(color, safeRadiusDp * density, density, role, isDark,
                effectTuning)
        val wrapped = run {
            val radiusDp = safeRadiusDp
            LumenControlShadow.wrap(base, radiusDp, density, controlShadow, isDark)
        }
        if (wrapped is ControlShadowDrawable) {
            if (!lifecycleEnded) {
                for (i in shadows.size - 1 downTo 0) if (shadows[i].ref.get() == null) shadows.removeAt(i)
                shadows.add(ShadowEntry(WeakReference(wrapped), role))
            }
            val roleOpacity = materialOpacities[role.ordinal]
            if (roleOpacity < 1f) wrapped.setRoleMaterialOpacity(roleOpacity)
        }
        return wrapped
    }

    /** 卡片角色表面背景（[SurfaceRole.CARD]，默认圆角 15dp）；未准备会话时返回等价静态材质。 */
    public fun cardBackground(color: Int = palette.surface, radiusDp: Float = 15f): Drawable =
        surface(color, radiusDp, SurfaceRole.CARD)

    /** 悬浮栏/胶囊角色表面背景（[SurfaceRole.FLOATING]，默认圆角 28dp）；未准备会话时返回等价静态材质。 */
    public fun floatingBackground(color: Int = palette.surface, radiusDp: Float = 28f): Drawable =
        surface(color, radiusDp, SurfaceRole.FLOATING)

    /** 顶栏角色表面背景（[SurfaceRole.TOP_BAR]，默认直角）；未准备会话时返回等价静态材质。 */
    public fun topBarBackground(color: Int = palette.surface, radiusDp: Float = 0f): Drawable =
        surface(color, radiusDp, SurfaceRole.TOP_BAR)

    /** 选中态条目/滑块角色表面背景（[SurfaceRole.SELECTED_ITEM]，默认圆角 22dp）；未准备会话时返回等价静态材质。 */
    public fun selectionBackground(color: Int = palette.surface, radiusDp: Float = 22f): Drawable =
        surface(color, radiusDp, SurfaceRole.SELECTED_ITEM)

    /** 弹窗/卡片面板角色表面背景（[SurfaceRole.MODAL]，默认圆角 28dp）；未准备会话时返回等价静态材质。 */
    public fun modalBackground(color: Int = palette.surface, radiusDp: Float = 28f): Drawable =
        surface(color, radiusDp, SurfaceRole.MODAL)

    /** 入口与全屏形变共享的表面；未生效高级材质时返回等价的静态背景。 */
    public fun motionSurfaceBackground(color: Int = palette.surface, radiusDp: Float): Drawable =
        surface(color, radiusDp, SurfaceRole.MOTION_SURFACE)

    /** 动态形变层只在高级材质已生效时接管；否则返回 null，由宿主保留自绘边界。 */
    public fun liquidMotionSurfaceBackgroundOrNull(color: Int = palette.surface, radiusDp: Float): Drawable? {
        if (!isLiquidEffective) return null
        val safeRadius = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(0f) else 0f
        return session?.surfaceBackground(color, safeRadius, SurfaceRole.MOTION_SURFACE)
    }

    /** 悬浮栏里的圆形按钮、选中指示：轻量叠层，不做逐个光学采样。 */
    public fun chromeOverlayBackground(color: Int = palette.surface, radiusDp: Float, selected: Boolean = false): Drawable =
        ModernMaterialDrawables.chromeOverlay(color, (if (radiusDp.isFinite()) radiusDp.coerceAtLeast(0f) else 0f) * density, density,
            if (selected) SurfaceRole.SELECTED_ITEM else SurfaceRole.FLOATING, isDark, effectTuning)

    /** 授权前也可用的窗口背景：只用配色，不读材质偏好、不做位图工作。 */
    public fun neutralWindowBackground(): Drawable = ModernMaterialDrawables.neutralWindow(palette)

    // ---------------- 控件（适配标准 §5.3） ----------------

    /**
     * 文字按钮换装：玻璃作为直接背景，涟漪放在前景（前景涟漪不会切断玻璃 Drawable 的 View 回调）。
     * 未准备会话时不做任何事。
     */
    public fun styleActionButton(view: TextView, filled: Boolean, radiusDp: Float = 20f) {
        if (!isPrepared) return
        val safeRadiusDp = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(0f) else 0f
        val text = palette.textSecondary
        view.setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(ColorUtils.setAlphaComponent(text, 0x66), text)))
        view.backgroundTintList = null
        replaceBackground(view,
            surface(palette.surface, safeRadiusDp, if (filled) SurfaceRole.FILLED_BUTTON else SurfaceRole.TEXT_BUTTON))
        val mask = GradientDrawable().apply {
            cornerRadius = safeRadiusDp * density
            setColor(Color.WHITE)
        }
        view.foreground = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(palette.primary, 0x33)),
            controlOutline(safeRadiusDp, filled), mask)
    }

    /** 可选中的条目：选中时用 SELECTED_ITEM，否则 CARD。 */
    public fun styleSelectionControl(view: View, radiusDp: Float, selected: Boolean) {
        if (!isPrepared) return
        val safeRadiusDp = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(0f) else 0f
        replaceBackground(view,
            surface(palette.surface, safeRadiusDp, if (selected) SurfaceRole.SELECTED_ITEM else SurfaceRole.CARD))
        view.foreground = controlOutline(safeRadiusDp, selected)
    }

    /**
     * 返回选框对应的背景与前景描边 Drawable（未准备会话时返回 null），无需创建临时 [View]。
     * 背景与 [styleSelectionControl] 同源（已生效高级材质时参与实时光学采样，否则返回静态材质）。
     */
    public fun selectionDrawables(radiusDp: Float, selected: Boolean): SelectionDrawables? {
        if (!isPrepared) return null
        val safeRadiusDp = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(0f) else 0f
        return SelectionDrawables(
            background = surface(palette.surface, safeRadiusDp, if (selected) SurfaceRole.SELECTED_ITEM else SurfaceRole.CARD),
            foreground = controlOutline(safeRadiusDp, selected)
        )
    }

    /** 小语义标签：保留可读的实色字形，不做逐个光学采样。 */
    public fun styleStatusChip(view: TextView, accent: Int, radiusDp: Float = 9f) {
        if (!isPrepared) return
        val safeRadiusDp = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(0f) else 0f
        replaceBackground(view, GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(ColorUtils.setAlphaComponent(palette.surface, 210),
                ColorUtils.setAlphaComponent(palette.surface, 160))).apply {
            cornerRadius = safeRadiusDp * density
            setStroke(density.toInt().coerceAtLeast(1), ColorUtils.setAlphaComponent(accent, 180))
        })
    }

    /** 控件描边：聚焦/按下时加粗加深。供可选模块 `lumen-controls` 与宿主自定义控件复用。 */
    public fun controlOutline(radiusDp: Float, emphasized: Boolean = false): Drawable =
        LumenControlOutline.create(density, palette.primary, radiusDp, emphasized)

    // ---------------- 回弹（适配标准 §5.4） ----------------

    /**
     * 让一个已在层级中的滚动 View 以前景内容参与系统 stretch（包进回弹视口，距离接到引擎的光学增益）。
     * 失败时保持原层级并返回 null——回弹只是修饰，不能拖垮页面。
     */
    public fun installStretch(scrollTarget: View, isStretchAllowed: () -> Boolean = { true }): View? =
        if (lifecycleEnded) null else session?.installStretchViewport(scrollTarget, isStretchAllowed)

    /** 结束一次回弹（例如翻页离开该页时），让视口立即归位。 */
    public fun finishStretch(view: View?) {
        if (!lifecycleEnded) session?.finishStretchViewport(view)
    }

    // ---------------- 状态与诊断 ----------------

    /** 持久化选择是否请求高级材质；未准备时为 false。 */
    public val isLiquidRequested: Boolean get() = session?.requestedSkin == SkinId.LIQUID

    /** 高级材质是否已在本 Activity 生效。 */
    public val isLiquidEffective: Boolean get() = session?.effectiveSkin == SkinId.LIQUID

    /** 当前实际渲染后端名称（REFRACTION / BLUR / TRANSLUCENT）；柔光或未准备时为 null。 */
    public val backendName: String? get() = session?.liquidBackendName

    /** 只读诊断摘要，不暴露渲染器或 View。 */
    public fun diagnostics(): SkinSessionDiagnostics? = session?.diagnostics

    /** Per-renderer work counters; null before preparation, after close or on non-Liquid fallback. */
    public fun liquidWorkDiagnostics(): com.lumen.coacervation.engine.liquid.LiquidWorkDiagnostics? =
        session?.liquidWorkDiagnostics()

    // ---------------- 生命周期转发 ----------------

    /** 转发 Activity `onStart()`（须在 `super.onStart()` 之后调用）：恢复活动渲染与采样调度。 */
    public fun onStart() {
        session?.onActivityStarted()
    }

    /** 转发 Activity `onStop()`（须在 `super.onStop()` 之前调用）：暂停后台期间的渲染与实时采集。 */
    public fun onStop() {
        session?.onActivityStopped()
    }

    /** 转发 Activity `onTrimMemory(level)`（须在 `super.onTrimMemory(level)` 之前调用）：按引擎分级策略修剪或释放图形资源。 */
    public fun onTrimMemory(level: Int) {
        session?.onTrimMemory(level)
    }

    /** 转发 Activity `onLowMemory()`（须在 `super.onLowMemory()` 之前调用）：释放可丢弃图形资源。 */
    public fun onLowMemory() {
        session?.onLowMemory()
    }

    /** 在 Activity `onDestroy` 调用 `super` 之前调用。幂等。 */
    public fun onDestroy() {
        lifecycleEnded = true
        shadows.clear()
        val current = session
        session = null
        current?.close()
    }

    private val isDark: Boolean get() = ColorUtils.calculateLuminance(palette.background) < .5

    /** 选框控件的双层 Drawable 组合：背景表面与视口固定描边前景。 */
    public data class SelectionDrawables(
        public val background: Drawable,
        public val foreground: Drawable
    )

    public companion object {
        /**
         * 无状态静态表面背景工厂：无需 [Activity]、会话或临时 [View]，输出与未准备会话时的 [surface] 完全一致。
         * 适用于脱离 Activity 生命周期的宿主卡片与列表项。
         */
        @JvmStatic
        @JvmOverloads
        public fun staticSurfaceBackground(
            palette: LumenPalette,
            density: Float,
            color: Int = palette.surface,
            radiusDp: Float = 15f,
            role: SurfaceRole = SurfaceRole.CARD,
            controlShadow: LumenControlShadowOptions = LumenControlShadowOptions.DISABLED,
            effectTuning: LumenEffectTuning = LumenEffectTuning.DEFAULT
        ): Drawable {
            require(density.isFinite() && density > 0f) { "density must be finite and positive" }
            val safeRadiusDp = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(0f) else 0f
            val dark = ColorUtils.calculateLuminance(palette.background) < .5
            val base = ModernMaterialDrawables.fallback(color, safeRadiusDp * density, density, role, dark, effectTuning)
            return LumenControlShadow.wrap(base, safeRadiusDp, density, controlShadow, dark)
        }

        /**
         * 无状态静态选框 `(background, foreground)` Drawable 工厂：无需 [Activity]、会话或临时 [View]。
         * 背景按 [selected] 选取 [SurfaceRole.SELECTED_ITEM] / [SurfaceRole.CARD]，前景为视口固定的 [LumenControlOutline]。
         */
        @JvmStatic
        @JvmOverloads
        public fun staticSelectionBackgrounds(
            palette: LumenPalette,
            density: Float,
            radiusDp: Float,
            selected: Boolean,
            controlShadow: LumenControlShadowOptions = LumenControlShadowOptions.DISABLED,
            effectTuning: LumenEffectTuning = LumenEffectTuning.DEFAULT
        ): SelectionDrawables {
            require(density.isFinite() && density > 0f) { "density must be finite and positive" }
            val safeRadiusDp = if (radiusDp.isFinite()) radiusDp.coerceAtLeast(0f) else 0f
            return SelectionDrawables(
                background = staticSurfaceBackground(
                    palette = palette,
                    density = density,
                    color = palette.surface,
                    radiusDp = safeRadiusDp,
                    role = if (selected) SurfaceRole.SELECTED_ITEM else SurfaceRole.CARD,
                    controlShadow = controlShadow,
                    effectTuning = effectTuning
                ),
                foreground = LumenControlOutline.create(density, palette.primary, safeRadiusDp, selected)
            )
        }
    }
}

