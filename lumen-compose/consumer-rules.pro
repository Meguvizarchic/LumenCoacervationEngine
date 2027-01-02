# The adapter uses public Compose APIs and requires no reflection rules.
# Prevent R8 from merging or inlining API-gated isolation helpers into minSdk 27 classes.
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.compose.**.*Api* { *; }
-keep,allowobfuscation,allowshrinking class com.lumen.coacervation.engine.compose.**.*Api*$* { *; }
