// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.interaction

import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.MainThread
import com.lumen.coacervation.engine.host.LumenLocalPressOptions
import com.lumen.coacervation.engine.host.LumenSurfaceBinding
import com.lumen.coacervation.engine.host.LumenSurfaceLightOptions
import com.lumen.coacervation.engine.motion.AnimatorDurationScale
import com.lumen.coacervation.engine.motion.LumenFixedFrameClock
import com.lumen.coacervation.engine.motion.LumenFrameClock
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Optional observer. The host forwards events; this class neither replaces a listener nor consumes clicks. */
@MainThread
public class LumenSurfaceInteraction @JvmOverloads constructor(
    view: View,private val binding: LumenSurfaceBinding,
    press: LumenLocalPressOptions=LumenLocalPressOptions(),
    light: LumenSurfaceLightOptions=LumenSurfaceLightOptions(),
    private val clock: LumenFrameClock=LumenFrameClock {System.nanoTime()}
) : AutoCloseable,View.OnAttachStateChangeListener,ViewTreeObserver.OnWindowFocusChangeListener {
    private val host=WeakReference(view)
    private var press=press;private var light=light
    private val spring=ElasticSpringAxis()
    private var target=0f
    private var x=0f;private var y=0f
    private var pointer=-1
    private var last=clock.nowNanos()
    private var sessionTimeNanos=0L
    private var lastRipple=Long.MIN_VALUE
    private var scheduled=false;private var paused=false;private var closed=false
    private var reducedMotion=false
    private var observer: ViewTreeObserver?=null
    private var filteredX=0f;private var filteredY=0f;private var filteredZ=1f
    private var lightSettling=false
    private val frame=Runnable {scheduled=false;advanceFrame();scheduleIfNeeded()}
    init {view.addOnAttachStateChangeListener(this);if(view.isAttachedToWindow)observe();resetLight()}

    private fun safeCoord(value: Float): Float = if(value.isFinite())value.coerceIn(-8192f,8192f)else 0f
    private fun safePressure(value: Float): Float = if(value.isNaN())0f else value.coerceIn(0f,1f)
    private fun frameTimeForBinding(now: Long): Long =
        if(clock is LumenFixedFrameClock)now.coerceAtLeast(0L) else sessionTimeNanos

    /** 更新局部按压、光源配置及减少动效开关，并立即推进一帧；关闭后为空操作。 */
    public fun update(press: LumenLocalPressOptions,light: LumenSurfaceLightOptions,reduceMotion: Boolean=false) {
        if(closed)return
        this.press=press;this.light=light;reducedMotion=reduceMotion
        if(!press.enabled||reduceMotion)cancel()
        resetLight();advanceFrame()
    }
    /** 转发宿主触摸事件以驱动按压光晕、涟漪与光源偏移；本方法不替换宿主监听器，也不消费点击。 */
    public fun observeTouch(event: MotionEvent) {
        if(closed||paused)return
        val view=host.get()?:return
        if(reducedMotion||!ValueAnimator.areAnimatorsEnabled()||AnimatorDurationScale.current(view.context)<=0f){
            if(hasTransientGesture()){cancel();advanceFrame()}
            return
        }
        if(!press.enabled&&!light.enabled)return
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN->{pointer=event.getPointerId(0);x=safeCoord(event.x);y=safeCoord(event.y);target=safePressure(event.pressure);last=clock.nowNanos();scheduleIfNeeded()}
            MotionEvent.ACTION_MOVE->{
                if(pointer<0)return
                val index=event.findPointerIndex(pointer)
                if(index<0){cancel();return}
                val rawX=event.getX(index);val rawY=event.getY(index)
                if(!rawX.isFinite()||!rawY.isFinite()){cancel();return}
                x=safeCoord(rawX);y=safeCoord(rawY)
                if(press.cancelOutside&&(x<0f||y<0f||x>view.width||y>view.height)){cancel();return}
                target=safePressure(event.getPressure(index));advanceFrame();scheduleIfNeeded()
            }
            MotionEvent.ACTION_UP->{
                if(pointer>=0&&press.rippleEnabled){binding.emitRipplePixels(safeCoord(x),safeCoord(y));lastRipple=clock.nowNanos()}
                if(!scheduled&&!needsFrame())last=clock.nowNanos()
                pointer=-1;target=0f;scheduleIfNeeded()
            }
            MotionEvent.ACTION_CANCEL->cancel()
            MotionEvent.ACTION_POINTER_UP->if(event.getPointerId(event.actionIndex)==pointer){
                if(!scheduled&&!needsFrame())last=clock.nowNanos()
                pointer=-1;target=0f;scheduleIfNeeded()
            }
        }
    }
    /** Manual clocks are advanced by their owner; no automatic frame callback runs for them. */
    public fun advanceFrame() {
        if(closed||paused)return
        if(!binding.isBound){close();return}
        val view=host.get()?:return
        if(!view.isAttachedToWindow||!view.isShown||!view.hasWindowFocus()){cancel();return}
        val durationScale=AnimatorDurationScale.current(view.context)
        val motionDisabled=reducedMotion||!ValueAnimator.areAnimatorsEnabled()||durationScale<=0f
        val now=clock.nowNanos()
        if(lastRipple!=Long.MIN_VALUE&&now-lastRipple>=press.rippleLifetimeMs*1_000_000L)lastRipple=Long.MIN_VALUE
        // Clear a gesture that began before the system setting changed, but keep static light/time updates.
        if(motionDisabled&&hasTransientGesture())cancel()
        val deltaNanos=(now-last).coerceAtLeast(0L);last=now
        if(clock !is LumenFixedFrameClock)sessionTimeNanos=(sessionTimeNanos+deltaNanos).coerceAtLeast(0L)
        val rawDt=(deltaNanos/1_000_000_000f).coerceAtMost(.1f)
        val dt=if(motionDisabled)0f else rawDt/durationScale.coerceAtLeast(.01f)
        if(motionDisabled)spring.reset()
        else spring.advance(dt,target,stiffness=(36f/(press.releaseDurationMs/1000f).let {it*it}).coerceIn(100f,2500f),dampingRatio=.85f)
        val safePress=if(press.enabled&&spring.value.isFinite())spring.value.coerceIn(0f,1f)else 0f
        binding.setFrameTimeNanos(frameTimeForBinding(now),clock is LumenFixedFrameClock)
        binding.setPressPixels(safeCoord(x),safeCoord(y),safePress)
        if(light.enabled){
            val angle=light.angleDegrees*Math.PI/180.0;val horizontal=sqrt((1f-light.altitude*light.altitude).coerceAtLeast(0f))
            val influence=light.gestureInfluence*safePress
            var tx=cos(angle).toFloat()*horizontal+(safeCoord(x)/view.width.coerceAtLeast(1)-.5f)*influence
            var ty=sin(angle).toFloat()*horizontal+(safeCoord(y)/view.height.coerceAtLeast(1)-.5f)*influence
            var tz=light.altitude;val length=sqrt(tx*tx+ty*ty+tz*tz)
            if(length.isFinite()&&length>1e-6f){tx/=length;ty/=length;tz/=length}else{tx=0f;ty=0f;tz=1f}
            val weight=if(light.smoothingTimeMs==0L)1f else 1f-exp(-dt/(light.smoothingTimeMs/1000f))
            filteredX+=(tx-filteredX)*weight;filteredY+=(ty-filteredY)*weight;filteredZ+=(tz-filteredZ)*weight
            if(!filteredX.isFinite()||!filteredY.isFinite()||!filteredZ.isFinite()){resetLight()}
            lightSettling=abs(tx-filteredX)+abs(ty-filteredY)+abs(tz-filteredZ)>.002f
            binding.setLightDirection(filteredX,filteredY,filteredZ)
        }
    }
    private fun needsFrame(): Boolean {
        val now=clock.nowNanos()
        if(lastRipple!=Long.MIN_VALUE&&now-lastRipple>=press.rippleLifetimeMs*1_000_000L)lastRipple=Long.MIN_VALUE
        val ripple=lastRipple!=Long.MIN_VALUE
        return !spring.atRest(target,.002f)||ripple||lightSettling
    }
    private fun hasTransientGesture(): Boolean = pointer>=0||target!=0f||spring.value!=0f||spring.velocity!=0f||
        lastRipple!=Long.MIN_VALUE||lightSettling
    private fun scheduleIfNeeded(){
        if(closed||paused||scheduled||clock is LumenFixedFrameClock||!needsFrame())return
        host.get()?.let {scheduled=true;it.postOnAnimation(frame)}
    }
    /** 取消进行中的按压/涟漪并复位光源方向；关闭后为空操作。 */
    public fun cancel(){
        if(closed)return
        pointer=-1;target=0f;spring.reset();lastRipple=Long.MIN_VALUE;lightSettling=false
        host.get()?.removeCallbacks(frame);scheduled=false;binding.clearTransientEffects();resetLight()
    }
    /** 暂停交互观测并清理瞬态效果；关闭后为空操作。 */
    public fun pause(){if(closed)return;cancel();paused=true}
    /** 恢复交互观测并重置帧时间戳；关闭后为空操作。 */
    public fun resume(){if(closed)return;paused=false;last=clock.nowNanos()}
    private fun resetLight(){
        lightSettling=false
        val angle=light.angleDegrees*Math.PI/180.0;val horizontal=sqrt((1f-light.altitude*light.altitude).coerceAtLeast(0f))
        filteredX=cos(angle).toFloat()*horizontal;filteredY=sin(angle).toFloat()*horizontal;filteredZ=light.altitude
    }
    private fun observe(){
        if(closed)return
        val view=host.get()?.takeIf {it.isAttachedToWindow}?:return
        val current=view.viewTreeObserver
        if(!current.isAlive)return
        if(observer===current){
            current.removeOnWindowFocusChangeListener(this)
            current.addOnWindowFocusChangeListener(this)
            return
        }
        observer?.takeIf {it.isAlive}?.removeOnWindowFocusChangeListener(this)
        observer=current
        current.removeOnWindowFocusChangeListener(this)
        current.addOnWindowFocusChangeListener(this)
    }
    override fun onWindowFocusChanged(hasFocus: Boolean){if(!closed&&!hasFocus)cancel()}
    override fun onViewAttachedToWindow(v: View){if(closed)return;observe();last=clock.nowNanos()}
    override fun onViewDetachedFromWindow(v: View){if(closed)return;cancel();observer?.takeIf {it.isAlive}?.removeOnWindowFocusChangeListener(this);observer=null}
    override fun close(){
        if(closed)return
        cancel();closed=true;host.get()?.removeOnAttachStateChangeListener(this)
        observer?.takeIf {it.isAlive}?.removeOnWindowFocusChangeListener(this);observer=null
    }
}
