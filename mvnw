#!/bin/sh
set -eu

MAVEN_VERSION="3.9.16"
MAVEN_SHA512="831a8591fe20c8243b1dbe7d71e3244f31d1665b0804b2e825e38cbbe5ce0cafb8338851f90780735568773e0a6cd07bbec107cda0b896b008b861075358b6f6"
BASE_DIR="${MAVEN_USER_HOME:-$HOME/.m2}/wrapper/dists/apache-maven-${MAVEN_VERSION}"
MAVEN_HOME="$BASE_DIR/apache-maven-${MAVEN_VERSION}"
ARCHIVE="$BASE_DIR/apache-maven-${MAVEN_VERSION}-bin.tar.gz"
URL="https://dlcdn.apache.org/maven/maven-3/${MAVEN_VERSION}/binaries/apache-maven-${MAVEN_VERSION}-bin.tar.gz"

if [ ! -x "$MAVEN_HOME/bin/mvn" ]; then
  mkdir -p "$BASE_DIR"
  if [ ! -f "$ARCHIVE" ]; then
    echo "Downloading Apache Maven ${MAVEN_VERSION}..." >&2
    if command -v curl >/dev/null 2>&1; then
      curl -fsSL "$URL" -o "$ARCHIVE"
    elif command -v wget >/dev/null 2>&1; then
      wget -q "$URL" -O "$ARCHIVE"
    else
      echo "Neither curl nor wget is available. Install Maven ${MAVEN_VERSION} manually." >&2
      exit 1
    fi
  fi

  if command -v sha512sum >/dev/null 2>&1; then
    ACTUAL_SHA512=$(sha512sum "$ARCHIVE" | awk '{print $1}')
  elif command -v shasum >/dev/null 2>&1; then
    ACTUAL_SHA512=$(shasum -a 512 "$ARCHIVE" | awk '{print $1}')
  else
    echo "A SHA-512 utility is required to verify Maven." >&2
    exit 1
  fi

  if [ "$ACTUAL_SHA512" != "$MAVEN_SHA512" ]; then
    echo "Maven archive checksum mismatch." >&2
    rm -f "$ARCHIVE"
    exit 1
  fi

  tar -xzf "$ARCHIVE" -C "$BASE_DIR"
fi

exec "$MAVEN_HOME/bin/mvn" "$@"
