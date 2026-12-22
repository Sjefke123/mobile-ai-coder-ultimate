plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.mobileaicoder"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.mobileaicoder.ultimate"
        minSdk = 26
        targetSdk = 35
        versionCode = 21
        versionName = "0.9.10"
    }
    // Fixed signing key so that in-app updates install over the previous version. This is the standard
    // public Android *debug* key: fine for sideloading/testing, replace with your own keystore before publishing.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore"); storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; aidl = true }
    packaging {
        jniLibs.useLegacyPackaging = true   // libllamaserver.so must exist as a real file so it can be executed
        resources.excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/INDEX.LIST") }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(bom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("org.eclipse.jgit:org.eclipse.jgit:5.13.3.202401111512-r")
    implementation("org.slf4j:slf4j-nop:1.7.36")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
}

// Keep unit tests independent of the developer machine's global git config (e.g. gpg.format=ssh breaks JGit 5.x).
tasks.withType<Test>().configureEach {
    val home = layout.buildDirectory.dir("fakehome").get().asFile
    doFirst { home.mkdirs() }
    systemProperty("user.home", home.path)
    environment("HOME", home.path)
    environment("XDG_CONFIG_HOME", home.path)
}

// GitHub allows files up to 100 MB. Fail the build early when the APK gets close, so heavy parts can be moved out in time.
tasks.register("checkApkSize") {
    doLast {
        val apk = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk").get().asFile
        val mb = apk.length() / 1024.0 / 1024.0
        println("APK size: %.1f MB (limit 95 MB)".format(mb))
        if (apk.exists() && mb > 95) throw GradleException("APK is %.1f MB; GitHub's file limit is 100 MB. Move large native binaries to separate downloads before releasing.".format(mb))
    }
}
afterEvaluate { tasks.findByName("assembleDebug")?.finalizedBy("checkApkSize") }
