import com.android.build.api.dsl.ApplicationExtension

apply(plugin = "com.android.application")
apply(plugin = "org.jetbrains.kotlin.android")

extensions.configure<ApplicationExtension>("android") {
    namespace = "tech.stpnk.translate"
    compileSdk = 35

    defaultConfig {
        applicationId = "tech.stpnk.translate"
        minSdk = 26
        targetSdk = 35
        versionCode = 12
        versionName = "0.5.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            // No bundled libraries or media exist to shrink. Disable the AGP resource
            // shrinker because it is not reliable in the restricted Windows sandbox.
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

dependencies {
    "testImplementation"("junit:junit:4.13.2")
    "testImplementation"("org.json:json:20240303")
    "testImplementation"("com.squareup.okhttp3:mockwebserver:4.12.0")
}
