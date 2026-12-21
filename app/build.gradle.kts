plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val releaseStoreFile = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull
val releaseStorePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
val releaseSigningConfigured = listOf(
    releaseStoreFile,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword
).all { !it.isNullOrBlank() }
val buildVersionCode = providers.environmentVariable("VERSION_CODE").orNull?.toIntOrNull() ?: 1
val buildVersionName = providers.environmentVariable("VERSION_NAME").orNull ?: "0.1.0"
val generatedLicenseAssets = layout.buildDirectory.dir("generated/licenseAssets")
val copyLicenseAssets = tasks.register<Copy>("copyLicenseAssets") {
    from(rootProject.file("LICENSE"))
    from(rootProject.file("LICENSE-THIRD-PARTY"))
    from(rootProject.file("NOTICE"))
    into(generatedLicenseAssets)
}

android {
    namespace = "com.denartes.nomad.dex"
    compileSdk = 37

    sourceSets.getByName("main").assets.srcDir(generatedLicenseAssets)

    signingConfigs {
        create("release") {
            if (releaseSigningConfigured) {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    defaultConfig {
        applicationId = "com.denartes.nomad.dex"
        minSdk = 31
        targetSdk = 37
        versionCode = buildVersionCode
        versionName = buildVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        aidl = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }
}

tasks.named("preBuild").configure {
    dependsOn(copyLicenseAssets)
}

dependencies {
    implementation("com.trinadhthatakula:wadb:1.0.2")

    testImplementation("junit:junit:4.13.2")
}
