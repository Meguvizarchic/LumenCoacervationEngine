# lumen-motion 不使用反射，也不按名字查找自己的类；宿主混淆时不需要额外保留规则。
# Preserve XML inflation constructors for Lumen* View subclasses (e.g. LumenSlider, LumenSlidingSelection).
-keepclassmembers,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.widget.Lumen* extends android.view.View {
    public <init>(android.content.Context, android.util.AttributeSet);
}
# Isolate API 29/31/33/34 classes from R8 horizontal merging or inlining into API 27 execution paths.
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.interaction.SystemGestureInsetsApi29 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.interaction.SystemGestureInsetsApi29$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.motion.AnimatorDurationScaleApi33 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.motion.AnimatorDurationScaleApi33$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.motion.modal.PredictiveBackApi33 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.motion.modal.PredictiveBackApi33$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.motion.morph.ScreenCornersApi31 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.motion.morph.ScreenCornersApi31$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.motion.pager.PageTextChain$AnimationMatrixApi29 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.widget.PrismSelectionShaderApi33 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.widget.PrismSelectionShaderApi33$* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.widget.SliderHdrHighlightApi34 { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.widget.SliderHdrHighlightApi34$* { *; }
