plugins { id("com.android.application") }

val includeOcr = !providers.gradleProperty("textOnly").isPresent

android {
    namespace = "com.orderlab.takeout"
    compileSdk { version = release(37) }
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.orderlab.takeout"
        minSdk = 30
        targetSdk = 36
        versionCode = 10
        versionName = "0.7.3"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    sourceSets.getByName("main").java.srcDir(if (includeOcr) "src/bundledOcr/java" else "src/textOnly/java")
}

dependencies {
    if (includeOcr) implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    testImplementation("junit:junit:4.13.2")
}
