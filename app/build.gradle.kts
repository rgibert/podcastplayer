import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.sentry.android.gradle)
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

/**
 * Build-time value lookup. Precedence: -P<gradleProp> > <ENV> env > local.properties <localKey>.
 * Returned escaped for use inside a BuildConfig string literal.
 */
fun buildValue(gradleProp: String, env: String, localKey: String): String =
    (
        providers.gradleProperty(gradleProp).orNull
            ?: providers.environmentVariable(env).orNull
            ?: localProperties.getProperty(localKey)
            ?: ""
    ).trim()
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")

// Podcast Index credentials (https://api.podcastindex.org). Search is disabled
// in the app when they are missing; adding feeds by URL still works.
val podcastIndexKey = buildValue("podcastIndexKey", "PODCAST_INDEX_KEY", "podcastindex.key")
val podcastIndexSecret = buildValue("podcastIndexSecret", "PODCAST_INDEX_SECRET", "podcastindex.secret")

// Optional YouTube Data API v3 key, for episode comments and matching a channel's back
// catalogue. Without it, YouTube links still open; comments are hidden.
val youtubeApiKey = buildValue("youtubeApiKey", "YOUTUBE_API_KEY", "youtube.key")

// Optional Sentry DSN. Sentry stays disabled when none is supplied.
val sentryDsn = buildValue("sentryDsn", "SENTRY_DSN", "sentry.dsn")

// Org auth token for uploading ProGuard/R8 mappings. Never commit it; CI reads
// it from the SENTRY_AUTH_TOKEN secret. Without it, mappings aren't uploaded.
val sentryAuthToken = providers.environmentVariable("SENTRY_AUTH_TOKEN").orNull
    ?: localProperties.getProperty("sentry.authToken")

val releaseKeystorePath = providers.environmentVariable("PODCAST_KEYSTORE_FILE").orNull

fun versionCodeFor(versionName: String): Int {
    val match = Regex("""^(\d+)\.(\d+)\.(\d+)""").find(versionName)
        ?: throw GradleException(
            "appVersionName \"$versionName\" must start with major.minor.patch",
        )
    val (major, minor, patch) = match.destructured
    return major.toInt() * 1_000_000 + minor.toInt() * 1_000 + patch.toInt()
}

// Set by CI: the tag's version on tagged builds, the short commit SHA otherwise.
val suppliedVersionName = (
    providers.gradleProperty("appVersionName").orNull
        ?: providers.environmentVariable("APP_VERSION_NAME").orNull
)?.trim()?.removePrefix("v")?.ifEmpty { null }

val appVersionName = suppliedVersionName ?: "0.1.0"

val appVersionCode = (
    providers.gradleProperty("appVersionCode").orNull
        ?: providers.environmentVariable("APP_VERSION_CODE").orNull
)
    ?.toIntOrNull()
    ?: versionCodeFor(appVersionName)

// Short commit SHA for local debug builds, which get no version from CI.
val gitSha = runCatching {
    providers.exec {
        commandLine("git", "rev-parse", "HEAD")
        isIgnoreExitValue = true
    }.standardOutput.asText.get()
}.getOrNull().orEmpty().trim().take(7).ifEmpty { "dev" }

android {
    namespace = "ca.gibert.podcastplayer"
    compileSdk = 35

    defaultConfig {
        applicationId = "ca.gibert.podcastplayer"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "PODCAST_INDEX_KEY", "\"$podcastIndexKey\"")
        buildConfigField("String", "PODCAST_INDEX_SECRET", "\"$podcastIndexSecret\"")
        buildConfigField("String", "SENTRY_DSN", "\"$sentryDsn\"")
        buildConfigField("String", "YOUTUBE_API_KEY", "\"$youtubeApiKey\"")
    }

    // "standard" is the phone/tablet app. "eink" is the same app tuned for E Ink
    // Android readers such as the Xteink S4: a black-and-white theme, no
    // artwork tints, ripples or transition animations, which leave ghosting and
    // force slow refreshes on E Ink panels. It has its own application ID so it
    // can be installed next to the standard build.
    flavorDimensions += "device"
    productFlavors {
        create("standard") {
            dimension = "device"
            isDefault = true
            buildConfigField("boolean", "EINK", "false")
        }
        create("eink") {
            dimension = "device"
            applicationIdSuffix = ".eink"
            versionNameSuffix = "-eink"
            buildConfigField("boolean", "EINK", "true")
        }
    }

    signingConfigs {
        // Release signing is optional. CI supplies these environment variables
        // from repository secrets; without them the release APK is unsigned.
        if (!releaseKeystorePath.isNullOrBlank()) {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storePassword = providers.environmentVariable("PODCAST_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("PODCAST_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("PODCAST_KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        // APP_VERSION is what the app shows (Profile, Sentry release, User-Agent).
        // Tagged builds show the release version in both build types; untagged
        // debug builds show the commit SHA.
        debug {
            buildConfigField("String", "APP_VERSION", "\"${suppliedVersionName ?: gitSha}\"")
        }
        release {
            buildConfigField("String", "APP_VERSION", "\"$appVersionName\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.sqlite.framework)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.extractor)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.palette)

    implementation(libs.coil.compose)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)
    implementation(libs.reorderable)

    implementation(libs.sentry.android.core)
    implementation(libs.sentry.android.sqlite)
    implementation(libs.sentry.okhttp)
    implementation(libs.sentry.compose.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.kxml2)
    testImplementation(libs.okhttp.mockwebserver)

    debugImplementation(libs.androidx.compose.ui.tooling)
}

// The Sentry Gradle plugin is used only to upload ProGuard/R8 mappings so
// release stack traces are readable. The SDK and its integrations are declared
// above and initialised manually, so auto-install and bytecode instrumentation
// stay off.
sentry {
    org.set("gibert")
    projectName.set("podcastplayer")
    authToken.set(sentryAuthToken)
    includeProguardMapping.set(true)
    autoUploadProguardMapping.set(!sentryAuthToken.isNullOrBlank())
    autoInstallation {
        enabled.set(false)
    }
    tracingInstrumentation {
        enabled.set(false)
    }
    includeSourceContext.set(false)
    telemetry.set(false)
}
