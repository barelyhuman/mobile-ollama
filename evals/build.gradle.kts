plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

application {
    mainClass.set("com.barelyhuman.mobileollama.agent.eval.EvalMainKt")
    applicationName = "evals"
}

dependencies {
    api(project(":agent"))
    api(project(":runner"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
