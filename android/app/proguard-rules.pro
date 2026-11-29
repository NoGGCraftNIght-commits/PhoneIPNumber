# WebRTC is called from native code via JNI.
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
