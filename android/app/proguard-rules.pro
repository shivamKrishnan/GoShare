# Proguard rules for Go Mobile bindings
-keep class go.** { *; }
-keep class sharebridge.** { *; }
-keepclassmembers class sharebridge.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
