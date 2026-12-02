import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20"
    id("org.jetbrains.compose") version "1.8.0"
}

group = "com.davidzhu.wantnote"
version = "0.30.1"

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(compose.desktop.windows_x64)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20240303")
    testImplementation(kotlin("test"))
}

tasks.register<Jar>("packageWindowsFatJar") {
    group = "distribution"
    description = "打包包含 Windows x64 运行时依赖的可执行 Fat JAR"
    archiveBaseName.set("wantnote-windows")
    archiveVersion.set(project.version.toString())
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes["Main-Class"] = "com.davidzhu.wantnote.desktop.MainKt"
    }
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({
        configurations.runtimeClasspath.get()
            .filter { it.name.endsWith(".jar") }
            .map { zipTree(it) }
    }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/MANIFEST.MF")
    }
}

compose.desktop {
    application {
        mainClass = "com.davidzhu.wantnote.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "WantNote"
            packageVersion = "0.30.1"
            description = "想记 WantNote — 跨平台卡片笔记桌面端"
            vendor = "WantNote"
            windows {
                menuGroup = "WantNote"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "7a3b4f92-2c18-4d6e-9b5a-1c8e3f4a0293"
            }
        }
    }
}
