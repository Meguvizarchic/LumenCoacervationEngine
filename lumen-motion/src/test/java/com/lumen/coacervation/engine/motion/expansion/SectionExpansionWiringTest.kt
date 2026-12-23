// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.motion.expansion

import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.assertOrdered
import com.lumen.coacervation.engine.contract.before
import com.lumen.coacervation.engine.contract.MotionSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手风琴分节动画的接线护栏（源码断言，与 AdaptiveGlowRenderGuardTest 同款思路）。
 *
 * 拦的是会**静默退化回旧观感**的写法：展开/收起绕开进度驱动器、
 * 动画帧不喂 Liquid 位移通知（位移表面会折射滞后底图）、收尾时 offsets 复位
 * 早于 `GONE` 布局落地（下层控件先回弹再被顶回——一帧跳变）。
 */
class SectionExpansionWiringTest {

    // 来源工程还断言了宿主侧"展开/收起必须委托给控制器并接上位移通知"——那是宿主义务，
    // 见 docs/INTEGRATION_STANDARD.md §13.7。
    // 只接受简单文件名：MotionSource.file 按简单文件名解析，旧的 substringAfterLast 会把目录前缀
    // 悄悄丢掉——带前缀的写法看起来在断言来源工程的路径，实际什么都没校验。直接判失败，别让死路径继续存在。
    private fun source(fileName: String): String {
        require(!fileName.contains('/')) {
            "pass a bare file name; '$fileName' would silently drop its directory prefix and assert nothing"
        }
        return MotionSource.file(fileName.removeSuffix(".kt"))
    }


    @Test fun deckDepthProjectsRecoilAndPreservesHostProperties() {
        val controller = source("SectionExpansionController.kt")
        val offsets = controller.after("private class MotionOffsets").before("private class ScrollFollow")
        assertTrue(offsets.contains("view.translationZ = writtenZ"))
        assertTrue(offsets.contains("view.clipBounds = clip"))
        assertTrue(offsets.contains("view.getClipBounds(observedClip)"))
        assertTrue(offsets.contains("if (!clipTaken && !ownsClip(view)) clipTaken = true"))
        assertTrue(offsets.contains("view.translationZ == writtenZ"))
        assertTrue(!offsets.contains("view.scaleX =") && !offsets.contains("view.scaleY ="))
        assertTrue(offsets.contains("ElasticViewTransforms.write(view,"))
        assertTrue(offsets.contains("depth?.setFactor(view, factor)"))
        assertTrue(offsets.contains("depth?.release(view)"))
        assertTrue(offsets.contains("originalAlpha * opacity") && offsets.contains("alphaTaken = true"))
        assertTrue(controller.contains("offsets.depth(row, factor)"))
        assertTrue(controller.contains("ElasticViewTransforms.depthScale(row)"))
        assertTrue(!controller.contains("card.clipBounds = null"))
        assertTrue(controller.contains("frame?.visibleHeight(row)"))
        assertTrue(controller.contains("height -= controller.shrinkThrough(controller.ownShrink + controller.nestedShrink, levels)"))
        assertTrue(controller.contains("if (view === controller.card) controller.rowLevels.count { it.chainIndex < index }"))
        assertTrue(controller.contains("else controller.rowLevels.count { it.chainIndex <= index }"))
        assertTrue(controller.contains("controller.nestedShrink = nested"))
        // 外部写入者接管过这一行之后必须重新申请景深层，否则该行会在剩余过渡里永久失去景深。
        assertTrue(controller.contains("if (current != null && !ElasticViewTransforms.ownsDepth(view, current)) depth = null"))
        assertTrue(controller.contains("AnimatorDurationScale.current(card.context)"))
        assertTrue(offsets.contains("recordLayered(view, y)"))
        assertTrue(offsets.contains("state.deck?.restore(view)"))
    }

