// :core — the shell that relocates (DESIGN.md §10.1).
//
// HARD RULE: this module must run unmodified on desktop JVM and inside the
// Android APK. Therefore: no java.awt, no android.*, no javax.swing — only
// java.* APIs that exist on Android API 29+ (java.util.zip, java.nio.file,
// java.net are all fine). Platform text rasterization enters through the
// wm.damage.core.text.TextRasterizer seam.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    // Feed (FEED.md §2.7): the article extractor parses HTML with jsoup — pure
    // Java, MIT, runs on Android and the JVM alike
    implementation(libs.jsoup)
    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
    // a scheduler a shell rig steps: its clock and its coroutines run on the test's virtual time
    testImplementation(libs.kotlinx.coroutines.test)
    // Build S1-3 B12: the terminal library on the TEST class path only, so the real-server look (`LookServer`) serves
    // it as the PC does; core's own code never depends on it (the phone never carries it)
    testRuntimeOnly(libs.xterm)
}

tasks.test {
    useJUnit()
    // a test JVM whose heap runs out exits at once, rather than staying up with its GC threads busy until the run's outer
    // bound ends it (measured on a stepped test whose clock ran away with its second guard off: 512 MiB full in 34 s)
    jvmArgs("-XX:+ExitOnOutOfMemoryError")
    testLogging {
        events("failed", "skipped")
        showStandardStreams = false
    }
    // The test JVM's temp folders live under this module's build directory, never /tmp (stage TMP, 2026-11-25: the
    // runs had left 10,002 folders there in nine days). Emptied at each run's start, so a stopped run's folders go with
    // the next run and two trees never share one; set as the task runs, so the path stays out of its cache key.
    val testTmp = layout.buildDirectory.dir("test-tmp")
    doFirst {
        val d = testTmp.get().asFile
        if (!d.deleteRecursively()) logger.warn("test-tmp: $d could not be emptied; what is left stays beside this run")
        d.mkdirs()
        systemProperty("java.io.tmpdir", d.absolutePath)
    }
    // Stage TE (2026-11-30; CLAUDE.md, Gates: the core suite is split by measured time): `-PexcludeTestsFrom=FILE` leaves
    // out the tests FILE names, `-PonlyTestsFrom=FILE` runs only those; with neither the selection is today's. FILE is
    // `private/tools/slowlist`'s output: `#` lines skipped, then one test a line as `--tests` takes it, the fully
    // qualified method name `package.Class.method` (spaces allowed) — Gradle 8.10.2's TestFilter.excludeTestsMatching /
    // includeTestsMatching. Both are honoured beside `--tests`. A missing or empty list, a '*' in a line or both options
    // at once stop the build: a list that selected more or less than it names would pass for a gate it is not.
    val skipFrom = providers.gradleProperty("excludeTestsFrom").orNull
    val onlyFrom = providers.gradleProperty("onlyTestsFrom").orNull
    if (skipFrom != null && onlyFrom != null) throw GradleException("-PexcludeTestsFrom and -PonlyTestsFrom: give one, not both")
    fun testList(path: String): List<String> {
        val f = rootProject.file(path)
        if (!f.isFile) throw GradleException("test list $f: no such file")
        val names = f.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        if (names.isEmpty()) throw GradleException("test list $f names no test")
        names.firstOrNull { '*' in it }?.let { throw GradleException("test list $f: '$it' is a pattern, not one test") }
        return names
    }
    skipFrom?.let { p -> testList(p).forEach { filter.excludeTestsMatching(it) } }
    onlyFrom?.let { p -> testList(p).forEach { filter.includeTestsMatching(it) } }
}

// Build S1-2 Q2 (S1-2 R0 §1, the real-server look; test code only): the test runtime classpath written to a file, so
// the stage starts `wm.damage.core.LookServerKt` as ONE JVM by hand, through the machine's JVM lock, and ends it.
tasks.register("lookClasspath") {
    dependsOn("testClasses")
    val out = layout.buildDirectory.file("look.classpath")
    val cp = sourceSets["test"].runtimeClasspath
    outputs.file(out)
    doLast { out.get().asFile.writeText(cp.files.joinToString(System.getProperty("path.separator"))) }
}
