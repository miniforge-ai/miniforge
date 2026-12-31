;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase.repair-memory-test
  (:require [ai.miniforge.phase.interface.repair-memory :as memory]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} base
  {:execution/id (random-uuid) :execution/origin-id (random-uuid)
   :execution/acting {:acting/tenant-id (random-uuid) :acting/principal-id (random-uuid)}
   :execution/workflow-id :factory :execution/workflow-version "1"
   :execution/current-phase :implement :execution/mode :local
   :execution/input {:task/id :a} :execution/opts {:repair-memory/read? (constantly true)}})

(def ^{:stratum 0} denied
  {:status :failed :started-at 10
   :phase/gate-failures
   [{:gate :policy-verify
     :errors [{:code :std/named-constants
               :location {:matches [{:line 58} {:line 165} {:semantic/judge-failure true}]}}
              {:check/unfinished "deadline"}]}]})

(defn- ^{:stratum 0} complete [ctx _]
  (memory/record-result ctx :implement {:status :completed}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} observations-are-occurrences
  (let [checkpoint (memory/record-result base :verify denied)
        later (-> checkpoint (complete nil) (memory/record-result :verify denied))
        observations (memory/recent checkpoint)]
    (is (= [{:position 1 :phase :verify :outcome :denied :reported 2 :unassessed 2
             :unfinished 1 :judge-failed 1
             :rules ["std/named-constants@58" "std/named-constants@165"]}] observations))
    (is (= [1 2 3] (mapv :position (memory/recent later))))
    (is (= observations (memory/recent checkpoint)))
    (is (= 10 (get-in checkpoint [:execution/repair-memory :rows 0 :started-ms])))
    (is (nil? (get-in checkpoint [:execution/repair-memory :rows 0 :digest])))
    (is (= base (dissoc later :execution/repair-memory)))
    (is (= base (memory/record-result base :release denied)))))

(deftest ^{:stratum 1} no-foreign-or-malformed-prefix
  (let [ctx (memory/record-result base :verify denied)]
    (doseq [[path value] [[[:execution/mode] :governed]
                          [[:execution/input :task/id] :b]
                          [[:execution/acting :acting/tenant-id] (random-uuid)]
                          [[:execution/acting :acting/principal-id] (random-uuid)]
                          [[:execution/workflow-version] "2"]
                          [[:execution/workflow-id] :other]
                          [[:execution/origin-id] (random-uuid)]
                          [[:execution/repair-memory :rows] [42]]
                          [[:execution/repair-memory :rows 0 :grant] true]
                          [[:execution/repair-memory :rows 0 :rules] ["std/name\nretry"]]
                          [[:execution/repair-memory :version] 2]]]
      (testing (str path)
        (let [foreign (assoc-in ctx path value)]
          (is (nil? (memory/recent foreign)))
          (is (= foreign (complete foreign nil))))))
    (is (nil? (memory/recent (assoc ctx :execution/current-phase :review))))
    (doseq [permission [nil true (constantly false) (constantly :approved)
                        (fn [_] (throw (ex-info "offline" {})))]]
      (is (nil? (memory/recent (assoc-in ctx [:execution/opts :repair-memory/read?] permission)))))
    (is (nil? (memory/recent (assoc-in base [:execution/input :execution/repair-memory]
                                       (:execution/repair-memory ctx)))))
    (is (= ctx (memory/record-result base :verify
                                     (assoc denied :instruction "retry" :grant true :gate/pass true))))
    (is (nil? (memory/recent (update-in ctx [:execution/repair-memory :rows]
                                        #(conj % (first %))))))))

(deftest ^{:stratum 1} scoped-replay
  (let [paths ["a" "" "a" " b "]
        digest (apply str (repeat 64 "f"))
        source (-> denied
                   (assoc-in [:artifact :artifact/digest] digest)
                   (assoc-in [:phase/gate-failures 0 :errors 0 :location :matches 0 :file] "b"))
        ctx (-> base
                (assoc-in [:execution/input :files-in-scope] paths)
                (memory/record-result :verify source))
        disabled (dissoc base :execution/opts)
        request (atom nil)
        reader (fn [query] (reset! request query) true)
        row (first (memory/recent (assoc-in ctx [:execution/opts :repair-memory/read?] reader)))]
    (is (= disabled (memory/record-result disabled :verify source)))
    (let [opaque (assoc-in disabled [:execution/input :files-in-scope]
                           (lazy-seq (throw (ex-info "unexpected path read" {}))))]
      (is (identical? opaque (memory/record-result opaque :verify source)))
      (is (nil? (memory/recent opaque))))
    (is (= [:repair :implementer (:execution/id base)] ((juxt :purpose :destination :attempt) @request)))
    (is (= "std/named-constants#F2@58" (first (:rules row))))
    (is (= digest (get-in ctx [:execution/repair-memory :rows 0 :digest])))
    (is (not (contains? row :digest)))
    (is (nil? (memory/recent (assoc-in ctx [:execution/input :files-in-scope] ["b" "a"]))))))

(deftest ^{:stratum 1} bounded-without-renumbering
  (let [ctx (reduce complete base (range 40))]
    (is (= (range 9 41) (map :position (get-in ctx [:execution/repair-memory :rows]))))
    (is (= [38 39 40] (mapv :position (memory/recent ctx))))))

(deftest ^{:stratum 1} set-scope-is-bound
  (let [scope [:execution/input :files-in-scope]
        ctx (memory/record-result (assoc-in base scope #{"a"}) :verify denied)]
    (is (seq (memory/recent ctx)))
    (is (nil? (memory/recent (assoc-in ctx scope #{"b"}))))
    (is (= (memory/recent ctx) (memory/recent (assoc-in ctx scope [" a "]))))))

(deftest ^{:stratum 1} distinguish-unassessed-sites-on-replay
  (let [record #(memory/record-result base :verify {:phase/gate-failures [{:errors [%]}]})
        counts #(mapv (juxt :unfinished :judge-failed :unassessed :reported) (memory/recent %))
        timeout {:check/unfinished "deadline"}
        failure {:semantic/judge-failure true}
        both (record (merge timeout failure))]
    (is (= [[1 0 1 0]] (counts (record timeout))))
    (is (= [[0 1 1 0]] (counts (record failure))))
    (is (= [[1 1 1 0]] (counts both)))
    (doseq [invalid [{:unfinished -1} {:judge-failed nil} {:unassessed 0} {:unassessed 3}]]
      (is (nil? (memory/recent (update-in both [:execution/repair-memory :rows 0] merge invalid)))))))

(deftest ^{:stratum 1} ordinal-follows-the-prompts-trimmed-paths
  (let [scope [:execution/input :files-in-scope]
        file [:phase/gate-failures 0 :errors 0 :location :matches 0 :file]
        ctx (memory/record-result (assoc-in base scope [" " "\u2003" "\u00a0" "a"]) :verify
                                  (assoc-in denied file "a"))]
    ;; EM SPACE trims to empty. NO-BREAK SPACE remains a path.
    (is (= (memory/recent ctx) (memory/recent (assoc-in ctx scope ["\u00a0" "a"]))))
    (is (= "std/named-constants#F2@58" (first (:rules (first (memory/recent ctx))))))
    (is (nil? (memory/recent (assoc-in ctx scope ["a"]))))))
