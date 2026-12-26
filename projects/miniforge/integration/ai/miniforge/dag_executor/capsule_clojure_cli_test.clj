;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.capsule-clojure-cli-test
  "The shipped clojure task image runs the `clojure` CLI in a real capsule.
   Runs on each OCI runtime here that already has the image: it never pulls
   or builds one. tools.deps downloads Clojure from Maven Central, so the
   capsule needs the network."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as process]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} image
  "The clojure task image (`runtime/images.edn` :clojure, built from
   `Dockerfile.task-runner-clojure`), used only when it is already present."
  (images/image :clojure))

(def ^{:stratum 0} image-check-timeout-ms
  "How long a runtime may take to say whether it has the image. The answer is
   local, so a runtime that takes longer has stalled."
  30000)

(def ^{:stratum 0} command-timeout-ms
  "Allows for the first run's downloads on the capsule's default half CPU."
  180000)

(def ^{:stratum 0} print-user-home
  "Clojure that prints the home directory the JVM, or bb, resolved."
  "(print (System/getProperty \"user.home\"))")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} image-present?
  "True when `kind`'s runtime has the image; false, so the test skips, when
   it does not answer within `image-check-timeout-ms`."
  [kind]
  (let [selection  (dag/select-runtime {:runtime-kind kind})
        descriptor (get-in selection [:data :descriptor])]
    (and (dag/ok? selection)
         (zero? (:exit (process/run-runtime-timed image-check-timeout-ms descriptor "image" "inspect" image))))))

(defn- ^{:stratum 1} check-capsule [kind]
  (let [executor (oci-cli/create-oci-cli-executor {:runtime-kind kind :image image})
        acquired (dag/acquire-environment! executor (random-uuid) {})
        env-id   (get-in acquired [:data :environment-id])
        exec!    (fn [argv] (:data (dag/execute! executor env-id argv {:timeout-ms command-timeout-ms})))]
    (when (is (dag/ok? acquired) (pr-str acquired))
      (try
        (exec! ["sh" "-c" "echo '{:deps {}}' > deps.edn"])
        (testing "given a project with a deps.edn → tools.deps resolves it into a Maven cache under HOME"
          (let [{:keys [exit-code stdout stderr]} (exec! ["clojure" "-Spath"])]
            (is (zero? exit-code) stderr)
            (is (str/includes? stdout (str dag/capsule-home "/.m2/repository/org/clojure/clojure/")))))
        (testing "given code to run → clojure and bb run it, with HOME as their user.home"
          (doseq [argv [["clojure" "-M" "-e" print-user-home] ["bb" "-e" print-user-home]]]
            (is (= [0 dag/capsule-home] ((juxt :exit-code :stdout) (exec! argv))) argv)))
        (finally
          (dag/release-environment! executor env-id))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-capsule-of-the-clojure-image-runs-the-clojure-cli
  (doseq [kind (registry/supported-kinds)]
    (if (image-present? kind)
      (testing (str "given a " (name kind) " capsule") (check-capsule kind))
      (println "SKIP capsule-clojure-cli-test:" (name kind) "or" image "is not present"))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.capsule-clojure-cli-test)
  :leave-this-here)
