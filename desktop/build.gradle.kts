plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    application
    id("com.gradleup.shadow") version "8.3.5"
}

group = "com.mobileaicoder"
version = "1.0.0"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

// The AI core (providers, agent, tools, git, skills, MCP, login, local web server …) is shared with the Android app: same source files,
// compiled here for the desktop JVM. Only Android-specific packages are left out.
sourceSets {
    main {
        kotlin {
            srcDir("../app/src/main/java")
            exclude(
                "com/mobileaicoder/ui/**", "com/mobileaicoder/adb/**", "com/mobileaicoder/service/**", "com/mobileaicoder/security/**", "com/mobileaicoder/update/**",
                "com/mobileaicoder/MainActivity.kt", "com/mobileaicoder/MobileApp.kt", "com/mobileaicoder/CrashReporter.kt",
                "com/mobileaicoder/share/Storage.kt", "com/mobileaicoder/util/AndroidUtil.kt",
            )
        }
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("org.eclipse.jgit:org.eclipse.jgit:5.13.3.202401111512-r")
    implementation("org.slf4j:slf4j-nop:1.7.36")
    implementation("org.apache.pdfbox:pdfbox:3.0.3")

    // Only to compile the own window; the app fetches these parts for the user's system when it needs them (see WindowParts).
    for (m in listOf("base", "graphics", "controls", "media", "web")) compileOnly("org.openjfx:javafx-$m:21.0.5:linux") { isTransitive = false }

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

application { mainClass.set("com.mobileaicoder.desktop.MainKt") }

tasks.shadowJar {
    archiveBaseName.set("mobile-ai-coder-desktop")
    archiveClassifier.set("")
    archiveVersion.set("")
    mergeServiceFiles()
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST")
    manifest { attributes("Main-Class" to "com.mobileaicoder.desktop.MainKt") }
}

tasks.test { systemProperty("user.home", layout.buildDirectory.dir("fakehome").get().asFile.path); environment("HOME", layout.buildDirectory.dir("fakehome").get().asFile.path) }
