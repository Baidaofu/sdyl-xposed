plugins {
    id("com.android.application")
}

android {
    namespace = "com.sdyl.xposed"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.sdyl.xposed"
        minSdk = 24
        targetSdk = 34
        versionCode = 14
        versionName = "0.11.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    compileOnly(files("libs/api-82.jar"))
    testImplementation("junit:junit:4.13.2")
}
