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
(ns ai.miniforge.agent-environment-kubernetes.http-checks-test
  "HTTP readiness checks through the provider, on a kind target only. The
   fixture installs the access, provisions one environment as the
   provider's account by impersonation, and, as an administrator, puts the
   `http-room` servers and Services in its namespace. Each check runs in a
   check pod of its own."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster-target :as cluster-target]
   [ai.miniforge.agent-environment-kubernetes.http-room :as room]
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} kind-cluster (cluster-target/kind-target))

(def ^{:stratum 0 :dynamic true} *room*
  "What the fixture made: `:provider`, `:target`, `:image` and `:as-admin`, a runner of args and stdin."
  nil)

(defn- ^{:stratum 0} admitted? [result] (= 0 (:kubectl/exit result)))

(defn- ^{:stratum 0} polled
  "`(poll)` until `done?` holds, at most `tries` a second apart."
  [tries done? poll]
  (loop [n tries]
    (let [r (poll)]
      (if (or (done? r) (zero? n)) r (do (Thread/sleep 1000) (recur (dec n)))))))

(defn- ^{:stratum 0} parsed [result] (json/parse-string (str (:kubectl/out result)) true))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} admin (partial cluster-target/pinned-run kubernetes/kubectl-run kind-cluster))

(defn- ^{:stratum 1} checked
  "Run `check` through the provider with `timeout-ms`: its answer and the milliseconds it took."
  [check timeout-ms]
  (let [{:keys [provider target]} *room*
        start (System/nanoTime)
        answer (protocol/run-check! provider target check timeout-ms)]
    [answer (quot (- (System/nanoTime) start) 1000000)]))

(defn- ^{:stratum 1} answer
  "The answer to an HTTP check of `path` on the Service `service`, with a 10 s timeout."
  [service path]
  (let [{:keys [provider target]} *room*]
    (protocol/run-check! provider target (room/http-check service path) 10000)))

(defn- ^{:stratum 1} room-read
  "kubectl's parsed JSON for `args` in the room's namespace, read as an administrator."
  [& args]
  (let [{:keys [as-admin target]} *room*]
    (parsed (as-admin (into ["-n" (:target/namespace target) "-o" "json"] args) nil))))

