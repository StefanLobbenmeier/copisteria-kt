plugins {
    kotlin("jvm") version "2.4.20"
    kotlin("plugin.serialization") version "2.4.20"
    id("org.jetbrains.dokka") version "2.1.0"
    id("com.vanniktech.maven.publish") version "0.36.0"
    application
}

repositories {
    mavenCentral()
}

group = "io.github.stefanlobbenmeier"
version = providers.gradleProperty("releaseVersion").getOrElse("0.2.0-alpha.2")

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    testImplementation(kotlin("test"))
}

application {
    mainClass = "io.github.stefanlobbenmeier.copisteria.MainKt"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    inputs.property("copistaModels", providers.environmentVariable("COPISTERIA_MODELS").orElse(""))
    providers.environmentVariable("COPISTERIA_WRITER_PARITY").orNull?.let {
        inputs.dir(it).withPathSensitivity(PathSensitivity.RELATIVE)
    }
}

tasks.jar {
    into("META-INF") {
        from("LICENSE", "NOTICE", "LICENSE-SCIPY", "LICENSE-NUMPY")
    }
}

mavenPublishing {
    publishToMavenCentral(
        automaticRelease = false,
        validateDeployment = com.vanniktech.maven.publish.DeploymentValidation.VALIDATED,
    )
    signAllPublications()
    pom {
        name.set("Copisteria Kotlin")
        description.set("Kotlin/JVM API for KobiMusic's Copisteria optical music recognition engine.")
        url.set("https://github.com/StefanLobbenmeier/copisteria-kt")
        licenses {
            license {
                name.set("Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0")
            }
        }
        developers {
            developer {
                id.set("StefanLobbenmeier")
                name.set("Stefan Lobbenmeier")
                url.set("https://github.com/StefanLobbenmeier")
            }
            developer {
                id.set("kobimusic")
                name.set("KobiMusic (upstream Copisteria)")
                url.set("https://github.com/kobimusic/copisteria")
            }
        }
        scm {
            url.set("https://github.com/StefanLobbenmeier/copisteria-kt")
            connection.set("scm:git:https://github.com/StefanLobbenmeier/copisteria-kt.git")
            developerConnection.set("scm:git:ssh://git@github.com/StefanLobbenmeier/copisteria-kt.git")
        }
    }
}
