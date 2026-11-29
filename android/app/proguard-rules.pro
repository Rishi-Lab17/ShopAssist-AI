# ShopAssist AI Production ProGuard & R8 Configuration

# Preserve data models used in JSON serialization
-keep class com.shopassist.mobile.data.models.** { *; }
-keepclassmembers class com.shopassist.mobile.data.models.** { *; }

# Preserve Coroutines and Lifecycle
-keep class kotlinx.coroutines.** { *; }
-keep class androidx.lifecycle.** { *; }

# Preserve Material Design 3 and AndroidX components
-keep class com.google.android.material.** { *; }
-dontwarn com.google.android.material.**

# Preserve reflection for view binding and inflation
-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*
-keepattributes Signature
