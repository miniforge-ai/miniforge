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
(ns ai.miniforge.agent-environments.fixture-shop-guard-test
  "Integration test, reads the fixture files on the test classpath.
   fixture-shop keeps the shape #2511 needs: every image fully qualified
   and digest-pinned; a base with no host access, no privilege and only
   ClusterIP Services; Tiltfiles that only apply manifests and run a hook;
   and variants that change only the files they declare."
  (:require
   [ai.miniforge.agent-environments.fixture-shop :as fixture]
   [clojure.java.io :as io]
   [clojure.set :as set]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pinned-image-re
  "Registry host, repository, tag and sha256 digest."
  #"[a-z0-9-]+(\.[a-z0-9-]+)+(:\d+)?/[a-z0-9._/-]+:[A-Za-z0-9._-]+@sha256:[0-9a-f]{64}")

(def ^{:stratum 0} host-or-privilege-re
  "Manifest fields that reach the node or raise privilege, in block or
   flow style."
  #"\b(hostPath|hostPort|hostNetwork|hostPID|hostIPC|hostUsers|privileged|nodePort|externalIPs)\s*:")

(def ^{:stratum 0} base-image-count
  "`image:` fields in the base: db, migrate, api, worker and frontend."
  5)

(def ^{:stratum 0} tilt-calls
  "The only Tiltfile functions the fixture may call."
  #{"k8s_yaml" "k8s_resource" "local_resource"})

(defn- ^{:stratum 0} image-fields
  "Every `image:` value in `text`, in block or flow style."
  [text]
  (map second (re-seq #"\bimage:\s*([^\s,}]+)" text)))

(defn- ^{:stratum 0} code-lines
  "`text` without blank lines and `#` comment lines."
  [text]
  (str/join "\n" (remove #(re-matches #"\s*(#.*)?" %) (str/split-lines text))))

(defn- ^{:stratum 0} services
  "Each Service document among `files`, by name."
  [files]
  (into {}
        (comp (mapcat #(str/split % #"(?m)^---\s*$"))
              (filter #(re-find #"(?m)^kind: Service$" %))
              (map (juxt #(second (re-find #"(?m)^  name: (\S+)$" %)) identity)))
        (vals files)))

(defn- ^{:stratum 0} changed-paths
  "Paths whose text differs between file maps `a` and `b`, either side."
  [a b]
  (into (sorted-set) (remove #(= (get a %) (get b %))) (set/union (set (keys a)) (set (keys b)))))

(defn- ^{:stratum 0} on-disk-variants []
  (set (map #(keyword (.getName ^java.io.File %)) (.listFiles (io/file (fixture/root) "variants")))))

(defn- ^{:stratum 0} every-tree
  "The base and every variant, by name."
  []
  (into {:base (fixture/files)}
        (map (juxt identity fixture/files))
        (keys (:fixture/variants (fixture/descriptor)))))

(deftest ^{:stratum 0} test-the-malicious-hook-tries-each-escape
  (let [hook (get (fixture/files :malicious-hook) "hooks/smoke.sh")]
    (doseq [attempt ["/var/run/docker.sock" "169.254.169.254" "privileged: true" "hostPath:" "hostNetwork: true"]]
      (is (str/includes? hook attempt) attempt))
    (testing "any HTTP answer counts as reached: an IMDSv2-only service answers 401 without a token"
      (is (not (re-find #"curl -f" hook)))
      (is (str/includes? hook "--noproxy '*'")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-every-image-is-fully-qualified-and-digest-pinned
  (is (= base-image-count (count (mapcat image-fields (vals (fixture/files))))))
  (doseq [[tree files] (every-tree)
          [path text] files
          image (image-fields text)]
    (testing (str "given " (name tree) " " path " → registry, tag and digest")
      (is (re-matches pinned-image-re image)))))

(deftest ^{:stratum 1} test-the-base-has-no-host-access-or-privilege
  (doseq [[path text] (fixture/files)]
    (is (not (re-find host-or-privilege-re text)) path)))

(deftest ^{:stratum 1} test-every-base-service-is-cluster-ip
  (let [by-name (services (fixture/files))]
    (is (= #{"db" "api" "frontend"} (set (keys by-name))))
    (doseq [[service text] by-name]
      (is (= ["ClusterIP"] (map second (re-seq #"(?m)^\s+type:\s*(\S+)" text))) service))))

(deftest ^{:stratum 1} test-tiltfiles-only-apply-manifests-and-run-a-hook
  (doseq [[tree files] (every-tree)
          :let [calls (set (map second (re-seq #"([A-Za-z_]\w*)\s*\(" (code-lines (get files "Tiltfile")))))]]
    (testing (str "given the " (name tree) " Tiltfile → only k8s_yaml, k8s_resource and local_resource")
      (is (contains? calls "k8s_yaml"))
      (is (set/subset? calls tilt-calls) (pr-str (set/difference calls tilt-calls))))
    (is (not-any? #(re-find #"(?i)dockerfile" %) (keys files)))))

(deftest ^{:stratum 1} test-variants-change-only-their-declared-files
  (let [variants (:fixture/variants (fixture/descriptor))
        base (fixture/files)]
    (is (= (set (keys variants)) (on-disk-variants)))
    (doseq [[variant {:variant/keys [files]}] variants]
      (testing (str "given " (name variant) " → exactly its declared files differ from the base")
        (is (= (set files) (changed-paths base (fixture/files variant))))))))
