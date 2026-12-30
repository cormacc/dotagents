(ns hooks.squint
  (:require [clj-kondo.hooks-api :as api]))

(defn- clause-named [kind node]
  (and (api/list-node? node)
       (= kind (some-> node :children first api/sexpr))))

(defn defclass
  "Present a Squint class as a `deftype`, whose fields are in scope in each method.
  The superclass and field initialisers stay visible as ordinary expressions."
  [{:keys [node]}]
  (let [[_ class-name & body] (:children node)
        {fields true others false} (group-by #(boolean (clause-named 'field %)) body)
        {supers true members false} (group-by #(boolean (clause-named 'extends %)) others)
        ;; A `deftype` method needs a protocol first; a constructor can precede `Object`.
        members (remove #(= 'Object (api/sexpr %)) members)]
    {:node (with-meta
             (api/list-node
              (concat [(api/token-node 'do)]
                      (mapcat #(rest (:children %)) supers)
                      (mapcat #(drop 2 (:children %)) fields)
                      [(api/list-node
                        (list* (api/token-node 'deftype)
                               class-name
                               (api/vector-node (map #(second (:children %)) fields))
                               (api/token-node 'Object)
                               members))]))
             (meta node))}))
