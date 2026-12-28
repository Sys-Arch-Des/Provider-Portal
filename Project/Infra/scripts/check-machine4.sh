#!/usr/bin/env bash
# M2-48a. Use the Kafka client already cached by the backend build.
set -eu
cd "$(dirname "$0")"
repo="${HOME}/.m2/repository"
kafka="$repo/org/apache/kafka/kafka-clients/3.9.2/kafka-clients-3.9.2.jar"
slf="$repo/org/slf4j/slf4j-api/2.0.18/slf4j-api-2.0.18.jar"
jackson="$repo/com/fasterxml/jackson/core/jackson-core/2.21.4/jackson-core-2.21.4.jar"
if [ ! -r "$jackson" ] || [ ! -r "$kafka" ] || [ ! -r "$slf" ]; then
  echo "SETUP    Maven has not downloaded the Kafka client yet. Run this in the project root, then try again:" >&2
  echo "         (cd Project/Backend && ./mvnw -B -DskipTests package)" >&2
  exit 2
fi
if ! java -version >/dev/null 2>&1; then
  echo "SETUP    Java 21 or newer is needed." >&2
  exit 2
fi
exec java -Djava.net.preferIPv4Stack=true --class-path "$kafka:$slf:$jackson" Machine4Check.java "$@"
