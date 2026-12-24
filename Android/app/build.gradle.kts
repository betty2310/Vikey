import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The release version is this number + the build number. It started as the version of the original project that this app
// comes from.
val marketingVersion = "1.0.34"
// CI (.github/workflows/fork-android.yml) passes -PbuildNumber=<run number + 100>, which grows with every run. Its builds
// get versionCode 1000000 + n and versionName "1.0.34.n", which is also the GitHub release tag, so Obtainium sees each
// build as newer than the one installed. The code must never go down: Android refuses the update.
val buildNumber: Int? = (project.findProperty("buildNumber") as String?)?.toInt()

android {
    // The Kotlin package and the JNI names stay app.vikey; only the installed app ID is Betty's own.
    namespace = "app.vikey"
    compileSdk = 36
    ndkVersion = "27.2.12479018"
    defaultConfig {
        applicationId = "app.betty.vikey"
        minSdk = 26
        targetSdk = 36
        versionCode = 1_000_000 + (buildNumber ?: 0)
        versionName = if (buildNumber != null) "$marketingVersion.$buildNumber" else marketingVersion
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild { cmake { cppFlags += "-std=c++17"; arguments += listOf("-DANDROID_STL=c++_static") } }
    }
    signingConfigs {
        create("release") {
            val props = Properties()
            val f = rootProject.file("keystore.properties")
            if (f.exists()) {
                props.load(f.inputStream())
                storeFile = rootProject.file(props["storeFile"] as String)
                storePassword = props["storePassword"] as String
                keyAlias = props["keyAlias"] as String
                keyPassword = props["keyPassword"] as String
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (rootProject.file("keystore.properties").exists()) signingConfig = signingConfigs.getByName("release")
        }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    sourceSets["main"].assets.srcDirs("src/main/assets", layout.buildDirectory.dir("generated/legal"))   // LICENSE, NOTICES.txt (copied below)
    // the models stay uncompressed in the APK: the keyboard maps them in place (reading one is a page, not the file)
    androidResources { noCompress += listOf("bin", "tsv") }
    testOptions { unitTests.isReturnDefaultValues = true }
}

// The GPL and the data's licenses ask for their text to go with each copy, so the app carries it (Acknowledgements shows it).
val copyLegal by tasks.registering(Sync::class) {
    from("../..") { include("LICENSE", "NOTICES.txt") }
    into(layout.buildDirectory.dir("generated/legal"))
}
tasks.named("preBuild") { dependsOn(copyLegal) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.autofill:autofill:1.1.0")   // the inline autofill chips' style (1Password, Bitwarden)
    testImplementation("junit:junit:4.13.2")
}
