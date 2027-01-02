# Public typed APIs; no Lumen reflection.
# libpag ships without consumer keep rules and resolves Java classes/constructors from JNI
# (including org.libpag.PAGFile.<init>(long) and relinker/tools helpers).
-keep class org.libpag.** { *; }
-keep class org.extra.relinker.** { *; }
-keep class org.extra.tools.** { *; }
