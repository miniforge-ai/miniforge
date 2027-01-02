;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.layout-replay-test
  (:require [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.event-stream.layout-reader :as reader]
            [ai.miniforge.event-stream.reader :as raw]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} file-stream [dir]
  (events/create-event-stream
   {:config {:observability {:event-sinks [{:type :file :base-dir (str dir)}]}}}))

(defn- ^{:stratum 0} archive! [dir id]
  (fs/create-dirs (fs/path dir "archived"))
  (fs/move (fs/path dir "live" (str id)) (fs/path dir "archived" (str id))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} complete! [dir id bundle]
  (let [stream (file-stream dir)
        event (events/workflow-completed stream id :completed 1)]
    (events/publish! stream (cond-> event bundle (assoc :workflow/evidence-bundle-id bundle)))
    (first (reader/event-files (events/workflow-events-dir dir id)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} tail-and-replay-restore-the-link-without-changing-raw-events
  (fs/with-temp-dir [dir {}]
    (let [id (random-uuid)
          bundle (random-uuid)
          file (complete! dir id bundle)
          typed (reader/read-event file)]
      (is (= (str bundle) (:workflow/evidence-bundle-id (events/read-event-file file))))
      (is (= bundle (:workflow/evidence-bundle-id typed)))
      (doseq [input [id (str id) (str/upper-case (str id))]]
        (is (= [typed] (events/read-layout-events dir input))))
      (archive! dir id)
      (doseq [input [id (str id) (str/upper-case (str id))]]
        (is (= [typed] (events/read-layout-events dir input)))))))

(deftest ^{:stratum 2} replay-preserves-the-writers-directory-spelling
  (fs/with-temp-dir [dir {}]
    (let [id (str/upper-case (str (random-uuid)))
          bundle (random-uuid)
          file (complete! dir id bundle)
          typed (reader/read-event file)
          paths raw/workflow-event-paths]
      (is (= (parse-uuid id) (:workflow/id typed)))
      ;; Model exact case on hosts where the filesystem accepts either spelling.
      (with-redefs [raw/workflow-event-paths (fn [root key] (paths root (if (= id (str key)) key :missing)))]
        (is (= [typed] (events/read-layout-events dir id)))
        (archive! dir id)
        (is (= [typed] (events/read-layout-events dir id)))))))

(deftest ^{:stratum 2} moving-during-a-read-retries-in-the-archive
  (fs/with-temp-dir [dir {}]
    (let [id (random-uuid)
          bundle (random-uuid)
          file (complete! dir id bundle)
          list-files reader/event-files]
      (with-redefs [reader/event-files (fn [d]
                                         (when (fs/exists? file) (archive! dir id))
                                         (list-files d))]
        (is (= [bundle] (mapv :workflow/evidence-bundle-id (events/read-layout-events dir id))))))))

(deftest ^{:stratum 2} missing-or-malformed-links-never-become-uuids
  (fs/with-temp-dir [dir {}]
    (doseq [bundle [nil "bad" "1-2-3-4-5"]]
      (let [event (reader/read-event (complete! dir (random-uuid) bundle))]
        (is (= :workflow/completed (:event/type event)))
        (is (= bundle (:workflow/evidence-bundle-id event)))
        (is (= (some? bundle) (contains? event :workflow/evidence-bundle-id)))))))

(deftest ^{:stratum 2} a-dangling-archive-root-blocks-fallback
  (fs/with-temp-dir [dir {}]
    (let [id (random-uuid)]
      (complete! dir id (random-uuid))
      (fs/create-sym-link (fs/path dir "archived") (fs/path dir "missing"))
      (is (= [] (events/read-layout-events dir id))))))

(deftest ^{:stratum 2} an-archived-uppercase-key-precedes-an-older-live-record
  (fs/with-temp-dir [dir {}]
    (let [id (random-uuid)
          upper (str/upper-case (str id))
          bundle (random-uuid)]
      (complete! dir upper bundle)
      (archive! dir upper)
      (complete! dir id (random-uuid))
      (doseq [key [id (str id) upper]]
        (is (= [bundle] (mapv :workflow/evidence-bundle-id (events/read-layout-events dir key))))))))

(deftest ^{:stratum 2} an-unusable-archive-never-selects-an-older-store
  (fs/with-temp-dir [dir {}]
    (let [id (random-uuid)
          archive (fs/create-dirs (fs/path dir "archived"))]
      (fs/create-file (fs/path archive (str id)))
      (is (= [] (events/read-layout-events dir id)))
      (complete! dir id (random-uuid))
      (is (= [] (events/read-layout-events dir id))))))

(deftest ^{:stratum 2} only-an-absent-layout-allows-fallback
  (fs/with-temp-dir [dir {}]
    (let [id (random-uuid)
          foreign (complete! dir (random-uuid) (random-uuid))
          live (fs/path dir "live" (str id))]
      (is (nil? (events/read-layout-events dir id)))
      (fs/create-dirs live)
      (is (= [] (events/read-layout-events dir id)))
      (let [file (fs/move foreign (fs/path live (fs/file-name foreign)))]
        (is (= [] (events/read-layout-events dir id)))
        (spit (str file) "invalid")
        (is (= [] (events/read-layout-events dir id)))))))
