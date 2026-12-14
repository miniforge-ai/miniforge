;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.policy-pack.looping-links-test
  "A directory link that leads back into the tree changes nothing a
   standards directory or a pack directory holds."
  (:require
   [ai.miniforge.policy-pack.interface :as sut]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} standards-with-a-looping-link-compile-test
  (fs/with-temp-dir [standards {}]
    (spit (str (fs/path standards "kept.mdc")) "---\ndewey: \"001\"\ndescription: Kept\n---\nBody")
    (fs/create-sym-link (fs/path standards "loop") ".")
    (let [result (sut/compile-standards-pack (str standards))]
      (is (= [:std/kept] (map :rule/id (get-in result [:pack :pack/rules])))
          (:anomaly/message result)))))

(deftest ^{:stratum 0} pack-rules-with-a-looping-link-load-once-test
  (fs/with-temp-dir [pack {}]
    (let [rules (fs/create-dir (fs/path pack "rules"))]
      (spit (str (fs/path pack "pack.edn"))
            (pr-str {:pack/id "looped" :pack/name "Looped" :pack/version "2026.12.13" :pack/description "Looped"
                     :pack/author "test" :pack/categories [] :pack/rules []
                     :pack/created-at #inst "2026-12-13" :pack/updated-at #inst "2026-12-13"}))
      (spit (str (fs/path rules "broken.edn")) "{")
      (fs/create-sym-link (fs/path rules "loop") ".")
      (let [{:keys [success? pack errors]} (sut/load-pack-from-directory (str pack))]
        (is success?)
        (is (= "looped" (:pack/id pack)))
        (is (= 1 (count errors)) "the broken rule, read once")))))
