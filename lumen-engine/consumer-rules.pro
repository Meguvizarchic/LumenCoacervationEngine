# 凝光视效引擎不使用反射，也不按名字查找自己的类；宿主混淆时不需要额外保留规则。
# AGSL 着色器以字符串常量内联在 Kotlin 源码里，R8 不会改动字符串内容。
# Isolate API 28/29/31/33/36/37.2 classes (plus companions and synthetic lambdas) from R8
# horizontal merging or static-method relocation into API 27 execution paths.
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.background.LiquidImageDecoderApi28 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.background.LiquidImageDecoderApi28$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.fluent.AcrylicBlendApi29 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.fluent.AcrylicBlendApi29$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.glow.BlurCapabilityProbeApi31 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.glow.BlurCapabilityProbeApi31$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.glow.GlowContentCaptureApi31 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.glow.GlowContentCaptureApi31$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.glow.GlowChromeBlurApi31 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.glow.GlowChromeBlurApi31$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.glow.GlowChromeGlassApi31 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.glow.GlowChromeGlassApi31$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.host.DirectSurfaceProgramApi33 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.host.DirectSurfaceProgramApi33$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.host.DrawableSceneApi29 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.host.DrawableSceneApi29$* { *; }
-keep,allowobfuscation,allowshrinking interface com.lumen.coacervation.engine.host.RenderTargetBackdropHandle { *; }
-keepclassmembers,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.host.LumenSurfaceSession$Entry {
    com.lumen.coacervation.engine.host.RenderTargetBackdropHandle nativeBackdrop;
}
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.host.RenderTargetBackdropApi37 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.host.RenderTargetBackdropApi37$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.host.SurfaceCaptureApi31 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.host.SurfaceCaptureApi31$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.host.SurfaceShaderPrewarmApi33 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.host.SurfaceShaderPrewarmApi33$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidBlurBackendApi31 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidBlurBackendApi31$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidChromeBackdropApi31 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidChromeBackdropApi31$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidChromeLensApi33 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidChromeLensApi33$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidPerformanceHintApi31 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidPerformanceHintApi31$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidOpticalUniformsApi33 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidOpticalUniformsApi33$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidRefractionBackendApi33 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidRefractionBackendApi33$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidThermalMonitorApi29 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.liquid.LiquidThermalMonitorApi29$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.material.FrostedChromeGlassApi31 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.material.FrostedChromeGlassApi31$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.material.FrostedChromeLensApi33 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.material.FrostedChromeLensApi33$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.prism.PrismHighlightApi33 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.prism.PrismHighlightApi33$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.prism.PrismLensApi33 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.prism.PrismLensApi33$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.runtime.ThermalStatusBackendApi29 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.runtime.ThermalStatusBackendApi29$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.runtime.ThermalHeadroomBackendApi36 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.runtime.ThermalHeadroomBackendApi36$* { *; }
