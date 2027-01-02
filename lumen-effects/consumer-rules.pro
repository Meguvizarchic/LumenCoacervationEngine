# Public typed APIs; no Lumen reflection.
# Prevent R8 from merging or inlining API-gated isolation helpers into minSdk 27 classes.
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.effects.**.*Api* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.effects.**.*Api*$* { *; }
