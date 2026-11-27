// Kotlin est compilé par le plugin Android lui-même (« built-in Kotlin », AGP 9) : plus de plugin
// « org.jetbrains.kotlin.android ». Sans la ligne ci-dessous, AGP 9.5 prendrait Kotlin 2.2.10 ; elle fixe la version.
buildscript {
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
}
