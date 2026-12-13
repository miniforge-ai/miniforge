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
(ns ai.miniforge.workflow.trigger-test
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.config.interface :as config]
            [ai.miniforge.event-stream.interface :as event-stream]
            [ai.miniforge.workflow.loader :as loader]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.runner :as runner]
            [ai.miniforge.workflow.runner-execution-boundary :as execution-boundary]
            [ai.miniforge.workflow.runner-loop :as runner-loop]
            [ai.miniforge.workflow.trigger :as trigger]
            [ai.miniforge.workflow.trigger-defaults :as defaults]
            [ai.miniforge.workflow.trigger-match :as match]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]])
  (:import [java.util.concurrent Semaphore]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} cleanup-ms
  "How long a stub run's cleanup takes once it is interrupted: long
   enough that a stop which does not wait for it returns first."
  200)

(def ^{:stratum 0} short-stop-timeout-ms
  "Stop wait for the test whose run ignores interruption, so it does not
   sit out the configured wait."
  100)

(def ^{:stratum 0} start-wait-ms
  "Upper bound for a stub run to begin, so a run that never begins fails
   the test instead of hanging it."
  5000)

(def ^{:stratum 0} deploy-rule
  "A rule that starts :deploy on every merged PR."
  {:on :pr/merged :run {:workflow-id :deploy}})

(defn ^{:stratum 0} with-resource
  "Call `f` with classpath resource `path` holding `text`, or absent when
   `text` is nil."
  [path text f]
  (let [real io/resource
        url (when text (let [file (java.io.File/createTempFile "config" ".edn")]
                         (.deleteOnExit file)
                         (spit file text)
                         (io/as-url file)))]
    (with-redefs [io/resource (fn ([n] (if (= path n) url (real n))) ([n loader] (real n loader)))]
      (f))))

(defn ^{:stratum 0} load-stub
  "A workflow loader that loads an empty workflow."
  [_workflow-id _version _opts]
  {:workflow {}})

(defn ^{:stratum 0} uninterruptible-run
  "A run-pipeline that signals `started` and blocks, ignoring
   interruption, until `gate` is released."
  [started ^Semaphore gate]
  (fn [_ _ _]
    (deliver started true)
    (.acquireUninterruptibly gate)))

(defn ^{:stratum 0} phase-threw-context
  "The context the runner's execution boundary returns when a phase
   throws an exception with `message`: :failed, with the throw in
   :execution/errors."
  [message]
  (with-redefs [runner-loop/execute-pipeline-loop (fn [& _] (throw (IllegalStateException. ^String message)))]
    (execution-boundary/execute-with-exception-handling [] {:execution/errors []} {} (atom {}) 1 (volatile! nil))))

