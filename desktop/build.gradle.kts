plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    alias(libs.plugins.kotlin.compose)
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.freedesktop.gstreamer:gst1-java-core:1.4.0")
    implementation("net.java.dev.jna:jna-platform:5.17.0")
    implementation("org.xerial:sqlite-jdbc:3.50.3.0")
    implementation("org.json:json:20250517")
    testImplementation(libs.junit)
}

tasks.test {
    testLogging { events("passed", "failed", "skipped") }
    environment("RTSP_FIXTURE_URL", System.getenv("RTSP_FIXTURE_URL").orEmpty())
    environment("RTSP_HEVC_FIXTURE_URL", System.getenv("RTSP_HEVC_FIXTURE_URL").orEmpty())
}

compose.desktop {
    application {
        mainClass = "uk.co.aaronburt.rtsp.desktop.MainKt"
        nativeDistributions {
            packageName = "RTSP"
            packageVersion = "0.1.0"
            modules("java.sql", "java.naming", "jdk.unsupported")
            appResourcesRootDir.set(layout.projectDirectory.dir("package-resources"))
        }
    }
}
