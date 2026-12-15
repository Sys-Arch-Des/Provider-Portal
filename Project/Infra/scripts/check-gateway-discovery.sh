#!/usr/bin/env bash
# Evidence for M2-02 (#52): Eureka needs a login (BE-U06) and the gateway answers a 503 with Retry-After
# when no service instance is available (BE-U07).
#
# Start only discovery and the gateway, so no service is registered, then run this from Project/Infra:
#   docker compose up -d --build discovery gateway
#   scripts/check-gateway-discovery.sh
# It reads EUREKA_USERNAME, EUREKA_PASSWORD, GATEWAY_PORT and DISCOVERY_PORT from .env (or the environment).
# Exit code 0 means every check passed, so it can also run in CI later.

set -uo pipefail
cd "$(dirname "$0")/.."

if [[ -f .env ]]; then
  set -a
  # shellcheck disable=SC1091
  source .env
  set +a
fi

: "${EUREKA_USERNAME:?set EUREKA_USERNAME in .env}"
: "${EUREKA_PASSWORD:?set EUREKA_PASSWORD in .env}"
EUREKA="http://localhost:${DISCOVERY_PORT:-8761}"
GATEWAY="http://localhost:${GATEWAY_PORT:-8080}"
APP="CHECK-SCRIPT"
INSTANCE_ID="check-script:1"
INSTANCE='{"instance":{"instanceId":"check-script:1","hostName":"localhost","app":"CHECK-SCRIPT","ipAddr":"127.0.0.1","vipAddress":"check-script","status":"UP","port":{"$":8080,"@enabled":"true"},"dataCenterInfo":{"@class":"com.netflix.appinfo.InstanceInfo$DefaultDataCenterInfo","name":"MyOwn"}}}'

failures=0

# check "<what is checked>" "<expected>" "<actual>"
check() {
  if [[ "$2" == "$3" ]]; then
    printf 'PASS  %s (%s)\n' "$1" "$3"
  else
    printf 'FAIL  %s (expected %s, got %s)\n' "$1" "$2" "$3"
    failures=$((failures + 1))
  fi
}

# http_status <curl args...> prints only the HTTP status code of the response
http_status() {
  curl -s -o /dev/null -w '%{http_code}' "$@"
}

register() { # $1 = user:password, empty for none
  local login=()
  [[ -n "$1" ]] && login=(-u "$1")
  # ${login[@]+...} keeps an empty array working on macOS's bash 3.2 under set -u
  http_status ${login[@]+"${login[@]}"} -X POST -H 'Content-Type: application/json' \
    -d "$INSTANCE" "$EUREKA/eureka/apps/$APP"
}

echo "== Discovery login (BE-U06) =="
check "register without a login" 401 "$(register '')"
check "register with a wrong password" 401 "$(register "$EUREKA_USERNAME:wrong-password")"
check "dashboard without a login" 401 "$(http_status "$EUREKA/")"
check "health stays open" 200 "$(http_status "$EUREKA/actuator/health")"
check "register with the right login" 204 "$(register "$EUREKA_USERNAME:$EUREKA_PASSWORD")"
# Remove the test instance again so it never shows up as a real service.
curl -s -o /dev/null -u "$EUREKA_USERNAME:$EUREKA_PASSWORD" -X DELETE "$EUREKA/eureka/apps/$APP/$INSTANCE_ID"

echo "== Gateway when no instance is available (BE-U07) =="
headers="$(mktemp)"
body="$(curl -s -D "$headers" -o - -w '\n%{http_code}' "$GATEWAY/api/v1/bookings/ping")"
check "routed path with no instance" 503 "${body##*$'\n'}"
check "Retry-After header" 5 "$(awk -F': *' 'tolower($1)=="retry-after"{gsub(/\r/,"",$2); print $2}' "$headers")"
case "$body" in
  *'{"error":{"code":"TEMPORARILY_UNAVAILABLE"'*'"retryable":true}}'*) check "body is the contract error" ok ok ;;
  *) check "body is the contract error" ok "$body" ;;
esac
rm -f "$headers"
check "path no route matches" 404 "$(http_status "$GATEWAY/api/v1/nothing-here")"

echo
if ((failures > 0)); then
  echo "$failures check(s) failed"
  exit 1
fi
echo "All checks passed"
