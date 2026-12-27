# smbj learns of a closed connection through mbassador, which finds the marked methods by reflection.
-keepattributes RuntimeVisibleAnnotations
-keep class net.engio.mbassy.** { *; }
-keepclassmembers class com.hierynomus.** { @net.engio.mbassy.listener.Handler <methods>; }
# Parts for desktop Java that this app never reaches.
-dontwarn javax.el.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.security.auth.**
-dontwarn javax.naming.**
-dontwarn org.slf4j.impl.**
