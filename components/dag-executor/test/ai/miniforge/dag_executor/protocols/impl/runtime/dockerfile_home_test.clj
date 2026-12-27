;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.protocols.impl.runtime.dockerfile-home-test
  "A capsule runs its task image as the runtime registry's uid and can write
   no home but `capsule-paths/home`, so the image must point no tool at
   another. Reads the Dockerfiles, since CI builds no clojure image;
   `capsule-clojure-cli-test` runs the image where it is present."
  (:require
   [ai.miniforge.dag-executor.capsule-paths :as capsule-paths]
   [ai.miniforge.dag-executor.protocols.impl.kubernetes-job-resources :as kubernetes-resources]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} env-instruction
  "An ENV instruction with its continuation lines."
  #"(?m)^ENV\s(?:.*\\\n)*.*$")

(defn- ^{:stratum 0} dockerfile-text [image-key]
  (slurp (io/resource (images/dockerfile image-key))))

(defn- ^{:stratum 0} capsule-uids
  "The uid each executor runs a capsule as."
  []
  (into #{kubernetes-resources/capsule-uid}
        (map #(registry/default % :uid))
        (registry/supported-kinds)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-no-image-env-points-a-tool-at-roots-home
  (doseq [image-key (keys (images/task-runner-images))]
    (testing (str "given " (name image-key) " → no ENV names a path under /root, which only root can read")
      (is (empty? (filter #(str/includes? % "/root") (re-seq env-instruction (dockerfile-text image-key))))))))

(deftest ^{:stratum 1} test-the-clojure-image-gives-the-capsule-user-the-capsules-home
  (doseq [uid (capsule-uids)]
    (testing (str "given capsule uid " uid " → its passwd entry, where Java reads user.home, names the capsule's HOME")
      (is (str/includes? (dockerfile-text :clojure)
                         (str "\nRUN usermod --home " capsule-paths/home " \"$(id -nu " uid ")\"\n"))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.dockerfile-home-test)
  :leave-this-here)
