plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.example.holaktm"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.holaktm"
        minSdk = 26
        targetSdk = 35
        versionCode = 31
        versionName = "1.20"
    }
    // La llave de firma no va en el repo: el APK se firma con la llave de depuración
    // de quien compila. Para instalar encima de una versión anterior hay que usar la
    // misma llave (agrega tu propio signingConfigs con un keystore fuera del repo).
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources { excludes += setOf("META-INF/*.txt", "META-INF/LICENSE*", "META-INF/NOTICE*") } }
}

dependencies {
    implementation("org.mozilla:rhino:1.7.14")
    testImplementation("junit:junit:4.13.2")
}
