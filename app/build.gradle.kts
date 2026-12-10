import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Upload credentials stay outside the project and are never embedded in the app.
val signingPropertiesPath = providers.environmentVariable("FONADO_ANDROID_SIGNING_PROPERTIES").orNull
val signingPropertiesFile = file(signingPropertiesPath
    ?: "${System.getProperty("user.home")}/Documents/.fonado-android-secrets/release-signing/signing.properties")
fun requirePrivateSigningFile(path: Path) {
    require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
        "Signing configuration requires a regular, protected file"
    }
    if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
        val permissions = Files.getPosixFilePermissions(path)
        require(permissions.none { it.name.startsWith("GROUP_") || it.name.startsWith("OTHERS_") }) {
            "Signing files must be accessible only to their owner"
        }
    }
}
val releaseCredentials = if (signingPropertiesFile.exists()) {
    requirePrivateSigningFile(signingPropertiesFile.toPath())
    require(signingPropertiesFile.length() <= 16_384) { "Invalid signing configuration" }
    Properties().apply {
        signingPropertiesFile.reader(Charsets.UTF_8).use { load(it) }
        require(setOf("storeFile", "storePassword", "keyAlias", "keyPassword").all {
            !getProperty(it).isNullOrBlank()
        }) { "Incomplete signing configuration" }
        val keyStorePath = Path.of(getProperty("storeFile"))
        require(keyStorePath.isAbsolute) { "Signing keystore path must be absolute" }
        requirePrivateSigningFile(keyStorePath)
    }
} else {
    require(signingPropertiesPath == null) { "Configured signing file is missing" }
    null
}

android {
    namespace = "ai.fonado.android"
    compileSdk = 36
    defaultConfig {
        applicationId = "ai.fonado.android"
        minSdk = 28
        targetSdk = 36
        versionCode = 3
        versionName = "0.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (releaseCredentials != null) {
            create("release") {
                storeFile = file(releaseCredentials.getProperty("storeFile"))
                storePassword = releaseCredentials.getProperty("storePassword")
                keyAlias = releaseCredentials.getProperty("keyAlias")
                keyPassword = releaseCredentials.getProperty("keyPassword")
                storeType = "PKCS12"
            }
        }
    }
    buildTypes {
        release {
            if (releaseCredentials != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/DEPENDENCIES")
        jniLibs.useLegacyPackaging = false
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2") }
    }
}

val validateReleaseSigning by tasks.registering {
    group = "verification"
    description = "Require protected upload credentials before building a release"
    doLast {
        check(releaseCredentials != null) {
            "Release signing is missing. Run tools/create-upload-key.py or set FONADO_ANDROID_SIGNING_PROPERTIES."
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(validateReleaseSigning)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.11.01"))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.fragment:fragment-ktx:1.8.9")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.linphone:linphone-sdk-android:5.5.23")
    implementation(platform("com.google.firebase:firebase-bom:34.6.0"))
    implementation("com.google.firebase:firebase-messaging")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation(platform("androidx.compose:compose-bom:2025.11.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.11.01"))
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Firebase identifiers are configuration, not secrets. They are deliberately supplied
// outside Git, and are optional for local builds while incoming push is not configured.
val firebaseConfig = rootProject.file("google-services.json")
if (firebaseConfig.exists()) {
    val parsed = groovy.json.JsonSlurper().parseText(firebaseConfig.readText()) as Map<*, *>
    val project = parsed["project_info"] as Map<*, *>
    val clients = parsed["client"] as List<*>
    val selected = clients.map { it as Map<*, *> }.firstOrNull {
        val info = it["client_info"] as Map<*, *>
        val android = info["android_client_info"] as Map<*, *>
        android["package_name"] == "ai.fonado.android"
    } ?: error("Firebase configuration does not contain ai.fonado.android")
    val info = selected["client_info"] as Map<*, *>
    val keys = selected["api_key"] as List<*>
    val key = keys.first() as Map<*, *>
    android.defaultConfig {
        resValue("string", "google_app_id", info["mobilesdk_app_id"].toString())
        resValue("string", "gcm_defaultSenderId", project["project_number"].toString())
        resValue("string", "project_id", project["project_id"].toString())
        resValue("string", "google_api_key", key["current_key"].toString())
    }
}