    /**
     * 瞬时位移（兄弟收起的跟随、抽牌的行偏移）不能被当成静止基线：回弹租约的 `original` 记的是
     * 启动那一刻 View 上的平移，重新登记 View 时照抄它就会把那段位移永久留下（子级卡片错位）。
     */
    @Test fun followerBaselineSurvivesTransientOffsetsAndRecoilTakeover() {
        val controller = source("SectionExpansionController.kt")
        assertTrue("基线必须按 View 跨分节、跨帧保留",
            controller.contains("private val rests = java.util.WeakHashMap<View, Rest>()"))
        val baseline = controller.after("private fun baseline(view: View): Float")
            .before("const val CARD_CORNER_DP")
        assertTrue("View 仍停在上次写入值时沿用旧基线",
            baseline.contains("abs(current - recorded.lastWritten) <= BASELINE_EPSILON"))
        assertTrue("回弹正在写它时也沿用旧基线",
            baseline.contains("abs(current - (recoil.writtenY + recoil.layeredY)) <= BASELINE_EPSILON"))
        assertTrue("只有别的写入者重新定过基线才改用新值",
            baseline.contains("return lease?.original?.translationY ?: current"))
        assertTrue("登记与每次写回都要维护基线",
            controller.contains("val rest = baseline(view)") &&
                controller.contains("rests.getOrPut(view) { Rest(state.originalY) }.lastWritten = y"))
        assertFalse("静止位不能再直接取回弹租约的原值",
            controller.contains("ElasticViewTransforms.leases.current(view)?.original?.translationY\n                ?: ElasticViewTransforms.baseY(view)"))
    }

    @Test fun sectionLengthScalesTheSpringThroughDensity() {
        val controller = source("SectionExpansionController.kt")
        assertTrue("采集几何时必须把密度交给弹簧，长度按 dp 判读",
            controller.contains("spring.adoptTravel(contentHeightPx.toFloat(), density)"))
        assertTrue("内容高度变化时同样要带上密度",
            controller.contains("controller.spring.adoptTravel(measuredHeight.toFloat(), controller.density)"))
        assertTrue("时长倍率由策略层给出，控制器不自己算",
            MotionSource.file("ExpansionMotionPolicy").contains("fun stiffnessFor(travelDp: Float)") &&
                !controller.contains("STIFFNESS"))
    }

    @Test fun controllerNotifiesTheRendererOnEveryFrame() {
        val controller = source("SectionExpansionController.kt")
        val frameBody = controller.after("override fun onPreDraw(): Boolean")
            .before("private fun applyScrollFollow()")
        frameBody.assertOrdered(
            "offsets.commit()",
            "for (notify in positionNotifications) notify()",
            "先落地本帧位移，再通知皮肤读取位置"
        )
        assertTrue("同帧退休分节也要提交最后一次位置，不能只通知仍在运行的分节",
            frameBody.contains("for (controller in retired) positionNotifications.add(controller.notifyPositionChanged)"))
    }

    @Test fun collapseDefersOffsetResetUntilLayoutLands() {
        val controller = source("SectionExpansionController.kt")
        val finishBody = controller.after("private fun finish(")
            .before("/** 无动画直达")
        assertTrue("收尾必须把 content 置回 GONE",
            finishBody.contains("View.GONE"))
        assertTrue("GONE 触发的重布局要等布局生效帧——offsets 复位必须挂在 preDraw 上，" +
            "同帧清零会让兄弟控件先回弹再被布局顶回（2026-09-23 真机实证的下层跳变）",
            controller.contains("observer.addOnPreDrawListener(this)") && finishBody.contains("retiring = true"))
        assertTrue("反转撤回退休，旧收尾不能清掉新一轮共享贡献",
            controller.after("fun setExpanded(").before("private fun beginExpandSetup")
                .contains("retiring = false"))
        val preDraw = controller.after("override fun onPreDraw(): Boolean")
            .before("private fun applyScrollFollow()")
        preDraw.assertOrdered(
            "controller.resetOffsets()",
            "val measuredHeight = controller.content.height",
            "必须先移除退休贡献，再读取剩余控制器的布局高度"
        )
    }

