# Entry is discovered through META-INF/xposed/java_init.list by the host.
# Keep this tiny adapter boundary predictable for framework reflection/hooks.
-keep class io.stari.monitor.next.systemui.** { *; }
-keep class io.stari.monitor.next.root.** { *; }

# Lite protobuf accesses generated message fields reflectively.
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
}

# MessageLiteToString discovers getter/setter names reflectively. Preserve these
# in release too, otherwise exported state/configuration collapse to object IDs.
-keepclassmembers class io.stari.monitor.next.protocol.Monitor$* extends com.google.protobuf.GeneratedMessageLite {
    *** get*(...);
    *** set*(...);
    *** has*(...);
}
