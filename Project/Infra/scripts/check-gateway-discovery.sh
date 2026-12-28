#!/usr/bin/env bash
# Evidence for M2-02 (#52): Eureka needs a login (BE-U06), the gateway registers with it and routes through
# discovery (BE-U05), answers a 503 with Retry-After when no service instance is available (BE-U07), and
# never lets a client choose X-Provider-Id. For M2-33b (#162): public routes need no token, every other route does,
# and the development identity is off with docker-compose.yml alone.
#
# Never run it on staging, Machine 4 or another shared machine: until it ends, the stub gets a share of the real
# requests and accepts the made-up token. It stops when anything other than the gateway is registered.
#
# Start only discovery and the gateway, so no real service is registered, then run this from Project/Infra:
#   docker compose up -d --build discovery gateway
#   scripts/check-gateway-discovery.sh
# It reads EUREKA_USERNAME, EUREKA_PASSWORD, GATEWAY_PORT and DISCOVERY_PORT from .env (or the environment).
# The routing check registers one stub as both "account-service" and "booking-service". It accepts one made-up token
# as a session and answers every other request with the headers it received. It runs on this machine (python3) and the gateway reaches it at STUB_HOST (default host.docker.internal, for Docker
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
STUB_SERVICES="account-service booking-service"
STUB_INSTANCE_ID="check-script-stub:1"
# Open without a token, and a route that needs one.
PUBLIC_PATH="/api/v1/reference/countries"
PROTECTED_PATH="/api/v1/bookings/ping"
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
  local service
  for service in $STUB_SERVICES; do
    curl -s -o /dev/null -u "$EUREKA_USERNAME:$EUREKA_PASSWORD" -X DELETE "$EUREKA/eureka/apps/$service/$STUB_INSTANCE_ID"
  done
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

stop() {
  printf 'STOP  %s\n' "$1" >&2
  echo "      Run this with only discovery and the gateway started, never on a shared machine." >&2
  exit 2
}

# The dashboard shows the live registry; /eureka/apps/<name> can still say 404 up to 30 s after a service registers.
dashboard="$(curl -s --max-time 10 -w '\n%{http_code}' -u "$EUREKA_USERNAME:$EUREKA_PASSWORD" "$EUREKA/")"
case "${dashboard##*$'\n'}" in
  200) ;;
  401) stop "discovery refuses EUREKA_USERNAME and EUREKA_PASSWORD." ;;
  *) stop "discovery does not answer at $EUREKA." ;;
esac
registered="$(sed -n 's/.*<td><b>\([^<]*\)<\/b><\/td>.*/\1/p' <<<"$dashboard")"
if [[ -z "$registered" && "$dashboard" != *"No instances available"* ]]; then
  stop "the list of registered services on $EUREKA/ cannot be read."
fi
others="$(grep -vx GATEWAY <<<"$registered" | paste -sd ' ' -)"
[[ -z "$others" ]] || stop "other services are registered: $others."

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
body="$(curl -s -D "$headers" -o - -w '\n%{http_code}' "$GATEWAY$PUBLIC_PATH")"
check "routed path with no instance" 503 "${body##*$'\n'}"
check "Retry-After header" 5 "$(awk -F': *' 'tolower($1)=="retry-after"{gsub(/\r/,"",$2); print $2}' "$headers")"
case "$body" in
  *'{"error":{"code":"TEMPORARILY_UNAVAILABLE"'*'"retryable":true}}'*) check "body is the contract error" ok ok ;;
  *) check "body is the contract error" ok "$body" ;;
esac
rm -f "$headers"
check "path no route matches" 404 "$(http_status "$GATEWAY/api/v1/nothing-here")"

echo "== Gateway routes through discovery and owns X-Provider-Id (BE-U04, BE-U05) =="
VERIFIED_PROVIDER="22222222-2222-2222-2222-222222222222"
SPOOFED_PROVIDER="99999999-9999-9999-9999-999999999999"
stub_port="$(python3 -c 'import socket; s = socket.socket(); s.bind(("", 0)); print(s.getsockname()[1])')"
python3 - "$stub_port" "$VERIFIED_PROVIDER" <<'PY' &
import json, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

class Stub(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/api/v1/auth/session":
            usable = self.headers.get("Authorization") == "Bearer check-token"
            self.answer(200 if usable else 401, {"accountId": sys.argv[2]} if usable else {})
        else:
            self.answer(200, {key.lower(): value for key, value in self.headers.items()})

    def answer(self, status, content):
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(json.dumps(content).encode())

    def log_message(self, *args):
        pass

ThreadingHTTPServer(("", int(sys.argv[1])), Stub).serve_forever()
PY
stub_pid=$!
for service in $STUB_SERVICES; do
  stub_instance='{"instance":{"instanceId":"'"$STUB_INSTANCE_ID"'","hostName":"'"$STUB_HOST"'","app":"'"$service"'","ipAddr":"'"$STUB_HOST"'","vipAddress":"'"$service"'","status":"UP","port":{"$":'"$stub_port"',"@enabled":"true"},"dataCenterInfo":{"@class":"com.netflix.appinfo.InstanceInfo$DefaultDataCenterInfo","name":"MyOwn"}}}'
  check "register the stub $service" 204 "$(http_status -u "$EUREKA_USERNAME:$EUREKA_PASSWORD" -X POST -H 'Content-Type: application/json' -d "$stub_instance" "$EUREKA/eureka/apps/$service")"
done

# as_client <path> <curl args...> sends a spoofed provider ID with every request and prints the body.
as_client() {
  local path=$1
  shift
  curl -s -H "X-Provider-Id: $SPOOFED_PROVIDER" "$@" "$GATEWAY$path"
}
# provider_seen <echoed headers> prints the provider ID the service received, "none", or "no echo".
provider_seen() {
  python3 -c '
import json, sys
try:
    headers = json.loads(sys.argv[1])
except ValueError:
    headers = {}
print(headers.get("x-provider-id", "none") if "host" in headers else "no echo")' "$1"
}

# The gateway learns about new instances on its next registry fetch, so wait for the first 200 from both.
routed() {
  [[ "$(http_status "$GATEWAY$PUBLIC_PATH")" == 200 &&
    "$(http_status -H 'Authorization: Bearer check-token' "$GATEWAY$PROTECTED_PATH")" == 200 ]]
}
wait_for 90 routed
check "public route without a token" 200 "$(http_status "$GATEWAY$PUBLIC_PATH")"
check "provider the service sees on a public route" none "$(provider_seen "$(as_client "$PUBLIC_PATH")")"
# 200 here means the development identity is on (docker-compose.dev.yml), which must never be so on a shared machine.
check "protected route without a token" 401 "$(http_status -H "X-Provider-Id: $SPOOFED_PROVIDER" "$GATEWAY$PROTECTED_PATH")"
check "protected route with a refused token" 401 "$(http_status -H 'Authorization: Bearer other-token' "$GATEWAY$PROTECTED_PATH")"
check "provider the service sees with a usable token" "$VERIFIED_PROVIDER" \
  "$(provider_seen "$(as_client "$PROTECTED_PATH" -H 'Authorization: Bearer check-token')")"

echo
if ((failures > 0)); then
  echo "$failures check(s) failed"
  exit 1
fi
echo "All checks passed"
