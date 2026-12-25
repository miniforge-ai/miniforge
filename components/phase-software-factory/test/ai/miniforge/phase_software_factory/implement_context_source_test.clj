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
(ns ai.miniforge.phase-software-factory.implement-context-source-test
  "Where implement takes its context pack and files from. A governed run's
   host worktree is a placeholder cut on the host; implement builds its
   context pack there only when it is at the commit the capsule's clean
   workspace is at, and otherwise reads the files in scope from the
   capsule. The capsule is a fake `:execution/execute-fn` and the host
   worktree's commit a stub of `host-head`; the integration test in
   projects/miniforge reads a real host repository."
  (:require
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.phase-software-factory.implement :as implement]
   [ai.miniforge.phase-software-factory.implement-context :as impl-context]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.loader :as loader]
   [ai.miniforge.response.interface :as response]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private host-sha
  "The commit the host placeholder is checked out at."
  (apply str (repeat 40 "b")))

(def ^{:stratum 0} ^:private task-a-sha
  "The commit of the parent task's branch the capsule was cloned at."
  (apply str (repeat 40 "a")))

(defn- ^{:stratum 0} capsule
  "A fake capsule exec at commit `head`, with `status` its porcelain status.
   A nil `head` makes rev-parse fail. Records each command in `calls`."
  [calls head status]
  (fn [_executor _env-id command _opts]
    (swap! calls conj command)
    (cond
      (= command "git rev-parse HEAD")
      (if head
        {:data {:exit-code 0 :stdout (str head "\n")}}
        {:data {:exit-code 128 :stdout ""}})

      (= command "git status --porcelain")
      {:data {:exit-code 0 :stdout status}}

      (str/starts-with? command "cat ")
      {:data {:exit-code 0 :stdout "(ns a) ;; capsule"}}

      :else {:data {:exit-code 1 :stdout ""}})))

(defn- ^{:stratum 0} governed-ctx
  [worktree-path execute-fn]
  {:execution/id (random-uuid)
   :execution/environment-id "capsule-env"
   :execution/executor ::capsule
   :execution/execute-fn execute-fn
   :execution/capsule-workdir "/workspace"
   :execution/worktree-path worktree-path
   :execution/input {:description "Change a" :title "Change a" :intent "testing"
                     :context {:files-in-scope ["src/a.clj"]}}
   :execution/metrics {:tokens 0 :duration-ms 0}})

(defn- ^{:stratum 0} build-task
  "build-implement-task over `ctx` with the host worktree at `host` and
   its context pack faked. Returns its result and whether the host pack
   was built."
  [ctx host]
  (let [built? (atom false)]
    (with-redefs [impl-context/host-head (constantly host)
                  impl-context/build-context-pack
                  (fn [_ _]
                    (reset! built? true)
                    {:existing-files [{:path "src/a.clj" :content "(ns a) ;; host"}]})]
      (assoc (implement/build-implement-task ctx) :host-pack-built? @built?))))

