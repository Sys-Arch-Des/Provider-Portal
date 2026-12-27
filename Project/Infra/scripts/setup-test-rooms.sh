#!/usr/bin/env bash
# M2-49a (#156). Sets up the joint checkout test rooms through the Rooms API. See test-rooms.md.
# Uses the Jackson jars already cached by the backend build.
set -eu
here="$(cd "$(dirname "$0")" && pwd)"
source="$here/../../Backend/services/room-service/src/test/java/com/roomscanner/pp/room/fixture/TestRoomSetup.java"
repo="${HOME}/.m2/repository/com/fasterxml/jackson/core"
databind="$repo/jackson-databind/2.21.4/jackson-databind-2.21.4.jar"
core="$repo/jackson-core/2.21.4/jackson-core-2.21.4.jar"
annotations="$repo/jackson-annotations/2.21/jackson-annotations-2.21.jar"
if [ ! -r "$databind" ] || [ ! -r "$core" ] || [ ! -r "$annotations" ]; then
  echo "SETUP    Maven has not downloaded Jackson yet. Run this in the project root, then try again:" >&2
  echo "         (cd Project/Backend && ./mvnw -B -DskipTests package)" >&2
  exit 2
fi
if ! java -version >/dev/null 2>&1; then
  echo "SETUP    Java 21 or newer is needed." >&2
  exit 2
fi
exec java --class-path "$databind:$core:$annotations" "$source" "$@"
