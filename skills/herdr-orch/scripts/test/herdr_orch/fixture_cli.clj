(ns herdr-orch.fixture-cli
  "Run the real CLI with a file-backed HTTP transport in offline subprocess tests."
  (:require [babashka.fs :as fs]
            [babashka.http-client :as http]
            [clojure.string :as str]
            [cheshire.core :as json]
            [herdr-orch.call-env :as call-env]
            [herdr-orch.cli :as cli]
            [herdr-orch.core :as core]
            [herdr-orch.pi-adapter :as pi-adapter]
            [herdr-orch.quota-credentials :as credentials]
            [herdr-orch.routing :as routing]
            [herdr-orch.usage :as usage]))

(defn fixture-http
  "Return only a fixture response for an exact subscription endpoint.
  Missing or malformed fixtures fail closed without contacting the network."
  [{:keys [url headers]}]
  (let [provider (some (fn [[provider endpoint]] (when (= endpoint url) provider)) usage/endpoints)]
    (when-not provider (throw (ex-info "unexpected fixture endpoint" {})))
    (spit (call-env/getenv "FAKE_QUOTA_LOG") (str provider "\n") :append true)
    (try
      (let [responses (json/parse-string (slurp (call-env/getenv "FAKE_QUOTA_REPORT")))
            response (if-let [accounts (get-in responses [provider "accounts"])]
                       (get accounts (get headers "Authorization"))
                       (get responses provider))]
        (if (map? response)
          {:status (if (and (contains? response "expectedAuthorization")
                            (not= (get response "expectedAuthorization") (get headers "Authorization")))
                     401 (get response "status" 200)) :headers (get response "headers" {})
           :body (json/generate-string (get response "body"))}
          {:status 200 :body "null" :headers {}}))
      (catch Exception _ {:status 200 :body "null" :headers {}}))))

(defn- simulate-refresh!
  "Stand in for the Pi loader's OAuth refresh: FAKE_PI_REFRESH=<account>=<access> rewrites
  that account's stored token with a far-future expiry, as a successful refresh would."
  []
  (when-let [spec (not-empty (call-env/getenv "FAKE_PI_REFRESH"))]
    (let [[account access] (str/split spec #"=" 2)
          path (str (fs/path (call-env/getenv "PI_CODING_AGENT_DIR") "auth.json"))
          auth (json/parse-string (slurp path))]
      (spit path (json/generate-string
                  (update auth account assoc "access" access "expires" 4102444800000))))))

;; A wrapper diverts only inside a fixture call: a call-env snapshot whose environment
;; names FAKE_QUOTA_REPORT, which `cli-test/fake-env` always sets. Other test namespaces in
;; the same process (for example the owned usage HTTP tests) keep the real transport.
(defn- fixture-call? [] (some? (call-env/getenv "FAKE_QUOTA_REPORT")))

(defn- fixture-model-inventory []
  (simulate-refresh!)
  (vec (for [canonical (distinct (concat (keys (:models (cli/config)))
                                         (filter string? (vals (:aliases (cli/config))))))
             account (cond-> [(core/provider-prefix canonical)]
                       (= "anthropic" (core/provider-prefix canonical))
                       (into (credentials/pi-accounts (credentials/environment))))]
         {:canonical canonical :account account :reasoning (vec (sort routing/levels))})))

(def install!
  "Install the fixture transport once per process. Deref before the first fixture call;
  later derefs do nothing. Vars are replaced at the root, not with `with-redefs`, because
  parallel tests in one process would race on the restore."
  (delay
    (let [run-op pi-adapter/run-op!
          http-fn usage/default-http-fn
          get-fn http/get]
      (alter-var-root #'pi-adapter/run-op!
                      (constantly (fn [file op request]
                                    (if (and (fixture-call?) (= op "model-inventory"))
                                      {:ok true :inventory (fixture-model-inventory)}
                                      (run-op file op request)))))
      (alter-var-root #'usage/default-http-fn
                      (constantly (fn [request]
                                    (if (fixture-call?) (fixture-http request) (http-fn request)))))
      (alter-var-root #'http/get
                      (constantly (fn [& args]
                                    (if (fixture-call?)
                                      (throw (ex-info "network escaped fixture transport" {}))
                                      (apply get-fn args)))))
      true)))

(defn -main [& argv]
  @install!
  (apply cli/-main argv))

