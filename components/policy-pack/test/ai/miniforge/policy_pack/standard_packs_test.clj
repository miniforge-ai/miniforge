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
(ns ai.miniforge.policy-pack.standard-packs-test
  "Tests for the 11 standard reference policy packs (N4 §5).

   Validates:
   - All packs load from classpath resources
   - All packs conform to PackManifest schema
   - All packs have taxonomy-ref pointing to miniforge/dewey
   - Rule counts match spec"
  (:require
   [clojure.test :refer [deftest testing is]]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [ai.miniforge.policy-pack.applicability :as applicability]
   [ai.miniforge.policy-pack.builders :as builders]
   [ai.miniforge.policy-pack.detection :as detection]
   [ai.miniforge.policy-pack.external :as external]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private pack-specs
  "Expected pack metadata for each reference pack."
  [{:file "foundations-1.0.0.pack.edn"     :id "miniforge/foundations"            :min-rules 4}
   {:file "terraform-aws-1.0.0.pack.edn"  :id "miniforge/terraform-aws"          :min-rules 5}
   {:file "kubernetes-1.0.0.pack.edn"      :id "miniforge/kubernetes"             :min-rules 5}
   {:file "pack-trust-1.0.0.pack.edn"     :id "miniforge/pack-trust"             :min-rules 3}
   {:file "task-scope-1.0.0.pack.edn"     :id "miniforge/task-scope"             :min-rules 5}
   {:file "capability-grant-1.0.0.pack.edn" :id "miniforge/capability-grant"     :min-rules 4}
   {:file "pack-high-risk-action-1.0.0.pack.edn" :id "miniforge/high-risk-action" :min-rules 3}
   {:file "external-pr-evaluation-1.0.0.pack.edn" :id "miniforge/external-pr-evaluation" :min-rules 3}
   {:file "opsv-governance-1.0.0.pack.edn" :id "miniforge/opsv-governance"       :min-rules 6}
   {:file "control-action-governance-1.0.0.pack.edn" :id "miniforge/control-action-governance" :min-rules 4}
   {:file "data-foundry-quality-1.0.0.pack.edn" :id "miniforge/data-foundry-quality" :min-rules 11}])

(defn- ^{:stratum 0} load-pack-resource [filename]
  (let [path (str "policy_pack/packs/" filename)]
    (when-let [resource (io/resource path)]
      (edn/read-string (slurp resource)))))

(defn- ^{:stratum 0} standards-pack-rule
  "A rule from the compiled standards pack that ships in the phase component."
  [id]
  (->> (io/file "components/phase/resources/packs/miniforge-standards.pack.edn")
       slurp
       edn/read-string
       :pack/rules
       (filter #(= id (:rule/id %)))
       first))

(def ^{:stratum 0} ^:private opsv-rule-phases
  {:opsv/instrumentation-gate #{:opsv/discover :opsv/execute}
   :opsv/environment-gate #{:opsv/plan :opsv/execute}
   :opsv/blast-radius-gate #{:opsv/plan :opsv/execute}
   :opsv/abort-gate #{:opsv/plan :opsv/execute}
   :opsv/actuation-gate #{:opsv/actuate}
   :opsv/evidence-completeness-gate #{:opsv/verify :opsv/actuate}})

(deftest ^{:stratum 0} compiled-standards-pack-is-valid-edn-test
  ;; Regression guard for the corruption that made policy unloadable: the
  ;; compiled standards pack (a phase resource produced by `bb standards:pack`)
  ;; was serialized valid by pprint, then a text-level sanitize regex consumed
  ;; the escaping backslash of an embedded `\"/Users/…\"`, leaving an unescaped
  ;; quote. The runtime loader's edn/read-string then failed → zero rules
  ;; loaded → policy silently never enforced. Parse the shipped file directly;
  ;; edn/read-string throws (fails the test) if the pack regresses.
  (testing "components/phase/.../miniforge-standards.pack.edn round-trips through edn/read-string"
    (let [f (io/file "components/phase/resources/packs/miniforge-standards.pack.edn")]
      (is (.exists f) "compiled standards pack present (run from repo root)")
      (when (.exists f)
        (let [content (slurp f)
              pack    (edn/read-string content)]
          (is (map? pack))
          (is (pos? (count (:pack/rules pack))) "compiled pack has rules")
          (is (not (re-find #"/Users/[A-Za-z0-9._-]+/" content))
              "no real local /Users/<name>/ path leaked (doc placeholders like /Users/$USER are fine)"))))))

(def ^{:stratum 0} ^:private shim-shebang-edit-diff
  "A PR diff that changes only a bb shim's shebang; `exec bb` stays context."
  (str "diff --git a/scripts/run.sh b/scripts/run.sh\n"
       "--- a/scripts/run.sh\n+++ b/scripts/run.sh\n"
       "@@ -1,2 +1,2 @@\n-#!/bin/sh\n+#!/usr/bin/env bash\n exec bb run \"$@\"\n"))

(def ^{:stratum 0} ^:private new-script-diff
  "A PR diff that adds a shell script that never calls bb."
  (str "diff --git a/scripts/build.sh b/scripts/build.sh\n"
       "new file mode 100755\n--- /dev/null\n+++ b/scripts/build.sh\n"
       "@@ -0,0 +1,2 @@\n+#!/usr/bin/env bash\n+make build\n"))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} all-standard-packs-load-test
  (doseq [{:keys [file id min-rules]} pack-specs]
    (testing (str "Pack " file " loads and validates")
      (let [pack (load-pack-resource file)]
        (is (some? pack) (str "Resource not found: " file))
        (when pack
          (is (= id (:pack/id pack)) (str file " has correct ID"))
          (is (>= (count (:pack/rules pack)) min-rules)
              (str file " has at least " min-rules " rules"))
          (is (= :miniforge/dewey (get-in pack [:pack/taxonomy-ref :taxonomy/id]))
              (str file " references miniforge/dewey taxonomy")))))))

(deftest ^{:stratum 1} all-packs-have-valid-rules-test
  (doseq [{:keys [file]} pack-specs]
    (testing (str "Rules in " file " have required fields")
      (when-let [pack (load-pack-resource file)]
        (doseq [rule (:pack/rules pack)]
          (is (keyword? (:rule/id rule)) (str "Rule in " file " has keyword :rule/id"))
          (is (string? (:rule/title rule)) (str "Rule " (:rule/id rule) " has title"))
          (is (#{:critical :high :medium :low :info} (:rule/severity rule))
              (str "Rule " (:rule/id rule) " has valid severity"))
          (is (map? (:rule/detection rule)) (str "Rule " (:rule/id rule) " has detection"))
          (is (map? (:rule/enforcement rule)) (str "Rule " (:rule/id rule) " has enforcement")))))))

(deftest ^{:stratum 1} total-reference-rules-test
  (testing "total reference rules across all packs is at least 53"
    (let [total (->> pack-specs
                     (keep (fn [{:keys [file]}]
                             (when-let [pack (load-pack-resource file)]
                               (count (:pack/rules pack)))))
                     (reduce + 0))]
      (is (>= total 53) (str "Expected at least 53 rules, got " total)))))

(deftest ^{:stratum 1} opsv-pack-uses-canonical-gates-and-phases
  (let [pack (load-pack-resource "opsv-governance-1.0.0.pack.edn")]
    (is (some? pack) "OPSV governance pack resource must be present")
    (when pack
      (let [rules (:pack/rules pack)
            actual (into {} (map (juxt :rule/id
                                       #(get-in % [:rule/applies-to :phases])))
                         rules)]
        (is (= opsv-rule-phases actual))
        (is (= (set (keys opsv-rule-phases))
               (set (get-in pack [:pack/categories 0 :category/rules]))))
        (is (every? symbol? (map #(get-in % [:rule/detection :custom-fn]) rules)))
        (is (= #{:hard-halt}
               (set (map #(get-in % [:rule/enforcement :action]) rules))))))))

;; Finding 7: no-hardcoded-secrets FP/FN. The original single regex was an FN
;; sieve (missed provider key shapes, unquoted values) and an FP generator.
;; Pin the improved patterns: high-confidence provider shapes + keyword-quoted
;; + a conservative unquoted case fire; env refs, config words, and comments do
;; not.
(defn- ^{:stratum 1} secrets-rule []
  (->> (load-pack-resource "foundations-1.0.0.pack.edn")
       :pack/rules
       (filter #(= :foundations/no-hardcoded-secrets (:rule/id %)))
       first))

;; Finding 7: no-inline-anon-fns missed the reader `#(...)` form; no-latest-tag
;; missed untagged images (implicitly :latest) and false-fired on :latest-*.
(defn- ^{:stratum 1} pack-rule [file id]
  (->> (load-pack-resource file) :pack/rules (filter #(= id (:rule/id %))) first))

;; The bundled 740 rule hard-halts, so it must pass what the rule permits: a
;; thin bb shim, and the fixtures its excludeGlobs carve out.
(deftest ^{:stratum 1} bundled-bb-over-shell-scope-test
  (let [rule     (standards-pack-rule :std/bb-over-shell)
        fires?   (fn [s] (boolean (detection/detect-content-scan rule {:artifact/content s} {})))
        applies? (fn [path] (applicability/rule-applies-to-artifact? rule {:artifact/path path}))]
    (is (= :hard-halt (get-in rule [:rule/enforcement :action])))
    (testing "a shell script without bb fires; a bb shim passes"
      (is (fires? "#!/usr/bin/env bash\nset -e\nmake build\n"))
      (is (not (fires? "#!/bin/sh\nexec bb embed:jvm \"$@\"\n"))))
    (testing "the fixtures 740 exempts are out of scope; other scripts are not"
      (is (not (applies? "examples/demo-polyglot-repo/scripts/setup.sh")))
      (is (not (applies? "components/x/test/fixtures/run.sh")))
      (is (applies? "examples/demo/run-demo.sh"))
      (is (applies? "scripts/build.sh")))))

(deftest ^{:stratum 1} bundled-bb-over-shell-external-pr-test
  (let [pack    (builders/create-pack "standards" "Standards" "desc" "author"
                                      :rules [(standards-pack-rule :std/bb-over-shell)])
        passed? (fn [d] (:evaluation/passed? (external/evaluate-external-pr pack {:diff d})))]
    (testing "a shebang-only edit of a bb shim passes"
      (is (true? (passed? shim-shebang-edit-diff))))
    (testing "a new shell script without bb is blocked"
      (is (false? (passed? new-script-diff))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} no-hardcoded-secrets-detection-test
  (let [rule (secrets-rule)
        fires? (fn [s] (boolean (detection/detect-content-scan
                                 rule {:artifact/content s :artifact/path "x.clj"} {})))]
    (is (some? rule) "foundations pack must expose :foundations/no-hardcoded-secrets")
    (testing "real secrets fire (incl. provider key shapes with no keyword)"
      (doseq [s ["password = \"hunter2xyz\""
                 "AKIAIOSFODNN7EXAMPLE"
                 "ghp_1234567890123456789012345678901234ab"
                 "ghs_1234567890123456789012345678901234ab"
                 "sk-abcdefghijklmnopqrstuvwxyz123456"
                 "-----BEGIN RSA PRIVATE KEY-----"
                 "password: aGVsbG8gd29ybGRzZWNyZXQ="
                 "SECRET=aGVsbG8gd29ybGRzZWNyZXQ="
                 "api_key: \"abcdefgh12345678\""
                 "client_secret = \"s3cr3tvalue99\""]]
        (is (fires? s) (str "should fire: " s))))
    (testing "non-secrets do not fire (env refs, function calls, config, comments)"
      (doseq [s ["password = env(\"SECRET\")"
                 "password: required"
                 "let token = getToken()"
                 "apikey = getApiKeyFromVault()"
                 "# password: use a secrets manager"
                 "password_field: user_name_column"
                 "(def x 42)"]]
        (is (not (fires? s)) (str "should NOT fire: " s))))))

(deftest ^{:stratum 2} no-inline-anon-fns-detection-test
  (let [rule (pack-rule "foundations-1.0.0.pack.edn" :foundations/no-inline-anon-fns)
        fires? (fn [s] (boolean (detection/detect-content-scan rule {:artifact/content s} {})))]
    (is (some? rule))
    (is (fires? "(map (fn [x] (inc x)) coll)") "explicit (fn [..])")
    (is (fires? "(map #(inc %) coll)") "reader #(..) — the missed form")
    (is (not (fires? "(map inc coll)")) "named fn is fine")
    (is (not (fires? "(filter even? coll)")) "named predicate is fine")))

(deftest ^{:stratum 2} no-latest-tag-detection-test
  (let [rule (pack-rule "kubernetes-1.0.0.pack.edn" :k8s/no-latest-tag)
        fires? (fn [s] (boolean (detection/detect-content-scan rule {:artifact/content s} {})))]
    (is (some? rule))
    (testing "explicit :latest and untagged images fire"
      (is (fires? "image: nginx:latest"))
      (is (fires? "image: \"nginx:latest\""))
      (is (fires? "image: nginx") "untagged is implicitly :latest")
      (is (fires? "image: myreg:5000/app") "registry-port but untagged"))
    (testing "pinned tags, digests, and :latest-* do not fire"
      (is (not (fires? "image: nginx:1.2.3")))
      (is (not (fires? "image: app@sha256:abcdef123")))
      (is (not (fires? "image: nginx:latest@sha256:abcdef123"))
          "tag+digest is pinned by the digest")
      (is (not (fires? "image: nginx:latest.stable")) "latest.stable is a pinned tag")
      (is (not (fires? "image: nginx:latest-stable")) "latest-stable is a pinned tag"))))

;; Finding 7: no-open-ingress matched only 0.0.0.0/0 as the sole list element,
;; missing multi-CIDR lists and IPv6 any (::/0).
(deftest ^{:stratum 2} no-open-ingress-detection-test
  (let [rule (pack-rule "terraform-aws-1.0.0.pack.edn" :tf-aws/no-open-ingress)
        fires? (fn [s] (boolean (detection/detect-content-scan rule {:artifact/content s} {})))]
    (is (some? rule))
    (testing "open ingress fires single-line, multi-line, and IPv6"
      (is (fires? "cidr_blocks = [\"0.0.0.0/0\"]"))
      (is (fires? "cidr_blocks = [\"10.0.0.0/8\", \"0.0.0.0/0\"]") "not only the sole element")
      (is (fires? "cidr_blocks = [\n  \"0.0.0.0/0\",\n]") "multi-line list (per-line engine)")
      (is (fires? "ipv6_cidr_blocks = [\n  \"::/0\",\n]") "IPv6 any, multi-line"))
    (testing "restricted CIDRs and prose mentions do not fire"
      (is (not (fires? "cidr_blocks = [\"10.0.0.0/8\"]")))
      (is (not (fires? "cidr_blocks = [\"192.168.1.0/24\"]")))
      (is (not (fires? "description = \"never allow 0.0.0.0/0 here\"")) "unquoted prose mention"))))

;; Finding 7: content-scan matches per-line, so require-resource-limits's
;; two-line pattern never matched and (negative mode) fired on EVERY manifest.
;; :multiline? makes it match whole-content.
(deftest ^{:stratum 2} require-resource-limits-multiline-test
  (let [rule (pack-rule "kubernetes-1.0.0.pack.edn" :k8s/require-resource-limits)
        fires? (fn [s] (boolean (detection/detect-content-scan rule {:artifact/content s} {})))]
    (is (some? rule))
    (is (true? (get-in rule [:rule/detection :multiline?])))
    (is (not (fires? "spec:\n  containers:\n  - name: app\n    resources:\n      limits:\n        cpu: 500m"))
        "a manifest WITH resource limits must pass (was firing pre-fix)")
    (is (fires? "spec:\n  containers:\n  - name: app")
        "a manifest WITHOUT resource limits fires")
    (is (nil? (detection/detect-content-scan
               rule {:artifact/content "spec:\n  containers:\n  - name: app"
                     :artifact/partial-content? true} {}))
        "an existing manifest's added lines are not judged as the whole file")))
