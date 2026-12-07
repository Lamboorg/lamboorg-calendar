plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// GitHub passes missing secrets as empty strings, so blank counts as unset.
fun env(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }

android {
    namespace = "com.lamboorg.mail"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lamboorg.mail"
        minSdk = 26
        targetSdk = 35
        versionCode = providers.gradleProperty("mailVersionCode").get().toInt()
        versionName = providers.gradleProperty("mailVersionName").get()
        vectorDrawables { useSupportLibrary = true }
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        buildConfigField("String", "GITHUB_REPO", "\"Lamboorg/lamboorg-calendar\"")
        // The writing assistant (llama.cpp) is built for real phones only.
        externalNativeBuild { cmake { abiFilters += listOf("arm64-v8a"); arguments += listOf("-DCMAKE_BUILD_TYPE=Release") } }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        create("release") {
            val ksFile = env("LAMBOORG_KEYSTORE_FILE")
            if (ksFile != null) {
                storeFile = file(ksFile)
                storePassword = env("LAMBOORG_KEYSTORE_PASSWORD")
                keyAlias = env("LAMBOORG_KEY_ALIAS")
                keyPassword = env("LAMBOORG_KEY_PASSWORD")
            } else {
                storeFile = file("../signing/lamboorg-dev.jks")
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

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module",
            )
            pickFirsts += setOf("META-INF/mailcap*", "META-INF/javamail.*", "META-INF/mimetypes.default")
        }
    }

    testOptions { unitTests.isReturnDefaultValues = true }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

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
    implementation("androidx.webkit:webkit:1.12.1")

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

    // IMAP/SMTP and MIME parsing (PGP/MIME bodies, IMAP accounts)
    implementation("com.sun.mail:android-mail:1.6.7")
    implementation("com.sun.mail:android-activation:1.6.7")
    // Cleaning e-mail HTML before it's shown
    implementation("org.jsoup:jsoup:1.18.3")

    testImplementation(libs.junit)
}
