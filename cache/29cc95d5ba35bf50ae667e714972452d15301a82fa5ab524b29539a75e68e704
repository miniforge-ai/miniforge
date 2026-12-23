//! In-process history notifications for runs with active readers.
//!
//! A held history long poll (`wait_new_event`) learns of new history in two
//! ways. A commit on this node publishes, for each run it changed, the newest
//! history sequence it allocated, and wakes that run's readers. Commits on
//! other nodes are seen by a timed read. Server #1683: that timed read is
//! shared. One read covers every run this process is waiting on, instead of
//! one read per held poll per second.
use std::{
    collections::{BTreeMap, HashMap},
    sync::{Arc, Mutex},
};
use tokio::{sync::Notify, time::Instant};

#[derive(Default)]
pub(super) struct HistoryWakes {
    runs: Mutex<HashMap<String, RunWaiters>>,
    /// Serializes the shared timed read, and holds when the last one started.
    timed: tokio::sync::Mutex<Option<Instant>>,
    #[cfg(test)]
    timed_turns: std::sync::atomic::AtomicUsize,
}

#[derive(Default)]
struct RunWaiters {
    notify: Arc<Notify>,
    count: usize,
    state: RunState,
}

/// What this process knows of a waited run's committed history.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(super) struct RunState {
    /// The newest committed history sequence this process has seen: from its
    /// own commits' allocators or from the shared timed read. A sequence is
    /// never lowered, so a value above a reader's cursor means a committed
    /// event the reader has not read.
    pub(super) committed: Option<i64>,
    /// Counts this node's commits that changed the run. A reader that is not
    /// already answered by `committed` reads the run itself after each one.
    pub(super) commits: u64,
    /// The shared timed read found no row for the run.
    pub(super) missing: bool,
}

impl RunState {
    /// The reader at `after` has an unread committed event.
    pub(super) fn answers(&self, after: i64) -> bool {
        self.committed.is_some_and(|committed| committed > after)
    }
}

impl HistoryWakes {
    pub(super) fn subscribe<'a>(&'a self, run_id: &'a str) -> HistoryWait<'a> {
        let mut runs = self.runs.lock().unwrap();
        let waiters = runs.entry(run_id.to_owned()).or_default();
        waiters.count += 1;
        HistoryWait {
            wakes: self,
            run_id,
            notify: waiters.notify.clone(),
        }
    }

    /// A committed transaction changed these runs. `sequences` holds the
    /// newest history sequence it allocated for a run, if it allocated one.
    pub(super) fn committed<'a>(
        &self,
        run_ids: impl IntoIterator<Item = &'a String>,
        sequences: &BTreeMap<String, i64>,
    ) {
        let mut runs = self.runs.lock().unwrap();
        if !runs.is_empty() {
            for run_id in run_ids {
                if let Some(waiters) = runs.get_mut(run_id) {
                    let state = &mut waiters.state;
                    state.commits += 1;
                    if let Some(sequence) = sequences.get(run_id) {
                        state.committed = state.committed.max(Some(*sequence));
                    }
                    waiters.notify.notify_waiters();
                }
            }
        }
    }

    /// Every run with a reader, for the shared timed read.
    pub(super) fn waited_runs(&self) -> Vec<String> {
        self.runs.lock().unwrap().keys().cloned().collect()
    }

    /// The shared timed read's answer for `runs`: each found run's committed
    /// sequence. A run whose sequence rose, or that was not found, wakes its
    /// readers.
    pub(super) fn observed(&self, runs: &[String], found: &HashMap<String, i64>) {
        let mut waited = self.runs.lock().unwrap();
        for run_id in runs {
            let Some(waiters) = waited.get_mut(run_id) else { continue };
            let state = &mut waiters.state;
            let changed = match found.get(run_id) {
                Some(sequence) if state.committed.is_none_or(|known| *sequence > known) => {
                    state.committed = Some(*sequence);
                    true
                }
                Some(_) => false,
                None => {
                    state.missing = true;
                    true
                }
            };
            if changed {
                waiters.notify.notify_waiters();
            }
        }
    }

    /// The shared timed read's lock. It holds when the last read started.
    pub(super) async fn timed(&self) -> tokio::sync::MutexGuard<'_, Option<Instant>> {
        #[cfg(test)]
        self.timed_turns.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        self.timed.lock().await
    }

    /// How many times a held poll's timer asked for the shared read.
    #[cfg(test)]
    pub(super) fn timed_turns(&self) -> usize {
        self.timed_turns.load(std::sync::atomic::Ordering::Relaxed)
    }
}

