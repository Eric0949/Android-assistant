plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
val keystorePath = System.getenv("MAPLE_KEYSTORE_PATH")
val keystorePass = System.getenv("MAPLE_KEYSTORE_PASS")
val keyAliasEnv = System.getenv("MAPLE_KEY_ALIAS")
val keyPass = System.getenv("MAPLE_KEY_PASS")
val hasFixedKeystore = !keystorePath.isNullOrBlank() &&
    !keystorePass.isNullOrBlank() &&
    !keyAliasEnv.isNullOrBlank() &&
    !keyPass.isNullOrBlank() &&
    file(keystorePath).exists()

if (System.getenv("CI") == "true" && !hasFixedKeystore) {
    throw GradleException("Fixed keystore missing in CI. Check MAPLE_KEYSTORE_* secrets.")
}

android {
    namespace = "com.example.myassistant"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.myassistant"
        minSdk = 26
        targetSdk = 35
        versionCode = 100 + runNumber
        versionName = "1.0.$runNumber"
    }

    signingConfigs {
        if (hasFixedKeystore) {
            create("mapleFixed") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePass
                keyAlias = keyAliasEnv
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (hasFixedKeystore) {
                signingConfig = signingConfigs.getByName("mapleFixed")
            }
        }
        getByName("release") {
            isMinifyEnabled = false
            if (hasFixedKeystore) {
                signingConfig = signingConfigs.getByName("mapleFixed")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES",
                "META-INF/INDEX.LIST"
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.indidevs.android:adbeesh:0.1.0-beta-2") {
        // Kadb AARs below are local copies with aar-metadata minCompileSdk lowered to 35.
        exclude(group = "com.github.IndiTheo.Kadb")
    }
    implementation(files("libs/kadb-android.aar", "libs/kadb-mdns-android.aar"))
    implementation("com.squareup.okio:okio-jvm:3.17.0")
    implementation("com.github.Flyfish233:spake2-java:1.1.1")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.11.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.84")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.84")
}
