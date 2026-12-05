# Accessibility service and activities are referenced from the manifest; AGP keeps them.

# R8 inlines OnBackPressedDispatcher$Api34Impl into the dispatcher's constructor, so the class
# that implements OnBackAnimationCallback (API 34) is resolved on every Android version. ART on
# Android 8.0 fails that class and logs NoClassDefFoundError on each Home (XGIMI Z6X, issue #303).
# Kept, the reference stays in a class that only API 34+ loads.
-keep class androidx.activity.OnBackPressedDispatcher$Api34Impl { *; }
-keep class androidx.activity.OnBackPressedDispatcher$Api33Impl { *; }

# Camera flavors reach the gomobile bridge and the overlay through Class.forName from the main
# source set, so R8 cannot see these references. Keep the named entry points and the stream API.
-keep class app.orchard.tv.camera.CameraBridgeImpl { public static *; }
-keep class app.orchard.tv.camera.CameraPopupImpl { public static *; }
-keep class xmbridge.** { *; }
# Paho finds its JSR47 logger and its jsr47min.properties by name at runtime.
-keep class org.eclipse.paho.** { *; }
-keepclassmembers class org.eclipse.paho.mqttv5.client.logging.JSR47Logger { <init>(); }
-keepclassmembers class org.eclipse.paho.mqttv5.client.logging.LoggerFactory { *; }
-dontwarn org.eclipse.paho.**
