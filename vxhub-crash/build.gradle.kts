plugins {
    alias(libs.plugins.vxhub.library)
    alias(libs.plugins.vxhub.publish)
}

description = "VxHub's own crash reporting: exceptions, ANRs and native crashes, sent to the panel."

android {
    namespace = "com.vxhub.crash"
}

// No dependency on vxhub-core: it starts before the rest and must not fail with it.
dependencies {
    implementation(libs.androidx.annotation)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
}
