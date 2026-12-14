import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    // El servidor IRC de mentira se comparte con las pruebas de la app.
    `java-test-fixtures`
}

// El núcleo es Kotlin puro (sin Android) para poder probarlo en la JVM,
// pero se ejecuta en el móvil: se compila contra la API de Java 8 para no
// usar por descuido clases que Android 8 no tiene.
java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        freeCompilerArgs.add("-Xjdk-release=1.8")
    }
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    // Las pruebas contra un servidor de verdad dependen de a cuál se apunte, y van contando lo que ven.
    val live = listOf("ONDA_REAL", "ONDA_ERGO", "ONDA_ERGO_TLS").associateWith { System.getenv(it) ?: "" }
    inputs.properties(live)
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = live.values.any { it.isNotEmpty() }
    }
}
