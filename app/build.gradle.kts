import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use(::load)
}
val mapsApiKey = providers.environmentVariable("MAPS_API_KEY").orNull
    ?.takeIf { it.isNotBlank() }
    ?: localProperties.getProperty("MAPS_API_KEY", "")
val gitCommitShort = providers.exec {
    commandLine("git", "rev-parse", "--short=7", "HEAD")
}.standardOutput.asText.map { it.trim() }.getOrElse("unknown")

android {
    namespace = "com.grant.routecollector"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.grant.routecollector"
        minSdk = 29
        targetSdk = 35
        // Use a timestamp-based version code so local sideloads and cloud builds share one
        // monotonically increasing version space. YYDDDHHmm fits safely in Android's Int
        // range through 2099 and lets a freshly built local APK update an older cloud APK.
        val buildVersionCode = (System.currentTimeMillis() / 60_000L - 28_000_000L).toInt()
        versionCode = buildVersionCode
        versionName = "0.1.$buildVersionCode"
        buildConfigField("String", "GIT_COMMIT_SHORT", "\"$gitCommitShort\"")
        manifestPlaceholders["MAPS_API_KEY"] = mapsApiKey
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    implementation(platform("androidx.compose:compose-bom:2024.11.00"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("com.google.android.gms:play-services-maps:19.2.0")
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("com.github.mwiede:jsch:2.28.8")
    implementation("org.bouncycastle:bcprov-jdk18on:1.86")
}
