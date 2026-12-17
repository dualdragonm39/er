#!/bin/sh
# Wrapper minimal. Membutuhkan gradle/wrapper/gradle-wrapper.jar
# (dibuat otomatis oleh Android Studio, atau jalankan: gradle wrapper --gradle-version 8.9)
APP_HOME=$(cd "$(dirname "$0")" && pwd -P)
JAR="$APP_HOME/gradle/wrapper/gradle-wrapper.jar"
if [ ! -f "$JAR" ]; then
  echo "gradle-wrapper.jar belum ada. Buka proyek di Android Studio dulu, atau jalankan: gradle wrapper --gradle-version 8.9" >&2
  exit 1
fi
exec java -classpath "$JAR" org.gradle.wrapper.GradleWrapperMain "$@"
