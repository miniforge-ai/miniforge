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
(ns ai.miniforge.pipeline-run-store.store-test
  "Runs on disk: who may claim one, what a later owner finds, and what a
   file that cannot be read or written does. Claims from another process
   are the durability gate's."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.pipeline-run-store.interface :as run-store]
   [ai.miniforge.pipeline-run-store.refusal :refer [explained]]
   [ai.miniforge.pipeline-run-store.run-fixtures
    :refer [admitted child-of-extract finish later stage-id start]]
   [ai.miniforge.pipeline-run-store.store-fixtures
    :refer [*dir* in-own-directory reason run-id store wanted]]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute PosixFilePermissions]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} extracted
  "`state` after Extract completed and spawned a stage."
  [state]
  (-> state
      (start (stage-id "Extract"))
      (finish (stage-id "Extract") :succeeded [(child-of-extract "Notes #1")])))

(defn- ^{:stratum 0} ended [state]
  (-> state
      (start (stage-id "Extract"))
      (finish (stage-id "Extract") :permanent-failure)
      (run-store/end-run {:status :failed :at later})))

(defn- ^{:stratum 0} record-file
  "The one file that holds a run's state."
  []
  (first (filter #(.endsWith (.getName %) ".edn") (file-seq (io/file *dir* ".runs" "runs")))))

(deftest ^{:stratum 0} test-a-run-has-one-owner-at-a-time
  (let [owner (run-store/start-run! (store) wanted)]
    (is (= [[:conflict :store/run-owned] [:conflict :store/run-owned]]
           (map reason [(run-store/start-run! (store) (assoc wanted :replace? true))
                        (run-store/resume-run! (store) wanted)])))
    (testing "releasing twice does not release the next owner's claim"
      (run-store/release-run! owner)
      (let [next-owner (run-store/resume-run! (store) wanted)]
        (run-store/release-run! owner)
        (is (= [:conflict :store/run-owned] (reason (run-store/resume-run! (store) wanted))))
        (run-store/release-run! next-owner)))))

(deftest ^{:stratum 0} test-where-a-lock-may-land
  (let [elsewhere (io/file *dir* "elsewhere")
        lock      (io/file *dir* ".runs" "owners" (str run-id ".lock"))]
    (run-store/release-run! (run-store/start-run! (store) wanted))
    (testing "the store's directories are private to their owner"
      (is (= "rwx------" (PosixFilePermissions/toString
                          (Files/getPosixFilePermissions (.toPath (io/file *dir* ".runs"))
                                                         (into-array java.nio.file.LinkOption []))))))
    (testing "a symbolic link in a lock's place is refused"
      (io/delete-file lock)
      (Files/createSymbolicLink (.toPath lock) (.toPath elsewhere) (into-array FileAttribute []))
      (is (= [:unavailable :store/lock-failed] (reason (run-store/resume-run! (store) wanted))))
      (is (not (.exists elsewhere))))))

(deftest ^{:stratum 0} test-only-an-admitted-plan-names-a-run
  (run-store/release-run! (run-store/start-run! (store) wanted))
  (let [files #(set (map str (file-seq *dir*)))
        before (files)]
    (doseq [plan  [nil {}
                   ;; A lookup of a keyword in this one throws.
                   (sorted-map 0 :invalid)
                   (assoc admitted :plan/run-id (str "../owners/" run-id))
                   (assoc admitted :plan/run-id (random-uuid))
                   (assoc-in admitted [:plan/stages 0 :stage/name] "Other")]
            claim [run-store/start-run! run-store/resume-run!]]
      (is (= [:invalid-input :store/not-a-plan] (reason (claim (store) (assoc wanted :plan plan))))))
    (is (= before (files)))))

(deftest ^{:stratum 0} test-a-refusal-keeps-a-write-the-ledger-could-not-undo
  (let [undo    {:ledger/key [run-id] :ledger/detail :ledger/undo-failed}
        written (anomaly/anomaly :unavailable "The write failed."
                                 {:ledger/key [run-id] :ledger/detail :ledger/write-failed :ledger/undo undo})
        refused (explained :result/not-written {:stage "Extract" :attempt 1} written)]
    (is (= [:unavailable undo [run-id]]
           [(:anomaly/type refused) (get-in refused [:anomaly/data :undo]) (get-in refused [:anomaly/data :file])]))
    (is (not (contains? (:anomaly/data (explained :result/not-written {:stage "Extract" :attempt 1}
                                                  (update written :anomaly/data dissoc :ledger/undo)))
                        :undo)))))

(deftest ^{:stratum 0} test-a-record-that-lost-its-state-is-kept
  (let [runs (ledger-store/file-ledger (io/file *dir* ".runs" "runs"))]
    (is (nil? (run-store/run-state (store) run-id)))
    (is (= 1 (:ledger/revision (ledger/write-entry! runs [run-id] nil nil))))
    (is (= (repeat 2 [:unavailable :record/not-a-state])
           (map reason [(run-store/run-state (store) run-id) (run-store/start-run! (store) wanted)])))
    (is (= 1 (:ledger/revision (ledger/read-entry runs [run-id]))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-later-owner-goes-on-with-the-run
  (let [first-owner  (run-store/start-run! (store) wanted)
        left         (run-store/update-run! first-owner extracted)
        _            (run-store/release-run! first-owner)
        second-owner (run-store/resume-run! (store) wanted)
        found        (run-store/current-state second-owner)]
    (is (= (dissoc left :run/owner) (dissoc found :run/owner)))
    (is (= [1 2] (map (comp :owner/epoch :run/owner) [left found])))
    (is (= found (run-store/run-state (store) run-id)))
    (testing "and the first owner can record nothing more"
      (is (= [:conflict :store/run-released]
             (reason (run-store/update-run! first-owner #(start % (:stage/id (child-of-extract "Notes #1")))))))
      (is (= found (run-store/run-state (store) run-id))))
    (run-store/release-run! second-owner)))

(deftest ^{:stratum 1} test-a-released-run-takes-no-more-changes
  (let [owner  (run-store/start-run! (store) wanted)
        before (run-store/current-state owner)]
    (run-store/release-run! owner)
    (testing "although nobody has claimed it since"
      (is (= [:conflict :store/run-released] (reason (run-store/update-run! owner extracted))))
      (is (= before (run-store/run-state (store) run-id))))))

(deftest ^{:stratum 1} test-a-run-written-by-another-takes-no-more-changes
  (testing "an owner whose lock did not keep another write out"
    (let [owner  (run-store/start-run! (store) wanted)
          before (slurp (record-file))
          _      (run-store/update-run! owner extracted)
          _      (spit (record-file) before)]
      (is (= [:conflict :record/owner-replaced]
             (reason (run-store/update-run! owner #(start % (:stage/id (child-of-extract "Notes #1")))))))
      (is (= before (slurp (record-file))))
      (run-store/release-run! owner))))

(deftest ^{:stratum 1} test-a-new-run-replaces-only-what-nobody-would-resume
  (let [start-run  #(run-store/start-run! (store) (merge wanted %))
        execution  (comp :run/execution-id run-store/current-state)
        untouched  (start-run {})
        _          (run-store/release-run! untouched)
        unfinished (start-run {})
        _          (run-store/update-run! unfinished #(start % (stage-id "Extract")))
        _          (run-store/release-run! unfinished)
        refused    (start-run {})
        replaced   (start-run {:replace? true})
        _          (run-store/update-run! replaced ended)
        _          (run-store/release-run! replaced)
        after-end  (start-run {})]
    (is (= [:conflict :store/run-unfinished] (reason refused)))
    (is (apply distinct? (map execution [untouched unfinished replaced after-end])))
    (run-store/release-run! after-end)))

(deftest ^{:stratum 1} test-what-cannot-be-resumed
  (let [resume     #(reason (run-store/resume-run! (store) (merge wanted %)))
        other-plan (assoc-in admitted [:plan/hashes :environment] (apply str (repeat 64 "0")))]
    (is (= [:not-found :store/run-unknown] (resume {})))
    (run-store/release-run! (run-store/start-run! (store) wanted))
    (is (= [:conflict :store/plan-changed] (resume {:plan other-plan})))
    (is (= [:conflict :store/implementation-changed] (resume {:implementation {:runner/version 2}})))
    (testing "each refusal gives the claim up, so the run can still be resumed"
      (let [owner (run-store/resume-run! (store) wanted)]
        (run-store/update-run! owner ended)
        (run-store/release-run! owner)))
    (is (= [:conflict :state/run-ended] (resume {})))))

(deftest ^{:stratum 1} test-a-state-that-cannot-be-read-stops-everything
  (run-store/release-run! (run-store/start-run! (store) wanted))
  (let [file    (record-file)
        written (slurp file)]
    (doseq [[expected text] {[:unavailable :record/unreadable]    (subs written 0 (quot (count written) 2))
                             [:unsupported :record/other-version] (.replace written ":run/state-version 1" ":run/state-version 2")}]
      (spit file text)
      (is (= (repeat 3 expected)
             (map reason [(run-store/run-state (store) run-id)
                          (run-store/resume-run! (store) wanted)
                          (run-store/start-run! (store) (assoc wanted :replace? true))])))
      (is (= text (slurp file))))))

(deftest ^{:stratum 1} test-a-refusal-names-the-file-and-the-problem
  (run-store/release-run! (run-store/start-run! (store) wanted))
  (let [written (slurp (record-file))
        others  (.replace written (str ":ledger/key [#uuid \"" run-id) (str ":ledger/key [#uuid \"" (random-uuid)))]
    (is (not= written others))
    (doseq [[text problem] [["{:cut" "EOF while reading"] [others ":ledger/misplaced-record"]]]
      (spit (record-file) text)
      (let [message (:anomaly/message (run-store/run-state (store) run-id))]
        (is (str/includes? message (.getPath (record-file))))
        (is (str/includes? message problem))))))

(deftest ^{:stratum 1} test-a-change-that-cannot-be-stored-does-not-happen
  (let [owner  (run-store/start-run! (store) wanted)
        before (run-store/current-state owner)
        runs   (.toPath (io/file *dir* ".runs" "runs"))
        allow! #(Files/setPosixFilePermissions runs (PosixFilePermissions/fromString %))]
    (testing "a state outside the schema"
      (is (= [:invalid-input :record/not-a-state]
             (reason (run-store/update-run! owner #(assoc % :run/status :lost))))))
    (testing "a directory that takes no new file"
      (allow! "r-x------")
      (is (= [:unavailable :record/not-written] (reason (run-store/update-run! owner extracted))))
      (allow! "rwx------"))
    (is (= before (run-store/current-state owner) (run-store/run-state (store) run-id)))
    (is (= 1 (count (:run/ended-stages (run-store/update-run! owner extracted)))))
    (run-store/release-run! owner)))

(deftest ^{:stratum 1} test-a-pending-interrupt-outlasts-a-write
  (let [owner (run-store/start-run! (store) wanted)
        _     (.interrupt (Thread/currentThread))
        state (run-store/update-run! owner extracted)
        kept? (Thread/interrupted)]
    (is (= 1 (count (:run/ended-stages state))))
    (is (true? kept?))
    (run-store/release-run! owner)))

(use-fixtures :each in-own-directory)

(comment
  (reason (run-store/run-state (store) run-id)))
