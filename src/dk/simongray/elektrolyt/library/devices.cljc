(ns dk.simongray.elektrolyt.library.devices
  "This browser among the listener's devices, for the views: the way that
  it syncs, and how its last sync went.")

(defn way
  "The way that this browser syncs the library in `state`, as a map of its
  :kind, or nil while it has none. A browser syncs one way at a time, and
  the one kind so far is :server, the folder that the app's server keeps."
  [state]
  (when (get-in state [:server :sync-folder?])
    {:kind :server}))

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
