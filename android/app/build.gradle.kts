plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

android {
    namespace = "com.parallelspace.parallel_space"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        // Historical debug cert used by published APKs. Reuses the Android
        // plugin debug store/key settings; does not replace ~/.android/debug.keystore.
        create("publishedDebug") {
            val debugCfg = signingConfigs.getByName("debug")
            storeFile = rootProject.file("debug.keystore")
            storePassword = debugCfg.storePassword
            keyAlias = debugCfg.keyAlias
            keyPassword = debugCfg.keyPassword
        }
    }

    defaultConfig {
        // TODO: Specify your own unique Application ID (https://developer.android.com/studio/build/application-id.html).
        applicationId = "com.parallelspace.parallel_space"
        // You can update the following values to match your application needs.
        // For more information, see: https://flutter.dev/to/review-gradle-config.
        minSdk = maxOf(24, flutter.minSdkVersion)
        targetSdk = flutter.targetSdkVersion
        // Uses the version code from pubspec.yaml. When using split APKs, 1000 * ABI_VERSION
        // is added automatically by Flutter. (https://developer.android.com/studio/build/configure-apk-splits#configure-APK-versions)
        // You can force using the value of versionCode by specifying the `-P force-version-code-ignoring-abi=true`
        // flag during build.
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("publishedDebug")
            // Flutter 3.47 在 release 上打开 R8 与 shrinkResources。
            // 不要在这里把 minify 设回 false，否则会和 shrinkResources 冲突。
            // proguard-rules.pro 由 Flutter Gradle 插件自动挂上，用来保住
            // ProcessNameCompat.get（AAR 补丁按这个名字调用）。
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

flutter {
    source = "../.."
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    // NewBlackbox Bcore（Apache-2.0）+ 反射辅助；不启用 Xposed / 伪装能力
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.github.tiann:FreeReflection:3.2.2")
    implementation("com.moandjiezana.toml:toml4j:0.7.2")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
}
