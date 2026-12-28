import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.xxmidroid.launcher"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.xxmidroid.launcher"
        minSdk = 29
        targetSdk = 35
        versionCode = 16
        versionName = "0.6.0-dev"

        ndk {
            abiFilters += "arm64-v8a"
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++20"
            }
        }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("dev-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    externalNativeBuild {
        cmake {
            path = rootProject.file("../native/CMakeLists.txt")
        }
    }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
}

val packageZygiskModuleZip by tasks.registering {
    dependsOn(tasks.matching { it.name.startsWith("externalNativeBuild") })
    doLast {
        val cxxDir = layout.buildDirectory.dir("intermediates/cxx").get().asFile
        val zygiskSo = cxxDir.walkTopDown()
            .firstOrNull { it.isFile && it.name == "libxxmi_zygisk.so" && it.parentFile.name == "arm64-v8a" }
            ?: error("libxxmi_zygisk.so (arm64-v8a) not found under $cxxDir")

        val moduleDir = rootProject.file("../native/zygisk/module")
        val assetsDir = file("src/main/assets")
        assetsDir.mkdirs()
        val outZip = File(assetsDir, "xxmi-droid-zygisk.zip")

        ZipOutputStream(FileOutputStream(outZip)).use { zos ->
            fun addFile(src: java.io.File, entryName: String) {
                zos.putNextEntry(ZipEntry(entryName))
                src.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
            addFile(File(moduleDir, "module.prop"), "module.prop")
            addFile(File(moduleDir, "customize.sh"), "customize.sh")
            addFile(zygiskSo, "zygisk/arm64-v8a.so")
        }
        logger.lifecycle("Packaged Zygisk module asset: ${outZip.absolutePath} (${outZip.length()} bytes)")
    }
}

afterEvaluate {
    tasks.matching { it.name == "mergeDebugAssets" || it.name == "mergeReleaseAssets" }
        .configureEach {
            dependsOn(packageZygiskModuleZip)
        }
}
