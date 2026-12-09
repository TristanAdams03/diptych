plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("app.cash.paparazzi")
}

android {
    namespace = "com.diptych.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.diptych.app"
        minSdk = 30
        targetSdk = 35
        versionCode = 25
        versionName = "0.9.4"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
    }
    packaging {
        jniLibs {
            // Ensure libttwright.so is extracted to nativeLibraryDir so ProcessBuilder can exec it.
            useLegacyPackaging = true
        }
    }
    sourceSets {
        getByName("test").resources.srcDir(layout.buildDirectory.dir("generated/protocolFixtures"))
    }
    testOptions {
        unitTests.all {
            // SpikeClientSmokeTest only runs with -Pmock=1 (needs tools/mockserver/kh1_mock.py on :7970);
            // TtwClientSmokeTest with -Pmock=ttw (tools/mockserver/ttw_mock.py on :7960).
            it.systemProperty("mock", project.findProperty("mock")?.toString() ?: "0")
            it.testLogging { events("passed", "skipped", "failed"); showStandardStreams = true }
        }
    }
}

// protocol/<game>/fixtures are the single source of truth; copy them into test resources: KH1's at /fixtures
// (where they have always been), TTW's at /fixtures/ttw, KH2's at /fixtures/kh2.
val copyProtocolFixtures by tasks.registering(Copy::class) {
    from(rootProject.file("../protocol/kh1/fixtures"))
    from(rootProject.file("../protocol/ttw/fixtures")) { into("ttw") }
    from(rootProject.file("../protocol/kh2/fixtures")) { into("kh2") }
    into(layout.buildDirectory.dir("generated/protocolFixtures/fixtures"))
}
tasks.matching { it.name.startsWith("process") && it.name.endsWith("UnitTestJavaRes") }
    .configureEach { dependsOn(copyProtocolFixtures) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
}
