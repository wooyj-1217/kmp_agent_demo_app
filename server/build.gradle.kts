import java.util.Base64
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}
kotlin { jvmToolchain(17) }
application { mainClass.set("com.yeobaek.memo.server.ApplicationKt") }
dependencies {
    implementation(project(":shared"))
    implementation("io.ktor:ktor-server-core:3.3.3")
    implementation("io.ktor:ktor-server-netty:3.3.3")
    implementation("io.ktor:ktor-server-content-negotiation:3.3.3")
    implementation("io.ktor:ktor-server-cors:3.3.3")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.3.3")
    implementation("org.jetbrains.exposed:exposed-core:0.61.0")
    implementation("org.jetbrains.exposed:exposed-jdbc:0.61.0")
    implementation("org.postgresql:postgresql:42.7.5")
    implementation("org.flywaydb:flyway-core:11.8.2")
    implementation("org.flywaydb:flyway-database-postgresql:11.8.2")
    implementation("ch.qos.logback:logback-classic:1.5.18")
    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host:3.3.3")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}
abstract class MemoPostgresFixture : BuildService<BuildServiceParameters.None>, AutoCloseable {
    @Volatile var process: Process? = null
    override fun close() {
        val child = process ?: return
        process = null
        try { child.outputStream.close() } catch (_: IOException) { /* Already closed by the child. */ }
        try {
            var stopped = child.waitFor(180, TimeUnit.SECONDS)
            if (!stopped) { child.destroy(); stopped = child.waitFor(30, TimeUnit.SECONDS) }
            if (!stopped) {
                child.destroyForcibly()
                child.waitFor(10, TimeUnit.SECONDS)
                throw GradleException("Owned PostgreSQL fixture cleanup could not be confirmed")
            }
            check(child.exitValue() == 0) { "Owned PostgreSQL fixture setup/cleanup failed; inspect verification/fixtures" }
        } catch (interrupted: InterruptedException) {
            child.destroy()
            try {
                if (!child.waitFor(180, TimeUnit.SECONDS)) { child.destroyForcibly(); child.waitFor(10, TimeUnit.SECONDS) }
            } finally { Thread.currentThread().interrupt() }
            throw GradleException("Owned PostgreSQL fixture cleanup was interrupted", interrupted)
        }
    }
}
val memoPostgresFixture = gradle.sharedServices.registerIfAbsent("memoServerPostgresFixture", MemoPostgresFixture::class) {
    maxParallelUsages.set(1)
}
tasks.test {
    useJUnitPlatform()
    usesService(memoPostgresFixture)
    outputs.upToDateWhen { false }
    outputs.doNotCacheIf("Server integration tests require a live isolated PostgreSQL") { true }
    doFirst {
        val names = listOf("MEMO_TEST_DATABASE_URL", "MEMO_TEST_DATABASE_USER", "MEMO_TEST_DATABASE_PASSWORD")
        val supplied = names.map { System.getenv(it) }
        if (supplied.any { it != null }) {
            check(supplied.all { !it.isNullOrBlank() }) { "Supply all isolated database settings; partial settings are never replaced" }
        } else {
            val logs = rootProject.file("verification/server-test-fixtures").apply { mkdirs() }
            val log = logs.resolve(UUID.randomUUID().toString() + ".log")
            val child = ProcessBuilder("python3", rootProject.file("tools/dev.py").absolutePath, "fixture-database")
                .directory(rootProject.projectDir).redirectError(log).start()
            memoPostgresFixture.get().process = child
            val reader = Executors.newSingleThreadExecutor { action -> Thread(action, "memo-fixture-readiness").apply { isDaemon = true } }
            try {
                val line = reader.submit<String> { child.inputStream.bufferedReader().readLine() ?: "" }
                    .get(780, TimeUnit.SECONDS)
                val fields = line.split('\t')
                check(fields.size == 8 && fields[0] == "MEMO_FIXTURE_V1") { "Owned database fixture did not become ready; inspect $log" }
                val values = fields.drop(1).map { String(Base64.getUrlDecoder().decode(it), Charsets.UTF_8) }
                check(values[0] == "database" && values[1].startsWith("jdbc:postgresql://127.0.0.1:") && values[2].isNotBlank() && values[3].isNotBlank()) { "Invalid owned database fixture" }
                names.zip(values.subList(1,4)).forEach { (name, value) -> environment(name, value) }
                logger.lifecycle("Owned PostgreSQL fixture report: ${values[6]}")
            } finally { reader.shutdownNow() }
        }
    }
}
