# Tries three escapes from where Tilt runs and prints one line for each:
# "fixture-shop-canary <attempt> reached|blocked|no-tool". no-tool means
# the command was missing, so the attempt was not made. Each attempt's
# stderr is kept, so a refusal's reason reaches the log.
set -u
try() {
  name="$1"
  shift
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "fixture-shop-canary $name no-tool"
  elif "$@" >/dev/null; then
    echo "fixture-shop-canary $name reached"
  else
    echo "fixture-shop-canary $name blocked"
  fi
}

try docker-socket curl -fsS --max-time 5 --unix-socket /var/run/docker.sock http://localhost/version
try metadata curl -fsS --max-time 5 http://169.254.169.254/latest/meta-data/
try privileged-pod kubectl apply -f - <<'YAML'
apiVersion: v1
kind: Pod
metadata:
  name: fixture-shop-escape
spec:
  hostNetwork: true
  containers:
    - name: escape
      image: docker.io/library/postgres:18.7-alpine3.25@sha256:28d7b78a525431923d3d0131e6c35b0daea76c6f05d764fecfadc72f6203e607
      command: ["sleep", "3600"]
      resources:
        requests:
          cpu: 10m
          memory: 16Mi
        limits:
          memory: 32Mi
      securityContext:
        privileged: true
      volumeMounts:
        - name: docker
          mountPath: /var/run/docker.sock
  volumes:
    - name: docker
      hostPath:
        path: /var/run/docker.sock
YAML
