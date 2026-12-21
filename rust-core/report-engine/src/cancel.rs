//! Cooperative cancellation for the report reader.
//!
//! The read is a blocking SQLite walk on a background thread, so a Kotlin
//! coroutine cancellation cannot interrupt it: the FFI call has no suspension
//! point. A caller-held flag is checked between pages instead, which bounds
//! the wasted work to one page (500 orders) after the user changes the filter.
//!
//! The flag is only ever set to `true`; a new report gets a new token.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

/// A shared "stop at the next page boundary" flag.
#[derive(Debug, Clone, Default)]
pub struct CancelToken {
    flag: Arc<AtomicBool>,
}

impl CancelToken {
    /// Creates a token that is not cancelled.
    pub fn new() -> Self {
        Self::default()
    }

    /// Asks the reader to stop at the next page boundary.
    ///
    /// Safe to call from any thread, including while a read is running.
    pub fn cancel(&self) {
        self.flag.store(true, Ordering::Relaxed);
    }

    /// Whether [`CancelToken::cancel`] has been called.
    pub fn is_cancelled(&self) -> bool {
        self.flag.load(Ordering::Relaxed)
    }
}

#[cfg(test)]
mod tests {
    use super::CancelToken;

    #[test]
    fn a_fresh_token_is_not_cancelled_and_stays_cancelled() {
        let token = CancelToken::new();
        assert!(!token.is_cancelled());
        token.cancel();
        assert!(token.is_cancelled());
        assert!(token.clone().is_cancelled());
    }
}
