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
(ns ai.miniforge.pipeline-run-store.result-test
  "What a stage produced, on disk: a later owner finds it, and one that was
   lost or changed is refused."
  (:require
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.pipeline-run-store.interface :as run-store]
   [ai.miniforge.pipeline-run-store.run-fixtures :refer [at later stage-id start]]
   [ai.miniforge.pipeline-run-store.store-fixtures :refer [*dir* in-own-directory reason store wanted]]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute PosixFilePermissions]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} other-plan
  (plan/admit {:request/key      "other"
               :request/pipeline {:pipeline/name   "Other"
                                  :pipeline/stages [{:stage/name "Extract" :stage/family :extract}]}}
              nil))

(def ^{:stratum 0} produced
  {:status  :completed
   :records (list {:id 1 :note "ö" :seen at} {:id 2 :score 1.5M :tags #{1 1.0 at (Date/from at)}})
   :cursor  {:cursor/type :offset :cursor/value 2}})

(defn- ^{:stratum 0} extract
  "The id of the stage named Extract in `state`."
  [state]
  (some (fn [[id {:stage/keys [name]}]] (when (= "Extract" name) id)) (:run/stages state)))

(defn- ^{:stratum 0} run-directory
  "Where the store keeps the results of `state`'s run, whatever execution."
  [state]
  (io/file *dir* ".runs" "results" (str (get-in state [:run/plan :plan/run-id]))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} result-files [state]
  (filter #(.endsWith (.getName %) ".edn") (file-seq (run-directory state))))

(defn- ^{:stratum 1} extracting
  "A new run from `options`, owned, with Extract running."
  [options]
  (let [owned (run-store/start-run! (store) (merge wanted options))]
    (run-store/update-run! owned #(start % (extract %)))
    owned))

(defn- ^{:stratum 1} end!
  "End the attempt that `state` has running at Extract with `result`."
  [owned state result]
  (run-store/end-attempt! owned (run-store/running-attempt state (extract state))
                          {:outcome :succeeded :children [] :at later :result result}))

(defn- ^{:stratum 1} read! [state]
  (run-store/stage-result (store) state (extract state)))

(defn- ^{:stratum 1} end-without-time!
  "Try to end the attempt that `state` has running at Extract, but leave out
   when. Its result is stored, and its end is refused."
  [owned state]
  (run-store/end-attempt! owned (run-store/running-attempt state (extract state))
                          {:outcome :succeeded :children [] :result produced}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-later-owner-reads-what-a-stage-produced
  (let [first-owner (extracting {})]
    (end! first-owner (run-store/current-state first-owner) produced)
    (run-store/release-run! first-owner)
    (let [owned (run-store/resume-run! (store) wanted)
          state (run-store/current-state owned)]
      (is (= :completed (get-in state [:run/stages (extract state) :stage/status])))
      (is (= produced (read! state)))
      (is (nil? (run-store/stage-result (store) state (stage-id "Check"))))
      (run-store/release-run! owned))))

(deftest ^{:stratum 2} test-ended-stages-are-read-in-the-order-they-ended
  (let [first-owner (extracting {})
        extracted   (extract (run-store/current-state first-owner))
        checked     (stage-id "Check")]
    (is (= [] (run-store/ended-results first-owner)))
    (end! first-owner (run-store/current-state first-owner) produced)
    (is (= [[extracted produced]] (run-store/ended-results first-owner)))
    (run-store/update-run! first-owner #(run-store/start-attempt % checked {:repeatable? false :at later}))
    (run-store/release-run! first-owner)
    (let [owned (run-store/resume-run! (store) wanted)]
      (testing "a stage that ended unknown has no result"
        (is (= [[extracted produced] [checked nil]] (run-store/ended-results owned))))
      (testing "one result that cannot be read is an anomaly, not a gap"
        (io/delete-file (first (result-files (run-store/current-state owned))))
        (is (= [:unavailable :result/not-as-recorded] (reason (run-store/ended-results owned)))))
      (run-store/release-run! owned))))

(deftest ^{:stratum 2} test-a-result-that-cannot-be-stored-ends-nothing
  (let [owned  (extracting {})
        before (run-store/current-state owned)]
    (doseq [value [inc ##NaN (Object.)]]
      (is (= [:invalid-input :result/not-storable]
             (reason (end! owned before (assoc produced :records [{:value value}]))))))
    (testing "nor does one in a directory that takes no file"
      (let [directory (io/file (run-directory before) (str (:run/execution-id before)))
            allow!    #(Files/setPosixFilePermissions (.toPath directory) (PosixFilePermissions/fromString %))]
        (allow! "r-x------")
        (is (= [:unavailable :result/not-written] (reason (end! owned before produced))))
        (allow! "rwx------")))
    (testing "nor does one where a file has the directory's place"
      (let [directory (io/file (run-directory before) (str (:run/execution-id before)))]
        (fs/delete-tree directory)
        (spit directory "a file")
        (is (= [:unavailable :result/not-written] (reason (end! owned before produced))))
        (io/delete-file directory)))
    (is (= before (run-store/current-state owned)))
    (is (empty? (result-files before)))
    (is (= 1 (count (:run/ended-stages (end! owned before produced)))))
    (run-store/release-run! owned)))

(deftest ^{:stratum 2} test-an-attempt-whose-end-was-not-recorded-can-end-again
  (let [corrected (assoc produced :records [{:id 3}])
        states    (.toPath (io/file *dir* ".runs" "runs"))
        allow!    #(Files/setPosixFilePermissions states (PosixFilePermissions/fromString %))
        unwritten (fn [owned state]
                    (allow! "r-x------")
                    (try (end! owned state produced)
                         (finally (allow! "rwx------"))))]
    (doseq [[why failed-end refused] [["the state could not be written" unwritten :unavailable]
                                      ["the end had no time" end-without-time! :invalid-input]]]
      (testing (str "its result was stored, but " why)
        (let [owned  (extracting {:replace? true})
              before (run-store/current-state owned)]
          (is (= refused (:anomaly/type (failed-end owned before))))
          (is (= before (run-store/current-state owned)))
          (is (= 1 (count (result-files before))))
          (is (= corrected (read! (end! owned before corrected))))
          (run-store/release-run! owned))))))

(deftest ^{:stratum 2} test-an-attempt-that-is-not-running-stores-nothing
  (let [first-owner (extracting {})
        stale       (run-store/current-state first-owner)
        _           (run-store/release-run! first-owner)
        owned       (run-store/resume-run! (store) wanted)]
    (run-store/update-run! owned #(start % (extract %)))
    (is (= [:conflict :state/attempt-stale] (reason (end! owned stale produced))))
    (is (empty? (result-files stale)))
    (run-store/release-run! owned)))

(deftest ^{:stratum 2} test-an-attempt-of-a-replaced-execution-stores-nothing
  (let [first-owner (extracting {})
        replaced    (run-store/current-state first-owner)
        _           (run-store/release-run! first-owner)
        owned       (extracting {:replace? true})]
    (is (= [:conflict :state/attempt-stale] (reason (end! owned replaced produced))))
    (is (empty? (result-files (run-store/current-state owned))))
    (run-store/release-run! owned)))

(deftest ^{:stratum 2} test-a-lost-or-changed-result-is-refused
  (let [owned (extracting {})
        state (end! owned (run-store/current-state owned) produced)
        file  (first (result-files state))
        text  (slurp file)]
    (doseq [[was now] [[":id 1" ":id 3"] ["1.0" ""] [":seen #mf/instant" ":seen #inst"]]]
      (is (not= text (.replace text was now)))
      (spit file (.replace text was now))
      (is (= [:unavailable :result/not-as-recorded] (reason (read! state))))
      (is (= {:file (.getPath (.getParentFile (.getParentFile file))) :newest-revision 1}
             (select-keys (:anomaly/data (read! state)) [:file :newest-revision]))))
    (spit file (subs text 0 40))
    (is (= [:unavailable :result/unreadable] (reason (read! state))))
    (io/delete-file file)
    (testing "also when its sole record is gone"
      (is (= [:unavailable :result/not-as-recorded] (reason (read! state))))
      (is (= {:file (.getPath (.getParentFile (.getParentFile file)))}
             (select-keys (:anomaly/data (read! state)) [:file :newest-revision]))))
    (run-store/release-run! owned)))

(deftest ^{:stratum 2} test-a-refusal-names-the-record-that-does-not-fit
  (doseq [[why damage! problem revision] [["is missing" io/delete-file :history/missing-record 1]
                                          ["was changed" #(spit % (.replace (slurp %) ":id 1" ":id 3"))
                                           :history/broken-chain 2]]]
    (testing (str "the first of an attempt's two records " why)
      (let [owned  (extracting {:replace? true})
            before (run-store/current-state owned)
            _      (end-without-time! owned before)
            state  (end! owned before produced)
            files  (vec (sort (result-files state)))]
        (damage! (first files))
        (is (= {:refusal/reason :result/unreadable
                :stage          (extract state)
                :attempt        1
                :file           (.getPath (nth files (dec revision)))
                :detail         problem
                :revision       revision}
               (:anomaly/data (read! state))))
        (run-store/release-run! owned)))))

(deftest ^{:stratum 2} test-a-new-run-deletes-only-the-results-it-replaces
  (let [finished (fn [options]
                   (let [owned (extracting options)
                         state (end! owned (run-store/current-state owned) produced)]
                     (run-store/release-run! owned)
                     state))
        other    (finished {:plan other-plan})
        replaced (finished {})
        current  (finished {:replace? true})]
    (is (= [produced produced] (map read! [other current])))
    (is (= 1 (count (result-files current))))
    (is (= [:unavailable :result/not-as-recorded] (reason (read! replaced))))
    (testing "what it cannot delete does not stop it, and the run after it deletes that"
      (let [directory (.toPath (.getParentFile (first (result-files current))))
            allow!    #(Files/setPosixFilePermissions directory (PosixFilePermissions/fromString %))
            _         (allow! "r-x------")
            next-run  (finished {:replace? true})]
        (is (= [produced produced] (map read! [current next-run])))
        (allow! "rwx------")
        (let [last-run (finished {:replace? true})]
          (is (= [produced produced] (map read! [other last-run])))
          (is (= 1 (count (result-files last-run)))))))))

(use-fixtures :each in-own-directory)

(comment
  (extracting {}))
