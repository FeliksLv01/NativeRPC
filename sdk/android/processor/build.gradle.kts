plugins {
    kotlin("jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

dependencies {
    implementation("com.google.devtools.ksp:symbol-processing-api:2.2.20-2.0.4")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.google.devtools.ksp:symbol-processing-aa-embeddable:2.2.20-2.0.4")
    testImplementation("com.google.devtools.ksp:symbol-processing-common-deps:2.2.20-2.0.4")
    testImplementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.2.20")
}
