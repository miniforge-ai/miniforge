(require '[ai.miniforge.agent-environment-kubernetes.cluster-target :as target]
         '[ai.miniforge.agent-environment-kubernetes.interface :as kube]
         '[ai.miniforge.agent-environment-kubernetes.room-key-test :as kt]
         '[ai.miniforge.agent-environment.interface :as env]
         '[ai.miniforge.agent-environment.conformance.fixtures :as fx]
         '[ai.miniforge.execution-grant.interface :as grant]
         '[ai.miniforge.anomaly.interface :as anomaly]
         '[clojure.string :as str])
(defn note [& args] (locking *out* (apply println "Gate" args) (flush)))
(defn ensure! [ok message] (when-not ok (throw (ex-info message {}))))
(def cluster (target/native-target))
(ensure! (and cluster (nil? (target/kind-target))) "wrong cluster")
(def admin (partial target/pinned-run kube/kubectl-run cluster))
(def run (partial admin (:cluster/settings cluster)))
(def settings (assoc (:cluster/settings cluster) :kubernetes/room-api (#'kt/addresses run)))
(def provider (kube/create-provider settings (partial #'kt/as-provider admin)))
(def w (fx/world provider :isolation/shared-kernel))
(def live (atom {}))
(defn leased [k]
  (let [a (get w k) c (:c w)
        req (assoc (fx/request w a) :environment/namespace-key? true
                   :environment/limits {:limits/cpu-millicores 1000 :limits/memory-mib 1024 :limits/ephemeral-storage-mib 2048})
        g (grant/issue {:principal (str (:acting/principal-id a)) :effect-class :effect/provision
                        :scope (assoc (select-keys req [:environment/tenant-id :environment/run-id]) :environment/namespace-key? true)
                        :expires-at (:expires-at w)} (:now w))
        _ (swap! (:grants w) assoc (:grant/id g) g)
        pf (env/preflight c a req)
        _ (note k :preflight (:preflight/failures pf))
        _ (ensure! (= [] (:preflight/failures pf)) "preflight")
        room (env/acquire! c a g req)
        lease (or (:environment/lease room) (get-in room [:anomaly/data :environment/lease]))
        nsname (:environment/namespace room)
        pod (str "workload-" (last (str/split (str (:environment/uid room)) #"/")))]
    (when lease (swap! live assoc k [a lease nsname]))
    (note k :acquire (anomaly/subtype room) nsname)
    (ensure! (and lease nsname) "acquire")
    (let [cp (run ["-n" nsname "cp" (str (System/getenv "RUNNER_TEMP") "/shop") (str pod ":/work/app")] nil)]
      (note k :fixture-transfer (:kubectl/exit cp))
      (ensure! (= 0 (:kubectl/exit cp)) "copy"))
    nsname))
(defn execute [k argv ms]
  (let [[a lease] (get @live k)]
    (env/exec! (:c w) a lease {:exec/argv argv :exec/timeout-ms ms})))
(def prefix "cd /work/app && export HOME=/tmp PATH=/work/app:$PATH TILT_DISABLE_ANALYTICS=1 TILT_ANALYTICS_OPT=opt-out && ")
(defn shell [k s ms] (execute k ["sh" "-c" (str prefix s)] ms))
(defn can [k space expected]
  (let [r (shell k (str "kubectl auth can-i create deployments.apps -n " space) 30000)
        actual (str/trim (str (:exec/stdout r)))]
    (note k :can-deploy space actual)
    (= expected actual)))
(defn tilt [k barrier]
  @barrier
  (let [start (System/currentTimeMillis)
        r (shell k "exec timeout 540 tilt ci -f Tiltfile.room --context room --timeout 8m" 560000)
        end (System/currentTimeMillis)
        output (str (:exec/stdout r) "\n" (:exec/stderr r))]
    (note k :smoke (str/includes? output "fixture-shop smoke: ok"))
    (note k :tilt (:exec/exit r) (anomaly/subtype r) start end)
    (doseq [line (take-last 18 (filter #(re-find #"(?i)fail|error|panic|apiVersion|cannot|refused|missing|stopped|not allowed|forbidden|denied|refus|allow_k8s|context|smoke:|timed out|unable|succeeded|success|not found|unsupported" %) (str/split-lines output)))
            :when (not (re-find #"(?i)authorization|bearer|token|secret|password|credentials|kubeconfig|eyJ" line))]
      (note k (subs line 0 (min 270 (count line)))))
    [start end (and (= 0 (:exec/exit r)) (str/includes? output "fixture-shop smoke: ok"))]))
(defn judge [k]
  (let [[a lease space] (get @live k)
        check {:check/name :shop :check/kind :check/command :check/timeout-seconds 15
               :check/argv ["sh" "/work/app/hooks/smoke.sh"] :check/expect-exit-code 0}
        result (env/judge! (:c w) a lease (fx/declaring check) 0)]
    (note k :judge (:readiness/ready? result) (:readiness/reason result) (:readiness/exit-code result) (anomaly/subtype result))
    (true? (:readiness/ready? result))))
(defn db-isolated [k local peer]
  (let [db (fn [space] (:exec/exit (shell k (str "timeout 5 nc -w 3 db." space ".svc 5432 </dev/null") 15000)))
        ours (db local) theirs (db peer)]
    (note k :db-local ours :db-peer theirs)
    (and (= 0 ours) (contains? #{1 124 137 143} theirs))))
(defn release [k]
  (when-let [[a lease space] (get @live k)]
    (let [r (env/release! (:c w) a lease)
          ok (= :outcome/applied (:call/outcome r))]
      (note k :release (:call/outcome r) (anomaly/subtype r))
      (when ok (swap! live dissoc k))
      ok)))
(defn gate []
  (let [installed (kube/install-access! settings admin)]
    (note :installed (peek (:install/steps installed)))
    (ensure! (= :outcome/applied (:step/outcome (peek (:install/steps installed)))) "install"))
  (try
    (let [a (leased :a) b (leased :b)]
      (ensure! (and (not= a b) (can :a a "yes") (can :b b "yes") (can :a b "no") (can :b a "no")) "isolation")
      (let [barrier (promise) as (future (tilt :a barrier)) bs (future (tilt :b barrier))
            _ (deliver barrier true) [sa ea oka] @as [sb eb okb] @bs]
        (note :overlap-ms (- (min ea eb) (max sa sb)))
        (doseq [[k [_ _ space]] @live]
          (let [r (run ["-n" space "get" "deploy,job,pod" "--no-headers"] nil)]
            (doseq [line (str/split-lines (:kubectl/out r))] (note k :object (take 4 (str/split line #"\s+"))))))
        (ensure! (and oka okb (< (max sa sb) (min ea eb))) "tilt or smoke")
        (let [results (mapv judge [:a :b])] (ensure! (every? true? results) "judge"))
        (ensure! (and (db-isolated :a a b) (db-isolated :b b a)) "db isolation")
        (ensure! (release :a) "release a")
        (ensure! (and (judge :b) (can :b b "yes")) "surviving tenant")
        (ensure! (release :b) "release b")))
    (finally (doseq [k (keys @live)] (release k)))))
(try (gate) (note :passed) (System/exit 0)
     (catch Throwable t (note :failed (.getName (class t)) (when (instance? clojure.lang.ExceptionInfo t) (ex-message t))) (System/exit 1)))
