plugins { `java-library` }
repositories { google(); mavenCentral(); gradlePluginPortal() }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
dependencies {
    api("com.android.tools.build:gradle:8.13.2")
    api("org.jetbrains.kotlin:kotlin-gradle-plugin:2.2.21")
    implementation("org.ow2.asm:asm:9.8")
}
