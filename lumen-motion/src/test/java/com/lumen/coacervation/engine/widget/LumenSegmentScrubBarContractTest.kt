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
        assertTrue(bar.contains("fun setSelectedIndex(index: Int, animate: Boolean = true)"))
    }

    @Test fun landingBounceFollowsTheTravelDirection() {
        val rebound = MotionSource.functions(bar, "reboundTo").single()
        assertTrue(rebound.contains("if (target.roundToInt() != previous)"))
        assertTrue(rebound.contains("landingVelocity = physical.coerceIn(-1f, 1f) * dp(LANDING_KICK_DP_PER_SECOND)"))
        assertTrue(rebound.contains("val bounce = LumenSpring(landing, 0f, landingVelocity, stiffness = 520f, dampingRatio = .55f)"))
        assertTrue(bar.contains("thumb.translationX = lensX + landing"))
        assertTrue(bar.contains("val squash = (abs(landing) / dp(LANDING_TRAVEL_DP))"))
    }
}
