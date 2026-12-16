import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kover)

    `maven-publish`
}
group = libs.versions.libraryGroupId.get()
version = libs.versions.libraryVersionName.get()

android {
    namespace = "com.metica.abassignment"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // android.util.Log and Looper return defaults in plain JVM tests.
        unitTests.isReturnDefaultValues = true
        unitTests.all { it.maxHeapSize = "2g" }
    }
    // spec/ is a test resource folder: the golden vectors (spec/golden-vectors), generated from Unity commit 816b846
    // (head of ab-assignment-unity PR #10, kept on main by a merge-commit merge), and a byte copy of the iOS parity
    // fixture (spec/ios-parity-fixture.json) from the same commit.
    sourceSets.getByName("test").resources.srcDir(rootProject.file("spec"))
    // The scratch folder of spec/generate.sh holds a Unity project, not test data.
    sourceSets.getByName("test").resources.exclude(".generator-work/**")

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = libs.versions.libraryGroupId.get()
            artifactId = libs.versions.libraryArtifactId.get()
            version = libs.versions.libraryVersionName.get()
            configurePom(pom)
            afterEvaluate {
                from(components["release"])
            }
        }
    }
    // Maven Central: add signing and the gradle-nexus publish plugin here. Until then the library is consumed as source, through JitPack or publishToMavenLocal.
}

fun configurePom(pom: MavenPom) = with(pom) {
    name.set("AB Assignment")
    description.set(
        "Deterministic on-device assignment of devices to a Metica group or a Baseline group, driven by one " +
            "Firebase Remote Config parameter. Sends its events straight to Metica ingestion."
    )
    url.set("https://www.metica.com/")
    licenses {
        license {
            name.set("AB Assignment License")
            url.set("https://github.com/meticalabs/ab-assignment-android/blob/main/LICENSE.md")
        }
    }
    developers {
        developer {
            name.set("Metica")
            url.set("https://www.metica.com/")
        }
    }
    scm {
        connection.set("scm:git:github.com/meticalabs/ab-assignment-android.git")
        developerConnection.set("scm:git:ssh://github.com/meticalabs/ab-assignment-android.git")
        url.set("https://github.com/meticalabs/ab-assignment-android")
    }
}

dependencies {
    implementation(libs.kotlin.stdlib)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.startup.runtime)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.mockk)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
}

kover {
    reports {
        filters {
            excludes {
                classes("*BuildConfig")
            }
        }
    }
}
