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
  "TCP and HTTP readiness checks through the provider, on a kind target only. The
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

(def ^{:stratum 0} check-timeout-ms
  "A check's timeout where it should answer: long enough that a Service that answers is not read as timed out on a
   loaded kind node."
  10000)

(def ^{:stratum 0} drop-timeout-ms
  "The drop case's check timeout: short, so the case is quick, and long enough to be most of the time the check
   takes."
  6000)

(def ^{:stratum 0} drop-latest-ms
  "The longest the drop case's check may take: its timeout and the check pod's create, start and delete on kind.
   It is below the pod's deadline, the timeout and the 15 s start allowance, so a watchdog that never fires fails."
  18000)

(def ^{:stratum 0} policy-attempts
  "How many times the drop case runs its check until the network policy takes effect, which takes seconds on kind."
  10)

(def ^{:stratum 0} check-pod-polls
  "How many one-second reads to wait for a check pod: its create and start on kind take a few seconds."
  30)

(defn- ^{:stratum 0} admitted? [result] (= 0 (:kubectl/exit result)))

(defn- ^{:stratum 0} polled
  "`(poll)` until `done?` holds, at most `tries` a second apart."
  [tries done? poll]
  (loop [n tries]
    (let [r (poll)]
      (if (or (done? r) (zero? n)) r (do (Thread/sleep 1000) (recur (dec n)))))))

(defn- ^{:stratum 0} sampled
  "Each `(sample)`, with a second's pause after each, until `(done?)` holds."
  [done? sample]
  (loop [samples []]
    (if (done?) samples (let [taken (sample)] (Thread/sleep 1000) (recur (conj samples taken))))))

(defn- ^{:stratum 0} parsed [result] (json/parse-string (str (:kubectl/out result)) true))

(defn- ^{:stratum 0} running?
  "True while a container of `pod`, as the API returns it, is running."
  [pod]
  (boolean (some (comp :running :state) (get-in pod [:status :containerStatuses]))))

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
  "The answer to an HTTP check of `path` on the Service `service`, with `check-timeout-ms`."
  [service path]
  (let [{:keys [provider target]} *room*]
    (protocol/run-check! provider target (room/http-check service path) check-timeout-ms)))

(defn- ^{:stratum 1} connected
  "Whether a TCP check of port 80 on the Service `service`, with `check-timeout-ms`, connected."
  [service]
  (let [{:keys [provider target]} *room*]
    (:result/connected? (protocol/run-check! provider target (room/tcp-check service) check-timeout-ms))))

(defn- ^{:stratum 1} room-read
  "kubectl's parsed JSON for `args` in the room's namespace, read as an administrator."
  [& args]
  (let [{:keys [as-admin target]} *room*]
    (parsed (as-admin (into ["-n" (:target/namespace target) "-o" "json"] args) nil))))