(deftest ^{:stratum 0} test-a-local-run-uses-its-worktree
  (testing "given no capsule → the worktree, which is the workspace, and no git runs"
    (with-redefs [impl-context/host-head (fn [_] (throw (ex-info "no host git expected" {})))]
      (is (= :worktree (impl-context/context-source {:execution/worktree-path "/w"} "/w"))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} source
  "context-source for a host worktree at `host` and the capsule `execute-fn`."
  [host execute-fn]
  (with-redefs [impl-context/host-head (constantly host)]
    (impl-context/context-source (governed-ctx "/host/worktree" execute-fn) "/host/worktree")))

(deftest ^{:stratum 1} test-a-chained-task-reads-its-files-from-the-capsule
  (testing "given task B's placeholder at the host's commit and its capsule
            at task A's → no host pack, and B's files come from the capsule"
    (let [calls (atom [])
          ctx (governed-ctx "/host/worktree" (capsule calls task-a-sha ""))
          {:keys [task context-source host-pack-built?]} (build-task ctx host-sha)]
      (is (= :capsule context-source))
      (is (not host-pack-built?))
      (is (= ["(ns a) ;; capsule"] (map :content (:task/existing-files task))))
      (is (some #(str/starts-with? % "cat ") @calls)))))

(deftest ^{:stratum 1} test-implement-records-and-reports-its-context-source
  (let [logged (atom [])
        enter (fn [ctx]
                (with-redefs [impl-context/host-head (constantly host-sha)
                              agent/create-implementer (fn [_] {:type :mock-implementer})
                              agent/invoke (fn [_ _ _]
                                             (response/success {:code/files []} {:tokens 1 :duration-ms 1}))
                              agent/curate-implement-output (fn [{:keys [implementer-result]}]
                                                              (response/success (:output implementer-result)
                                                                                {:metrics (:metrics implementer-result)}))
                              log/warn (fn [_ _ event data]
                                         (when (= :implement/context-from-capsule event)
                                           (swap! logged conj data)))]
                  ((:enter (phase/get-phase-interceptor {:phase :implement}))
                   (assoc ctx :phase-config {:phase :implement}))))
        first-entry (enter (governed-ctx "/host/worktree" (capsule (atom []) task-a-sha "")))]
    (testing "given a capsule source → it is carried for later attempts and travels with the result"
      (is (= :capsule (:execution/context-source first-entry)))
      (is (= :capsule (get-in first-entry [:phase :result :output :code/context-source]))))
    (testing "given no repository index → one warning, from the catalog, and none on a later attempt"
      (is (= 1 (count @logged)))
      (is (not (str/blank? (:message (first @logged)))))
      (enter (assoc (governed-ctx "/host/worktree" (capsule (atom []) task-a-sha ""))
                    :execution/context-source :capsule))
      (is (= 1 (count @logged)) "a later attempt reuses the decision without a second warning"))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-placeholder-at-the-capsule-s-commit-gives-the-host-pack
  (let [ctx (governed-ctx "/host/worktree" (capsule (atom []) host-sha ""))]
    (testing "given a placeholder at the clean capsule's commit → the worktree,
              since it holds what the capsule holds"
      (is (= :worktree (source host-sha (capsule (atom []) host-sha "")))))
    (testing "given the same → implement builds its context pack there"
      (let [{:keys [task context-source host-pack-built?]} (build-task ctx host-sha)]
        (is (= :worktree context-source))
        (is host-pack-built?)
        (is (= ["(ns a) ;; host"] (map :content (:task/existing-files task))))))))

(deftest ^{:stratum 2} test-a-commit-either-side-cannot-read-is-not-equal
  (testing "given a host worktree git cannot read, as a placeholder with no base commit → the capsule"
    (is (= :capsule (source nil (capsule (atom []) host-sha "")))))
  (testing "given a capsule whose rev-parse fails → the capsule"
    (is (= :capsule (source host-sha (capsule (atom []) nil "")))))
  (testing "given a capsule with uncommitted changes, which holds more than its commit → the capsule"
    (is (= :capsule (source host-sha (capsule (atom []) host-sha " M src/a.clj\n")))))
  (testing "given a capsule exec that throws → the capsule"
    (is (= :capsule (source host-sha (fn [& _] (throw (ex-info "exec failed" {}))))))))

(deftest ^{:stratum 2} test-an-interrupt-or-an-error-from-git-propagates
  (let [interrupt  #(throw (ex-info "exec stopped" {} (InterruptedException. "run cancelled")))
        outcome    (fn [f] (let [o (try+ (f) :returned
                                         (catch InterruptedException _ :interrupted))]
                             ;; Read before any `is`, which clears the flag.
                             [o (Thread/interrupted)]))]
    (testing "given a capsule exec that throws an ex-info caused by an interrupt →
              the interrupt propagates, with the thread's flag set"
      (is (= [:interrupted true] (outcome #(source host-sha (fn [& _] (interrupt)))))))
    (testing "given a host git that throws an ex-info caused by an interrupt → the same"
      (is (= [:interrupted true]
             (outcome #(with-redefs [shell/sh (fn [& _] (interrupt))]
                         (impl-context/host-head "/host/worktree"))))))
    (testing "given a capsule exec or a host git that throws an Error → it propagates"
      (is (thrown? StackOverflowError (source host-sha (fn [& _] (throw (StackOverflowError.))))))
      (is (thrown? StackOverflowError (with-redefs [shell/sh (fn [& _] (throw (StackOverflowError.)))]
                                        (impl-context/host-head "/host/worktree")))))
    (testing "given a host git that throws an ordinary exception → none"
      (is (nil? (with-redefs [shell/sh (fn [& _] (throw (ex-info "no git" {})))]
                  (impl-context/host-head "/host/worktree")))))))

(use-fixtures :each
  (fn [f]
    (phase/reset-phase-loader!)
    (try
      (binding [loader/phase-loader-config-resource "config/phase/test-support-namespaces.edn"]
        (f))
      (finally
        (phase/reset-phase-loader!)))))
