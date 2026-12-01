plugins { id("com.android.application") }

android {
    namespace = "com.otidotid.alke.helio.lab"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.otidotid.alke.helio.lab"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1-phase1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        debug { isMinifyEnabled = false }
    }
}