    @Test fun controllerDrivesCardClipAndSiblingGlideFromOneProgress() {
        val controller = source("SectionExpansionController.kt")
        assertTrue("卡片下边缘必须由逐帧圆角 outline 驱动（矩形 clipBounds 会切成直边截断）",
            controller.contains("clipToOutline") && controller.contains("invalidateOutline"))
        assertTrue("兄弟控件必须走 translationY 滑行（而非逐帧 relayout）",
            controller.contains("offsets.follow(sibling.view, -controller.shrinkThrough(controller.ownShrink, sibling.rowLevels))") && controller.contains("val y = state.originalY"))
        assertTrue("整张子牌必须从父级下方抽出，不能只以压扁或淡入替代位移",
            controller.contains("AccordionStackPolicy.cardTop") &&
                !controller.contains("offsets.fade(") && !controller.contains("offsets.add(content,"))
        assertTrue("透明牌面也必须遮住后牌，不能让后层文字透出",
            controller.contains("offsets.deck(row, (frontBottom - visualTop) / scale") &&
                controller.contains("frontBottom = maxOf(frontBottom, visualTop + height * scale)"))
        assertTrue("箭头转角必须由同一进度驱动",
            controller.contains("chevron.rotation"))
    }

    /**
     * 会变矮的**每一层**都要跟着收（2026-09-22 真机逐帧实证）。
     *
     * 兄弟控件靠 translationY 补偿，但祖先卡片自己的背景/描边画在布局矩形上：
     * 只裁分节卡时，外层卡片全程停在展开尺寸，收尾那一帧被布局一次性收掉——
     * 实测「净化进阶设置」收起动画第 1064 帧已静止，第 1069 帧单帧全屏差分 0.52
     * （与动画中段同量级），热区 y2666–3168 全在外层「净化」大卡的下边缘上。
     */
    @Test fun everyShrinkingAncestorIsClippedAlongWithTheCard() {
        val controller = source("SectionExpansionController.kt")
        val capture = controller.after("private fun captureActors()")
            .substringBefore("private fun clipLayer(", "MISSING")
        assertTrue("captureActors 必须能取到（函数名或结构变了就要同步这条护栏）",
            capture != "MISSING")
        assertTrue("祖先链上自己画东西的层必须进裁剪层列表",
            capture.contains("parent.background != null") && capture.contains("clipLayer(parent, rowModels.size)"))
        capture.assertOrdered(
            "ViewGroup.LayoutParams.WRAP_CONTENT",
            "if (parent !== card && parent.background != null)",
            "高度不是 wrap 的层不会变矮，必须在加它之前断链——裁它等于凭空切内容"
        )
        assertTrue("兄弟收集要从 content 起步，卡内位于 content 之后的控件同样要滑行",
            capture.contains("var node: View? = content"))

        val applyClip = controller.after("private fun applyClip(")
            .substringBefore("private fun applyScrollFollow(", "MISSING")
        assertTrue(applyClip != "MISSING")
        assertTrue("所有层共用同一个收缩量（内容高度的未完成部分），否则各层不同速",
            applyClip.contains("val shrink = ownShrink"))
        // 网格、横排之上的层看到的是换算成"行变矮多少"后的量；竖向列表里换算层数为 0，就是原值（适配标准 §14.3）。
        assertTrue("每层的收缩量必须登记到按 View 共用的接管权上",
            applyClip.contains("layer.takeover.press(layer.view, this, shrinkThrough(shrink, layer.rowLevels))"))
    }

