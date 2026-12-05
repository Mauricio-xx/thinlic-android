// Injects scripted multi-finger gestures into whatever is on screen:
//   adb shell am instrument -w -e g "<gesture>" cl.mont.thinlic.touch/.Touch
//   adb shell am instrument -w -e hover "x,y" ...   (mouse move, no click)
// A gesture is fingers separated by ';', each "x1,y1>x2,y2" in screen pixels,
// moved together over -e ms (default 400). Self-instrumenting, so no app is
// restarted. A development tool, never shipped.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "cl.mont.thinlic.touch"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        applicationId = "cl.mont.thinlic.touch"
        minSdk = 31
        targetSdk = 37
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin { jvmToolchain(21) }
