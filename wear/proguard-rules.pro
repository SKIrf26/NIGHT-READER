# Keep app + shared playback code (media session service is referenced from the manifest)
-keep class app.nightowl.** { *; }
-dontwarn org.jetbrains.annotations.**
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**