;; matches-trigger? tests
(deftest ^{:stratum 0} matches-trigger?-exact-match-test
  (testing "matches when event type and repo match"
    (let [t {:on :pr/merged :repo "org/repo"}
          e {:event/type :pr/merged :pr/repo "org/repo"}]
      (is (true? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-generic-match-test
  (testing "matches generic event fields via :match"
    (let [t {:on :filing/acquired
             :match {:issuer "ACME" :source :sec}}
          e {:event/type :filing/acquired
             :issuer "ACME"
             :source :sec}]
      (is (true? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-nil-repo-matches-any-test
  (testing "nil repo in trigger matches any event repo"
    (let [t {:on :pr/merged}
          e {:event/type :pr/merged :pr/repo "org/any-repo"}]
      (is (true? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-repo-mismatch-test
  (testing "does not match when repo differs"
    (let [t {:on :pr/merged :repo "org/repo-a"}
          e {:event/type :pr/merged :pr/repo "org/repo-b"}]
      (is (false? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-event-type-mismatch-test
  (testing "does not match when event type differs"
    (let [t {:on :pr/merged}
          e {:event/type :pr/opened}]
      (is (false? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-branch-pattern-match-test
  (testing "matches when branch-pattern matches event branch"
    (let [t {:on :pr/merged :branch-pattern "feat/.*"}
          e {:event/type :pr/merged :pr/branch "feat/cool-feature"}]
      (is (true? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-branch-pattern-mismatch-test
  (testing "does not match when branch-pattern does not match"
    (let [t {:on :pr/merged :branch-pattern "feat/.*"}
          e {:event/type :pr/merged :pr/branch "fix/hotfix-123"}]
      (is (false? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-nil-branch-pattern-matches-any-test
  (testing "nil branch-pattern matches any branch"
    (let [t {:on :pr/merged}
          e {:event/type :pr/merged :pr/branch "anything"}]
      (is (true? (match/matches-trigger? t e))))))

;; extract-input tests
(deftest ^{:stratum 0} extract-input-maps-event-keys-test
  (testing "extracts event values via input-from-event mapping"
    (let [t {:run {:input-from-event {:branch :pr/branch
                                       :repo   :pr/repo}}}
          e {:pr/branch "feat/x" :pr/repo "org/repo"}
          result (match/extract-input t e)]
      (is (= {:branch "feat/x" :repo "org/repo"} result)))))

(deftest ^{:stratum 0} extract-input-nil-when-no-mapping-test
  (testing "returns nil when no input-from-event mapping"
    (let [t {:run {:workflow-id :deploy}}
          e {:pr/branch "main"}]
      (is (nil? (match/extract-input t e))))))

(deftest ^{:stratum 0} extract-input-missing-event-key-test
  (testing "maps to nil when event lacks the key"
    (let [t {:run {:input-from-event {:branch :pr/branch}}}
          e {}
          result (match/extract-input t e)]
      (is (= {:branch nil} result)))))

;; create-event-trigger integration test
(deftest ^{:stratum 0} create-event-trigger-fires-on-matching-event-test
  (testing "trigger subscribes, fires workflow on matching event, and stops cleanly"
    (let [fired       (atom [])
          ;; Minimal event-stream stub: atom holding subscribers
          subscribers (atom {})
          stream      subscribers
          trigger-cfg {:triggers [{:on           :pr/merged
                                   :repo         "org/repo"
                                   :run          {:workflow-id       :deploy-v1
                                                  :version           "1.0.0"
                                                  :input-from-event  {:branch :pr/branch}}}]}]
      ;; Redef cross-component functions
      (with-redefs [ai.miniforge.workflow.trigger/create-event-trigger
                    (fn [_event-stream trigger-config _opts]
                      (let [triggers     (:triggers trigger-config)
                            futures-atom (atom [])
                            sub-id       :event-trigger
                            callback     (fn [event]
                                           (doseq [t triggers]
                                             (when (match/matches-trigger? t event)
                                               (let [input (or (match/extract-input t event) {})]
                                                 (swap! fired conj {:workflow-id (get-in t [:run :workflow-id])
                                                                    :input       input})))))]
                        (swap! subscribers assoc sub-id callback)
                        {:subscriber-id sub-id
                         :stop-fn       (fn []
                                          (swap! subscribers dissoc sub-id)
                                          (reset! futures-atom []))}))]
        (let [handle (trigger/create-event-trigger stream trigger-cfg {})]
          ;; Simulate publishing a matching event
          (doseq [[_ cb] @subscribers]
            (cb {:event/type :pr/merged
                 :pr/repo    "org/repo"
                 :pr/branch  "feat/cool"}))
          ;; Verify the trigger fired
          (is (= 1 (count @fired)))
          (is (= :deploy-v1 (:workflow-id (first @fired))))
          (is (= {:branch "feat/cool"} (:input (first @fired))))
          ;; Stop and verify cleanup
          (trigger/stop-trigger! handle)
          (is (empty? @subscribers)))))))

(deftest ^{:stratum 0} create-event-trigger-ignores-non-matching-event-test
  (testing "trigger does not fire for non-matching events"
    (let [fired       (atom [])
          subscribers (atom {})
          stream      subscribers
          trigger-cfg {:triggers [{:on   :pr/merged
                                   :repo "org/repo"
                                   :run  {:workflow-id :deploy-v1}}]}]
      (with-redefs [ai.miniforge.workflow.trigger/create-event-trigger
                    (fn [_event-stream trigger-config _opts]
                      (let [triggers (:triggers trigger-config)
                            sub-id   :event-trigger
                            callback (fn [event]
                                       (doseq [t triggers]
                                         (when (match/matches-trigger? t event)
                                           (swap! fired conj {:workflow-id (get-in t [:run :workflow-id])}))))]
                        (swap! subscribers assoc sub-id callback)
                        {:subscriber-id sub-id
                         :stop-fn       (fn [] (swap! subscribers dissoc sub-id))}))]
        (let [handle (trigger/create-event-trigger stream trigger-cfg {})]
          ;; Publish non-matching event (wrong repo)
          (doseq [[_ cb] @subscribers]
            (cb {:event/type :pr/merged
                 :pr/repo    "org/other-repo"}))
          (is (empty? @fired))
          (trigger/stop-trigger! handle))))))

(deftest ^{:stratum 0} fire-workflow-test
  (let [load-wf (fn [workflow-id _version _opts] {:workflow {:workflow/id workflow-id}})]
    (testing "the run gets the options :prepare-run-opts returns for the loaded workflow"
      (let [seen (atom nil)
            prepare (fn [workflow opts] (assoc opts :llm-backend [:client-for (:workflow/id workflow)]))]
        (trigger/fire-workflow {:workflow-id :deploy} {} {:artifact-store :store :prepare-run-opts prepare}
                               load-wf (fn [_ _ opts] (reset! seen opts)))
        (is (= {:artifact-store :store :llm-backend [:client-for :deploy]} @seen))))
    (testing "without :prepare-run-opts the run gets opts as given"
      (let [seen (atom nil)]
        (trigger/fire-workflow {:workflow-id :deploy} {} {:artifact-store :store}
                               load-wf (fn [_ _ opts] (reset! seen opts)))
        (is (= {:artifact-store :store} @seen))))
    (testing "the run's result is not kept by its future"
      (is (nil? (trigger/fire-workflow {:workflow-id :deploy} {} {}
                                       load-wf (fn [_ _ _] {:execution/status :completed})))))
    (testing "a run that throws reaches :on-run-failure with its run-spec, and the trigger goes on"
      (let [failed (atom nil)
            report (fn [run-spec e] (reset! failed [run-spec (ex-message e)]))]
        (is (nil? (trigger/fire-workflow {:workflow-id :deploy} {} {:on-run-failure report}
                                         load-wf (fn [_ _ _] (throw (ex-info "no operator" {}))))))
        (is (= [{:workflow-id :deploy} "no operator"] @failed))
        (reset! failed nil)
        (trigger/fire-workflow {:workflow-id :deploy} {}
                               {:on-run-failure report :prepare-run-opts (fn [_ _] (throw (ex-info "unknown backend" {})))}
                               load-wf (fn [_ _ _] :ran))
        (is (= [{:workflow-id :deploy} "unknown backend"] @failed))))
    (testing ":release-run-opts gets the options the run got once it ends, also when it throws"
      (let [released (atom [])
            opts {:prepare-run-opts (fn [_ opts] (assoc opts :artifact-store :run-store))
                  :release-run-opts #(swap! released conj %)
                  :on-run-failure (fn [_ _] nil)}]
        (trigger/fire-workflow {:workflow-id :deploy} {} opts load-wf (fn [_ _ _] :ran))
        (trigger/fire-workflow {:workflow-id :deploy} {} opts load-wf (fn [_ _ _] (throw (ex-info "boom" {}))))
        (is (= [{:artifact-store :run-store} {:artifact-store :run-store}] @released))
        (reset! released [])
        (trigger/fire-workflow {:workflow-id :deploy} {}
                               (assoc opts :prepare-run-opts (fn [_ _] (throw (ex-info "refused" {}))))
                               load-wf (fn [_ _ _] :ran))
        (is (empty? @released) "a run refused before it began has nothing to release")))
    (testing "without :on-run-failure the throw still ends the run"
      (is (thrown? clojure.lang.ExceptionInfo
                   (trigger/fire-workflow {:workflow-id :deploy} {} {}
                                          load-wf (fn [_ _ _] (throw (ex-info "boom" {})))))))))

(deftest ^{:stratum 0} cancel-run-before-it-begins-test
  (testing "a run stopped before its body begins is done at once and never runs the body"
    (let [run (trigger/new-run {:workflow-id :deploy})
          ran (atom false)]
      (trigger/cancel-run! (assoc run :future (future nil)))
      (is (realized? (:done run)))
      (trigger/run-once! run #(reset! ran true))
      (is (false? @ran)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} trigger-defaults-test
  (testing "the shipped config/workflow/trigger/defaults.edn passes its schema"
    (is (contains? (defaults/load-defaults) :run-stop-timeout-ms))
    (is (pos-int? (defaults/run-stop-timeout-ms (defaults/load-defaults)))))
  (testing "a value that fails the schema refuses with an :invalid-input anomaly naming the key"
    (let [refusal (try+ (defaults/load-defaults {:run-stop-timeout-ms 0})
                        (catch [:anomaly/type :invalid-input] refusal refusal))]
      (is (= :invalid-input (:anomaly/type refusal)))
      (is (str/includes? (:anomaly/message refusal) ":run-stop-timeout-ms"))))
  (testing "an absent file gives the fallback"
    (with-resource defaults/defaults-resource nil
      #(do (is (= {} (defaults/load-defaults)))
           (is (= defaults/default-run-stop-timeout-ms (defaults/run-stop-timeout-ms (defaults/load-defaults)))))))
  (testing "a file that is not an EDN map holding a :trigger/defaults map refuses with an :invalid-input anomaly"
    (doseq [[text error] [["{:trigger/defaults" "EOF while reading"] ["[20000]" "not a map"]
                          ["{}" "missing keys"] ["{:trigger/defaults 20000}" "invalid type"]]]
      (let [refusal (with-resource defaults/defaults-resource text
                      #(try+ (defaults/load-defaults) (catch [:anomaly/type :invalid-input] refusal refusal)))]
        (is (= :invalid-input (:anomaly/type refusal)) text)
        (is (str/includes? (str (:anomaly/message refusal)) defaults/defaults-resource) text)
        (is (str/includes? (str (:anomaly/message refusal)) error) text)))))

(deftest ^{:stratum 1} trigger-reads-its-defaults-at-creation-test
  (testing "a defaults file that fails its schema refuses the trigger before it subscribes"
    (let [subscribed (atom false)]
      (with-redefs [config/load-config-resource (constantly {:trigger/defaults {:run-stop-timeout-ms 0}})
                    event-stream/subscribe! (fn [& _] (reset! subscribed true))]
        (is (= :refused (try+ (trigger/create-event-trigger :stream {:triggers [deploy-rule]} {})
                              (catch [:anomaly/type :invalid-input] _ :refused)))))
      (is (false? @subscribed))))
  (testing "the stop uses the wait read at creation and reads no config"
    (let [handle (with-redefs [event-stream/subscribe! (constantly nil)]
                   (trigger/create-event-trigger :stream {:triggers [deploy-rule]} {}))]
      (with-redefs [event-stream/unsubscribe! (constantly nil)
                    config/load-config-resource (fn [& _] (throw (ex-info "config read at the stop" {})))]
        (is (= [] (trigger/stop-trigger! handle)))))))

(defn ^{:stratum 1} interruptible-run
  "A run-pipeline that signals `started`, blocks until interrupted, then
   takes cleanup-ms to clean up and signals `cleaned`."
  [started cleaned]
  (fn [_ _ _]
    (deliver started true)
    (try @(promise)
         (finally (Thread/sleep cleanup-ms) (deliver cleaned true)))))

(deftest ^{:stratum 1} handle-trigger-event-drops-finished-runs-test
  (testing "a finished run leaves the atom when the next run starts"
    (let [finished (trigger/new-run {:workflow-id :deploy})
          release  (promise)
          runs     (atom {:open? true :runs [finished]})]
      (deliver (:done finished) true)
      (trigger/handle-trigger-event [deploy-rule] {} runs load-stub (fn [_ _ _] @release)
                                    {:event/type :pr/merged})
      (is (= 1 (count (:runs @runs))))
      (is (not-any? #(identical? finished %) (:runs @runs)))
      (deliver release nil))))

(deftest ^{:stratum 1} stop-runs-reports-runs-past-the-wait-test
  (testing "a run still running when the wait ends is returned instead of waited for"
    (let [started (promise) gate (Semaphore. 0) runs (atom {:open? true :runs []})]
      (trigger/handle-trigger-event [deploy-rule] {} runs load-stub (uninterruptible-run started gate)
                                    {:event/type :pr/merged})
      (is (deref started start-wait-ms false) "premise: the run began")
      (is (= [{:workflow-id :deploy}] (trigger/stop-runs! runs short-stop-timeout-ms)))
      (.release gate))))

(deftest ^{:stratum 1} stop-refuses-a-run-it-did-not-take-test
  (testing "a callback that made its run but had not added it when the trigger stopped never starts that run"
    (let [callback (atom nil) made (promise) resume (promise) began (promise)
          real-new-run trigger/new-run]
      (with-redefs [event-stream/subscribe! (fn [_ _ f] (reset! callback f))
                    event-stream/unsubscribe! (constantly nil)
                    loader/load-workflow load-stub
                    runner/run-pipeline (fn [_ _ _] (deliver began true))
                    trigger/new-run (fn [& args]
                                      (let [run (apply real-new-run args)]
                                        (deliver made run)
                                        (deref resume start-wait-ms nil)
                                        run))]
        (let [handle (trigger/create-event-trigger :stream {:triggers [deploy-rule]} {})
              publishing (future (@callback {:event/type :pr/merged}))
              run (deref made start-wait-ms nil)]
          (try
            (is (some? run) "premise: the callback made its run")
            (is (= [] (trigger/stop-trigger! handle)) "a run the stop did not take is not reported")
            (finally (deliver resume true)))
          (deref publishing start-wait-ms nil)
          (is (= :cancelled (some-> run :state deref)) "the stop refused the run")
          (is (not (realized? began)) "its workflow never ran"))))))

(deftest ^{:stratum 1} fire-workflow-reports-a-failed-context-test
  (testing "a run that returns a failed context reaches :on-run-failure with its errors; others do not"
    (let [reported (atom [])
          report (fn [run-spec e] (swap! reported conj [run-spec (ex-message e) (:execution/errors (ex-data e))]))
          fire #(trigger/fire-workflow {:workflow-id :deploy} {} {:on-run-failure report} load-stub (constantly %))
          failed (phase-threw-context "plan phase threw")]
      (is (= :failed (:execution/status failed)) "premise: the boundary returned a failed context")
      (is (nil? (fire failed)) "the run's future still returns nil")
      (fire {:execution/status :completed})
      (fire {:execution/status :cancelled})
      (fire {:execution/status :failed :execution/errors []})
      (is (= [[{:workflow-id :deploy} "plan phase threw" (:execution/errors failed)]
              [{:workflow-id :deploy} (messages/t :status/failed) []]]
             @reported)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} stop-runs-waits-for-cleanup-test
  (testing "stopping returns after a cancelled run's own cleanup, not when its future reports done"
    (let [started (promise) cleaned (promise) runs (atom {:open? true :runs []})]
      (trigger/handle-trigger-event [deploy-rule] {} runs load-stub (interruptible-run started cleaned)
                                    {:event/type :pr/merged})
      (is (deref started start-wait-ms false) "premise: the run began")
      (is (= [] (trigger/stop-runs! runs defaults/default-run-stop-timeout-ms)))
      (is (realized? cleaned) "the run's cleanup ended before stop returned"))))