pub(super) struct HistoryWait<'a> {
    wakes: &'a HistoryWakes,
    run_id: &'a str,
    pub(super) notify: Arc<Notify>,
}

impl HistoryWait<'_> {
    /// What this process knows of the run now.
    pub(super) fn state(&self) -> RunState {
        self.wakes.runs.lock().unwrap()[self.run_id].state
    }
}

impl Drop for HistoryWait<'_> {
    fn drop(&mut self) {
        let mut runs = self.wakes.runs.lock().unwrap();
        let waiters = runs.get_mut(self.run_id).expect("subscribed run");
        waiters.count -= 1;
        if waiters.count == 0 {
            runs.remove(self.run_id);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;
    use tokio::time::timeout;

    #[tokio::test]
    async fn committed_history_wakes_only_that_runs_readers() {
        let wakes = HistoryWakes::default();
        let run = String::from("committed-run");
        let first = wakes.subscribe(&run);
        let second = wakes.subscribe(&run);
        let other = wakes.subscribe("other-run");
        let first_change = first.notify.notified();
        let second_change = second.notify.notified();
        let other_change = other.notify.notified();

        wakes.committed([&run], &BTreeMap::new());

        timeout(Duration::ZERO, first_change).await.unwrap();
        timeout(Duration::ZERO, second_change).await.unwrap();
        assert!(timeout(Duration::ZERO, other_change).await.is_err());
        assert_eq!(first.state(), RunState { committed: None, commits: 1, missing: false });
        assert_eq!(other.state(), RunState::default());
        drop(first);
        assert!(wakes.runs.lock().unwrap().contains_key(&run));
        drop(second);
        drop(other);
        assert!(wakes.runs.lock().unwrap().is_empty());
    }

    #[tokio::test]
    async fn committed_sequences_only_rise_and_answer_readers_behind_them() {
        let wakes = HistoryWakes::default();
        let run = String::from("sequenced-run");
        let wait = wakes.subscribe(&run);
        wakes.committed([&run], &BTreeMap::from([(run.clone(), 7)]));
        assert_eq!(wait.state().committed, Some(7));
        assert!(wait.state().answers(6));
        assert!(!wait.state().answers(7));
        // An older allocation never lowers what is known.
        wakes.committed([&run], &BTreeMap::from([(run.clone(), 5)]));
        assert_eq!(wait.state(), RunState { committed: Some(7), commits: 2, missing: false });
        // A sequence for a run the commit did not change publishes nothing.
        wakes.committed(std::iter::empty(), &BTreeMap::from([(run.clone(), 9)]));
        assert_eq!(wait.state().committed, Some(7));
    }

    #[tokio::test]
    async fn the_shared_read_wakes_only_runs_that_advanced_or_vanished() {
        let wakes = HistoryWakes::default();
        let (still, advanced, gone) = (String::from("still"), String::from("advanced"), String::from("gone"));
        let still_wait = wakes.subscribe(&still);
        let advanced_wait = wakes.subscribe(&advanced);
        let gone_wait = wakes.subscribe(&gone);
        let mut runs = wakes.waited_runs();
        runs.sort();
        assert_eq!(runs, [advanced.clone(), gone.clone(), still.clone()]);
        wakes.observed(&runs, &HashMap::from([(still.clone(), 3), (advanced.clone(), 4)]));
        assert_eq!(still_wait.state().committed, Some(3));
        let (still_change, advanced_change, gone_change) =
            (still_wait.notify.notified(), advanced_wait.notify.notified(), gone_wait.notify.notified());
        wakes.observed(&runs, &HashMap::from([(still.clone(), 3), (advanced.clone(), 5)]));
        assert!(timeout(Duration::ZERO, still_change).await.is_err());
        timeout(Duration::ZERO, advanced_change).await.unwrap();
        timeout(Duration::ZERO, gone_change).await.unwrap();
        assert_eq!(advanced_wait.state().committed, Some(5));
        assert!(gone_wait.state().missing);
        assert!(!still_wait.state().missing);
        // A run whose last reader left is not recreated by a late answer.
        drop(gone_wait);
        wakes.observed(&runs, &HashMap::new());
        assert!(!wakes.runs.lock().unwrap().contains_key(&gone));
    }
}