(defn- ^{:stratum 1} check-pods
  "The names of the check pods now in the room."
  []
  (let [{:keys [as-admin target]} *room*
        args ["get" "pods" "-n" (:target/namespace target) "-l" (str manifests/check-label "=true") "-o" "json"]]
    (mapv #(get-in % [:metadata :name]) (:items (parsed (as-admin args nil))))))

(defn- ^{:stratum 1} in-room!
  "Apply `objects` in the room's namespace as an administrator."
  [objects]
  (let [{:keys [as-admin target]} *room*
        items {:apiVersion "v1"
               :kind "List"
               :items objects}]
    (as-admin ["apply" "-n" (:target/namespace target) "-f" "-"] (json/generate-string items))))

(defn- ^{:stratum 1} reached-from?
  "True when a pod in the namespace `outside` fetches the room's web Service by name."
  [outside]
  (let [{:keys [as-admin target image]} *room*
        pod-name (str "outside-" (subs (str (random-uuid)) 0 8))
        url (str "http://web." (:target/namespace target) ".svc.cluster.local/")
        phase #(get-in (parsed (as-admin ["get" "pod" pod-name "-n" outside "-o" "json"] nil)) [:status :phase])]
    (as-admin ["create" "-n" outside "-f" "-"] (json/generate-string (room/fetcher pod-name image url)))
    (let [ended (polled 60 #{"Succeeded" "Failed"} phase)]
      (as-admin ["delete" "pod" pod-name "-n" outside "--wait=false"] nil)
      (= "Succeeded" ended))))

;------------------------------------------------------------------------------ Layer 2

(defn- ^{:stratum 2} with-room
  "Around `f`: install the access, provision a shared-kernel environment as
   the provider, put the room's servers and Services in it and wait until
   a check reaches the web server. Then release it."
  [f]
  (if-not kind-cluster
    (f)
    (let [settings (:cluster/settings kind-cluster)
          image (:kubernetes/image settings)
          as-admin #(admin settings %1 %2)
          provider (kubernetes/create-provider settings (partial cluster-target/as-provider admin))
          target {:target/namespace (str "mf-env-http-" (subs (str (random-uuid)) 0 8))
                  :target/generation 1}
          request {:environment/isolation :isolation/shared-kernel
                   :environment/tenant-id (random-uuid)
                   :environment/run-id (random-uuid)
                   :environment/task-id (random-uuid)
                   :environment/limits {:limits/cpu-millicores 100
                                        :limits/memory-mib 64
                                        :limits/ephemeral-storage-mib 64}}
          installed (kubernetes/install-access! settings admin)
          leased (assoc target :target/uid (:provision/uid (protocol/provision! provider target request)))]
      (is (= :outcome/applied (:step/outcome (peek (:install/steps installed)))))
      (try
        (binding [*room* {:provider provider
                          :target leased
                          :image image
                          :as-admin as-admin}]
          (is (admitted? (in-room! (room/room-objects image))))
          (is (admitted? (as-admin (into ["wait" "-n" (:target/namespace leased) "--for=condition=Ready" "--timeout=180s"
                                          "pod/web"]
                                         (map #(str "pod/" %) room/nc-servers))
                                   nil)))
          (is (= 200 (:result/status (polled 30 #(= 200 (:result/status %)) #(answer "web" "/")))))
          (f))
        (finally
          (is (= [:outcome/applied] (mapv :step/outcome (:deprovision/steps (protocol/deprovision! provider leased))))))))))

(deftest ^{:stratum 2} test-an-http-check-reads-the-status-the-service-answers
  (when kind-cluster
    (testing "given httpd → the status of each path, a redirect not followed, a query passed as it is"
      (is (= [200 404 302 200] (mapv #(:result/status (answer "web" %)) ["/" "/missing" "/sub" "/index.html?a=1&b=*"]))))
    (testing "given a server that answers 204 only to the Host header naming the Service and port → 204"
      (is (= 204 (:result/status (answer "host" "/")))))
    (testing "given a server that answers 200 and holds the connection 30 s → 200, well inside the 20 s timeout"
      (let [[held ms] (checked (room/http-check "hold" "/") 20000)]
        (is (= 200 (:result/status held)))
        (is (< ms 10000) (str ms " ms"))))
    (testing "given each check ended → no check pod left"
      (is (= [] (check-pods))))))

(deftest ^{:stratum 2} test-an-http-check-tells-silence-from-refusal
  (when kind-cluster
    (testing "given a Service with no endpoints, a port nothing listens on, or no Service → not connected"
      (is (= [false false false] (mapv #(:result/connected? (answer % "/")) ["empty" "closed" "absent"]))))
    (testing "given a server that answers a line that is not HTTP and holds the connection → not connected, at once"
      (let [[junk ms] (checked (room/http-check "junk" "/") 20000)]
        (is (false? (:result/connected? junk)))
        (is (< ms 10000) (str ms " ms"))))
    (testing "given a bare CRLF, then the connection held → not connected, at once"
      (let [[blank ms] (checked (room/http-check "blank" "/") 20000)]
        (is (false? (:result/connected? blank)))
        (is (< ms 10000) (str ms " ms"))))
    (testing "given a status line with no line end, then the connection held → timed out, at the timeout"
      (let [[fragment ms] (checked (room/http-check "frag" "/") 3000)]
        (is (true? (:result/timed-out? fragment)))
        (is (<= 3000 ms 15000) (str ms " ms"))))
    (testing "given a server that accepts and never answers → timed out, at the timeout"
      (let [[silent ms] (checked (room/http-check "hang" "/") 3000)]
        (is (true? (:result/timed-out? silent)))
        (is (<= 3000 ms 15000) (str ms " ms"))))
    (testing "given a headless or ExternalName Service → check-unsupported, and no pod made"
      (is (= [:anomalies.agent-environment-kubernetes/check-unsupported :anomalies.agent-environment-kubernetes/check-unsupported]
             (mapv #(anomaly/subtype (answer % "/")) ["headless" "external"])))
      (is (= [] (check-pods))))))

(deftest ^{:stratum 2} test-a-check-pod-is-never-a-ready-endpoint
  (when kind-cluster
    (let [running (future (checked (room/http-check "hang" "/") 8000))
          slices #(mapcat :endpoints (:items (room-read "get" "endpointslices" "-l" "kubernetes.io/service-name=checks")))
          listed (polled 30 seq slices)]
      (testing "given a Service selecting the check label and a check running → the check pod listed, never ready"
        (is (seq listed))
        (is (every? #(false? (get-in % [:conditions :ready])) listed)))
      (is (true? (:result/timed-out? (first @running)))))))

(deftest ^{:stratum 2} test-a-full-quota-refuses-the-check-pod
  (when kind-cluster
    (let [pods (str (count (:items (room-read "get" "pods"))))
          quota {:apiVersion "v1"
                 :kind "ResourceQuota"
                 :metadata {:name "full"}
                 :spec {:hard {:pods pods}}}
          counted #(get-in (room-read "get" "resourcequota" "full") [:status :used :pods])]
      (try
        (is (admitted? (in-room! [quota])))
        (is (= pods (polled 30 #(= pods %) counted)))
        (testing "given the namespace's pod quota used up → check-pod-refused, naming the quota"
          (let [refused (answer "web" "/")]
            (is (= :anomalies.agent-environment-kubernetes/check-pod-refused (anomaly/subtype refused)))
            (is (str/includes? (str (get-in refused [:anomaly/data :kubectl/err])) "exceeded quota: full"))))
        (finally
          ((:as-admin *room*) ["delete" "resourcequota" "full" "-n" (get-in *room* [:target :target/namespace])] nil))))
    (testing "given the quota removed → answered again"
      (is (= 200 (:result/status (answer "web" "/")))))))

(deftest ^{:stratum 2} test-a-cancel-deletes-a-running-check-pod
  (when kind-cluster
    (let [{:keys [provider target]} *room*
          running (future (checked (room/http-check "hang" "/") 30000))]
      (is (seq (polled 30 seq check-pods)))
      (testing "given a check pod running → both cancel steps applied, and the check pod gone"
        (is (= [:outcome/applied :outcome/applied] (mapv :step/outcome (:cancel/steps (protocol/cancel! provider target)))))
        (is (= [] (check-pods))))
      (testing "given its pod deleted → the check ends early, with an anomaly"
        (let [[ended ms] @running]
          (is (anomaly/anomaly? ended) (pr-str ended))
          (is (< ms 30000) (str ms " ms")))))))

(deftest ^{:stratum 2} test-checks-pass-under-a-stand-in-room-policy
  (when kind-cluster
    (let [{:keys [as-admin target]} *room*
          outside (str "mf-http-outside-" (subs (str (random-uuid)) 0 8))]
      (is (admitted? (as-admin ["create" "namespace" outside] nil)))
      (try
        (testing "given no policy → the room's web Service reached from another namespace"
          (is (true? (reached-from? outside))))
        (is (admitted? (in-room! [room/stand-in-policy])))
        (testing "given the stand-in policy → not reached from another namespace, the negative control"
          (is (false? (polled 10 false? #(reached-from? outside)))))
        (testing "given the stand-in policy → each check from the room's own check pods still answered"
          (is (= [200 204] [(:result/status (answer "web" "/")) (:result/status (answer "host" "/"))])))
        (finally
          (as-admin ["delete" "networkpolicy" "stand-in-room-policy" "-n" (:target/namespace target) "--ignore-not-found=true"] nil)
          (as-admin ["delete" "namespace" outside "--wait=false"] nil))))))

(use-fixtures :once with-room)
