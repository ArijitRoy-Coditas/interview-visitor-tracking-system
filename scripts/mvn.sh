#!/usr/bin/env bash
# Runs Maven inside Docker (no local JDK/Maven needed). Usage: scripts/mvn.sh <maven args>
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$HOME/.m2"
exec docker run --rm --network host --user "$(id -u):$(id -g)" \
  -e MAVEN_CONFIG=/var/maven/.m2 -e HOME=/var/maven \
  -v "$HOME/.m2":/var/maven/.m2 -v "$ROOT/backend":/app -w /app \
  maven:3.9-eclipse-temurin-21 mvn -Duser.home=/var/maven "$@"
