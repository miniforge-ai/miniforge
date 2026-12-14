;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.agent-environment-kubernetes.http-room
  "API surface class 1 (test harness). The objects the TCP and HTTP check
   cluster tests put in an environment's namespace as an administrator, as
   a consuming application's stack would: servers on the provider's pinned
   busybox image, Services in front of them, and network policies to apply."
  (:require
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} server-scripts
  "Servers busybox nc runs per connection: `hold` answers 200 and keeps the
   connection open; `lf` answers 200 with LF line ends; `slow` answers 200
   after 3 s; `hang` and `drop` accept and never answer, and `drop-policy`
   makes the network drop every connection to `drop`; `junk`, `frag` and `blank`
   send a line that is not HTTP, a status line with no line end, or a bare
   CRLF, then keep the connection open; `cut` sends a status line with no
   line end and closes; `host` answers 204, with no reason phrase, only to
   the request line for `/q?a=1&b=*` with the Host header `host:80`."
  {"hold.sh" "printf 'HTTP/1.1 200 OK\\r\\nContent-Length: 100\\r\\n\\r\\npartial'; exec sleep 30"
   "lf.sh" "printf 'HTTP/1.0 200 OK\\n\\n'; exec sleep 30"
   "slow.sh" "sleep 3; printf 'HTTP/1.1 200 OK\\r\\n\\r\\n'; exec sleep 30"
   "hang.sh" "exec sleep 30"
   "drop.sh" "exec sleep 30"
   "junk.sh" "printf 'SSH-2.0-junk\\r\\n'; exec sleep 30"
   "frag.sh" "printf 'HTTP/1.1 200 OK'; exec sleep 30"
   "blank.sh" "printf '\\r\\n'; exec sleep 30"
   "cut.sh" "printf 'HTTP/1.1 200 OK'"
   "host.sh" (str "read -r l; read -r h; r=$(printf '\\r'); l=${l%\"$r\"}; h=${h%\"$r\"}; "
                  "if [ \"$l\" = 'GET /q?a=1&b=* HTTP/1.0' ] && [ \"$h\" = 'Host: host:80' ]; "
                  "then printf 'HTTP/1.0 204\\r\\n\\r\\n'; else printf 'HTTP/1.0 421 Misdirected\\r\\n\\r\\n'; fi")})

(def ^{:stratum 0} nc-servers
  "The names of the servers busybox nc runs."
  ["hold" "lf" "slow" "hang" "drop" "junk" "frag" "blank" "cut" "host"])

(def ^{:stratum 0} restricted
  "A container security context the namespace's restricted pod security admits."
  {:allowPrivilegeEscalation false
   :capabilities {:drop ["ALL"]}
   :runAsNonRoot true
   :runAsUser 65534
   :seccompProfile {:type "RuntimeDefault"}})

(def ^{:stratum 0} stand-in-policy
  "The rules of the room's network policy, which `room/resources` applies
   only to a namespace with a key: deny all ingress and egress but traffic
   within the namespace and DNS. The cluster tests' environment has no key,
   so they apply these rules themselves, under another name."
  (let [dns-ports [{:port 53
                    :protocol "UDP"}
                   {:port 53
                    :protocol "TCP"}]
        dns {:to [{:namespaceSelector {:matchLabels {"kubernetes.io/metadata.name" "kube-system"}}
                   :podSelector {:matchLabels {"k8s-app" "kube-dns"}}}]
             :ports dns-ports}]
    {:apiVersion "networking.k8s.io/v1"
     :kind "NetworkPolicy"
     :metadata {:name "stand-in-room-policy"}
     :spec {:podSelector {}
            :policyTypes ["Ingress" "Egress"]
            :ingress [{:from [{:podSelector {}}]}]
            :egress [{:to [{:podSelector {}}]}
                     dns]}}))

(def ^{:stratum 0} drop-policy
  "A network policy that admits no ingress to the `drop` server, so the network drops every connection to it."
  {:apiVersion "networking.k8s.io/v1"
   :kind "NetworkPolicy"
   :metadata {:name "drop-ingress"}
   :spec {:podSelector {:matchLabels {"app" "drop"}}
          :policyTypes ["Ingress"]}})

