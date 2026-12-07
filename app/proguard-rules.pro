# BouncyCastle registers its algorithms by class name, and sshj finds its
# ciphers, key exchanges and key formats the same way: keep them whole.
-keep class org.bouncycastle.** { *; }
-keep class net.schmizz.** { *; }
-keep class com.hierynomus.** { *; }

# Optional dependencies of sshj and BouncyCastle that Android lacks.
-dontwarn javax.naming.**
-dontwarn org.slf4j.**
-dontwarn org.ietf.jgss.**
-dontwarn sun.security.**
-dontwarn javax.security.auth.login.**
-dontwarn com.jcraft.jzlib.**
-dontwarn net.i2p.crypto.eddsa.**
