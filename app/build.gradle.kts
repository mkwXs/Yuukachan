plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("androidx.room")
}

val releaseSigningNames = listOf(
    "ANDROID_KEYSTORE_PATH",
    "ANDROID_STORE_PASSWORD",
    "ANDROID_KEY_ALIAS",
    "ANDROID_KEY_PASSWORD",
)
val releaseSigning = releaseSigningNames.associateWith { providers.environmentVariable(it).orNull }
val missingReleaseSigning = releaseSigningNames.filter { releaseSigning[it].isNullOrBlank() }
val verifyReleaseSigningInputs = tasks.register("verifyReleaseSigningInputs") {
    doLast {
        check(missingReleaseSigning.isEmpty()) {
            "Release signing requires these environment variables: ${missingReleaseSigning.joinToString()}."
        }
        val keystore = file(requireNotNull(releaseSigning.getValue("ANDROID_KEYSTORE_PATH")))
        check(keystore.isFile && keystore.canRead()) { "The Release keystore file is missing or unreadable." }
    }
}

android {
    namespace = "com.smartledger.prototype"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.smartledger.prototype"
        minSdk = 26
        targetSdk = 35
        versionCode = 42
        versionName = "1.2.4"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val releaseRepository = providers.gradleProperty("yuukachanReleaseRepository").get()
        require(releaseRepository.matches(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")))
        buildConfigField("String", "RELEASE_REPOSITORY", "\"$releaseRepository\"")
    }

    signingConfigs {
        if (missingReleaseSigning.isEmpty()) {
            create("release") {
                storeFile = file(requireNotNull(releaseSigning.getValue("ANDROID_KEYSTORE_PATH")))
                // The historical Yuukachan store is PKCS12. CI probes the restored file before building.
                storeType = "PKCS12"
                storePassword = releaseSigning.getValue("ANDROID_STORE_PASSWORD")
                keyAlias = releaseSigning.getValue("ANDROID_KEY_ALIAS")
                keyPassword = releaseSigning.getValue("ANDROID_KEY_PASSWORD")
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(verifyReleaseSigningInputs)
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    ksp("androidx.room:room-compiler:2.7.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