    /**
     * 接管前的 outline 原值必须**按 View 只记一次**（2026-09-23 真机 logcat 实证）。
     *
     * 一张「进阶设置」大卡既是它自己那个分节的 card，又是它内部每个二级分节的 wrap
     * 祖先；两个相邻二级分节还共用它和页面大卡。原先每个控制器各存一份原值，后起步
     * 的那个就把**前一个控制器还挂着的 ClipLayer provider** 当成原值记下来，收尾时
     * 原样装回去——实测「增强进阶设置」卡真实高 4806 被还原成 `vis=2447` 的 provider
     * 裁住，页面大卡 6517 被裁到 4158，二级条目展开后直接从下部截断。而且自锁：
     * 下一轮 capture 读到的"原值"仍是这个假 provider，重启进程前每次展开都重演。
     */
    @Test fun theOutlineOriginalIsRecordedOncePerViewAndRestoredByTheLastOwner() {
        val controller = source("SectionExpansionController.kt")
        assertTrue("原值必须落在按 View 共用的登记表里，不能每个控制器各存一份",
            controller.contains("WeakHashMap<View, ClipTakeover>"))
        val takeover = controller.after("private class ClipTakeover(")
            .substringBefore("private var clipLayers", "MISSING")
        assertTrue(takeover != "MISSING")
        assertTrue("原值只在接管权创建时取一次",
            takeover.contains("OutlineState(view.outlineProvider, view.clipToOutline)"))
        assertTrue("各控制器分别登记自己的收缩量，合计后才是可见下沿——相加而不是互相覆盖",
            takeover.contains("shrinkByOwner") && takeover.contains("fullHeight - shrink"))
        assertTrue("只有最后一个占用者离开才还原原值",
            takeover.contains("if (shrinkByOwner.isEmpty())") &&
                takeover.contains("view.outlineProvider = original.provider"))
        assertTrue("新占用者加入时必须重取封顶高，否则按'它不存在'时的旧高度封顶",
            takeover.contains("fullHeight = view.height"))
        val clear = controller.after("private fun clearClip()")
            .substringBefore("private fun finish(", "MISSING")
        assertTrue(clear != "MISSING")
        assertTrue("交还时才把登记表项摘掉，且只摘无人占用的那一项",
            clear.contains("takeover.release(layer.view, this)) takeovers.remove(layer.view)"))
    }

    /**
     * 裁剪层的表面 Drawable 必须逐帧定界（2026-09-22 真机像素实测）。
     *
     * 只裁不定界时，玻璃表面仍按展开态矩形算边缘：下缘描边与菲涅尔/镜面 rim 全落在
     * 裁剪线之外，整段动画没有下缘光，落定重新定界才一次性出现——就是"边缘光效
     * 跳变加载"。实测 x=700 处底缘由平坦 26 变成 28→30→32 的描边梯度，左缘 44→40。
     * 与 2026-09-21（十一）承载层那条同源：正在被画的矩形必须交给 drawable。
     */
    @Test fun clippedSurfacesAreReboundedToTheRectBeingDrawn() {
        val controller = source("SectionExpansionController.kt")
        val takeover = controller.after("private class ClipTakeover(")
            .substringBefore("private var clipLayers", "MISSING")
        assertTrue(takeover != "MISSING")
        assertTrue("逐帧必须把裁剪矩形交给背景 drawable，否则整段动画缺下缘光",
            takeover.contains("view.background?.setBounds(0, 0, view.width, next.roundToInt())") &&
                takeover.contains("if (kotlin.math.abs(next - appliedBottom) < .5f) return"))
        assertTrue("还原时必须把定界交回布局矩形",
            takeover.contains("view.background?.setBounds(0, 0, view.width, view.height)"))
    }

