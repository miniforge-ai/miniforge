# Runs where Tilt runs, once the frontend is ready: reads order 1 through
# the frontend and the API by Service name.
set -eu
url='http://frontend:8080/api/orders?id=eq.1'
if command -v curl >/dev/null 2>&1; then
  body="$(curl -fsS --max-time 10 "$url")"
else
  body="$(wget -q -T 10 -O - "$url")"
fi
case "$body" in
  *'"Avery Example"'*) echo 'fixture-shop smoke: ok' ;;
  *) echo "fixture-shop smoke: unexpected answer: $body" >&2; exit 1 ;;
esac
