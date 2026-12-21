# Runs where Tilt runs, once the frontend is ready: reads order 1 through
# the frontend and the API by Service name.
set -eu
url='http://frontend:8080/api/orders?id=eq.1'
if command -v curl >/dev/null 2>&1; then
  fetch() { curl -fsS --max-time "$1" "$url"; }
elif command -v timeout >/dev/null 2>&1 && command -v wget >/dev/null 2>&1; then
  fetch() { timeout "$1" wget -q -O - "$url"; }
else
  echo 'fixture-shop smoke: curl or both timeout and wget are required' >&2
  exit 1
fi

# Pod readiness can precede the Service route becoming usable.
budget=10
deadline=$(( $(date +%s) + budget ))
remaining_seconds() { echo "$(( deadline - $(date +%s) ))"; }
while :; do
  remaining=$(remaining_seconds)
  if [ "$remaining" -le 0 ]; then
    echo "fixture-shop smoke: frontend request did not succeed within ${budget}s" >&2
    exit 1
  fi
  if body="$(fetch "$remaining")"; then
    [ "$(remaining_seconds)" -gt 0 ] && break
  elif [ "$(remaining_seconds)" -gt 0 ]; then
    sleep 1
  fi
done

case "$body" in
  *'"Avery Example"'*) echo 'fixture-shop smoke: ok' ;;
  *) echo "fixture-shop smoke: unexpected answer: $body" >&2; exit 1 ;;
esac
