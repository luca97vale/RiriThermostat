# ADR-0006: Build the Android app with the installed JDK 25
Status: accepted (2026-12-11)

## Context
The machine has JDK 25 (D:\Android\jdk25), Gradle 9.9.1 and Android SDK 36/37. The user asked not to install another JDK.

## Decision
Use the Gradle wrapper pinned to a Gradle version that runs on Java 25, an Android Gradle Plugin and Kotlin version compatible with it, and compile to Java bytecode target 17 without toolchain auto-provisioning.

## Consequences
If a plugin does not yet support running on Java 25, versions are bumped rather than adding a JDK.
