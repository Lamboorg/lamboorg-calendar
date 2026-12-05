plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val versionNameProp = providers.gradleProperty("appVersionName").get()
// GitHub passes missing secrets as empty strings, so blank counts as unset.
fun env(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }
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
        // Pixels / GrapheneOS are arm64; x86_64 keeps emulators working. Keeps Vosk's native libs small.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    signingConfigs {
        // CI uses repository secrets when they exist; otherwise the dev key in signing/.
        create("release") {
            val ksFile = env("LAMBOORG_KEYSTORE_FILE")
            if (ksFile != null) {
                storeFile = file(ksFile)
                storePassword = env("LAMBOORG_KEYSTORE_PASSWORD")
                keyAlias = env("LAMBOORG_KEY_ALIAS")
                keyPassword = env("LAMBOORG_KEY_PASSWORD")
            } else {
                storeFile = rootProject.file("signing/lamboorg-dev.jks")
                storePassword = "lamboorg-dev"
                keyAlias = "lamboorg"
                keyPassword = "lamboorg-dev"
            }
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
    defaultConfig {
        buildConfigField("String", "GITHUB_REPO", "\"Lamboorg/lamboorg-calendar\"")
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

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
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

    // OpenPGP (Bouncy Castle) for Proton's end-to-end encryption
    implementation(libs.bcpg)
    implementation(libs.bcprov)

    // Offline speech recognition (used when the phone has no speech service, e.g. GrapheneOS)
    implementation(libs.vosk)
    implementation("${libs.jna.get()}@aar")

    testImplementation(libs.junit)
}
