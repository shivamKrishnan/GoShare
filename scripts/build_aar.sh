#!/usr/bin/env bash
set -euo pipefail

# Script to compile Go sharebridge package into an Android .aar archive using gomobile.
# Usage:
#   ./scripts/build_aar.sh                        # All Android ABIs (arm64-v8a, armeabi-v7a, x86_64, x86)
#   ./scripts/build_aar.sh android/arm64,android/arm  # ARM-only ABIs (arm64-v8a, armeabi-v7a)

GOMOBILE_TARGET="${1:-android}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [ -d "$SCRIPT_DIR/sharebridge" ]; then
    PROJECT_ROOT="$SCRIPT_DIR"
else
    PROJECT_ROOT="$(dirname "$SCRIPT_DIR")"
fi

SHAREBRIDGE_DIR="$PROJECT_ROOT/sharebridge"
OUTPUT_DIR="$PROJECT_ROOT/android/app/libs"
OUTPUT_AAR="$OUTPUT_DIR/sharebridge.aar"

echo "=========================================="
echo " Building GoShare Android Bridge (.aar)     "
echo "=========================================="

# Check for Go
if ! command -v go &>/dev/null; then
    echo "ERROR: Go is not installed or not in PATH."
    exit 1
fi

export GOPATH="${GOPATH:-$(go env GOPATH)}"
export PATH="$GOPATH/bin:$PATH"

# Auto-detect javac / JDK if not in PATH
if ! command -v javac &>/dev/null; then
    if [ -d "/opt/android-studio/jbr/bin" ]; then
        echo "Using Java from Android Studio JBR: /opt/android-studio/jbr"
        export JAVA_HOME="/opt/android-studio/jbr"
        export PATH="$JAVA_HOME/bin:$PATH"
    elif [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
        export PATH="$JAVA_HOME/bin:$PATH"
    fi
fi

if ! command -v javac &>/dev/null; then
    echo "ERROR: 'javac' could not be found. Please install a JDK or set JAVA_HOME."
    exit 1
fi

# Check for gomobile
if ! command -v gomobile &>/dev/null; then
    echo "Installing gomobile and gobind..."
    go install golang.org/x/mobile/cmd/gomobile@latest
    go install golang.org/x/mobile/cmd/gobind@latest
fi

# Ensure gomobile is initialized
echo "Checking gomobile initialization..."
gomobile init || true

# Check Android SDK
if [ -z "${ANDROID_HOME:-}" ] && [ -d "$HOME/Android/Sdk" ]; then
    export ANDROID_HOME="$HOME/Android/Sdk"
fi

if [ -z "${ANDROID_HOME:-}" ]; then
    echo "WARNING: ANDROID_HOME is not set."
else
    echo "Using Android SDK at: $ANDROID_HOME"
fi

mkdir -p "$OUTPUT_DIR"

echo "Compiling sharebridge with gomobile bind (target: $GOMOBILE_TARGET)..."
cd "$SHAREBRIDGE_DIR"

gomobile bind -target="$GOMOBILE_TARGET" -androidapi=24 -ldflags="-s -w" -trimpath -o "$OUTPUT_AAR" .

# Clean up any obsolete stub jars or legacy ftpbridge artifacts if present
rm -f "$OUTPUT_DIR/sharebridge.jar" "$OUTPUT_DIR/ftpbridge.jar" "$OUTPUT_DIR/ftpbridge.aar" "$OUTPUT_DIR/ftpbridge-sources.jar"

echo "=========================================="
echo " SUCCESS! AAR generated at:               "
echo " $OUTPUT_AAR"
echo "=========================================="
