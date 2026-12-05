#!/bin/sh
set -eu
APP_ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
export GRADLE_USER_HOME="$APP_ROOT/tools/.runtime/gradle-home"
export KONAN_DATA_DIR="$APP_ROOT/tools/.runtime/konan"
if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/libexec/java_home ]; then
    JAVA_HOME=$(/usr/libexec/java_home -v 17 2>/dev/null || /usr/libexec/java_home)
    export JAVA_HOME
fi
if [ -z "${ANDROID_HOME:-}" ] && [ -d "$HOME/Library/Android/sdk" ]; then
    ANDROID_HOME="$HOME/Library/Android/sdk"
    export ANDROID_HOME
fi
JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/}java"
if [ ! -f "$APP_ROOT/gradle/wrapper/gradle-wrapper.jar" ]; then
    echo 'Run the approved tools/dev.py bootstrap command first.' >&2
    exit 1
fi
exec "$JAVA_BIN" -Dorg.gradle.appname=gradlew -classpath "$APP_ROOT/gradle/wrapper/gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain "$@"
