plugins {
id("com.android.application")
id("org.jetbrains.kotlin.android")
id("org.jetbrains.kotlin.plugin.compose")
}
android {
namespace = "com.copycat.chess"
compileSdk = 35
defaultConfig {
applicationId = "com.copycat.chess"
minSdk = 29
targetSdk = 35
versionCode = 4
versionName = "0.4.0"
}
buildFeatures { compose = true }
packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/libstockfish.so" } }
compileOptions {
sourceCompatibility = JavaVersion.VERSION_17
targetCompatibility = JavaVersion.VERSION_17
}
kotlinOptions { jvmTarget = "17" }
}
dependencies {
implementation("com.microsoft.onnxruntime:onnxruntime-android:1.24.3")
implementation("androidx.work:work-runtime-ktx:2.10.0")
implementation("com.github.bhlangonijr:chesslib:1.3.7")
testImplementation("junit:junit:4.13.2")
implementation("androidx.core:core-ktx:1.15.0")
implementation("androidx.activity:activity-compose:1.10.0")
implementation(platform("androidx.compose:compose-bom:2024.12.01"))
implementation("androidx.compose.ui:ui")
implementation("androidx.compose.foundation:foundation")
implementation("androidx.compose.material3:material3")
implementation("androidx.compose.material:material-icons-extended")
}