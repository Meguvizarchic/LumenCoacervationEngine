// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.lumen.coacervation.engine.effects

import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.Build
import kotlin.math.*

internal class EffectDrawable(private val density:Float,initial:LumenEffectOptions=LumenEffectOptions()):Drawable() {
    var options=initial
    val particles=ParticlePool(options.seed)
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val rectangle=RectF();private val clip=Path();private val matrix=Matrix()
    private var program:ProceduralProgramApi33?=null;private var failed=false;private var alphaValue=255
    private val grainX=FloatArray(512);private val grainY=FloatArray(512);private val grainWeight=FloatArray(512)
    private var gradient:LinearGradient?=null
    private var energyShader:RadialGradient?=null
    private val energyMatrix=Matrix()
    private var energyColor=0
    private var grainReady=false;private var grainSeed=1
    private var gradientFilm:LumenFilmOptions?=null;private var gradientColor=0
    var phase=0f
    var frames=0L;private set
    var shaderBuilds=0L;private set
    var configureCalls=0L;private set
    var grainRegenerations=0L;private set
    var gradientBuilds=0L;private set
    val shaderFailed get()=failed
    init{configure(options)}
    fun configure(value:LumenEffectOptions){
        configureCalls++
        val reseed=value.seed!=options.seed;val particleChange=value.particles!=options.particles;options=value
        if(reseed)particles.reseed(value.seed)else if(particleChange)particles.clear()
        val normalizedSeed=if(value.seed==0)1 else value.seed
        if(!grainReady||grainSeed!=normalizedSeed){
            var seed=normalizedSeed
            fun next():Float{seed=seed xor(seed shl 13);seed=seed xor(seed ushr 17);seed=seed xor(seed shl 5);return(seed ushr 8)/16777216f}
            for(i in 0..511){grainX[i]=next();grainY[i]=next();grainWeight[i]=next()-.5f}
            grainSeed=normalizedSeed;grainReady=true;grainRegenerations++
        }
        val film=value.procedural.film;val base=value.procedural.color
        if(gradient==null||gradientFilm!=film||gradientColor!=base){
            fun spectral(fraction:Float):Int{
                val optical=film.thicknessNm*(.4f+.6f*fraction);val amount=(film.iridescence*(1f-film.roughness*.7f)*film.intensity).coerceIn(0f,1f)
                fun channel(source:Int,wavelength:Float)=((source/255f*(1f-amount)+(.5+.5*cos(4*PI*optical/wavelength))*amount)*255).roundToInt().coerceIn(0,255)
                return Color.rgb(channel(Color.red(base),650f),channel(Color.green(base),510f),channel(Color.blue(base),440f))
            }
            val radians=film.angleDegrees*PI/180.0;val dx=cos(radians).toFloat();val dy=sin(radians).toFloat()
            gradient=LinearGradient(.5f-dx*.5f,.5f-dy*.5f,.5f+dx*.5f,.5f+dy*.5f,intArrayOf(spectral(0f),spectral(.5f),spectral(1f)),null,Shader.TileMode.CLAMP)
            gradientFilm=film;gradientColor=base;gradientBuilds++
        }
        if(energyShader==null||energyColor!=base){
            val glow=energyTint(base)
            val center=Color.argb(190,Color.red(glow),Color.green(glow),Color.blue(glow))
            val mid=Color.argb(95,Color.red(glow),Color.green(glow),Color.blue(glow))
            val edge=Color.argb(0,Color.red(glow),Color.green(glow),Color.blue(glow))
            energyShader=RadialGradient(0f,0f,1f,intArrayOf(center,mid,edge),floatArrayOf(0f,.55f,1f),Shader.TileMode.CLAMP)
            energyColor=base
        }
        onBoundsChange(bounds);invalidateSelf()
    }
    override fun onBoundsChange(bounds:Rect){rectangle.set(bounds);clip.rewind();val r=options.procedural.radiusDp*density;clip.addRoundRect(rectangle,r,r,Path.Direction.CW)
        matrix.setScale(bounds.width().coerceAtLeast(1).toFloat(),bounds.height().coerceAtLeast(1).toFloat());gradient?.setLocalMatrix(matrix)
        val span=(maxOf(bounds.width(),bounds.height())*.55f).coerceAtLeast(1f)
        energyMatrix.setScale(span,span);energyMatrix.postTranslate(bounds.centerX().toFloat(),bounds.centerY().toFloat());energyShader?.setLocalMatrix(energyMatrix)}
    override fun draw(canvas:Canvas){
        if(bounds.isEmpty||bounds.width().toLong()*bounds.height()>options.maximumRenderPixels)return
        val saved=canvas.save();if(options.clipToBounds)canvas.clipPath(clip)
        try{
            val c=options.procedural
            if(c.enabled&&c.opacity>0f){
                var gpu=false
                if(Build.VERSION.SDK_INT>=33&&canvas.isHardwareAccelerated&&c.gpuEnabled&&!failed){
                    try{val p=program?:ProceduralProgramApi33().also{program=it;shaderBuilds++};gpu=p.draw(canvas,rectangle,c,density,phase,options.seed,alphaValue/255f)}
                    catch(_:Exception){failed=true;program?.discard();program=null}
                }
                if(!gpu)drawCompatibility(canvas,c)
            }
            val particle=options.particles
            if(particle.enabled){paint.shader=null;paint.style=Paint.Style.FILL;paint.color=particle.color
                for(i in 0..127){if(particles.alpha[i]<=0f)continue;paint.alpha=(Color.alpha(particle.color)*particle.opacity*particles.alpha[i]*alphaValue/255f).roundToInt()
                    if(particle.shape==LumenParticleShape.ORB)canvas.drawCircle(particles.x[i],particles.y[i],particles.radius[i],paint)
                    else{paint.strokeWidth=particles.radius[i]*2f;paint.strokeCap=Paint.Cap.ROUND;canvas.drawLine(particles.x[i],particles.y[i],particles.x[i],particles.y[i]-particle.trailLengthDp*density,paint)}
                }
            }
            frames++
        }finally{paint.shader=null;canvas.restoreToCount(saved)}
    }
    private fun drawCompatibility(canvas:Canvas,c:LumenProceduralOptions){
        paint.style=Paint.Style.FILL;paint.shader=if(c.kind==LumenProceduralKind.FILM)gradient else null;paint.color=c.color
        paint.alpha=(Color.alpha(c.color)*c.opacity*alphaValue/255f).roundToInt();if(c.kind!=LumenProceduralKind.ENERGY)canvas.drawRoundRect(rectangle,c.radiusDp*density,c.radiusDp*density,paint);paint.shader=null
        if(c.kind==LumenProceduralKind.PAPER&&c.paper.grainEnabled){
            for(i in 0 until c.paper.grainCount){paint.color=if(grainWeight[i]<0)Color.BLACK else Color.WHITE
                paint.alpha=((abs(grainWeight[i])*c.paper.contrast+c.paper.relief*.05f)*c.opacity*alphaValue*.6f).roundToInt().coerceIn(0,255)
                canvas.drawCircle(rectangle.left+grainX[i]*rectangle.width(),rectangle.top+grainY[i]*rectangle.height(),c.paper.grainSizeDp*density*.5f,paint)}
        }else if(c.kind==LumenProceduralKind.ENERGY){
            val burst=sin(phase.coerceIn(0f,1f)*PI).toFloat().coerceAtLeast(0f)
            val env=c.opacity*(alphaValue/255f)*burst*c.energy.intensity.coerceIn(0f,1f)
            if(env>0f){
                val r=c.radiusDp*density
                val baseAlpha=(Color.alpha(c.color)*env).roundToInt().coerceIn(0,255)
                if(baseAlpha>0){paint.style=Paint.Style.FILL;paint.shader=null;paint.color=c.color;paint.alpha=baseAlpha;canvas.drawRoundRect(rectangle,r,r,paint)}
                val glowAlpha=(255f*c.opacity*(alphaValue/255f)*burst*(c.energy.intensity*.55f).coerceIn(0f,1f)).roundToInt().coerceIn(0,255)
                val aura=energyShader
                if(glowAlpha>0&&aura!=null){paint.style=Paint.Style.FILL;paint.shader=aura;paint.alpha=glowAlpha;canvas.drawRoundRect(rectangle,r,r,paint);paint.shader=null}
                val wavelength=c.energy.wavelengthDp*density
                val wavePhase=(phase*c.energy.speed)%1f
                val maxRadius=hypot(rectangle.width()*.5f,rectangle.height()*.5f).coerceAtLeast(1f)
                paint.style=Paint.Style.STROKE;paint.color=energyTint(c.color)
                val ringScale=c.opacity*(alphaValue/255f)*burst*(c.energy.intensity*.65f).coerceIn(0f,1f)
                for(i in 0 until c.energy.bands){
                    val ringRadius=(i+wavePhase)*wavelength;if(ringRadius<=.5f)continue
                    val falloff=(1f-ringRadius/(maxRadius+wavelength)).coerceIn(.15f,1f)
                    val outerAlpha=(255f*ringScale*falloff*.28f).roundToInt().coerceIn(0,255)
                    val innerAlpha=(255f*ringScale*falloff*.72f).roundToInt().coerceIn(0,255)
                    if(outerAlpha>0){paint.strokeWidth=6f*density;paint.alpha=outerAlpha;canvas.drawCircle(rectangle.centerX(),rectangle.centerY(),ringRadius,paint)}
                    if(innerAlpha>0){paint.strokeWidth=2f*density;paint.alpha=innerAlpha;canvas.drawCircle(rectangle.centerX(),rectangle.centerY(),ringRadius,paint)}
                }
                paint.style=Paint.Style.FILL
            }
        }
    }
    private fun energyTint(base:Int):Int=Color.rgb(
        (Color.red(base)+89).coerceAtMost(255),
        (Color.green(base)+38).coerceAtMost(255),
        (Color.blue(base)+128).coerceAtMost(255)
    )
    fun release(){if(Build.VERSION.SDK_INT>=33)program?.close();program=null;paint.shader=null;particles.clear()}
    override fun setAlpha(alpha:Int){alphaValue=alpha.coerceIn(0,255);invalidateSelf()}
    override fun getAlpha():Int=alphaValue
    override fun setColorFilter(filter:ColorFilter?){paint.colorFilter=filter;invalidateSelf()}
    @Deprecated("Deprecated in Java")override fun getOpacity():Int=PixelFormat.TRANSLUCENT
}
