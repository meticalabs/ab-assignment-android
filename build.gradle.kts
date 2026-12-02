// Top-level build file where you can add configuration options common to all sub-projects/modules.
group = libs.versions.libraryGroupId.get()
version = libs.versions.libraryVersionName.get()

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kover) apply false
    alias(libs.plugins.google.services) apply false

    // Maven Central publishing goes here later, as in metica-android-sdk: the gradle-nexus publish plugin
    // (io.github.gradle-nexus.publish-plugin) with a nexusPublishing { sonatype { ... } } block. Not set up yet.
}
