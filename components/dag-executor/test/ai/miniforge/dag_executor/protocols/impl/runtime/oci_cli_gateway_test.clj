;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-management platform
;; Author: Christopher Lester
;; Line: christopher@miniforge.ai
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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-gateway-test
  "The OCI-CLI executor's acquire and release of a capsule with a model
   gateway (N11-delta-2 §5.8.9), the gate and the launch plan real and each
   runtime step faked: the order, the refusals that create nothing, the
   release of the sidecar on each failure, and the credential value kept
   out of everything but the sidecar's delivery."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-test-support :as support]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition :as acq]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-acquire :as gateway-acquire]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-fixtures :as fx]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-sidecar :as sidecar]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image :as oci-image]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch :as launch]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files :as session-files]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.logging.interface :as log]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} task-id
  "A task id as the workflow gives one: the capsule's name takes its first 8 characters."
  "a1b2c3d4-0000-4000-8000-000000000001")

(def ^{:stratum 0} digest
  "A pinned image digest of the form the gate requires."
  (str "sha256:" (apply str (repeat 64 "a"))))

(def ^{:stratum 0} rollbacks
  "An acquire's failure after the sidecar started, for each rollback path:
   a failed create, and a failed attach after the capsule started."
  [["a create that fails" {#'oci-ctr/create-container (constantly (result/err :container-create-failed "no"))}
    :container-create-failed]
   ["an attach that fails" {#'network/connect! (constantly (result/err :egress/network-attach-failed "no"))}
    :egress/network-attach-failed]])

(defn- ^{:stratum 0} executor []
  (assoc (oci-cli/create-oci-cli-executor {:runtime-kind :podman}) :session-root nil))

(defn- ^{:stratum 0} steps [calls] (mapv first @calls))

(defn- ^{:stratum 0} empty-root? [root] (empty? (.list (java.io.File. ^String root))))

(def ^{:stratum 0} fake-token
  "A run token's shape, visibly fake."
  "FAKE-run-token-notarealtoken0notarealtoken0")

(defn- ^{:stratum 0} releases
  "A fake `sidecar/release!` that returns `results` in turn, counting its
   calls in `n`."
  [n results]
  (fn [& _] (nth results (dec (swap! n inc)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} start-with-secrets
  "A fake sidecar start whose record holds a token and an upstream, which
   what a release leaves must not repeat."
  (fn [_ l]
    (result/ok {:attempt (:attempt l) :sidecar "x-gateway" :capsule-attach ["x-net"]
                :networks ["x-net" "x-out"] :token fake-token :upstream "https://api.anthropic.com"})))

(defn- ^{:stratum 1} with-fake-runtime
  "Calls (f calls) with every runtime step of an acquire and a release
   faked and appended to the atom `calls` as [step ...], the gate and the
   launch plan real. `prepare` is real and gets an empty process env in
   place of this host's, so no host variable reaches it. `overrides`
   replaces a step's fake."
  [overrides f]
  (let [calls (atom [])
        step  (fn [k r] (fn [& args] (swap! calls conj (into [k] args)) r))
        fakes (merge {#'gateway-acquire/prepare
                      (let [prepare gateway-acquire/prepare]
                        (fn [d g f c a env-config _ now-ms] (prepare d g f c a env-config {} now-ms)))
                      #'oci-image/ensure-task-image!     (step :build (result/ok {}))
                      #'oci-image/resolve-image!          (constantly {:digest digest})
                      #'oci-image/image-env               (constantly {})
                      #'oci-image/container-image-digest  (constantly nil)
                      #'sidecar/start!
                      (fn [_ l]
                        (swap! calls conj [:sidecar-start l])
                        (result/ok {:attempt (:attempt l) :sidecar "x-gateway" :capsule-attach ["x-net"]}))
                      #'sidecar/release!
                      (step :sidecar-release (result/ok {:released? true :evidence/model-gateway {:requests 0}}))
                      #'sidecar/check-unowned             (step :check-unowned nil)
                      #'network/connect!                  (step :connect (result/ok {}))
                      #'network/runtime-facts             (constantly fx/qualified-facts)
                      #'oci-ctr/create-container
                      (fn [_ c _ _ env _ _ & {:keys [execution-plan]}]
                        (swap! calls conj [:create c execution-plan env])
                        (result/ok {:container-id "id"}))
                      #'oci-ctr/stop-container            (step :stop (result/ok {}))
                      #'oci-ctr/remove-container          (step :remove (result/ok {:released? true}))
                      #'oci-ctr/remove-attempt-containers (step :remove-attempt (result/ok {:released? true}))
                      #'oci-ctr/new-attempt               (constantly support/attempt)
                      #'llm/backends                      fx/backends}
                     overrides)]
    (with-redefs-fn fakes #(f calls))))

(defn- ^{:stratum 1} acquire! [ex env-config]
  (proto/acquire-environment! ex task-id (merge {:workdir "/workspace" :acquisition-timeout-ms 0} env-config)))

(deftest ^{:stratum 1} test-a-rollback-release-with-no-record-left-names-nothing
  (let [busy (result/err :egress/gateway-release-failed "busy")]
    (doseq [[what second-release] [["finds no record" nil] ["fails with no record left" busy]]]
      (testing (str "given a release that fails, then one that " what " → the failure, with no :gateway-left")
        (let [n (atom 0)
              r (with-redefs [gateway-acquire/release! (releases n [busy second-release])]
                  (gateway-acquire/rollback-release! nil (atom {}) "cap" "a1"))]
          (is (= 2 @n))
          (is (= :egress/gateway-release-failed (fx/code r)))
          (is (not (contains? (get-in r [:error :data]) :gateway-left))))))))

(deftest ^{:stratum 1} test-a-rollback-retry-that-reads-complete-evidence-keeps-it
  (let [unavailable (result/err :egress/gateway-release-failed "busy"
                                {:evidence/model-gateway-unavailable {:reason :no-sidecar}})]
    (doseq [[what again] [["succeeds" (result/ok {:released? true :evidence/model-gateway {:requests 5}})]
                          ["fails" (result/err :egress/network-in-use "busy" {:evidence/model-gateway {:requests 5}})]]]
      (testing (str "given a first release with no evidence, then one that " what " with every request line → those lines")
        (let [n (atom 0)
              r (with-redefs [gateway-acquire/release! (releases n [unavailable again])]
                  (gateway-acquire/rollback-release! nil (atom {}) "cap" "a1"))
              d (if (result/ok? r) (:data r) (get-in r [:error :data]))]
          (is (= {:requests 5} (:evidence/model-gateway d)))
          (is (not (contains? d :evidence/model-gateway-unavailable))))))))

(deftest ^{:stratum 1} test-a-rollback-release-that-throws-keeps-the-first-failure-and-what-is-left
  (let [record   {:attempt "a1" :sidecar "cap-gateway" :networks ["n1"] :token fake-token}
        first    (result/err :egress/network-in-use "busy" {:evidence/model-gateway {:requests 3}})
        thrown   (fn [n results]
                   (try+ (with-redefs [gateway-acquire/release!
                                       (fn [& _]
                                         (let [r (nth results (dec (swap! n inc)))]
                                           (if (instance? Throwable r) (throw r) r)))]
                           (gateway-acquire/rollback-release! nil (atom {"cap" record}) "cap" "a1"))
                         (catch Object _ (:throwable &throw-context))))
        failure  #(#'acq/acquire-failed-result %)]
    (testing "given a release that fails, then a retry that throws → the throw, carrying the first failure and the record"
      (let [n (atom 0)
            e (thrown n [first (AssertionError. "FAKE rm")])
            r (failure e)]
        (is (= 2 @n))
        (is (= "FAKE rm" (ex-message e)))
        (is (= {:requests 3} (get-in r [:error :data :outcomes 0 :error :data :evidence/model-gateway])))
        (is (= {:attempt "a1" :sidecar "cap-gateway" :networks ["n1"]} (get-in r [:error :data :gateway-left])))
        (is (not (str/includes? (pr-str r) fake-token)))))
    (testing "given a first release that throws with its record left → the throw, carrying what is left, not retried"
      (let [n (atom 0)
            e (thrown n [(AssertionError. "FAKE rm")])
            r (failure e)]
        (is (= 1 @n))
        (is (= :egress/gateway-release-failed (get-in r [:error :data :outcomes 0 :error :code])))
        (is (= {:attempt "a1" :sidecar "cap-gateway" :networks ["n1"]} (get-in r [:error :data :gateway-left])))))))

(deftest ^{:stratum 1} test-a-late-acquires-failed-release-is-logged-with-what-it-left
  (let [gateways (atom {"cap" {:attempt "a1" :sidecar "cap-gateway" :networks ["n1"] :token fake-token}})
        run      (fn [release!]
                   (let [[logger entries] (log/collecting-logger)
                         r (try+ (gateway-acquire/late-release! logger gateways "cap" release!)
                                 (catch Object _ (:throwable &throw-context)))]
                     [r @entries]))]
    (testing "given a late release that fails → that failure, logged once with its code and what it left, no token"
      (let [[r entries] (run (constantly (result/err :egress/gateway-release-failed "busy")))]
        (is (= :egress/gateway-release-failed (fx/code r)))
        (is (= [{:code :egress/gateway-release-failed :environment-id "cap"
                 :gateway-left {:attempt "a1" :sidecar "cap-gateway" :networks ["n1"]}}]
               (map :data entries)))
        (is (not (str/includes? (pr-str entries) fake-token)))))
    (testing "given a late release that throws → logged once with the throw's class, then rethrown"
      (let [[e entries] (run (fn [] (throw (AssertionError. "FAKE rm"))))]
        (is (= "FAKE rm" (ex-message e)))
        (is (= ["java.lang.AssertionError"] (map #(get-in % [:data :exception-class]) entries)))
        (is (not-any? #(contains? (:data %) :capsule-released?) entries))))
    (testing "given a gateway release that throws after the capsule's removal said :released? false → logged with that flag"
      (let [[e entries] (run #(acq/attaching-on-throw (result/ok {:released? false})
                                                      (fn [] (throw (AssertionError. "FAKE rm")))))]
        (is (= "FAKE rm" (ex-message e)))
        (is (= [["java.lang.AssertionError" false]]
               (map (juxt #(get-in % [:data :exception-class]) #(get-in % [:data :capsule-released?])) entries)))))
    (testing "given a late release that is ok but whose capsule was not removed → logged once with :released? false"
      (let [[r entries] (run (constantly (result/ok {:released? false})))]
        (is (= {:released? false} (:data r)))
        (is (= [false] (map #(get-in % [:data :released?]) entries)))))
    (testing "given a late release whose gateway and capsule both fail → logged once, naming both"
      (let [[_ entries] (run (constantly (assoc-in (result/err :egress/gateway-release-failed "busy")
                                                   [:error :data :capsule :released?] false)))]
        (is (= [[:egress/gateway-release-failed false]]
               (map (juxt #(get-in % [:data :code]) #(get-in % [:data :capsule-released?])) entries)))))
    (testing "given a late release that throws and a log that throws → the release's throw, the log's suppressed"
      (let [e (try+ (with-redefs [log/warn (fn [& _] (throw (IllegalStateException. "FAKE sink")))]
                      (gateway-acquire/late-release! (first (log/collecting-logger)) gateways "cap"
                                                     (fn [] (throw (java.io.IOException. "FAKE rm")))))
                    (catch Object _ (:throwable &throw-context)))]
        (is (= "FAKE rm" (ex-message e)))
        (is (= ["FAKE sink"] (map ex-message (.getSuppressed ^Throwable e))))))
    (testing "given a late release that succeeds → nothing logged"
      (is (empty? (second (run (constantly (result/ok {:released? true})))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-sidecar-starts-before-the-capsule-and-is-released-after-it
  (with-fake-runtime {}
    (fn [calls]
      (let [ex       (executor)
            err      (java.io.StringWriter.)
            acquired (volatile! nil)
            out      (binding [*err* err] (with-out-str (vreset! acquired (acquire! ex fx/governed))))
            id       (get-in @acquired [:data :environment-id])
            recorded @(:gateways ex)
            released (proto/release-environment! ex id)
            [_ _ plan] (some #(when (= :create (first %)) %) @calls)]
        (testing "given a governed acquire and its release → image, sidecar, capsule, attach, then capsule, sidecar"
          (is (:ok? @acquired))
          (is (= [:build :sidecar-start :create :connect :stop :remove :sidecar-release] (steps calls)))
          (is (= ["x-net" "id"] (subvec (nth @calls 3) 2)) "the capsule, by its create's id, joins the record's network")
          (is (= (str "http://" id "-gateway:8790") (get-in plan [:env "ANTHROPIC_BASE_URL"])))
          (is (= {:requests 0} (get-in released [:data :evidence/model-gateway])) "the evidence is on the release")
          (is (contains? recorded id) "recorded under the environment id")
          (is (empty? @(:gateways ex)) "a released gateway is forgotten"))
        (testing (str "given an acquire and its release → the value reaches no plan, create argument, record,"
                      " result, log or gateway record")
          (is (not (fx/holds-value? @calls)) "the resolved value is a closure, which prints as an object")
          (is (not (fx/holds-value? [@acquired recorded released out (str err)]))))))))

(deftest ^{:stratum 2} test-no-host-variable-reaches-the-gateways-prepare
  (with-fake-runtime {}
    (fn [_]
      (let [seen (atom ::not-read)]
        (with-redefs [gateway-acquire/runtime-no-proxy (fn [process-env] (reset! seen process-env) {})]
          (acquire! (executor) fx/governed))
        (testing "given this host's environment → prepare reads an empty process env"
          (is (= {} @seen)))))))

(deftest ^{:stratum 2} test-a-launch-without-the-key-gets-no-gateway
  (with-fake-runtime {}
    (fn [calls]
      (let [ex (executor)
            id (get-in (acquire! ex (dissoc fx/governed :model-gateway/backend)) [:data :environment-id])]
        (proto/release-environment! ex id)
        (testing (str "given a launch without :model-gateway/backend → the image, the capsule's create, stop and"
                      " remove, then the check for a gateway it has no record of")
          (is (= [:build :create :stop :remove :check-unowned] (steps calls)))
          (is (= [id [(str id "-gateway") (str id "-net")]] (subvec (last @calls) 2))))))))

(deftest ^{:stratum 2} test-a-release-with-no-gateway-record-removes-the-capsule-and-names-what-remains
  (let [unowned (result/err :egress/gateway-unowned "left" {:containers ["x-gateway"] :networks ["x-net"]})]
    (with-fake-runtime {#'sidecar/check-unowned (fn [& _] unowned)}
      (fn [calls]
        (let [released (proto/release-environment! (executor) (support/capsule-name task-id support/attempt))]
          (testing "given resources with the gateway's names and no record → :egress/gateway-unowned; the capsule removed"
            (is (= :egress/gateway-unowned (fx/code released)))
            (is (= ["x-gateway"] (get-in released [:error :data :containers])))
            (is (= [:stop :remove] (steps calls)) "nothing of the gateway is stopped or removed")))))
    (with-fake-runtime {}
      (fn [calls]
        (let [ex (executor)
              id (get-in (acquire! ex fx/governed) [:data :environment-id])]
          (proto/release-environment! ex id)
          (testing "given a gateway already released → a second release checks its names and, none left, succeeds"
            (is (:ok? (proto/release-environment! ex id)))
            (is (= [:sidecar-release :stop :remove :check-unowned] (subvec (steps calls) 6)))))))))

(deftest ^{:stratum 2} test-a-refused-gateway-creates-nothing
  (with-fake-runtime {}
    (fn [calls]
      (testing "given :none or an executor without records → its refusal before the image build, no runtime call"
        (is (= :egress/gateway-needs-network (fx/code (acquire! (executor) (assoc fx/governed :network-profile :none)))))
        (is (= :egress/gateway-unrecorded (fx/code (acquire! (assoc (executor) :gateways nil) fx/governed))))
        (is (empty? @calls)))
      (testing "given a launch with no time limit → :egress/gateway-unbounded before the image build, no runtime call"
        (is (= :egress/gateway-unbounded (fx/code (acquire! (executor) (dissoc fx/governed :time-limit-ms)))))
        (is (empty? @calls)))
      (testing "given a provider variable in the env → the gate's refusal after the image build, nothing created"
        (is (= :egress/provider-mode-unsupported
               (fx/code (acquire! (executor) (assoc-in fx/governed [:env "CLAUDE_CODE_USE_VERTEX"] "1")))))
        (is (= [:build] (steps calls)))))))

(deftest ^{:stratum 2} test-an-unqualified-runtime-is-refused-before-anything-and-read-once
  (let [reads (atom 0)]
    (with-fake-runtime {#'network/runtime-facts (fn [_] (swap! reads inc) (assoc fx/qualified-facts :rootless "true"))}
      (fn [calls]
        (let [ex (executor)]
          (testing "given a launch without the key → the facts are not read"
            (acquire! (executor) (dissoc fx/governed :model-gateway/backend))
            (is (zero? @reads))
            (reset! calls []))
          (testing "given live facts the qualification does not accept → refused before the image build"
            (is (= :egress/runtime-unqualified (fx/code (acquire! ex fx/governed))))
            (is (empty? @calls)))
          (testing "given a second gateway launch on the same executor → the facts are not read again"
            (acquire! ex fx/governed)
            (is (= 1 @reads))))))))

(deftest ^{:stratum 2} test-a-failed-facts-read-is-read-again-by-the-next-launch
  (let [reads (atom 0)]
    (with-fake-runtime {#'network/runtime-facts (fn [_] (when (< 1 (swap! reads inc)) fx/qualified-facts))}
      (fn [_]
        (let [ex (executor)]
          (testing "given a first read that fails → that launch is refused as facts that could not be read"
            (let [r (acquire! ex fx/governed)]
              (is (= :egress/runtime-unqualified (fx/code r)))
              (is (= :info (get-in r [:error :data :fact])))))
          (testing "given a second launch whose read succeeds → it qualifies"
            (is (:ok? (acquire! ex fx/governed))))
          (testing "given a third launch → the good read is kept, not made again"
            (acquire! ex fx/governed)
            (is (= 2 @reads))))))))

(deftest ^{:stratum 2} test-each-failure-after-the-sidecar-releases-it
  (testing "given a sidecar that does not start → no capsule is created and nothing is recorded"
    (with-fake-runtime {#'sidecar/start! (constantly (result/err :egress/gateway-start-failed "no"))}
      (fn [calls]
        (let [ex (executor)]
          (is (= :egress/gateway-start-failed (fx/code (acquire! ex fx/governed))))
          (is (not-any? #{:create :sidecar-release} (steps calls)))
          (is (empty? @(:gateways ex)))))))
  (doseq [[what overrides expected]
          [["a create that fails"
            {#'oci-ctr/create-container (constantly (result/err :container-create-failed "no"))}
            :container-create-failed]
           ["a create that throws"
            {#'oci-ctr/create-container (fn [& _] (throw (java.io.IOException. "env file")))}
            :acquire-failed]
           ["an attach that fails"
            {#'network/connect! (constantly (result/err :egress/network-attach-failed "no"))}
            :egress/network-attach-failed]]]
    (testing (str "given " what " → the capsule, then the sidecar, is released")
      (with-fake-runtime overrides
        (fn [calls]
          (let [ex (executor)]
            (is (= expected (fx/code (acquire! ex fx/governed))))
            (is (= :sidecar-release (last (steps calls))))
            (is (empty? @(:gateways ex)))))))))

(deftest ^{:stratum 2} test-a-rollback-keeps-the-gateways-failed-release
  (doseq [[what overrides expected] rollbacks]
    (let [n (atom 0)
          busy (result/err :egress/gateway-release-failed "busy")]
      (with-fake-runtime (assoc overrides #'sidecar/start! start-with-secrets #'sidecar/release! (releases n [busy busy]))
        (fn [_]
          (testing (str "given " what " and a sidecar release that fails twice → that failure, the gateway's under"
                        " it, what it left named without the token or the upstream")
            (let [r (acquire! (executor) fx/governed)]
              (is (= expected (fx/code r)))
              (is (= :egress/gateway-release-failed (get-in r [:error :data :model-gateway :code])))
              (is (= 2 @n) "the removal is tried twice")
              (is (= #{:attempt :sidecar :networks} (set (keys (get-in r [:error :data :gateway-left])))))
              (is (= ["x-gateway" ["x-net" "x-out"]] ((juxt :sidecar :networks) (get-in r [:error :data :gateway-left]))))
              (is (not (str/includes? (pr-str r) fake-token)))
              (is (not (str/includes? (pr-str r) "api.anthropic.com"))))))))))

(deftest ^{:stratum 2} test-a-rollbacks-second-release-that-succeeds-leaves-nothing
  (doseq [[what overrides expected] rollbacks
          [second-release evidence]
          [[(result/ok {:released? true :evidence/model-gateway {:requests 0}}) {:requests 0}]
           [(result/ok {:released? true :evidence/model-gateway-unavailable {:reason :no-sidecar}}) {:requests 3}]]]
    (let [n     (atom 0)
          first-release (if (= {:requests 3} evidence)
                          (result/err :egress/network-in-use "busy" {:evidence/model-gateway {:requests 3}})
                          (result/err :egress/gateway-release-failed "busy"))]
      (with-fake-runtime (assoc overrides #'sidecar/release! (releases n [first-release second-release]))
        (fn [_]
          (testing (str "given " what " and a sidecar release that fails, then succeeds → the acquire's failure, no"
                        " record left, the first release's evidence when it had one")
            (let [ex (executor)
                  r  (acquire! ex fx/governed)]
              (is (= expected (fx/code r)))
              (is (= 2 @n))
              (is (empty? @(:gateways ex)))
              (is (nil? (get-in r [:error :data :gateway-left])))
              (is (= evidence (get-in r [:error :data :model-gateway :evidence/model-gateway]))))))))))

(deftest ^{:stratum 2} test-a-rollback-releases-the-gateway-before-deleting-the-directory
  (let [delete session-files/delete-tree!]
    (doseq [[what overrides] rollbacks]
      (let [root (session-files/root!)]
        (with-fake-runtime (assoc overrides #'session-files/delete-tree! (fn [_] (throw (java.io.IOException. "busy"))))
          (fn [calls]
            (testing (str "given " what " and a directory delete that throws → the acquire fails; its gateway released")
              (is (= :acquire-failed (fx/code (acquire! (assoc (executor) :session-root (delay root)) fx/governed))))
              (is (some #{:sidecar-release} (steps calls))))))
        (delete root)))))

(deftest ^{:stratum 2} test-a-gateway-release-that-throws-in-a-rollback-still-deletes-the-directory
  (let [delete session-files/delete-tree!
        failed {#'sidecar/start! (fn [_ l]
                                   (assoc-in (result/err :egress/gateway-start-failed "no")
                                             [:error :data :release-record] {:attempt (:attempt l) :sidecar "x-gateway"}))}]
    (doseq [[what overrides] (conj rollbacks ["a start that fails and leaves its record" failed])]
      (let [root (session-files/root!)]
        (with-fake-runtime (assoc overrides #'sidecar/release! (fn [& _] (throw (AssertionError. "FAKE sidecar"))))
          (fn [_]
            (testing (str "given " what " and a sidecar release that throws → the acquire fails; the directory deleted")
              (is (= :acquire-failed (fx/code (acquire! (assoc (executor) :session-root (delay root)) fx/governed))))
              (is (empty-root? root)))))
        (delete root)))))

(deftest ^{:stratum 2} test-a-failed-start-lists-no-capsule-and-retries-its-gateway-once
  (let [delete session-files/delete-tree!
        left   (fn [l] {:attempt (:attempt l) :sidecar "x-gateway"})]
    (doseq [[what start! code released-at]
            [["returns its failure"
              (fn [l] (assoc-in (result/err :egress/gateway-start-failed "no") [:error :data :release-record] (left l)))
              :egress/gateway-start-failed
              #(get-in % [:error :data :model-gateway :evidence/model-gateway])]
             ["throws"
              (fn [l] (throw (doto (ex-info "interrupted" {}) (.addSuppressed (ex-info "no" {:release-record (left l)})))))
              :acquire-failed
              #(some :evidence/model-gateway (map :data (get-in % [:error :data :outcomes])))]]]
      (let [root   (session-files/root!)
            listed (atom 0)]
        (with-fake-runtime {#'sidecar/start!                    (fn [_ l] (start! l))
                            #'oci-ctr/remove-attempt-containers (fn [& _] (swap! listed inc) (result/ok {:released? false}))}
          (fn [calls]
            (let [ex (assoc (executor) :session-root (delay root))
                  r  (acquire! ex fx/governed)]
              (testing (str "given a start that " what " and left its record → its failure; its gateway released once,"
                            " no capsule listed, the directory deleted")
                (is (= code (fx/code r)))
                (is (= [:build :sidecar-release] (steps calls)))
                (is (= {:requests 0} (released-at r)) "the release's outcome stays with the failure")
                (is (zero? @listed))
                (is (empty? @(:gateways ex)))
                (is (empty-root? root))))))
        (delete root)))))

(deftest ^{:stratum 2} test-a-throw-keeps-the-failure-it-replaced-and-the-gateways-release
  (let [delete   session-files/delete-tree!
        busy     (fn [_] (throw (java.io.IOException. "busy")))
        released #(keep (fn [o] (get-in o [:data :evidence/model-gateway])) (get-in % [:error :data :outcomes]))
        replaced #(keep (fn [o] (get-in o [:error :code])) (get-in % [:error :data :outcomes]))]
    (doseq [[what overrides message failures cleanups]
            [["a create that fails, then a directory delete that throws"
              {#'oci-ctr/create-container (constantly (result/err :container-create-failed "no"))
               #'session-files/delete-tree! busy}
              "busy" [:container-create-failed] ["java.io.IOException"]]
             ["an attach that fails, then a directory delete that throws"
              {#'network/connect! (constantly (result/err :egress/network-attach-failed "no"))
               #'session-files/delete-tree! busy}
              "busy" [:egress/network-attach-failed] ["java.io.IOException"]]
             ["a create that throws, then a directory delete that throws"
              {#'oci-ctr/create-container (fn [& _] (throw (java.io.IOException. "env file")))
               #'session-files/delete-tree! busy}
              "env file" [] ["java.io.IOException"]]
             ["an attach that throws"
              {#'network/connect! (fn [& _] (throw (java.io.IOException. "attach")))}
              "attach" [] []]
             ["a create that throws, then a directory delete that fails with an Error"
              {#'oci-ctr/create-container (fn [& _] (throw (java.io.IOException. "env file")))
               #'session-files/delete-tree! (fn [_] (throw (AssertionError. "disk")))}
              "disk" [] ["java.lang.AssertionError"]]
             ["a create that throws with an Error as its cause"
              {#'oci-ctr/create-container (fn [& _] (throw (ex-info "wrapped" {} (AssertionError. "fatal"))))}
              "fatal" [] []]
             ["a create that throws, then a directory delete whose throw has an Error as its cause"
              {#'oci-ctr/create-container (fn [& _] (throw (java.io.IOException. "env file")))
               #'session-files/delete-tree! (fn [_] (throw (ex-info "wrapped" {} (AssertionError. "disk"))))}
              "disk" [] ["clojure.lang.ExceptionInfo"]]
             ["a create that throws, then a capsule listing that throws an Error"
              {#'oci-ctr/create-container (fn [& _] (throw (java.io.IOException. "env file")))
               #'oci-ctr/remove-attempt-containers (fn [& _] (throw (AssertionError. "list")))}
              "list" [] ["java.lang.AssertionError"]]
             ["an attach that fails, then a capsule removal that throws an Error"
              {#'network/connect! (constantly (result/err :egress/network-attach-failed "no"))
               #'oci-ctr/remove-container (fn [& _] (throw (AssertionError. "rm")))}
              "rm" [:egress/network-attach-failed] ["java.lang.AssertionError"]]]]
      (let [root (session-files/root!)]
        (with-fake-runtime overrides
          (fn [_]
            (let [r (acquire! (assoc (executor) :session-root (delay root)) fx/governed)]
              (testing (str "given " what " → the rethrown failure's message, with the gateway's release and the"
                            " failure it replaced; each cleanup's own throw, rethrown or suppressed, named by class alone")
                (is (= :acquire-failed (fx/code r)))
                (is (= message (get-in r [:error :message])))
                (is (= [{:requests 0}] (released r)))
                (is (= failures (replaced r)))
                (is (= cleanups (get-in r [:error :data :cleanup-throws] [])))))))
        (delete root)))))

(deftest ^{:stratum 2} test-a-launch-without-the-key-never-joins-a-record-left-under-its-name
  (with-fake-runtime {}
    (fn [calls]
      (let [ex (executor)]
        (reset! (:gateways ex) {(support/capsule-name task-id support/attempt) {:attempt "earlier" :capsule-attach ["old-net"]}})
        (testing "given a record an earlier acquisition left under the name → a launch without the key joins no network"
          (is (:ok? (acquire! ex (dissoc fx/governed :model-gateway/backend))))
          (is (not-any? #{:connect} (steps calls))))))))

(deftest ^{:stratum 2} test-a-refused-or-unbuilt-launch-makes-no-session-directory
  (doseq [[what overrides env-config expected]
          [["a gateway refusal" {} (assoc fx/governed :network-profile :none) :egress/gateway-needs-network]
           ["an image build that fails" {#'oci-image/ensure-task-image! (constantly (result/err :image-build-failed "no"))}
            fx/governed :image-build-failed]]]
    (with-fake-runtime overrides
      (fn [_]
        (let [root (delay (throw (ex-info "the session root was made" {})))]
          (testing (str "given " what " → that failure, and the session root never made")
            (is (= expected (fx/code (acquire! (assoc (executor) :session-root root) env-config))))
            (is (not (realized? root)))))))))

(deftest ^{:stratum 2} test-a-failed-acquire-leaves-another-acquisitions-gateway-of-the-same-name
  (with-fake-runtime {#'sidecar/start! (constantly (result/err :egress/gateway-start-failed "name in use"))}
    (fn [calls]
      (let [ex    (executor)
            other {:attempt "another-attempt" :sidecar "held"}]
        (reset! (:gateways ex) {(support/capsule-name task-id support/attempt) other})
        (testing "given a sidecar name another acquisition holds → start fails; that gateway stays, unreleased"
          (is (= :egress/gateway-start-failed (fx/code (acquire! ex fx/governed))))
          (is (not-any? #{:sidecar-release} (steps calls)))
          (is (= other (get @(:gateways ex) (support/capsule-name task-id support/attempt)))))))))

(deftest ^{:stratum 2} test-a-capsule-release-that-throws-an-error-still-releases-its-gateway
  (let [root   (session-files/root!)
        delete session-files/delete-tree!]
    (with-fake-runtime {}
      (fn [calls]
        (let [ex (assoc (executor) :session-root (delay root))
              id (get-in (acquire! ex fx/governed) [:data :environment-id])
              e  (with-redefs [session-files/delete-tree! (fn [_] (throw (AssertionError. "disk")))]
                   (try+ (proto/release-environment! ex id) nil
                         (catch Object _ (:throwable &throw-context))))]
          (testing "given a capsule removed whose directory delete throws an Error → that Error, the sidecar released"
            (is (= "disk" (ex-message e)))
            (is (= :sidecar-release (last (steps calls))))
            (is (= [{:requests 0}] (keep #(get-in (ex-data %) [::acq/outcome :data :evidence/model-gateway])
                                         (.getSuppressed ^Throwable e)))
                "the gateway's release is on the Error")))))
    (delete root)))

(deftest ^{:stratum 2} test-a-capsule-that-is-not-removed-still-releases-its-gateway
  (with-fake-runtime {#'oci-ctr/remove-container (constantly (result/err :release-failed "busy"))}
    (fn [calls]
      (let [ex       (executor)
            id       (get-in (acquire! ex fx/governed) [:data :environment-id])
            released (proto/release-environment! ex id)]
        (testing "given a capsule whose removal fails → that failure with the gateway's evidence; the sidecar released"
          (is (= :release-failed (fx/code released)))
          (is (= {:requests 0} (get-in released [:error :data :model-gateway :evidence/model-gateway])))
          (is (= :sidecar-release (last (steps calls)))))))))

(deftest ^{:stratum 2} test-a-gateway-release-that-throws-keeps-the-capsules-result
  (with-fake-runtime {#'oci-ctr/remove-container (constantly (result/ok {:released? false}))}
    (fn [_]
      (let [ex (executor)
            id (get-in (acquire! ex fx/governed) [:data :environment-id])
            e  (with-redefs [sidecar/release! (fn [& _] (throw (AssertionError. "FAKE sidecar")))]
                 (try+ (proto/release-environment! ex id) nil
                       (catch Object _ (:throwable &throw-context))))]
        (testing "given a capsule not removed and a sidecar release that throws → that throw, with the capsule's result"
          (is (= "FAKE sidecar" (ex-message e)))
          (is (= [{:released? false}] (keep #(get-in (ex-data %) [::acq/outcome :data]) (.getSuppressed ^Throwable e)))))))))

(deftest ^{:stratum 2} test-an-acquire-abandoned-at-its-deadline-releases-the-gateway
  (let [late     (promise)
        started  (promise)
        released (promise)
        cancel   future-cancel]
    (with-fake-runtime {#'oci-ctr/create-container (fn [& _]
                                                     (deliver started true)
                                                     ;; Past the deadline, whose interrupt it ignores, for
                                                     ;; at most 10 s, so an acquire that no longer stops at
                                                     ;; its timeout fails this test instead of hanging it.
                                                     (let [end (+ (System/nanoTime) 10000000000)]
                                                       (while (and (not (realized? late)) (< (System/nanoTime) end))
                                                         (Thread/onSpinWait)))
                                                     (result/ok {:container-id "id"}))
                        #'sidecar/release!         (fn [_ record]
                                                     (deliver released record)
                                                     (result/ok {:released? true}))
                        ;; The deadline can fire before the body reaches create, so the cancel waits for
                        ;; create to start, as `cancel-once-started` in oci_cli_test.clj does. It stands in
                        ;; for the `future-cancel` that `with-acquisition-timeout` calls and must change with it.
                        #'future-cancel            (fn [f] (deref started 2000 nil) (cancel f))}
      (fn [calls]
        (let [ex (executor)]
          (testing "given a create that finishes ok after the deadline → a timeout; the capsule, then its gateway, released"
            (is (= :timeout (fx/code (acquire! ex (assoc fx/governed :acquisition-timeout-ms 20)))))
            (deliver late true)
            (is (= "x-gateway" (:sidecar (deref released 5000 nil))) "the late ok acquire is released")
            (is (= [:stop :remove] (take-last 2 (steps calls))) "its capsule first")))))))

(deftest ^{:stratum 2} test-an-acquire-that-fails-after-its-deadline-logs-what-its-gateway-left
  (let [late    (promise)
        started (promise)
        cancel  future-cancel
        busy    (result/err :egress/gateway-release-failed "busy")
        [logger entries] (log/collecting-logger)]
    (with-fake-runtime {#'sidecar/start!           start-with-secrets
                        #'oci-ctr/create-container (fn [& _]
                                                     (deliver started true)
                                                     ;; Past the deadline, at most 10 s, as in the test above.
                                                     (let [end (+ (System/nanoTime) 10000000000)]
                                                       (while (and (not (realized? late)) (< (System/nanoTime) end))
                                                         (Thread/onSpinWait)))
                                                     (result/err :container-create-failed "no"))
                        #'sidecar/release!         (constantly busy)
                        #'future-cancel            (fn [f] (deref started 2000 nil) (cancel f))}
      (fn [_]
        (let [ex (assoc (executor) :logger logger)]
          (testing "given a create that fails after the deadline and a gateway release that fails twice → logged once"
            (is (= :timeout (fx/code (acquire! ex (assoc fx/governed :acquisition-timeout-ms 20)))))
            (deliver late true)
            (let [end (+ (System/nanoTime) 5000000000)]
              (while (and (empty? @entries) (< (System/nanoTime) end))
                (Thread/onSpinWait)))
            (is (= [:container-create-failed] (map #(get-in % [:data :code]) @entries)))
            (is (some? (get-in (first @entries) [:data :gateway-left :sidecar])))
            (is (not (str/includes? (pr-str @entries) fake-token)))))))))

(deftest ^{:stratum 2} test-a-late-release-of-an-earlier-acquisition-leaves-a-later-one
  ;; The two attempts share their first 8 hex characters and differ in their last bit.
  (let [first-attempt  "11111111-0000-4000-8000-000000000000"
        second-attempt "11111111-0000-4000-8000-000000000001"
        attempts       (atom [first-attempt second-attempt])]
    (with-fake-runtime {#'oci-ctr/new-attempt #(ffirst (swap-vals! attempts rest))}
      (fn [calls]
        (let [ex      (executor)
              earlier (get-in (acquire! ex fx/governed) [:data :environment-id])
              _       (proto/release-environment! ex earlier)
              later   (get-in (acquire! ex fx/governed) [:data :environment-id])]
          (reset! calls [])
          (proto/release-environment! ex earlier)
          (testing "given two acquisitions of one task whose attempts share a prefix → each its own capsule name"
            (is (= [(support/capsule-name task-id first-attempt) (support/capsule-name task-id second-attempt)]
                   [earlier later]))
            (is (not= earlier later)))
          (testing "given a second release of the earlier one after the later acquired → nothing of the later is touched"
            (is (not-any? #{later} (mapcat rest @calls)))
            (is (contains? @(:gateways ex) later))))))))

(deftest ^{:stratum 2} test-the-capsule-gets-the-time-left-after-its-gateway-started
  ;; The gate's clock is an atom the fake sidecar start advances, so the
  ;; time the start takes is set by the test, not slept.
  (let [gate   launch/gate-before-deadline
        create oci-ctr/create-container
        start  (System/currentTimeMillis)
        clock  (atom start)
        argv   (atom nil)
        run    (fn [start-ms]
                 (reset! clock start)
                 (reset! argv nil)
                 (with-fake-runtime
                   {#'launch/gate-before-deadline (fn [env-config _ gate-fn] (gate env-config #(deref clock) gate-fn))
                    #'sidecar/start!              (fn [_ l]
                                                    (swap! clock + start-ms)
                                                    (result/ok {:attempt (:attempt l) :sidecar "x-gateway"
                                                                :capsule-attach ["x-net"]}))
                    #'oci-ctr/create-container    create
                    #'oci-run/run-runtime-process (fn [_ args & _] (reset! argv (vec args)) {:exit 0 :out "id\n" :err ""})}
                   (fn [calls]
                     [(acquire! (executor) (assoc fx/governed :deadline-ms (+ start 60000))) (steps calls)])))]
    (testing "given a gateway start of 10 s under a deadline 60 s ahead → the capsule's run sleeps 50 s"
      (let [[r] (run 10000)]
        (is (:ok? r))
        (is (= ["--entrypoint" "/bin/sleep"] (take 2 (take-last 4 @argv))))
        (is (= "50" (last @argv)))))
    (testing "given a gateway start that ends past the deadline → :timeout, no capsule run, the sidecar released"
      (let [[r done] (run 70000)]
        (is (= :timeout (fx/code r)))
        (is (nil? @argv))
        (is (= [:build :sidecar-release] done))))))

(deftest ^{:stratum 2} test-the-record-takes-the-warnings-of-the-gate-the-capsule-launched-from
  (let [check launch/security-gate-check
        runs  (atom 0)]
    (with-fake-runtime {#'launch/security-gate-check
                        (fn [& args]
                          (assoc-in (apply check args) [:data :security/warnings] [(str "run " (swap! runs inc))]))}
      (fn [_]
        (testing "given two gate runs whose warnings differ → the record holds the second's alone"
          (is (= ["run 2"] (get-in (acquire! (executor) fx/governed) [:data :metadata :security/warnings]))))))))

(deftest ^{:stratum 2} test-a-gate-that-throws-after-the-gateway-started-releases-it
  (let [check launch/security-gate-check
        runs  (atom 0)]
    (with-fake-runtime {#'launch/security-gate-check
                        (fn [& args] (if (= 2 (swap! runs inc)) (throw (ex-info "FAKE gate" {})) (apply check args)))}
      (fn [calls]
        (testing "given a gate that throws on its run after the gateway's start → the acquire fails; the sidecar released"
          (is (= :acquire-failed (fx/code (acquire! (executor) fx/governed))))
          (is (= [:build :sidecar-start :sidecar-release] (steps calls))))))))

(deftest ^{:stratum 2} test-a-launch-without-a-gateway-is-gated-once
  (let [check launch/security-gate-check
        runs  (atom 0)]
    (with-fake-runtime {#'launch/security-gate-check (fn [& args] (swap! runs inc) (apply check args))}
      (fn [_]
        (testing "given a launch without :model-gateway/backend → the security gate runs once, as before the gateway"
          (is (:ok? (acquire! (executor) (dissoc fx/governed :model-gateway/backend))))
          (is (= 1 @runs)))))))
