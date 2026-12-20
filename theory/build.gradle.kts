import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The theory engine is a Kotlin Multiplatform module (backend review G3, step 1 of the
// one-engine migration): the code lives in commonMain and compiles BOTH to the JVM (what
// :audio and :app consume, unchanged) and to JavaScript (a library that will one day
// replace the hand-written TypeScript mirror in chorect-web/src/theory). See
// docs/ARCHITECTURE.md "One theory engine (KMP)" for how the migration continues.
//
//   src/commonMain  - the engine (no java.*, no JVM-only stdlib)
//   src/jvmMain     - JVM-only bits: file-writing tools, BigDecimal number formatting
//   src/jsMain      - JS actuals + the @JsExport surface of the library
//   src/jvmTest     - every unit test (JUnit 5, @Tag filtering via -Ptags)
//
// JS library:  .\gradlew.bat :theory:jsNodeProductionLibraryDistribution
//   -> theory/build/dist/js/productionLibrary/chorect-theory.js (+ .d.ts)
// CI (kotlin-tests.yml, job "kotlin-js") builds it and runs tools/kmp-goldens-parity.cjs,
// which loads the compiled JS under Node and diffs its goldens against tools/goldens/.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    jvm {
        @OptIn(ExperimentalKotlinGradlePluginApi::class)
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    js(IR) {
        moduleName = "chorect-theory"
        nodejs()
        binaries.library()
        generateTypeScriptDefinitions()
    }

    sourceSets {
        val jvmTest by getting {
            dependencies {
                implementation(libs.junit.jupiter)
                implementation(libs.kotlin.test.junit5)
            }
        }
    }
}

tasks.named<Test>("jvmTest") {
    // -Ptags=cavaq,chords runs only tests carrying one of those @Tag values.
    val tags = (project.findProperty("tags") as String?)?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
    useJUnitPlatform { if (!tags.isNullOrEmpty()) includeTags(*tags.toTypedArray()) }
    testLogging {
        events("failed", "skipped")
    }
}

// A KMP module has no `test` task of its own, so a root `./gradlew.bat test` would
// silently skip the theory tests. Keep `test` / `:theory:test` meaning "the JVM tests".
// (jsTest is not wired here: it needs Node, which only CI has.)
tasks.register("test") {
    group = "verification"
    description = "Runs the theory unit tests on the JVM (alias of jvmTest)"
    dependsOn("jvmTest")
}

/** Runtime classpath of the JVM main compilation, for the JavaExec tools below. */
val jvmToolClasspath: FileCollection = files(
    provider {
        val main = kotlin.jvm().compilations.getByName("main")
        listOf(main.output.allOutputs, main.runtimeDependencyFiles)
    }
)

// Renders a drum-machine pattern to a WAV with the SAME engine the in-app export uses:
//   .\gradlew :theory:renderPercussion --args="--bpm 90 --track surdo --out C:\path\surdo.wav"
// Run with no --args to see the option list in the error.
tasks.register<JavaExec>("renderPercussion") {
    group = "tools"
    description = "Render a percussion pattern (or one track of it) to a WAV file"
    mainClass.set("app.guitar.theory.tools.RenderPercussion")
    classpath = jvmToolClasspath
    workingDir = rootDir
}

// Emits the cavaquinho G-chord shapes JSON consumed by tools/build_cavaco_chord_pdf.py
// (the reproducible chord-sheet PDF pipeline): .\gradlew :theory:emitCavacoShapes
tasks.register<JavaExec>("emitCavacoShapes") {
    group = "tools"
    description = "Emit cavaquinho G-chord shapes as JSON for the PDF generator"
    mainClass.set("app.guitar.theory.tools.EmitCavacoShapesKt")
    classpath = jvmToolClasspath
    args(rootDir.resolve("tools/cavaco_g_shapes.json").absolutePath)
}

// Golden fixtures (backend review G2): the theory engine's output for fixed inputs, as
// JSON under tools/goldens/. chorect-web's verify area `goldens` asserts the TS port
// reproduces them exactly; GoldensTest fails when they are stale; the CI kotlin-js job
// asserts the Kotlin/JS build reproduces them too. Regenerate after an intended change:
// .\gradlew.bat :theory:emitGoldens
tasks.register<JavaExec>("emitGoldens") {
    group = "tools"
    description = "Write the cross-platform golden fixtures to tools/goldens/"
    mainClass.set("app.guitar.theory.tools.EmitGoldensKt")
    classpath = jvmToolClasspath
    args(rootDir.resolve("tools/goldens").absolutePath)
}

// Guard (2026-12-10, after the KMP move): files left in the old JVM-only source dirs would be
// silently ignored by the multiplatform build. Fail loudly instead.
val guardLegacySourceDirs by tasks.registering {
    val legacy = listOf("src/main", "src/test").map { layout.projectDirectory.dir(it).asFile }
    doLast {
        val bad = legacy.filter { d -> d.exists() && d.walkTopDown().any { it.isFile } }
        if (bad.isNotEmpty()) throw GradleException(
            "theory is Kotlin Multiplatform: move ${bad.joinToString()} to src/commonMain (engine), " +
                "src/jvmMain (JVM tools) or src/jvmTest (tests)."
        )
    }
}
tasks.matching { it.name == "compileKotlinJvm" || it.name == "jvmTest" }.configureEach { dependsOn(guardLegacySourceDirs) }

// The lint tests in jvmTest (ComponentLintTest, AppBarLintTest, InitOrderLintTest, ...) read
// app/ and chorect-web/ sources; declare them as inputs so an edit there re-runs the tests
// instead of hitting Gradle's up-to-date cache (found 2026-12-10).
tasks.matching { it.name == "jvmTest" }.configureEach {
    inputs.dir(rootProject.file("app/src/main/kotlin")).withPropertyName("appSources")
    inputs.dir(rootProject.file("chorect-web/src")).withPropertyName("webSources")
}