(defn- ^{:stratum 1} check-pods
  "The names of the check pods now in the room, or of those for which `keep?` holds."
  ([] (check-pods any?))
  ([keep?]
   (let [{:keys [as-admin target]} *room*
         args ["get" "pods" "-n" (:target/namespace target) "-l" (str manifests/check-label "=true") "-o" "json"]]
     (into [] (comp (filter keep?) (map #(get-in % [:metadata :name]))) (:items (parsed (as-admin args nil)))))))

(defn- ^{:stratum 1} in-room!
  "Apply `objects` in the room's namespace as an administrator."
  [objects]
  (let [{:keys [as-admin target]} *room*
        items {:apiVersion "v1"
               :kind "List"
               :items objects}]
    (as-admin ["apply" "-n" (:target/namespace target) "-f" "-"] (json/generate-string items))))

(defn- ^{:stratum 1} fetched
  "How a pod in the namespace `outside` ended fetching the room's web Service by name: \"Succeeded\" or
   \"Failed\"; nil when it was not created or had not ended within 60 s."
  [outside]
  (let [{:keys [as-admin target image]} *room*
        pod-name (str "outside-" (subs (str (random-uuid)) 0 8))
        url (str "http://web." (:target/namespace target) ".svc.cluster.local/")
        phase #(get-in (parsed (as-admin ["get" "pod" pod-name "-n" outside "-o" "json"] nil)) [:status :phase])]
    (when (admitted? (as-admin ["create" "-n" outside "-f" "-"] (json/generate-string (room/fetcher pod-name image url))))
      (let [ended (polled 60 #{"Succeeded" "Failed"} phase)]
        (as-admin ["delete" "pod" pod-name "-n" outside "--wait=false"] nil)
        (#{"Succeeded" "Failed"} ended)))))

(defn- ^{:stratum 1} started-check-endpoints
  "The `checks` Service's endpoints whose target is a check pod now in the room with its container ready, which,
   with no readiness probe on a check pod, means running."
  []
  (let [{:keys [as-admin target]} *room*
        listed #(:items (parsed (as-admin ["get" %1 "-n" (:target/namespace target) "-l" %2 "-o" "json"] nil)))
        pods (into {} (map (juxt (comp :name :metadata) identity)) (listed "pods" (str manifests/check-label "=true")))
        ready? #(some (comp true? :ready) (get-in (get pods (get-in % [:targetRef :name])) [:status :containerStatuses]))]
    (filterv ready? (mapcat :endpoints (listed "endpointslices" "kubernetes.io/service-name=checks")))))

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
    (testing "given httpd → the status of each path, a redirect not followed, a query accepted"
      (is (= [200 404 302 200] (mapv #(:result/status (answer "web" %)) ["/" "/missing" "/sub" "/index.html?a=1&b=*"]))))
    (testing "given a server that answers 204 only to the path and query as given and the Host naming the Service → 204"
      (is (= 204 (:result/status (answer "host" "/q?a=1&b=*")))))
    (testing "given a status line ended by LF alone, or sent after 3 s of a 10 s timeout → 200"
      (is (= [200 200] (mapv #(:result/status (answer % "/")) ["lf" "slow"]))))
    (testing "given a server that answers 200 and holds the connection 30 s → 200, well inside the 20 s timeout"
      (let [[held ms] (checked (room/http-check "hold" "/") 20000)]
        (is (= 200 (:result/status held)))
        (is (< ms 15000) (str ms " ms"))))
    (testing "given each check ended → no check pod left"
      (is (= [] (check-pods))))))

(deftest ^{:stratum 2} test-an-http-check-tells-silence-from-refusal
  (when kind-cluster
    (testing "given a Service with no endpoints, a port nothing listens on, or no Service → not connected"
      (is (= [false false false] (mapv #(:result/connected? (answer % "/")) ["empty" "closed" "absent"]))))
    (testing "given a line that is not HTTP, a bare CRLF, each with the connection held, or a status line with no
              line end and a close → not connected, well inside the 20 s timeout"
      (doseq [server ["junk" "blank" "cut"]]
        (let [[unanswered ms] (checked (room/http-check server "/") 20000)]
          (is (false? (:result/connected? unanswered)) server)
          (is (< ms 15000) (str server " " ms " ms")))))
    (testing "given a status line with no line end, then the connection held → timed out, at the timeout"
      (let [[fragment ms] (checked (room/http-check "frag" "/") 3000)]
        (is (true? (:result/timed-out? fragment)))
        (is (<= 3000 ms 15000) (str ms " ms"))))
    (testing "given a server that accepts and never answers → timed out, at the timeout"
      (let [[silent ms] (checked (room/http-check "hang" "/") 3000)]
        (is (true? (:result/timed-out? silent)))
        (is (<= 3000 ms 15000) (str ms " ms"))))
    (testing "given a headless or ExternalName Service → check-unsupported, and no check pod left"
      (is (= [:anomalies.agent-environment-kubernetes/check-unsupported :anomalies.agent-environment-kubernetes/check-unsupported]
             (mapv #(anomaly/subtype (answer % "/")) ["headless" "external"])))
      (is (= [] (check-pods))))))

(deftest ^{:stratum 2} test-a-tcp-check-connects-from-a-check-pod
  (when kind-cluster
    (testing "given httpd, or a server that accepts and never answers → connected"
      (is (= [true true] (mapv connected ["web" "hang"]))))
    (testing "given a port nothing listens on, a Service with no endpoints, or no Service → not connected"
      (is (= [false false false] (mapv connected ["closed" "empty" "absent"]))))
    (testing "given the drop server with no policy → connected, the control"
      (is (true? (connected "drop"))))
    (try
      (is (admitted? (in-room! [room/drop-policy])))
      (testing "given the network dropping every connection to it → a check pod made, then timed out, at the timeout"
        (let [timed-out? #(true? (:result/timed-out? (first %)))
              running (future (polled policy-attempts timed-out? #(checked (room/tcp-check "drop") drop-timeout-ms)))
              seen (future (polled check-pod-polls seq check-pods))
              [dropped ms] @running]
          (is (seq @seen))
          (is (true? (:result/timed-out? dropped)) (pr-str dropped))
          (is (<= drop-timeout-ms ms drop-latest-ms) (str ms " ms"))))
      (finally
        (let [{:keys [as-admin target]} *room*
              policy (get-in room/drop-policy [:metadata :name])]
          (as-admin ["delete" "networkpolicy" policy "-n" (:target/namespace target)] nil))))
    (testing "given each check ended → no check pod left"
      (is (= [] (check-pods))))))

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
      (is (= 200 (:result/status (polled 10 #(= 200 (:result/status %)) #(answer "web" "/"))))))))

(deftest ^{:stratum 2} test-a-cancel-deletes-a-running-check-pod
  (when kind-cluster
    (let [{:keys [provider target]} *room*
          running (future (checked (room/http-check "hang" "/") 30000))]
      (is (seq (polled check-pod-polls seq #(check-pods running?))) "a check pod's container running before the cancel")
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
          (is (= "Succeeded" (polled 3 #{"Succeeded"} #(fetched outside)))))
        (is (admitted? (in-room! [room/stand-in-policy])))
        (testing "given the stand-in policy → refused from another namespace three times in a row, the negative control"
          (is (= "Failed" (polled 10 #{"Failed"} #(fetched outside))))
          (is (= ["Failed" "Failed"] [(fetched outside) (fetched outside)])))
        (testing "given the stand-in policy → each check from the room's own check pods still answered"
          (is (= [200 204] [(:result/status (answer "web" "/")) (:result/status (answer "host" "/q?a=1&b=*"))])))
        (finally
          (as-admin ["delete" "networkpolicy" "stand-in-room-policy" "-n" (:target/namespace target) "--ignore-not-found=true"] nil)
          (is (= "Succeeded" (polled 10 #{"Succeeded"} #(fetched outside))) "reached again once the policy is gone")
          (as-admin ["delete" "namespace" outside "--wait=false"] nil))))))

(deftest ^{:stratum 2} test-a-check-pod-is-never-a-ready-endpoint
  (when kind-cluster
    (let [running (future (checked (room/http-check "hang" "/") 8000))
          listed (into [] cat (sampled #(realized? running) started-check-endpoints))]
      (testing "given a Service selecting check pods and one running → listed, and not ready in any read until it ends"
        (is (seq listed))
        (is (every? #(false? (get-in % [:conditions :ready])) listed)))
      (is (true? (:result/timed-out? (first @running)))))))

(use-fixtures :once with-room)
