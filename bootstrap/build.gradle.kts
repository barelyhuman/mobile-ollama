plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

evaluationDependsOn(":runner")

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // Only for PinnedTls.normalize and the token/fingerprint formats shared with the app.
    api(project(":agent"))
    implementation(libs.sshlib)

    testImplementation(libs.junit)
    testImplementation(project(":runner"))
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    // Tests that bootstrap a real machine need the runner distribution.
    dependsOn(":runner:distTar")
    systemProperty("runner.dist", project(":runner").tasks.named<Tar>("distTar").get().archiveFile.get().asFile.path)
}
