#!/usr/bin/env bash
# Evidence for M2-02 (#52): Eureka needs a login (BE-U06), the gateway registers with it and routes through
# discovery (BE-U05), answers a 503 with Retry-After when no service instance is available (BE-U07), and
# never lets a client choose X-Provider-Id.
#
# Start only discovery and the gateway, so no real service is registered, then run this from Project/Infra:
#   docker compose up -d --build discovery gateway
#   scripts/check-gateway-discovery.sh
# It reads EUREKA_USERNAME, EUREKA_PASSWORD, GATEWAY_PORT and DISCOVERY_PORT from .env (or the environment).
# The routing check registers a stub "booking-service" that answers with the headers it received. It runs on
# this machine (python3) and the gateway reaches it at STUB_HOST (default host.docker.internal, for Docker
# Desktop). Exit code 0 means every check passed, so it can also run in CI later.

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

STUB_HOST="${STUB_HOST:-host.docker.internal}"
STUB_APP="BOOKING-SERVICE"
STUB_INSTANCE_ID="check-script-stub:1"
stub_pid=""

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

# Always remove what the script registered or started, even when a check fails.
cleanup() {
  if [[ -n "$stub_pid" ]]; then
    kill "$stub_pid" 2>/dev/null
    wait "$stub_pid" 2>/dev/null
  fi
  curl -s -o /dev/null -u "$EUREKA_USERNAME:$EUREKA_PASSWORD" -X DELETE "$EUREKA/eureka/apps/$APP/$INSTANCE_ID"
  curl -s -o /dev/null -u "$EUREKA_USERNAME:$EUREKA_PASSWORD" -X DELETE "$EUREKA/eureka/apps/$STUB_APP/$STUB_INSTANCE_ID"
}
trap cleanup EXIT

# registry_status <APP> [<instance id>] prints the HTTP status of that app, or of one instance, in the registry.
# The per-instance lookup reads the live registry; the per-app list is served from a cache that is up to 30 s old.
registry_status() {
  http_status -u "$EUREKA_USERNAME:$EUREKA_PASSWORD" -H 'Accept: application/json' "$EUREKA/eureka/apps/$1${2:+/$2}"
}

# wait_for <seconds> <command...> runs the command every 2 s until it succeeds or the time is up
wait_for() {
  local seconds=$1
  shift
  local waited=0
  until "$@"; do
    ((waited >= seconds)) && return 1
    sleep 2
    waited=$((waited + 2))
  done
}

echo "== Discovery login (BE-U06) =="
check "register without a login" 401 "$(register '')"
check "register with a wrong password" 401 "$(register "$EUREKA_USERNAME:wrong-password")"
check "dashboard without a login" 401 "$(http_status "$EUREKA/")"
check "health stays open" 200 "$(http_status "$EUREKA/actuator/health")"
check "the two rejected clients are not in the registry" 404 "$(registry_status "$APP" "$INSTANCE_ID")"
check "register with the right login" 204 "$(register "$EUREKA_USERNAME:$EUREKA_PASSWORD")"
check "the accepted client is in the registry" 200 "$(registry_status "$APP" "$INSTANCE_ID")"
curl -s -o /dev/null -u "$EUREKA_USERNAME:$EUREKA_PASSWORD" -X DELETE "$EUREKA/eureka/apps/$APP/$INSTANCE_ID"

echo "== Gateway registers with the login (BE-U06) =="
gateway_registered() { [[ "$(registry_status GATEWAY)" == 200 ]]; }
wait_for 30 gateway_registered
check "gateway is in the registry" 200 "$(registry_status GATEWAY)"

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

echo "== Gateway routes through discovery and owns X-Provider-Id (BE-U05) =="
stub_port="$(python3 -c 'import socket; s = socket.socket(); s.bind(("", 0)); print(s.getsockname()[1])')"
python3 - "$stub_port" <<'PY' &
import json, sys
from http.server import BaseHTTPRequestHandler, HTTPServer

class Echo(BaseHTTPRequestHandler):
    def do_GET(self):
        body = json.dumps({key.lower(): value for key, value in self.headers.items()}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass

HTTPServer(("", int(sys.argv[1])), Echo).serve_forever()
PY
stub_pid=$!
stub_instance='{"instance":{"instanceId":"'"$STUB_INSTANCE_ID"'","hostName":"'"$STUB_HOST"'","app":"'"$STUB_APP"'","ipAddr":"'"$STUB_HOST"'","vipAddress":"booking-service","status":"UP","port":{"$":'"$stub_port"',"@enabled":"true"},"dataCenterInfo":{"@class":"com.netflix.appinfo.InstanceInfo$DefaultDataCenterInfo","name":"MyOwn"}}}'
check "register the stub booking-service" 204 "$(http_status -u "$EUREKA_USERNAME:$EUREKA_PASSWORD" -X POST -H 'Content-Type: application/json' -d "$stub_instance" "$EUREKA/eureka/apps/$STUB_APP")"

# The gateway learns about new instances on its next registry fetch, so wait for the first 200.
CLIENT_PROVIDER="99999999-9999-9999-9999-999999999999"
routed() { [[ "$(http_status -H "X-Provider-Id: $CLIENT_PROVIDER" "$GATEWAY/api/v1/bookings/ping")" == 200 ]]; }
wait_for 90 routed
echo_body="$(curl -s -H "X-Provider-Id: $CLIENT_PROVIDER" "$GATEWAY/api/v1/bookings/ping")"
check "request reaches the discovered service" 200 "$(http_status "$GATEWAY/api/v1/bookings/ping")"
printf 'INFO  headers the service received: %s\n' "$echo_body"
case "$echo_body" in
  *x-provider-id*) check "a client X-Provider-Id never reaches the service" absent "present: $echo_body" ;;
  *'"host"'*) check "a client X-Provider-Id never reaches the service" absent absent ;;
  *) check "a client X-Provider-Id never reaches the service" absent "no echo from the service: $echo_body" ;;
esac

echo
if ((failures > 0)); then
  echo "$failures check(s) failed"
  exit 1
fi
echo "All checks passed"
