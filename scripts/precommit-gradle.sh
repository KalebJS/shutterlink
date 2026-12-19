#!/usr/bin/env sh
# Run Gradle from pre-commit with a compatible JDK even when the hook shell has no JAVA_HOME.
set -eu

if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/libexec/java_home ]; then
    if DETECTED_JDK="$(/usr/libexec/java_home -v 17 2>/dev/null)"; then
        export JAVA_HOME="$DETECTED_JDK"
    fi
fi

exec ./gradlew "$@"