(defn ^{:stratum 0} tcp-check
  "A TCP check of port 80 of the Service `service`."
  [service]
  {:check/name (keyword service)
   :check/kind :check/tcp
   :check/timeout-seconds 10
   :check/service service
   :check/port 80})

(defn ^{:stratum 0} http-check
  "An HTTP check of `path` on port 80 of the Service `service`."
  [service path]
  {:check/name (keyword service)
   :check/kind :check/http
   :check/timeout-seconds 10
   :check/service service
   :check/port 80
   :check/path path
   :check/expect-status 200})

(defn- ^{:stratum 0} service
  "A Service named `service-name` on port 80 to `target-port` of the pods `selector` selects."
  [service-name selector target-port]
  {:apiVersion "v1"
   :kind "Service"
   :metadata {:name service-name}
   :spec {:selector selector
          :ports [{:port 80
                   :targetPort target-port}]}})

(defn- ^{:stratum 0} config-map [map-name data]
  {:apiVersion "v1"
   :kind "ConfigMap"
   :metadata {:name map-name}
   :data data})

(defn- ^{:stratum 0} mounted [volume-name path]
  {:name volume-name
   :mountPath path})

(defn- ^{:stratum 0} from-config-map [map-name]
  {:name map-name
   :configMap {:name map-name}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} server
  "A pod named `app`, labelled `app=<app>`, running `container`, restricted, with `volumes`."
  [app container volumes]
  {:apiVersion "v1"
   :kind "Pod"
   :metadata {:name app
              :labels {"app" app}}
   :spec {:containers [(merge {:name app
                               :imagePullPolicy "IfNotPresent"
                               :securityContext restricted}
                              container)]
          :volumes volumes}})

(defn- ^{:stratum 1} nc-container
  "A busybox nc server on port 8080 on `image`, running `<app>.sh` per connection."
  [image app]
  {:image image
   :command ["nc" "-lk" "-p" "8080" "-e" "sh" (str "/srv/" app ".sh")]
   :volumeMounts [(mounted "servers" "/srv")]})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} room-objects
  "Everything the room holds, on `image`: busybox httpd serving a page at /
   and a directory at /sub; the `nc-servers`; a Service for each, and
   `closed` (a port nothing listens on), `empty` (no endpoints), `checks`
   (selecting the check label), `headless` and an ExternalName `external`."
  [image]
  (let [web {:image image
             :command ["httpd" "-f" "-p" "8080" "-h" "/www"]
             :volumeMounts [(mounted "site" "/www") (mounted "pages" "/www/sub")]}
        nc-server #(server % (nc-container image %) [(from-config-map "servers")])
        external {:apiVersion "v1"
                  :kind "Service"
                  :metadata {:name "external"}
                  :spec {:type "ExternalName"
                         :externalName "web.default.svc.cluster.local"}}]
    (into [(config-map "servers" server-scripts)
           (config-map "site" {"index.html" "root"})
           (config-map "pages" {"index.html" "sub"})
           (server "web" web [(from-config-map "site") (from-config-map "pages")])
           (service "web" {"app" "web"} 8080)
           (service "closed" {"app" "web"} 9999)
           (service "empty" {"app" "nothing"} 8080)
           (service "checks" {manifests/check-label "true"} 8080)
           (assoc-in (service "headless" {"app" "web"} 8080) [:spec :clusterIP] "None")
           external]
          (mapcat (fn [app] [(nc-server app) (service app {"app" app} 8080)]) nc-servers))))

(defn ^{:stratum 2} fetcher
  "A pod named `pod-name` on `image` that fetches `url` once and ends: Succeeded when it was reached."
  [pod-name image url]
  (let [container {:image image
                   :command ["wget" "-q" "-T" "3" "-O" "/dev/null" url]}]
    (assoc-in (server pod-name container []) [:spec :restartPolicy] "Never")))
