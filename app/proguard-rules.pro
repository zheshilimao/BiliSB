# Everything the module loads *by name* at runtime is pinned below; the rest is
# free to shrink and obfuscate.

# The bundled Kotlin runtime must keep its package.
#
# `ParentLoader` hands every name that is *not* `kotlin.*` / `com.bilisponsor.*`
# to the host class loader first. Without this rule R8 renames the runtime into
# the default package (`kotlin.Lazy` -> `l1`, `SynchronizedLazyImpl` -> `p2`),
# the rule stops matching, and the module's own `p2` is silently replaced by
# whatever the host happens to call `p2`. The result is a `VerifyError` inside
# `Env.<clinit>`: the module never installs a hook, so the settings entry
# disappears. Unused classes may still be removed, they just may not be renamed.
-keep,allowshrinking class kotlin.** { *; }

# Entry point named in META-INF/xposed/java_init.list.
-keep class com.bilisponsor.module.SponsorModule { *; }

# Started through `Class.forName("...Bootstrap").getMethod("start", ...)`.
-keep class com.bilisponsor.module.bootstrap.Bootstrap {
    public static void start(...);
}

# The bridge is the only class the feature dex resolves from the framework
# loader (see ParentLoader), so its package and names must survive.
-keep class com.bilisponsor.module.bridge.** { *; }
-keep interface com.bilisponsor.module.bridge.** { *; }

# `ParentLoader` decides what to delegate by package prefix, and the settings
# hook recognises its own fragment class by the same prefix.
-keeppackagenames com.bilisponsor.module.**

# Compile-time mirrors of host types. R8 would happily drop the empty
# `IControlWidget` interface from `ControlWidgetRow` (an "interface removal"
# that makes the class lighter), and the player's cast would then fail.
-keep interface tv.danmaku.biliplayerv2.widget.IControlWidget { *; }
-keep class tv.danmaku.biliplayerv2.** { *; }
-keep class * implements tv.danmaku.biliplayerv2.widget.IControlWidget { *; }

# Reflective field reads (`MoveToFront` walks declared lists, `Reflect` looks up
# getters) need the original member names.
-keepclassmembers class com.bilisponsor.module.** {
    <fields>;
}
-keepattributes Signature, *Annotation*, InnerClasses, EnclosingMethod

# Provided by the host at runtime (compileOnly), so R8 cannot resolve them.
-dontwarn io.github.libxposed.**
-dontwarn androidx.**
-dontwarn tv.danmaku.**
