import groovy.json.JsonSlurper
import java.security.KeyStore
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release builds must use the persistent signing key. Never silently fall back to the debug key.
val keystorePath: String? = System.getenv("ANDROID_KEYSTORE_PATH")
val haveKeystore = keystorePath != null && file(keystorePath).exists()
val releaseCode = System.getenv("HOMEDROP_VERSION_CODE")?.toIntOrNull()
val releaseName = System.getenv("HOMEDROP_VERSION_NAME")
val sourceVersion = "0.5.0-alpha.16"
val ledgerFile = rootProject.file("../tools/ci/versions.json")
fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

val ledgerCheck =
    tasks.register("validateReleaseLedger") {
        doLast {
            val snapshot = ledgerFile.readBytes()
            require(sha256(snapshot) == System.getenv("ANDROID_LEDGER_SHA256")) { "Unapproved Android ledger" }
            val ledger = JsonSlurper().parseText(snapshot.toString(Charsets.UTF_8)) as Map<*, *>
            val identity = ledger["android"] as Map<*, *>
            val entry = (identity["releases"] as List<*>).last() as Map<*, *>
            require(
                identity["applicationId"] == "com.lotus.homedrop" &&
                    identity["trustedSignerSha256"] is String &&
                    identity["trustedSignerSha256"] == System.getenv("HOMEDROP_SIGNER_PIN") &&
                    ledger["androidVersion"] == sourceVersion &&
                    entry["versionName"] == sourceVersion &&
                    entry["versionCode"] == releaseCode &&
                    releaseName == sourceVersion
            ) { "Release identity or version differs from the approved ledger" }
        }
    }

val preflight =
    tasks.register("validateReleaseIdentity") {
        dependsOn(ledgerCheck)
        doLast {
            require(
                haveKeystore &&
                    releaseCode != null &&
                    releaseCode in 1..2100000000 &&
                    releaseName == sourceVersion &&
                    System.getenv("BELLA_DO_IT") == "true"
            ) {
                "Use tools/ci/client.py with the canonical ledger, authorized version and original signer"
            }
            val keystore =
                KeyStore.getInstance(
                    file(keystorePath!!),
                    System.getenv("ANDROID_KEYSTORE_PASSWORD").toCharArray(),
                )
            val cert = requireNotNull(keystore.getCertificate(System.getenv("ANDROID_KEY_ALIAS")))
            val actual = sha256(cert.encoded)
            require(actual == System.getenv("HOMEDROP_SIGNER_PIN")) {
                "Unexpected release signing certificate"
            }
        }
    }

tasks.configureEach { if (name == "preReleaseBuild") dependsOn(preflight) }

fun debugCode(): Int {
    val ledger = JsonSlurper().parse(ledgerFile) as Map<*, *>
    val android = ledger["android"] as Map<*, *>
    val entry = (android["releases"] as List<*>).last() as Map<*, *>
    return (entry["versionCode"] as Number).toInt()
}

android {
    namespace = "com.lotus.homedrop"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lotus.homedrop"
        minSdk = 26
        targetSdk = 35
        // A debug package has its own ID and cannot replace a production installation.
        versionCode = releaseCode ?: debugCode()
        manifestPlaceholders["homeDropLabel"] = "HomeDrop"
        versionName = sourceVersion
    }

    signingConfigs {
        if (haveKeystore) {
            create("homedrop") {
                storeFile = file(keystorePath!!)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // Parallel preview never takes over the data of a different debug signing key.
            val parallel = project.providers.gradleProperty("homeDropPreview").orNull == "true"
            val batchPreview = project.providers.gradleProperty("homeDropBatchPreview").orNull == "true"
            applicationIdSuffix = when {
                parallel && batchPreview -> ".preview.send"
                parallel -> ".preview"
                else -> ".debug"
            }
            if (parallel) manifestPlaceholders["homeDropLabel"] = if (batchPreview) "HomeDrop 发送测试" else "HomeDrop 预览"
        }
        release {
            isMinifyEnabled = false
            if (haveKeystore) {
                signingConfig = signingConfigs.getByName("homedrop")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isIncludeAndroidResources = true }
    buildFeatures { compose = true }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
