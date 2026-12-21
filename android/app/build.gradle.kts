import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// For the developer's own devices only (spec section 7). local.properties is gitignored and may be absent.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

// Java string literal escaping for values that come from properties.
fun javaStringLiteral(raw: String): String =
    "\"" + raw.trim().replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "").replace("\r", "") + "\""

// The proxy base URL (public, no secret): Gradle property for both build types; debug may also use local.properties.
val gradleProxyBaseUrl: String = providers.gradleProperty("rtt.proxyBaseUrl").orNull ?: ""

// The journey planner (no secret): Gradle properties for both build types, empty by default.
val gradlePlannerBaseUrl: String = providers.gradleProperty("planner.baseUrl").orNull ?: ""
val gradlePlannerContact: String = providers.gradleProperty("planner.contact").orNull ?: ""

android {
    namespace = "com.trainalarm.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.trainalarm.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        buildConfigField("String", "PLANNER_BASE_URL", javaStringLiteral(gradlePlannerBaseUrl))
        buildConfigField("String", "PLANNER_CONTACT", javaStringLiteral(gradlePlannerContact))
    }

    buildTypes {
        debug {
            buildConfigField("String", "RTT_PROXY_BASE_URL",
                javaStringLiteral(gradleProxyBaseUrl.ifBlank { localProperties.getProperty("rtt.proxyBaseUrl", "") }))
            // Only debug builds carry a token: RTT's terms forbid shipping one in a distributed app.
            buildConfigField("String", "RTT_ACCESS_TOKEN", "\"${localProperties.getProperty("rtt.accessToken", "").trim()}\"")
        }
        release {
            // Release reads only the Gradle property, never local.properties.
            buildConfigField("String", "RTT_PROXY_BASE_URL", javaStringLiteral(gradleProxyBaseUrl))
            buildConfigField("String", "RTT_ACCESS_TOKEN", "\"\"")   // release builds never contain a token
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation(platform("androidx.compose:compose-bom:2024.09.02"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("org.maplibre.gl:android-sdk:12.3.1")

    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a build-time stub that throws on every call in JVM unit
    // tests; this pulls in the real implementation so RttMapper tests actually parse.
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
