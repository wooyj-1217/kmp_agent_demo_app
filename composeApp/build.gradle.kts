plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.sqldelight)
}

kotlin {
    jvmToolchain(17)
    androidTarget()
    iosArm64()
    iosSimulatorArm64()
    targets.withType<org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget>().configureEach {
        binaries.framework { baseName = "ComposeApp"; isStatic = true }
    }
    js(IR) {
        browser { commonWebpackConfig { outputFileName = "composeApp.js" } }
        binaries.executable()
    }
    sourceSets {
        commonMain.dependencies {
            implementation(project(":shared"))
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation(compose.components.resources)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.json)
            implementation(libs.sqldelight.runtime)
            implementation("app.cash.sqldelight:async-extensions:2.1.0")
        }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.10.1")
            implementation("app.cash.sqldelight:android-driver:2.1.0")
            implementation("io.ktor:ktor-client-okhttp:3.3.3")
        }
        iosMain.dependencies {
            implementation("app.cash.sqldelight:native-driver:2.1.0")
            implementation("io.ktor:ktor-client-darwin:3.3.3")
        }
        jsMain.dependencies {
            implementation("app.cash.sqldelight:web-worker-driver:2.1.0")
            implementation("io.ktor:ktor-client-js:3.3.3")
            implementation(npm("sql.js", "1.13.0"))
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
        androidUnitTest.dependencies {
            implementation("app.cash.sqldelight:sqlite-driver:2.1.0")
        }
    }
}

tasks.named<Copy>("jsProcessResources") {
    dependsOn(rootProject.tasks.named("kotlinNpmInstall"))
    from(rootProject.layout.buildDirectory.dir("js/node_modules/sql.js/dist")) {
        include("sql-wasm.js", "sql-wasm.wasm")
    }
}

// Exact approved test tasks must emit fresh JUnit on each verification invocation.
tasks.matching { it.name == "testDebugUnitTest" || it.name == "iosSimulatorArm64Test" }.configureEach {
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
}

compose.resources { packageOfResClass = "com.yeobaek.memo.resources" }

android {
    namespace = "com.yeobaek.memo"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
}

sqldelight {
    databases {
        create("MemoDatabase") {
            packageName.set("com.yeobaek.memo.db")
            generateAsync.set(true)
        }
    }
}
