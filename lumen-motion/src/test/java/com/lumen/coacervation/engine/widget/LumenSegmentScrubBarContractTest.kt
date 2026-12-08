package com.lumen.coacervation.engine.widget

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.before
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分段档位条作为"内联页面滑块"时的约定：连续位置要逐帧报给跟随者（原始类型接口，不装箱），
 * 松手先报结束再报提交；换档时按行进方向给滑块一个落位冲量；对外可程序同步选中项。
 */
class LumenSegmentScrubBarContractTest {
    private val bar = MotionSource.file("LumenSegmentScrubBar")

    @Test fun scrubbingReportsEveryPositionAndEndsBeforeTheCommit() {
        assertTrue(bar.contains("var onScrub: OnScrubListener? = null"))
        assertTrue(bar.contains("fun interface OnScrubListener"))
        assertTrue(bar.contains("var onScrubStart: (() -> Unit)? = null"))
        assertTrue(bar.contains("var onScrubEnd: ((Int, Float) -> Unit)? = null"))
        val move = bar.after("if (gesture.intent == NavigationBarIntent.SCRUB) {").before("val factor = NavigationBarMotion.displacementScale")
        assertTrue(move.contains("onScrubStart?.invoke()"))
        assertTrue(move.contains("onScrub?.onScrub(displayedPosition)"))
        val up = bar.after("val target = gesture.finish(false, displayedPosition, releaseIndex, count)").before("touchActive = false")
        assertTrue(up.contains("onScrubEnd?.invoke(target ?: selected, velocity)"))
        assertTrue(up.indexOf("onScrubEnd?.invoke") < up.indexOf("onSelect?.invoke(target)"))
        // 提交判读以按下那一刻的选中项为准：跟随者在 onScrubEnd 里同步了选中项也不能漏掉提交。
        assertTrue(up.contains("val previous = gestureSelected"))
        assertTrue(up.contains("if (target != null && target != gestureSelected) onSelect?.invoke(target)"))
        val down = bar.after("MotionEvent.ACTION_DOWN -> {").before("MotionEvent.ACTION_MOVE -> {")
        assertTrue(down.contains("gestureSelected = selected"))
        assertTrue(bar.contains("@JvmOverloads\n    fun setSelectedIndex(index: Int, animate: Boolean = true)"))
        // 触摸进行中只同步语义：滑块由松手路径从当前位置连续滑过去，不能直接改到目标。
        val sync = MotionSource.functions(bar, "setSelectedIndex").single()
        assertTrue(sync.contains("if (touchActive) return"))
        assertTrue(sync.indexOf("if (touchActive) return") < sync.indexOf("reboundTo(pagerPosition, previous)"))
        // 直接落位也要先停掉在跑的回弹，否则下一帧它会把滑块拉回旧目标。
        assertTrue(sync.contains("stopRebound()"))
    }

    /** 取消、尺寸变化、脱离窗口与重新配置都必须结束进行中的拖动，否则跟随者会永远停在半路。 */
    @Test fun everyInterruptionEndsTheScrubForTheFollower() {
        assertTrue(bar.contains("private fun endScrubIfActive()"))
        val end = MotionSource.functions(bar, "endScrubIfActive").single()
        assertTrue(end.contains("onScrub?.onScrub(selected.toFloat())"))
        assertTrue(end.contains("onScrubEnd?.invoke(selected, 0f)"))
        for (name in listOf("cancelTouch", "resetInteraction", "configure")) {
            assertTrue(name, MotionSource.functions(bar, name).single().contains("endScrubIfActive()"))
        }
    }

    @Test fun landingBounceFollowsTheTravelDirection() {
        val rebound = MotionSource.functions(bar, "reboundTo").single()
        assertTrue(rebound.contains("if (target.roundToInt() != previous)"))
        assertTrue(rebound.contains("landingVelocity = physical.coerceIn(-1f, 1f) * dp(LANDING_KICK_DP_PER_SECOND)"))
        assertTrue(rebound.contains("val bounce = LumenSpring(landing, 0f, landingVelocity,"))
        assertTrue(bar.contains("private const val LANDING_KICK_DP_PER_SECOND"))
        assertTrue(bar.contains("val thumbX = lensX + landing"))
        assertTrue("形变真的变了才通知宿主刷新采样原点",
            bar.contains("if (thumb.translationX != thumbX) { thumb.translationX = thumbX; moved = true }") &&
                bar.contains("if (moved) onVisualMovement?.invoke(this)"))
        assertTrue(bar.contains("val squash = (abs(landing) / dp(LANDING_TRAVEL_DP))"))
        // 弹动中途被打断时，残留的冲过头偏移与压扁必须一起清掉。
        assertTrue(MotionSource.functions(bar, "stopRebound").single().contains("landing = 0f"))
    }
}
