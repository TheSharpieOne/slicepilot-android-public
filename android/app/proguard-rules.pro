-keepattributes Signature, *Annotation*, InnerClasses, EnclosingMethod, JavascriptInterface

-keep class world.yemyat.slicepilot.NativeLib { *; }
-keep interface world.yemyat.slicepilot.NativeLib$SliceCallback { *; }
-keep interface world.yemyat.slicepilot.NativeLib$PreviewCallback { *; }

-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class world.yemyat.slicepilot.ui.MakerWorldJsBridge { *; }

-keep class world.yemyat.slicepilot.MainActivity { *; }
-keep class world.yemyat.slicepilot.SliceForegroundService { *; }
-keep class world.yemyat.slicepilot.tracking.CrashlyticsEventTracker$Companion$* { *; }

# AGP 9.0 strict R8 full mode no longer implicitly keeps <init>() for -keep class rules
# without a member block. firebase-components-18.0.0 (Firebase Crashlytics, Analytics,
# Installations, Sessions, and ML Kit Barcode) and versionedparcelable-1.1.1 ship
# consumer rules without { <init>(); }, causing ComponentDiscovery NoSuchMethodException
# on startup unless the default constructors are kept explicitly.
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    <init>();
}
-keep class * implements androidx.versionedparcelable.VersionedParcelable {
    <init>();
}

# AndroidX Lifecycle and Compose AARs ship their own minimal consumer ProGuard rules;
# avoid blanket -keep rules on androidx.lifecycle.** / androidx.compose.** so R8 can
# shrink unused framework classes and reduce DEX size.

-keep class io.netty.** { *; }
-keep class com.hivemq.** { *; }
-keep class io.agora.** { *; }
-keep class org.jctools.** { *; }
-keep class io.reactivex.** { *; }

-dontwarn io.netty.**
-dontwarn com.hivemq.**
-dontwarn io.agora.**
-dontwarn org.jctools.**
-dontwarn io.reactivex.**
