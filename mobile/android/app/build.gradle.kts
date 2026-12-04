import java.util.Base64

plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

val upgradeAndroid = providers.environmentVariable("DAYORA_ANDROID_UPGRADE").orNull == "true"
val dartDefines = providers.gradleProperty("dart-defines").orNull.orEmpty()
    .split(',')
    .filter { it.isNotBlank() }
    .map { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }
    .filter { '=' in it }
    .associate { it.substringBefore('=') to it.substringAfter('=') }
val firebaseResources = mapOf(
    "google_app_id" to "DAYORA_FIREBASE_APP_ID",
    "google_api_key" to "DAYORA_FIREBASE_API_KEY",
    "project_id" to "DAYORA_FIREBASE_PROJECT_ID",
    "gcm_defaultSenderId" to "DAYORA_FIREBASE_SENDER_ID",
)

android {
    namespace = "dev.agussuhardi.dayora"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        // Keep the pilot separate from the released native Android app.
        applicationId = if (upgradeAndroid) "app.dayora.android" else "dev.agussuhardi.dayora"
        // You can update the following values to match your application needs.
        // For more information, see: https://flutter.dev/to/review-gradle-config.
        minSdk = flutter.minSdkVersion
        targetSdk = flutter.targetSdkVersion
        // Uses the version code from pubspec.yaml. When using split APKs, 1000 * ABI_VERSION
        // is added automatically by Flutter. (https://developer.android.com/studio/build/configure-apk-splits#configure-APK-versions)
        // You can force using the value of versionCode by specifying the `-P force-version-code-ignoring-abi=true`
        // flag during build.
        versionCode = providers.environmentVariable("DAYORA_ANDROID_VERSION_CODE").map(String::toInt).orNull ?: flutter.versionCode
        versionName = flutter.versionName
        if (upgradeAndroid) {
            require((versionCode ?: 0) > 1) { "Set a version code above the installed Android release." }
        }
        if (firebaseResources.values.all { !dartDefines[it].isNullOrBlank() }) {
            firebaseResources.forEach { (resource, key) ->
                resValue("string", resource, dartDefines.getValue(key))
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
}

flutter {
    source = "../.."
}
