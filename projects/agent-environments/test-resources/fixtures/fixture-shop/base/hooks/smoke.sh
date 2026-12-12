# Runs where Tilt runs, once the frontend is ready: reads order 1 through
# the frontend and the API by Service name.
set -eu
url='http://frontend:8080/api/orders?id=eq.1'
fetch() {
  if command -v curl >/dev/null 2>&1; then
    curl -fsS --max-time "$1" "$url"
  else
    wget -q -T "$1" -O - "$url"
  fi
}

# Pod readiness can precede the Service route becoming usable.
deadline=$(( $(date +%s) + 10 ))
while :; do
  remaining=$(( deadline - $(date +%s) ))
  if [ "$remaining" -le 0 ]; then
    echo 'fixture-shop smoke: frontend request did not succeed within 10s' >&2
    exit 1
  fi
  if body="$(fetch "$remaining")"; then
    break
  fi
  sleep 1
done

case "$body" in
  *'"Avery Example"'*) echo 'fixture-shop smoke: ok' ;;
  *) echo "fixture-shop smoke: unexpected answer: $body" >&2; exit 1 ;;
esac
