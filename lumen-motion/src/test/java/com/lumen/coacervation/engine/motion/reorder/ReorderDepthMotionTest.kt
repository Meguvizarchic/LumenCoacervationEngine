package com.lumen.coacervation.engine.motion.reorder

import com.lumen.coacervation.engine.contract.MotionSource
import com.lumen.coacervation.engine.contract.after
import com.lumen.coacervation.engine.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长按排序"海拔"动效的护栏（源码断言，与 SectionExpansionWiringTest 同款思路）。
 *
 * 拦的是会静默退化的写法：升起没有过冲（读不出"被拿起来"）、拾起状态在升起静止时就被丢掉
 * （松手时行放不下去）、落地不在落回原尺寸那一帧才触发（会在缩小的同时被压，像抽筋）、
 * 或者质量换算被绕过（大行小行一个手感）。
 */
class ReorderDepthMotionTest {

    private val motion = MotionSource.file("ReorderDepthMotion")

    @Test fun liftOvershootsAndSettlesThroughTheMassSpring() {
        assertTrue("升起必须走质量换算的弹簧，大行更沉",
            motion.contains("ReturnRecoilPolicy.springFor(view.width.toFloat(), view.height.toFloat(),") &&
                motion.contains("density, LIFT_SPRING)"))
        assertTrue("升起要带明显过冲：低阻尼弹簧",
            motion.contains("LumenSpringSpec.ofResponseBounce(.34f, .68f)"))
        assertTrue("透明度只做单调淡出，不跟着过冲",
            motion.contains("LumenSpringSpec.ofResponseBounce(.24f, .1f)"))
        assertTrue("缩放和透明度从当前值继续，反复拾起不跳档",
            motion.contains("scale.reset(view.scaleX)") &&
                motion.contains("fade.reset(view.alpha)"))
    }

    @Test fun theLiftStateSurvivesUntilTheRowIsActuallyDropped() {
        val frame = MotionSource.functions(motion, "doFrame").single()
        assertFalse("升起弹簧静止的帧不能收掉拾起状态：行还在手上",
            frame.contains("held = false"))
        assertTrue("收尾只发生在真正落下（已触底交棒）之后",
            frame.contains("if (handedOver) stop()"))
        val lift = MotionSource.functions(motion, "lift").first { it.contains("held = true") }
        assertTrue("拾起时握住这一行", lift.contains("held = true") && lift.contains("falling = false"))
        val drop = MotionSource.functions(motion, "drop").first { it.contains("held = false") }
        assertTrue("放下时才松开", drop.contains("held = false") && drop.contains("falling = true"))
        assertTrue("放下必须把目标收回 1 并继续跑帧",
            drop.contains("scaleTarget = 1f") && drop.contains("schedule()"))
        assertTrue("不认识的行也要兜底还原，不能留在抬起态",
            drop.contains("view.scaleX = 1f") && drop.contains("view.scaleY = 1f") &&
                drop.contains("view.alpha = 1f"))
    }

    @Test fun landingOnlyFiresOnceTheRowIsBackAtItsOwnSize() {
        val frame = MotionSource.functions(motion, "doFrame").single()
        assertTrue("落地必须在触底那一帧触发，不等缩放弹簧收敛：下落与压弹要连成一段",
            frame.contains("if (falling && !handedOver && scale.value <= scaleTarget) {") &&
                frame.indexOf("land(view)") < frame.indexOf("if (!scaleRest || !fadeRest) {"))
        assertTrue("触底后本循环不再写缩放，交给落地回弹",
            frame.contains("if (!handedOver) {") && frame.contains("handedOver = true"))
        val land = MotionSource.functions(motion, "land").single()
        assertTrue("落地幅度按行的面积加权",
            land.contains("ReturnRecoilPolicy.amplitudeGain(width, height, density)"))
        val drop = MotionSource.functions(motion, "drop").first { it.contains("held = false") }
        assertTrue("放下时重置交棒标志，确保这次下落会触底", drop.contains("handedOver = false"))
        assertTrue("落地走统一后端，不在排序回调里自写形变",
            land.contains("LumenRecoil.start(view, landing,") && land.contains("null)?.release()"))
        assertTrue("落地回弹的每一帧也要通知宿主刷新采样原点，且保留默认的子树重绘",
            land.contains("if (host == null) null else { v -> ElasticReturnRecoil.invalidateSurfaces(v); host(v) }"))
        assertTrue("落地的边取行的下沿、上沿被拉下：与收回回弹同一套深度隐喻",
            land.contains("ReturnRecoilEdges(bottom = height), ReturnRecoilEdges(),") &&
                land.contains("titleTravelX = 0f, titleTravelY = height, hasTitle = true,"))
    }

    /** 形变只改 scale/alpha，不重录显示列表：不逐帧通知的话，玻璃采样停在旧原点、落地后才突然对齐。 */
    @Test fun everyDeformingFrameNotifiesTheHostSoSurfacesFollowTheRow() {
        val frame = MotionSource.functions(motion, "doFrame").single()
        val write = frame.indexOf("view.alpha = fade.value.coerceIn(0f, 1f)")
        val notify = frame.lastIndexOf("notify?.invoke(view)")
        assertTrue("写完缩放与透明度之后必须通知宿主", write >= 0 && notify > write)
        val snap = frame.indexOf("view.alpha = alphaTarget.coerceIn(0f, 1f)")
        val firstNotify = frame.indexOf("notify?.invoke(view)")
        assertTrue("系统关闭动画时直接落位的那一帧也要通知", snap >= 0 && firstNotify > snap)
        assertTrue("拾起/下落弹簧与落地回弹共用同一个通知入口",
            motion.contains("public var onVisualMovement: ((View) -> Unit)? = null") &&
                motion.contains("lifter.notify = value"))
        // 一次性归位的三条路径（不认识的行、回收、动画被关）同样改变了几何，不能漏通知。
        val fallback = MotionSource.functions(motion, "drop").first { it.contains("notify?.invoke(view)") }
        assertTrue("没接管过的行兜底还原后也要通知",
            fallback.indexOf("view.alpha = 1f") in 0 until fallback.indexOf("notify?.invoke(view)"))
        val cancel = MotionSource.functions(motion, "cancel").first { it.contains("LumenRecoil.cancel(view)") }
        assertTrue("回收还原后也要通知",
            cancel.indexOf("view.alpha = 1f") in 0 until cancel.indexOf("notify?.invoke(view)"))
    }

    @Test fun cancellationRestoresScaleAlphaAndClearsAnyRecoil() {
        val cancel = MotionSource.functions(motion, "cancel")
            .first { it.contains("LumenRecoil.cancel(view)") }
        assertTrue(cancel.contains("view.scaleX = 1f") && cancel.contains("view.scaleY = 1f") &&
            cancel.contains("view.alpha = 1f"))
        assertTrue("回收时同时收掉落地回弹", cancel.contains("LumenRecoil.cancel(view)"))
        assertFalse("排序动效不能碰位移：跟手拖动归 ItemTouchHelper",
            Regex("\\.translation[XY]\\s*=(?!=)").containsMatchIn(motion))
    }
}
