// build.gradle.kts
// NativeRPC Android SDK
//
// Standalone, connection-agnostic Android SDK with zero Flutter dependencies.
// KSP auto-registration processor lives in `sdk/android/processor` (`:processor`).

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.nativerpc"
    compileSdk = 35
    if (providers.gradleProperty("nativeRPCBinarySchema").isPresent) {
        buildFeatures.prefabPublishing = true
        prefab.create("native_rpc_ffi")
        defaultConfig.externalNativeBuild.cmake.arguments += "-DANDROID_STL=c++_shared"
    }

    defaultConfig {
        minSdk = 21

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    sourceSets {
        getByName("main") {
            java.srcDirs("src/main/kotlin")
        }
        getByName("test") {
            java.srcDirs("src/test/kotlin")
        }
    }
}

// RN configures its subprojects for Java 17; standalone and Flutter hosts use Java 11.
kotlin {
    compilerOptions {
        jvmTarget.set(provider {
            org.jetbrains.kotlin.gradle.dsl.JvmTarget.fromTarget(android.compileOptions.targetCompatibility.toString())
        })
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.google.code.gson:gson:2.11.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}

// Hosts can include just sdk/android as a project. Keep the checks on a separate
// JVM classpath so neither the lint API nor the detector enters the Android app.
val lintVersion = "31.11.1"
val ruleApi = configurations.create("nativeRpcLintApi") { isCanBeConsumed = false }
val ruleTests = configurations.create("nativeRpcLintTests") {
    isCanBeConsumed = false
    extendsFrom(ruleApi)
}

dependencies {
    add(ruleApi.name, "com.android.tools.lint:lint-api:$lintVersion")
    add(ruleTests.name, "com.android.tools.lint:lint-tests:$lintVersion")
    add(ruleTests.name, "junit:junit:4.13.2")
}

val compileRules = tasks.register<JavaCompile>("compileNativeRpcLint") {
    source("lint/src/main/java")
    classpath = ruleApi
    destinationDirectory.set(layout.buildDirectory.dir("nativeRpcLint/classes"))
    options.release.set(11)
}

val ruleJar = tasks.register<Jar>("nativeRpcLintJar") {
    archiveFileName.set("nativerpc-lint.jar")
    destinationDirectory.set(layout.buildDirectory.dir("nativeRpcLint"))
    from(compileRules.flatMap { it.destinationDirectory })
    from("lint/src/main/resources")
}

dependencies.add("lintPublish", files(ruleJar))

val compileRuleTests = tasks.register<JavaCompile>("compileNativeRpcLintTests") {
    source("lint/src/test/java")
    classpath = files(ruleJar, ruleTests)
    destinationDirectory.set(layout.buildDirectory.dir("nativeRpcLint/testClasses"))
    options.release.set(17)
}

val checkRules = tasks.register<Test>("testNativeRpcLint") {
    group = "verification"
    testClassesDirs = files(compileRuleTests.flatMap { it.destinationDirectory })
    classpath = files(testClassesDirs, ruleJar, ruleTests)
    useJUnit()
}

tasks.named("check") { dependsOn(checkRules) }
