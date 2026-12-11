import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.jetbrains.compose)
}

kotlin {
    sourceSets.getByName("main").kotlin.srcDir(rootProject.file("shared/src/main/kotlin"))
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(libs.json)
    implementation("net.java.dev.jna:jna-platform:5.17.0")
    val javafxVersion = "17.0.14"
    implementation("org.openjfx:javafx-base:$javafxVersion:win")
    implementation("org.openjfx:javafx-graphics:$javafxVersion:win")
    implementation("org.openjfx:javafx-media:$javafxVersion:win")
    testImplementation(kotlin("test"))
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.desktop.uiTestJUnit4)
}

tasks.named<org.gradle.language.jvm.tasks.ProcessResources>("processResources") {
    from(rootProject.file("app/src/main/assets/theme-illustrations")) { into("theme-illustrations") }
    from(rootProject.file("app/src/main/assets/theme-environments")) { into("theme-environments") }
    from(rootProject.file("app/src/main/res/raw")) {
        include("ui_tap_tick.wav", "ui_delete_shatter.wav", "ui_sync_complete_chime.wav")
        into("interaction-sounds")
    }
}

compose.desktop {
    application {
        mainClass = "com.praveen.ridernotes.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "RiderNotesPC"
            packageVersion = "0.1.17"
            description = "Windows companion for Rider Notes backups"
            vendor = "Praveen Kumar V"
            // Compose Desktop and JavaFX Media need more than java.desktop at runtime.
            // Keep these explicit so jpackage cannot produce a launcher whose JVM starts
            // without the modules required by the UI/audio stack.
            modules(
                "java.desktop",
                "java.logging",
                "java.management",
                "java.naming",
                "java.prefs",
                "java.rmi",
                "java.scripting",
                "java.sql",
                "java.xml",
                "jdk.unsupported"
            )
            windows {
                console = false
                menuGroup = "Rider Notes"
                shortcut = true
                perUserInstall = true
                iconFile.set(project.file("src/main/resources/rider_notes.ico"))
            }
        }
    }
}
