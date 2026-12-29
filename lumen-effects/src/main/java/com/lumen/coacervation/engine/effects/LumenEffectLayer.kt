// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.effects

import android.animation.ValueAnimator
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.MainThread
import com.lumen.coacervation.engine.motion.LumenFixedFrameClock
import com.lumen.coacervation.engine.motion.LumenFrameClock
import java.lang.ref.WeakReference

/** Independent decoration through ViewOverlay. It owns no background, child, input listener or capture source. */
@MainThread
public class LumenEffectLayer @JvmOverloads constructor(view:View,options:LumenEffectOptions=LumenEffectOptions(),private val clock:LumenFrameClock=LumenFrameClock{System.nanoTime()})
    :AutoCloseable,View.OnAttachStateChangeListener,View.OnLayoutChangeListener,ViewTreeObserver.OnPreDrawListener,ViewTreeObserver.OnWindowFocusChangeListener {
    private val host=WeakReference(view);private var options=options
    private val drawable=EffectDrawable(view.resources.displayMetrics.density,options)
    private var observer:ViewTreeObserver?=null
    private val visibleRect=Rect()
    private var closed=false;private var paused=false;private var scheduled=false;private var visible=false
    private var energyBorn=Long.MIN_VALUE;private var energyElapsed=0L;private var last=clock.nowNanos()
    private var suspendedAt=Long.MIN_VALUE
    private var state=LumenEffectState.DISABLED
    private val tick=Runnable{scheduled=false;advanceFrame();schedule()}
    init{
        checkMain()
        try{
            view.overlay.add(drawable);view.addOnAttachStateChangeListener(this);view.addOnLayoutChangeListener(this)
            if(view.isAttachedToWindow)observe();layout(view);refresh()
        }catch(error:Throwable){
            close()
            throw error
        }
    }
    public fun update(value:LumenEffectOptions){if(closed)return;checkMain();val energyChanged=value.procedural.energy!=options.procedural.energy
        options=value;drawable.configure(value)
        if(energyChanged||!value.procedural.enabled||value.procedural.kind!=LumenProceduralKind.ENERGY){energyBorn=Long.MIN_VALUE;energyElapsed=0;drawable.phase=0f}
        if(value.reduceMotion)clear();if(!active())stopTick();host.get()?.let{layout(it)};refresh();schedule()}
    public fun emitBurst(x:Float,y:Float):Int{if(closed)return 0;checkMain();val view=host.get()?:return 0
        require(x.isFinite()&&y.isFinite()&&x>=0f&&y>=0f)
        if(view.width<=0||view.height<=0)return 0
        require(x<=view.width.toFloat()&&y<=view.height.toFloat())
        if(!runningAllowed()||options.reduceMotion||!ValueAnimator.areAnimatorsEnabled())return 0
        val count=drawable.particles.emit(x,y,view.resources.displayMetrics.density,clock.nowNanos(),options.particles);view.invalidate();schedule();return count}
    public fun triggerEnergy(){if(closed)return;checkMain();if(!runningAllowed()||!options.procedural.enabled||options.procedural.kind!=LumenProceduralKind.ENERGY||options.reduceMotion||!ValueAnimator.areAnimatorsEnabled())return
        val now=clock.nowNanos();energyBorn=if(now==Long.MIN_VALUE)Long.MIN_VALUE+1L else now;energyElapsed=0;last=now;drawable.phase=0f;host.get()?.invalidate();schedule()}
    public fun pause(){if(closed)return;checkMain();paused=true;stopTick();refresh();state=LumenEffectState.PAUSED}
    public fun resume(){if(closed)return;checkMain();paused=false;last=clock.nowNanos();refresh();schedule()}
    public fun clear(){if(closed)return;checkMain();resetEffects(invalidateHost=true)}
    private fun resetEffects(invalidateHost:Boolean){drawable.particles.clear();energyBorn=Long.MIN_VALUE;energyElapsed=0;drawable.phase=0f;stopTick();if(invalidateHost)host.get()?.invalidate()}
    public fun advanceFrame(){if(closed)return;checkMain();refresh();if(!runningAllowed())return
        if(options.reduceMotion||!ValueAnimator.areAnimatorsEnabled()){clear();state=LumenEffectState.IDLE;return}
        val now=clock.nowNanos();if(now-last<0L){clear();last=now;return};last=now
        drawable.particles.update(now)
        if(energyBorn!=Long.MIN_VALUE){
            val delta=now-energyBorn
            if(delta<0L){energyBorn=Long.MIN_VALUE;energyElapsed=0;drawable.phase=0f}
            else{
                energyElapsed=delta/1_000_000L;drawable.phase=(energyElapsed.toFloat()/options.procedural.energy.durationMs).coerceIn(0f,1f)
                if(energyElapsed>=options.procedural.energy.durationMs)energyBorn=Long.MIN_VALUE
            }
        }
        if(!options.particles.enabled)drawable.particles.clear()
        host.get()?.invalidate();state=if(active())LumenEffectState.ACTIVE else if(drawable.shaderFailed)LumenEffectState.SHADER_FALLBACK else LumenEffectState.IDLE
    }
    public fun diagnostics():LumenEffectDiagnostics{if(!closed)checkMain();return LumenEffectDiagnostics(state,drawable.particles.live,drawable.frames,drawable.shaderBuilds,drawable.particles.dropped,scheduled,shaderFallback=drawable.shaderFailed)}
    public fun workDiagnostics():LumenEffectWorkDiagnostics{if(!closed)checkMain();return LumenEffectWorkDiagnostics(drawable.configureCalls,drawable.grainRegenerations,drawable.gradientBuilds)}
    private fun active():Boolean=drawable.particles.live>0||energyBorn!=Long.MIN_VALUE
    private fun runningAllowed():Boolean{val v=host.get()?:return false;return !closed&&!paused&&visible&&v.width.toLong()*v.height<=options.maximumRenderPixels}
    private fun refresh(){if(closed)return;val v=host.get();val shown=v!=null&&v.isAttachedToWindow&&v.isShown&&(!options.pauseWhenUnfocused||v.hasWindowFocus())&&v.width>0&&v.height>0&&v.getGlobalVisibleRect(visibleRect)
        if(v==null||!shown||paused){if(visible){val now=clock.nowNanos();suspendedAt=if(now==Long.MIN_VALUE)Long.MIN_VALUE+1L else now;if(options.clearOnPause)resetEffects(invalidateHost=shown)};visible=false;stopTick();drawable.setVisible(false,false);state=if(paused)LumenEffectState.PAUSED else LumenEffectState.HIDDEN;return}
        val becameVisible=!visible
        if(becameVisible&&suspendedAt!=Long.MIN_VALUE){val now=clock.nowNanos();val delta=now-suspendedAt
            if(delta<0L)resetEffects(invalidateHost=true)else if(!options.clearOnPause){drawable.particles.shiftTime(delta);if(energyBorn!=Long.MIN_VALUE){val shifted=energyBorn+delta;energyBorn=if(shifted==Long.MIN_VALUE)shifted+1L else shifted}};suspendedAt=Long.MIN_VALUE;last=now}
        visible=true;drawable.setVisible(options.procedural.enabled||options.particles.enabled,false)
        state=when{v.width.toLong()*v.height>options.maximumRenderPixels->LumenEffectState.BUDGET;!options.procedural.enabled&&!options.particles.enabled->LumenEffectState.DISABLED;active()->LumenEffectState.ACTIVE;else->LumenEffectState.IDLE}
        if(becameVisible)schedule()
    }
    private fun schedule(){if(closed||scheduled||clock is LumenFixedFrameClock||!runningAllowed()||!active())return;scheduled=true;mainHandler().postDelayed(tick,(1000L/options.framesPerSecond).coerceAtLeast(16))}
    private fun stopTick(){mainHandler().removeCallbacks(tick);scheduled=false}
    private fun layout(v:View){drawable.setBounds(0,0,v.width,v.height);v.invalidate()}
    private fun observe(){if(closed)return;val v=host.get();if(v==null||!v.isAttachedToWindow)return;val o=v.viewTreeObserver;if(observer===o&&o.isAlive)return;unobserve();if(!o.isAlive)return;o.removeOnPreDrawListener(this);o.removeOnWindowFocusChangeListener(this);observer=o;o.addOnPreDrawListener(this);o.addOnWindowFocusChangeListener(this)}
    private fun unobserve(){
        val previous=observer;observer=null
        previous?.takeIf{it.isAlive}?.let{it.removeOnPreDrawListener(this);it.removeOnWindowFocusChangeListener(this)}
        val current=host.get()?.viewTreeObserver
        if(current!=null&&current!==previous&&current.isAlive){current.removeOnPreDrawListener(this);current.removeOnWindowFocusChangeListener(this)}
    }
    override fun onPreDraw():Boolean{if(closed){unobserve();return true};refresh();return true}
    override fun onWindowFocusChanged(hasFocus:Boolean){if(closed){unobserve();return};refresh();schedule()}
    override fun onViewAttachedToWindow(v:View){if(closed)return;observe();layout(v);refresh();schedule()}
    override fun onViewDetachedFromWindow(v:View){if(closed)return;resetEffects(invalidateHost=false);stopTick();unobserve();drawable.release();visible=false;state=LumenEffectState.HIDDEN}
    override fun onLayoutChange(v:View,l:Int,t:Int,r:Int,b:Int,ol:Int,ot:Int,or:Int,ob:Int){if(closed)return;layout(v);refresh()}
    override fun close(){if(closed)return;checkMain();resetEffects(invalidateHost=false);closed=true;stopTick();unobserve();host.get()?.let{it.overlay.remove(drawable);it.removeOnAttachStateChangeListener(this);it.removeOnLayoutChangeListener(this)};drawable.release();state=LumenEffectState.CLOSED}
    private fun checkMain(){check(Looper.myLooper()===Looper.getMainLooper()){"Effects require the main thread"}}
    private companion object {
        private var cachedMain:Handler?=null
        fun mainHandler():Handler{
            val looper=Looper.getMainLooper()
            val existing=cachedMain
            if(existing!=null&&existing.looper===looper)return existing
            return Handler(looper).also{cachedMain=it}
        }
    }
}
