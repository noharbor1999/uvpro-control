plugins {
    id("com.android.application") version "9.5.2" apply false
}
// All Gradle output goes to gradle-out/ (instead of build/); see README.
allprojects { layout.buildDirectory.set(file("gradle-out")) }
