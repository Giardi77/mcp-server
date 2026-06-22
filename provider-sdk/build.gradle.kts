plugins {
    `java-library`
}

group = rootProject.group
version = rootProject.version

dependencies {
    compileOnly(libs.burp.montoya.api)
    implementation(libs.jackson.databind)

    testImplementation(libs.burp.montoya.api)
    testImplementation(libs.bundles.test.framework)
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(providers.gradleProperty("java.toolchain.version").get().toInt()))
    }
    withSourcesJar()
}

tasks.test {
    useJUnitPlatform()
}
