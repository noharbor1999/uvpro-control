// AGP 9 has Kotlin built in.
plugins { id("com.android.application") }
android {
    namespace = "com.noharbor.uvprobe"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.noharbor.uvprobe"
        minSdk = 31
        targetSdk = 36
        versionCode = 5
        versionName = "0.2.2"
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
    implementation("androidx.core:core-ktx:1.17.0")   // FileProvider, insets
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.12.0")
    testImplementation("junit:junit:4.13.2")
}