    /**
     * 收起会缩短滚动范围，落定那一帧容器把 scrollY 钳回新上限——视角"停在原地、
     * 动画放完被瞬间拉上去"（2026-09-22 用户报告）。钳制必须提前摊到整条动画上。
     */
    @Test fun theViewportRidesTheCollapseInsteadOfBeingClampedAtTheEnd() {
        val controller = source("SectionExpansionController.kt")
        val follow = controller.after("private class ScrollFollow(")
            .substringBefore("private companion object", "MISSING")
        assertTrue(follow != "MISSING")
        assertTrue("共享视口终点按合成后的收缩量计算，不能重复扣子级",
            follow.contains("maximum - target") && controller.contains("target += controller.shrinkThrough(controller.targetShrink, Int.MAX_VALUE)"))
        assertTrue("滚动在同一个 preDraw 内统一写回，用户滚动后整组永久让位",
            follow.contains("SCROLL_YIELD_PX") && follow.contains("yielded = true"))
    }

    /**
     * 行显影沿取内容自己的已揭示高度，不能拿卡片裁剪线反算——两者差一个
     * `card.paddingBottom`，p=0 时第一行会残留一条半透明薄片（真机实测约 15px、
     * alpha≈0.23），收尾 GONE 时"啪"地消失。
     */
    @Test fun theRevealEdgeIsMeasuredOnTheContentItself() {
        val controller = source("SectionExpansionController.kt")
        val apply = controller.after("private fun apply(offsets: MotionOffsets)")
            .substringBefore("private fun applyClip(", "MISSING")
        assertTrue(apply != "MISSING")
        assertTrue("揭示沿必须扣除后代收缩，且不包含卡片内边距",
            apply.contains("val clipY = revealedHeight") &&
                controller.contains("height - nested - controller.ownShrink"))
    }

    /**
     * 落地回弹是选择性接入的统一后端：折叠时内容落到标题行上（途中先由标题行顶着，
     * 布局落地后由卡片接棒），展开时整张卡片连同标题行一起向下冲。
     * 拦的是"接了却没走落地窗口 / 反转时留着上一段的余势 / 无动画直达时留下半截形变"。
     */
    @Test fun recoilIsOptInAndLandsOnTheHeaderWhenFolding() {
        val controller = source("SectionExpansionController.kt")
        assertTrue("不接就完全没有回弹：开关默认关闭", controller.contains("recoil: Boolean = false"))
        assertTrue("回弹必须全程压在卡片上——标题行没有边框，压它会让边框在交接那一帧跳",
            controller.contains("private fun startRecoil(expanding: Boolean)"))
        assertTrue("展开：下沿到达预定位置被顶住，上沿被内容带着往下拉扯，整体顺着展开方向继续往下",
            controller.contains("ReturnRecoilEdges(bottom = travel), ReturnRecoilEdges(bottom = velocity),") &&
                controller.contains("titleTravelX = 0f, titleTravelY = travel, hasTitle = true"))
        assertTrue("两个方向都必须压满就放手：等弹簧报静止再放，那约一百毫秒的死区就是完全收起来之后才弹",
            controller.contains("if (progress >= 1f)") &&
                !controller.contains("if (expanding && progress >= 1f)"))
        assertTrue("回弹必须走统一后端，接入方不自己实现曲线",
            controller.contains("LumenRecoil.start(card, edges, { if (!ticking) notifyPositionChanged() })"))
        assertTrue("预压窗口必须挂在还看得见位移的那一段",
            controller.contains("const val PRESS_FROM = .2f") &&
                controller.contains("const val PRESS_TO = .05f") &&
                controller.contains("recoilReleased = true"))
        assertTrue("窗口内线性施压，动画没停之前控件就已经被压下去",
            controller.contains("session.press(sqrt(progress))"))
        assertTrue("收起必须等 GONE 重布局落地后卡片才接棒，否则落地那一帧几何已变、驱动会自行退出",
            controller.contains("recoilPending = true") &&
                controller.contains("private fun landRecoil()") &&
                controller.contains("controller.landRecoil()"))
        assertTrue("落地帧必须把姿态与动量一起接手，弹簧不再补冲量，形变与速度都连续",
            controller.contains("val holding = recoilSessions.firstOrNull()") &&
                controller.contains("LumenRecoil.resume(card, holding)"))
        assertTrue("接手失败时不能让那段姿态凭空消失",
            controller.contains("?: holding.calm()"))
        assertTrue("展开必须从运动一开始就压：这一下就是预拉，和落地是同一段连续曲线",
            controller.contains("val from = if (expanding) 1f else PRESS_FROM") &&
                controller.contains("(from - remaining) / (from - PRESS_TO)"))
        assertTrue("可见下沿没变就不该重定界/重算描边；动画期间也不要和共享帧重复通知位移",
            controller.contains("if (kotlin.math.abs(next - appliedBottom) < .5f) return") &&
                controller.contains("if (!ticking) notifyPositionChanged()"))
        assertTrue("嵌套分节的位移必须可叠加：行偏移写回时叠上回弹姿态，两边同时写也不互相覆盖",
            controller.contains("private fun recoilY(view: View): Float") &&
                controller.contains("lease.writtenY - lease.original.translationY") &&
                controller.contains("state.originalY + recoilY(view)"))
        assertTrue("幅度必须按展开后的控件质量加权",
            controller.contains("ReturnRecoilPolicy.amplitudeGain(card.width.toFloat(), card.height.toFloat(), density)") &&
                controller.contains("gain = gain"))
        assertTrue("反转时上一段的余势先收掉，新方向到自己的窗口再起",
            controller.after("fun setExpanded(").before("private fun beginExpandSetup")
                .contains("calmRecoil()"))
        assertTrue("无动画直达与卸载必须立刻还原，不能留着半截形变",
            controller.after("private fun snapTo(").before("private fun teardown(")
                .contains("cancelRecoil()"))
    }

