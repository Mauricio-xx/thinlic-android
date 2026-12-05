// A terminal probe for a real ThinLinc server: runs the same transport code as
// the app, so questions about the server don't need a trip through the phone.
plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(project(":transport"))
    implementation(libs.bcprov)
}

application {
    mainClass.set("cl.mont.thinlic.probe.MainKt")
}
