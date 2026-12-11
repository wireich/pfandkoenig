plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Wird beim Bauen auf GitHub automatisch gesetzt (z. B. "name/pfandkoenig")
val repo = System.getenv("GITHUB_REPOSITORY") ?: "unbekannt/pfandkoenig"
val owner = repo.substringBefore("/").lowercase()
val repoName = repo.substringAfter("/")
val buildNr = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "de.pfandkoenig.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "de.pfandkoenig.app"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNr
        versionName = "2.0.$buildNr"
        buildConfigField("String", "GAME_URL", "\"https://$owner.github.io/$repoName/\"")
        buildConfigField("String", "REPO", "\"$repo\"")
        buildConfigField("int", "BUILD_NR", "$buildNr")
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("KEYSTORE_FILE")
            if (ks != null) {
                storeFile = file(ks)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures { buildConfig = true }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
}
