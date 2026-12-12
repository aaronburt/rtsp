plugins {
    kotlin("jvm")
}

kotlin { jvmToolchain(17) }

dependencies {
    compileOnly("org.json:json:20250517")
    implementation("com.google.zxing:core:3.5.4")
}
