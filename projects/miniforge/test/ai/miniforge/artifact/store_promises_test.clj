;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.store-promises-test
  "What the ArtifactStore protocol promises, from each bundled store over a
   real directory."
  (:require
   [ai.miniforge.artifact.interface :as sut]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} artifact [fields]
  (merge {:artifact/id (random-uuid) :artifact/type :code :artifact/version "1.0.0"} fields))

(defn- ^{:stratum 0} links [store id]
  (select-keys (sut/load-artifact store id) [:artifact/parents :artifact/children]))

(defn- ^{:stratum 0} with-each-store
  "Call `f` with a function that opens each bundled store over a directory
   of its own."
  [f]
  (doseq [[adapter create] [["Transit" sut/create-transit-store] ["Datalevin" sut/create-store]]]
    (testing adapter
      (fs/with-temp-dir [directory {}]
        (f #(create {:dir (str directory)}))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-save-replaces-everything-but-the-links-test
  (with-each-store
    (fn [open]
      (let [store (open)
            [parent-1 parent-2 child] (repeatedly random-uuid)
            before (artifact {:artifact/content nil :artifact/metadata {:language :clojure}
                              :artifact/parents [parent-1] :artifact/children [child]})
            after (-> (assoc before :artifact/content "again" :artifact/parents [parent-2])
                      (dissoc :artifact/metadata :artifact/children))
            id (:artifact/id before)]
        (is (= [id before] [(sut/save! store before) (sut/load-artifact store id)]))
        (sut/save! store after)
        (is (= (dissoc after :artifact/parents)
               (dissoc (sut/load-artifact store id) :artifact/parents :artifact/children)))
        (is (= [#{parent-1 parent-2} [child]]
               (-> (links store id) (update :artifact/parents set) ((juxt :artifact/parents :artifact/children)))))
        (is (true? (sut/close-store store)))))))

(deftest ^{:stratum 1} a-refused-link-changes-nothing-test
  (with-each-store
    (fn [open]
      (let [store (open)
            id (sut/save! store (artifact {}))
            missing (random-uuid)]
        (doseq [[parent child] [[id missing] [missing id] [id id]]]
          (is (false? (sut/link! store parent child)))
          (is (= {} (links store id)))
          (is (nil? (sut/load-artifact store missing))))
        (is (true? (sut/close-store store)))))))

(deftest ^{:stratum 1} a-store-opened-next-has-every-change-test
  (with-each-store
    (fn [open]
      (let [store (open)
            [parent child :as saved] [(artifact {}) (artifact {:artifact/type :spec})]
            [parent-id child-id] (map #(sut/save! store %) saved)]
        (is (= [true true] (vec (repeatedly 2 #(sut/link! store parent-id child-id)))))
        (is (true? (sut/close-store store)))
        (let [reopened (open)
              linked [(assoc parent :artifact/children [child-id]) (assoc child :artifact/parents [parent-id])]]
          (is (= (set linked) (set (sut/query reopened {}))))
          (is (= [(second linked)] (sut/query reopened {:artifact/type :spec})))
          (is (every? vector? (map #(sut/query reopened %) [{} {:artifact/type :spec} {:artifact/type :none}])))
          (is (true? (sut/close-store reopened))))))))
