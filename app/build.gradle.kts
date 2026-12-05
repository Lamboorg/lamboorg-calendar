plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val versionNameProp = providers.gradleProperty("appVersionName").get()
val versionCodeProp = providers.gradleProperty("appVersionCode").get().toInt()

android {
    namespace = "com.lamboorg.calendar"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lamboorg.calendar"
        minSdk = 26
        targetSdk = 35
        versionCode = versionCodeProp
        versionName = versionNameProp
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        // CI uses repository secrets when they exist; otherwise the dev key in signing/.
        create("release") {
            val ksFile = System.getenv("LAMBOORG_KEYSTORE_FILE")
            storeFile = if (ksFile != null) file(ksFile) else rootProject.file("signing/lamboorg-dev.jks")
            storePassword = System.getenv("LAMBOORG_KEYSTORE_PASSWORD") ?: "lamboorg-dev"
            keyAlias = System.getenv("LAMBOORG_KEY_ALIAS") ?: "lamboorg"
            keyPassword = System.getenv("LAMBOORG_KEY_PASSWORD") ?: "lamboorg-dev"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module"
            )
        }
    }

    testOptions { unitTests.isReturnDefaultValues = true }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work.runtime)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    // OpenPGP for Proton's end-to-end encryption
    implementation(libs.pgpainless)
    implementation(libs.slf4j.nop)

    // Offline speech recognition (used when the phone has no speech service, e.g. GrapheneOS)
    implementation(libs.vosk)
    implementation("${libs.jna.get()}@aar")

    testImplementation(libs.junit)
}
