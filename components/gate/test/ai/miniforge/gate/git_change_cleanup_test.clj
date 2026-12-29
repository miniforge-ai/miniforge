;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.gate.git-change-cleanup-test
  "A cleanup command through `git-change/cleanup!`, with
   `subprocess/run-bounded` stubbed: it runs under its own bound, outside
   the `failing-closed` watch, so how it ends never changes a gate's
   verdict, and any ending but exit 0 is logged."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-fixtures :refer [at-top deadlines ended exited host-ctx]]
            [ai.miniforge.gate.lint.base :as base]
            [ai.miniforge.gate.messages :as messages]
            [ai.miniforge.gate.timeouts-config :as timeouts-config]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private read-ms
  "A read deadline the shipped file does not set."
  4321)

(def ^{:stratum 0} ^:private cleanup-ms
  "A cleanup bound the shipped file does not set, unlike `read-ms`."
  1234)

(def ^{:stratum 0} ^:private export-dir
  "Where the stand-in export says it wrote the base tree."
  "/export")

(def ^{:stratum 0} ^:private findings
  "What the check under test gives: a denial of its own."
  {:passed? false :errors [{:type :lint-finding :message "a.clj:1: unused"}]})

(defn- ^{:stratum 0} removing-with
  "A stand-in for `subprocess/run-bounded` that records [argv opts] in SEEN,
   answers the removal with REMOVAL and every other command, the export
   among them, with an exit 0 printing DIR. The checkout is its
   repository's top, and that read is not recorded."
  [seen removal dir]
  (at-top (fn [argv opts]
            (swap! seen conj [argv opts])
            (if (= "rm" (first argv))
              removal
              (exited 0 dir)))))

(defn- ^{:stratum 0} exporting-check
  "A gate check that uses the base export, then gives RESULT."
  [result _artifact ctx]
  (base/with-base-tree ctx "base" (fn [export] @export result)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} checked-with-removal
  "[result entries seen] of a check that uses the base export and gives
   `findings`, wrapped in `failing-closed`, when the export's removal ends
   with REMOVAL."
  [removal]
  (let [[logger entries] (log/collecting-logger)
        seen             (atom [])
        closed           (git-change/failing-closed (partial exporting-check findings)
                                                    :test-unfinished :lint/git-unfinished)]
    (with-redefs [timeouts-config/timeouts (deadlines {:gate/git-timeout-ms     read-ms
                                                       :gate/cleanup-timeout-ms cleanup-ms})
                  subprocess/run-bounded   (removing-with seen removal export-dir)]
      [(closed {} (assoc host-ctx :execution/logger logger)) @entries @seen])))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-cleanup-that-does-not-succeed-leaves-the-verdict
  (testing "given a check with findings whose export removal times out, exits nonzero or cannot start → the check's own result, and one cleanup-failed entry"
    (doseq [removal [(ended :timed-out) (exited 1 "") {:outcome :not-started}]]
      (let [[result entries] (checked-with-removal removal)]
        (is (= findings result) (pr-str removal))
        (is (= [:gate/cleanup-failed] (mapv :log/event entries)) (pr-str removal)))))
  (testing "given a removal that exits 0 → the check's own result, and nothing logged"
    (let [[result entries] (checked-with-removal (exited 0 ""))]
      (is (= findings result))
      (is (empty? entries)))))

(deftest ^{:stratum 2} test-a-cleanup-runs-under-its-own-bound
  (testing "given a removal stopped at its bound → it ran under the cleanup bound, the export under the read deadline, and the entry names the bound"
    (let [[_ entries seen] (checked-with-removal (ended :timed-out))
          bound-of         (into {} (map (fn [[argv opts]] [(first argv) (:timeout-ms opts)])) seen)]
      (is (= {"sh" read-ms "rm" cleanup-ms} bound-of))
      (is (str/includes? (:log/message (first entries))
                         (messages/t :git-change/timed-out {:timeout-ms cleanup-ms}))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
