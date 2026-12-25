(ns dk.simongray.elektrolyt.library.devices
  "This browser among the listener's devices, for the views: whether the
  app's server keeps a sync folder, and how the last sync went.")

(defn offered?
  "Whether the app's server keeps a folder that the listener's devices sync
  through, by the `state`."
  [state]
  (boolean (get-in state [:server :sync?])))

;; podcast-clj keeps what the next sync starts from in the library, which
;; the tabs share, so that every tab says the same
(defn last-sync
  "How the last sync of the library in `state` went, in any tab: a map of
  the :at when it ended and whether it :failed?, or nil before the first."
  [{:keys [library] :as state}]
  (let [{:keys [at failures]} (:sync library)]
    (when at
      {:at at :failed? (pos? (or failures 0))})))

(defn status-text
  "What Settings says of a sync that the listener asked for, by how it
  stands: :syncing, :synced, :busy while another tab syncs, or else a
  failure."
  [outcome]
  (case outcome
    :syncing "Syncing…"
    :synced  "Synced."
    :busy    "Another tab is syncing."
    "Couldn't sync."))
