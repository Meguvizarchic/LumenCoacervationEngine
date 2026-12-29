// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.effects

import kotlin.math.*

/** Analytic age integration is deterministic across frame rates; all 128 slots are allocated once. */
internal class ParticlePool(seed:Int) {
    val x=FloatArray(128);val y=FloatArray(128);val radius=FloatArray(128);val alpha=FloatArray(128)
    private val startX=FloatArray(128);private val startY=FloatArray(128);private val velocityX=FloatArray(128);private val velocityY=FloatArray(128)
    private val born=LongArray(128){Long.MIN_VALUE};private val duration=LongArray(128);private val gravity=FloatArray(128)
    private var random=if(seed==0)1 else seed;private var last=Long.MIN_VALUE
    var live=0;private set
    var dropped=0L;private set
    fun clear(){born.fill(Long.MIN_VALUE);alpha.fill(0f);live=0;last=Long.MIN_VALUE}
    fun reseed(seed:Int){clear();random=if(seed==0)1 else seed}
    fun shiftTime(nanos:Long){
        if(nanos<=0L)return
        for(i in 0..127){
            val b=born[i]
            if(b!=Long.MIN_VALUE){val shifted=b+nanos;born[i]=if(shifted==Long.MIN_VALUE)shifted+1L else shifted}
        }
        if(last!=Long.MIN_VALUE){val shifted=last+nanos;last=if(shifted==Long.MIN_VALUE)shifted+1L else shifted}
    }
    private fun next():Float{var n=random;n=n xor(n shl 13);n=n xor(n ushr 17);n=n xor(n shl 5);random=n;return (n ushr 8)/16777216f}
    fun emit(px:Float,py:Float,density:Float,now:Long,c:LumenParticleOptions):Int {
        require(px.isFinite()&&py.isFinite()&&density.isFinite()&&density>0f)
        if(!c.enabled)return 0
        val safeNow=if(now==Long.MIN_VALUE)Long.MIN_VALUE+1L else now
        update(safeNow)
        var pixels=0f;for(i in 0..127)if(born[i]!=Long.MIN_VALUE)pixels+=4f*radius[i]*radius[i]+2f*radius[i]*c.trailLengthDp*density
        var added=0
        repeat(c.burstCount){
            val slot=(0 until c.maximumParticles).firstOrNull{born[it]==Long.MIN_VALUE}
            val r=c.radiusDp*density*(.5f+next()*.5f);val area=4f*r*r+2f*r*c.trailLengthDp*density
            if(slot==null||area+pixels>c.maximumParticlePixels){dropped++;return@repeat}
            val angle=(c.directionDegrees+(next()-.5f)*c.spreadDegrees)*PI/180.0;val speed=c.speedDpPerSecond*density*(.6f+.4f*next())
            startX[slot]=px;startY[slot]=py;x[slot]=px;y[slot]=py;velocityX[slot]=cos(angle).toFloat()*speed;velocityY[slot]=sin(angle).toFloat()*speed
            radius[slot]=r;gravity[slot]=c.gravityDpPerSecondSquared*density;born[slot]=safeNow;duration[slot]=c.lifetimeMs*1_000_000L
            alpha[slot]=1f;pixels+=area;added++
        }
        update(safeNow);return added
    }
    fun update(now:Long){
        val safeNow=if(now==Long.MIN_VALUE)Long.MIN_VALUE+1L else now
        if(last!=Long.MIN_VALUE&&safeNow-last<0L){clear();return};last=safeNow;live=0
        for(i in 0..127){val birth=born[i];if(birth==Long.MIN_VALUE)continue;val age=safeNow-birth
            if(age<0L||age>=duration[i]){born[i]=Long.MIN_VALUE;alpha[i]=0f;continue}
            val t=age/1_000_000_000f;x[i]=startX[i]+velocityX[i]*t;y[i]=startY[i]+velocityY[i]*t+.5f*gravity[i]*t*t
            alpha[i]=(1f-age.toFloat()/duration[i]).coerceIn(0f,1f);live++
        }
    }
}
