# UniFFI talks to the Rust library through JNA reflection.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.dsh_ffi.** { *; }
-dontwarn java.awt.**
# Tink (security-crypto) references compile-only annotations.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