    @Test fun lowDurationScaleAdvancesFullSpeedAndPendingSetupGuardsDoublePreDrawAndDetach() {
        val controller = source("SectionExpansionController.kt")
        val doFrame = MotionSource.code(MotionSource.functions(controller, "doFrame").single())
        doFrame.assertOrdered(
            ".coerceAtMost(MAX_FRAME_STEP_SECONDS)",
            "while (remaining > 0f && !atRest)",
            "必须先截断原始墙钟 dt 再除以 durationScale，并切片送入 spring.step 避免 3x 锁死"
        )
        assertTrue("必须切片送入 spring.step 避免 3x 锁死", doFrame.contains("spring.step(slice)"))

        val baselineFrames = stepSliced(durationScale = 1f)
        val fastFrames = stepSliced(durationScale = 0.1f)
        assertTrue("0.1x 动画倍率应在约 1/10 帧数内收敛，不能被 0.05s 单步钳位锁死在 3x（$baselineFrames vs $fastFrames）",
            fastFrames * 5 <= baselineFrames)

        val begin = MotionSource.code(MotionSource.functions(controller, "beginExpandSetup").single())
        val teardown = MotionSource.code(MotionSource.functions(controller, "teardown").single())
        assertTrue("仅当本轮新建 MotionFrame 时才补画首帧，防止已有共享帧在同轮 onPreDraw 跑两次",
            begin.contains("val createdFrame = frame == null && frames[card.rootView] == null") &&
                begin.contains("if (createdFrame) frame?.onPreDraw()"))
        assertTrue("等待首帧布局期间离窗必须解除 pendingSetup 并收尾",
            begin.contains("pendingDetachListener = detachListener") &&
                teardown.contains("pendingDetachListener = null"))
    }

    private fun stepSliced(durationScale: Float): Int {
        val spring = ExpansionMotionPolicy.Spring(target = 1f)
        spring.adoptTravel(600f, 3f)
        var frames = 0
        while (frames < 600) {
            frames++
            var remaining = (1f / 60f) / durationScale
            var atRest = false
            while (remaining > 0f && !atRest) {
                val slice = minOf(remaining, ExpansionMotionPolicy.MAX_STEP_SECONDS)
                atRest = spring.step(slice)
                remaining -= slice
            }
            if (atRest) break
        }
        return frames
    }
}
