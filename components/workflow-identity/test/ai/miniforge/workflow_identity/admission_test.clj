;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.admission-test
  (:require [ai.miniforge.workflow-identity.registration-test :as fixture]
            [ai.miniforge.workflow-identity.interface :as identity]
            [ai.miniforge.workflow-identity.schema-test :as sample]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each fixture/isolated)

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} resolution [claims]
  {:inputs {:workflow/definition {:workflow/id :build :workflow/version "1.2.3"}
            :workflow/spec (.getBytes "spec" "UTF-8")
            :workflow/contract {:phases [:plan :build]}
            :workflow/intent {:repo "example" :commit "a"}
            :execution/constraints {:network :deny}
            :policy/baseline {:revision "r1"}}
   :execution/allowed-runtime-classes #{:k8s}
   :principal/id (:principal/id claims)
   :policy/revision "r1"})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} target [claims state]
  (assoc (fixture/controller claims)
         :resolve-inputs (fn [_ _] (resolution claims))
         :retain-snapshot! (fn [k digest data] (swap! state assoc [k digest] data) true)
         :read-snapshot (fn [k digest] (get @state [k digest]))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} defaults-apply-only-at-admission
  (let [claims (sample/example)
        request (select-keys claims [:workflow/id])
        state (atom {})
        c (target claims state)
        signed (identity/admit! c (assoc request :principal/id (random-uuid)) :admit)
        stored (:identity/claims signed)]
    (is (= :governed (:execution/mode stored)))
    (is (= :capsule (:execution/isolation stored)))
    (is (= (:principal/id claims) (:principal/id stored)))
    (is (= 6 (count @state)))
    (is (= "d4f02eaafd1a9e9de7d10972ca8e47fa7a985825c3c9c1e249c72683cb3e4f19" (:workflow/spec-digest stored)))
    (is (nil? (identity/admit! c request :admit)))))

(deftest ^{:stratum 2} local-requires-explicit-approval
  (let [claims (sample/example)
        local {:workflow/id (random-uuid) :execution/mode :local}
        c (target claims (atom {}))
        permitted (assoc c :resolve-inputs (fn [_ _] (assoc (resolution claims) :execution/local-permitted? true)))]
    (is (nil? (identity/admit! c (assoc local :execution/local-permitted? true) :admit)))
    (is (nil? (identity/admit! permitted (assoc local :execution/mode nil) :admit)))
    (is (= #{:worktree} (:execution/allowed-runtime-classes
                         (:identity/claims (identity/admit! permitted local :admit)))))))

(deftest ^{:stratum 2} failed-retention-consumes-no-run
  (let [claims (sample/example)
        request (select-keys claims [:workflow/id])
        c (target claims (atom {}))]
    (is (nil? (identity/admit! (assoc c :read-snapshot (constantly (byte-array 1))) request :admit)))
    (is (nil? (identity/admit! (dissoc c :retain-snapshot!) request :admit)))
    (is (some? (identity/admit! c request :admit)))))

(deftest ^{:stratum 2} verify-the-retained-bytes-before-issuing
  (let [claims (sample/example)
        request (select-keys claims [:workflow/id])
        c (target claims (atom {}))]
    (doseq [version ["LATEST" " current " "*"]]
      (let [bad (assoc-in (resolution claims) [:inputs :workflow/definition :workflow/version] version)]
        (is (nil? (identity/admit! (assoc c :resolve-inputs (fn [_ _] bad)) request :admit)))))
    (is (nil? (identity/admit! (assoc c :read-snapshot (constantly (byte-array [0]))) request :admit)))
    (is (nil? (identity/admit! c (assoc request :identity/recovery-of {}) :admit)))
    (is (some? (identity/admit! c request :admit)))))

(deftest ^{:stratum 2} a-reader-gets-only-verified-copies
  (let [claims (sample/example)
        state (atom {})
        c (target claims state)
        id (:workflow/id claims)
        request {:workflow/id id}
        read! #(identity/load-admission c id)]
    (is (nil? (identity/admit! c request :denied)))
    (is (nil? (identity/admit! (assoc c :authorize? (constantly {:error :denied})) request :admit)))
    (let [signed (identity/admit! c request :admit)
          loaded (read!)]
      (is (= signed (:identity loaded)))
      (aset-byte ^bytes (get-in loaded [:snapshots :workflow/spec]) 0 (byte 0))
      (is (= "spec" (String. ^bytes (get-in (read!) [:snapshots :workflow/spec]) "UTF-8")))
      (doseq [k (keys @state)]
        (let [old @state]
          (swap! state assoc k (byte-array [0]))
          (is (nil? (read!)))
          (reset! state old))))))

(deftest ^{:stratum 2} unencodable-input-never-reserves-the-subject
  (let [claims (sample/example)
        request (select-keys claims [:workflow/id])
        state (atom {})
        c (target claims state)]
    (doseq [value [(Object.) (str (char 0xD800)) (nth (iterate vector nil) 65)]]
      (let [bad (assoc-in (resolution claims) [:inputs :workflow/intent] value)]
        (is (nil? (identity/admit! (assoc c :resolve-inputs (fn [_ _] bad)) request :admit)))))
    (let [bad (assoc (resolution claims) :policy/revision (str (char 0xD800)))
          invalid (assoc c :resolve-inputs (fn [_ _] bad))]
      (is (nil? (identity/admit! invalid request :admit))))
    (is (nil? (identity/admit! (assoc c :authority/root-id (str (char 0xD800))) request :admit)))
    (is (empty? @state))
    (is (some? (identity/admit! c request :admit)))))

(comment (resolution (sample/example)))
