(ns org-tasks.browser-test
  "Runs the scenarios that `herdr-app/tests/org-tasks-browser.test.mjs` runs on the
  Squint output, so both hosts have the same browser."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [clojure.walk :as walk]
            [nexus.core :as nexus]
            [org-tasks.browser :as browser]))

(def ^:private effects
  {:state/assoc (fn [_ {:keys [!state]} & kvs] (swap! !state merge (apply hash-map kvs)))
   :tree/scroll-to-cursor (fn [& _])
   :command/run (fn [_ {:keys [!run]} cmd opts _] (swap! !run conj [cmd opts]))
   :remove/preview (fn [_ {:keys [!state !previews]} id]
                     (swap! !previews conj id)
                     (swap! !state assoc :remove-confirmation {:task-id id}))})

(defn- run [{:keys [tasks selected text reveal without changed] ks :keys}]
  (let [system {:!state (atom (browser/open-tasks {} tasks selected)) :!run (atom []) :!previews (atom [])}
        dispatch! #(nexus/dispatch {:nexus/system->state (comp deref :!state)
                                    :nexus/effects effects
                                    :nexus/actions browser/actions}
                                   system {} %)]
    (doseq [k ks] (dispatch! (browser/actions-for-key #(= k %))))
    (when (or without changed)
      (swap! (:!state system) browser/reload-tasks
             (vec (keep #(when-not (= without (:id %)) (if (= (:id changed) (:id %)) changed %)) tasks)) nil))
    (when text
      (dispatch! [[:state/assoc :new-task (assoc (:new-task @(:!state system)) :input text)]
                  [:new-task/submit]]))
    (when reveal (dispatch! (browser/reveal-task @(:!state system) reveal)))
    (let [state @(:!state system)]
      {:visible (mapv :id (:visible-tasks state))
       :cursor (browser/cursor-id state)
       :previews @(:!previews system)
       :run (walk/postwalk #(if (keyword? %) (name %) %) @(:!run system))})))

(def ^:private fixtures
  (json/parse-stream (io/reader "skills/org-tasks/scripts/test/fixtures/browser/scenarios.json") true))

(defn- run-board
  "The current card after each key, what the other actions are, and what replaces the last
  card when it goes."
  [columns {:keys [card] ks :keys}]
  (let [step (fn [{:keys [card] :as state} k]
               (reduce (fn [state [action delta :as whole]]
                         (case action
                           :board/card (update state :card #(or (:key (browser/card-beside columns % delta)) %))
                           :board/column (update state :card #(or (:key (browser/card-across columns % delta)) %))
                           :board/move-card (update state :run conj ["board/move-card" (browser/status-beside columns card delta)])
                           (update state :run conj (update whole 0 #(subs (str %) 1)))))
                       state (browser/board-actions-for-key #(= k %))))
        states (rest (reductions step {:card card :run []} ks))]
    {:cards (mapv :card states)
     :run (:run (last states))
     :near (mapv :key (browser/cards-near columns (:card (last states))))}))

(deftest board-scenarios
  (let [{:keys [columns board]} fixtures]
    (is (seq board))
    (doseq [scenario board]
      (testing (:name scenario)
        (is (= (merge {:run []} (select-keys scenario [:cards :run :near]))
               (run-board columns scenario)))))))

(deftest scenarios
  (let [{:keys [tasks scenarios]} fixtures]
    (is (seq scenarios))
    (doseq [scenario scenarios]
      (testing (:name scenario)
        (is (= (-> {:previews []}
                   (merge (select-keys scenario [:visible :cursor :previews]))
                   (assoc :run (walk/stringify-keys (:run scenario))))
               (run (merge {:tasks tasks} scenario))))))))
