import java.nio.file.Files
import java.time.LocalDateTime
import java.nio.file.StandardCopyOption

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.core)
    // PC-direct BLE: BlueZ over D-Bus (Linux only; §10.7 defers macOS/Windows)
    implementation(libs.bluez.dbus)
    implementation(libs.dbus.java.core)
    runtimeOnly(libs.dbus.java.unixsocket)
    runtimeOnly(libs.slf4j.simple)
    // Music (MUSIC.md §9.1): Postgres over the Unix socket, peer auth
    implementation(libs.postgresql)
    implementation(libs.junixsocket.core)
    // Tmux's desk terminal (build S1-3 B12): resources only, read from the class path by `ClassPathVendor`
    runtimeOnly(libs.xterm)
    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
    // a scheduler a shell rig steps: its clock and its coroutines run on the test's virtual time
    testImplementation(libs.kotlinx.coroutines.test)
}

application {
    mainClass.set("wm.damage.desktop.MainKt")
}

tasks.test {
    useJUnit()
    // The test JVM's temp folders under this module's build directory, never /tmp: as in core/build.gradle.kts
    val testTmp = layout.buildDirectory.dir("test-tmp")
    doFirst {
        val d = testTmp.get().asFile
        if (!d.deleteRecursively()) logger.warn("test-tmp: $d could not be emptied; what is left stays beside this run")
        d.mkdirs()
        systemProperty("java.io.tmpdir", d.absolutePath)
    }
}

// A runnable fat jar so `damage` works without gradle in the loop.
tasks.register<Jar>("fatJar") {
    archiveBaseName.set("damage")
    manifest { attributes["Main-Class"] = "wm.damage.desktop.MainKt" }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({ configurations.runtimeClasspath.get().filter { it.name.endsWith("jar") }.map { zipTree(it) } })
}

// Stage the jar at the STABLE path the OpenRC service runs (DAILY.md): builds
// land in build/libs and get copied here deliberately, so a half-broken tree
// never changes what the daily driver boots. Staged via a temp file + ATOMIC
// move: an in-place truncation broke the RUNNING service's lazy class loads
// (its shutdown hook threw NoClassDefFoundError, 2026-08-31) — a new inode
// leaves the live process its old jar until restart.
tasks.register("stageJar") {
    dependsOn("fatJar")
    val src = layout.buildDirectory.file("libs/damage.jar")
    doLast {
        val dst = File(System.getProperty("user.home"), ".damage/damage.jar").toPath()
        val tmp = dst.resolveSibling("damage.jar.staging")
        Files.createDirectories(dst.parent)
        Files.copy(src.get().asFile.toPath(), tmp, StandardCopyOption.REPLACE_EXISTING)
        Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}

// A build stamp the journal records at every session start (HANDOFF §41):
// the short git sha and the build time, so a journal read a week later says
// which tree wrote it. Regenerated on every build; read by Main as a resource.
val buildStamp = tasks.register("buildStamp") {
    val dir = layout.buildDirectory.dir("generated/stamp")
    outputs.dir(dir)
    outputs.upToDateWhen { false }
    doLast {
        val sha = try {
            ProcessBuilder("git", "rev-parse", "--short", "HEAD").directory(rootDir)
                .redirectErrorStream(true).start().inputStream.bufferedReader().readText().trim()
        } catch (e: Exception) { "unknown" }
        val f = dir.get().file("damage-build.txt").asFile
        f.parentFile.mkdirs()
        f.writeText("$sha ${LocalDateTime.now().withNano(0)}")
    }
}
sourceSets["main"].resources.srcDir(buildStamp)
