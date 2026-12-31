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
(ns ai.miniforge.sandbox.local-routes-integration-test
  (:require
   [ai.miniforge.sandbox-http.local-routes :as routes]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} definition [context]
  (let [pin (get-in context [:targets :plan])
        summary {"id" "example/orders" "version" "1.0.0" "project" {"name" "Local" "id" (str (:project pin))}
                 "isolation" "shared-kernel" "lifetimeSeconds" 1800 "data" {"kind" "empty"}}]
    (assoc (select-keys pin [:project :definition :dataset]) :tenant fx/tenant :summary summary)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise! [{:keys [ports journal target fence]} id _]
  (let [owner {:identity/caller "operator" :identity/tenant {:tenant/id fx/tenant} :identity/principal fx/principal}
        context (-> fx/context (assoc-in [:snapshot :tenant] fx/tenant)
                    (update-in [:snapshot :actions] conj :sandbox/discover))
        session (:session context)
        row (definition context)
        live {:target target :context context :definitions [row] :rows [] :allow? (constantly true)
              :policy-project (get-in context [:targets :project])}
        snapshot (atom live)
        service {:fence fence :owner owner :target target :policy-revision 1 :clock (:clock ports)
                 :resolve! (fn [_] @snapshot) :epoch "private" :db ports :journal journal}
        bound (routes/bind service #{:catalog :list :inspect :create :status :events})
        invoke! (fn [action path]
                  ((bound action) session (assoc (dissoc fx/command :mutation) :read {:path path :version "1.0"})))
        catalog! #(invoke! :catalog "/v1/definitions")
        url (str "/v1/operations/" id)
        status! #(invoke! :status url)]
    (is (nil? (routes/bind service #{:destroy})))
    (is (= {:status 503} (catalog!)))
    (.lock fence)
    (try
      (is (= {:status 400} ((:status bound) session fx/command)))
      (is (= {:status 401} ((:create bound) (random-uuid) fx/command)))
      (is (= {:status 401} ((:create bound) session (assoc fx/command :principal (random-uuid)))))
      (is (= {:status 200 :projection {"definitions" [(:summary row)]}} (catalog!)))
      (is (= {:status 200 :projection {"environments" []}} (invoke! :list "/v1/environments")))
      (is (= {:status 404} (invoke! :inspect (str "/v1/environments/" (random-uuid)))))
      (is (= {:status 202 :operation-id id} ((:create bound) session fx/command)))
      (is (= 200 (:status (status!))))
      (is (= 200 (:status (invoke! :events (str url "/events")))))
      (doseq [[path value] [[[:target] (random-uuid)] [[:context :snapshot :tenant] (random-uuid)]
                            [[:context :snapshot :mapping-revision] 2] [[:context :checker] (constantly :indeterminate)]]]
        (reset! snapshot (assoc-in live path value))
        (is (= {:status 503} (catalog!)))
        (is (= {:status 503} (status!))))
      (doseq [action [:sandbox/discover :sandbox/read]]
        (reset! snapshot (update-in live [:context :snapshot :actions] disj action))
        (is (= {:status 200 :projection {"definitions" []}} (catalog!))))
      (is (= {:status 404} (status!)))
      (let [check (fn [& _]
                    (when (.isHeldByCurrentThread fence) (.unlock fence))
                    :allow)]
        (reset! snapshot (assoc-in live [:context :checker] check))
        (try
          (is (= {:status 503} (catalog!)))
          (finally (when-not (.isHeldByCurrentThread fence) (.lock fence)))))
      (finally (.unlock fence)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} authorize-at-dispatch
  (w/exercise! exercise!))

(comment (authorize-at-dispatch))
