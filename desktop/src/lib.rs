//! Desktop reader for the shop-yoo reports served by the phone.
//!
//! The crate keeps the network, storage, and UI layers separate so the
//! logic can be tested on the host without a window or a real phone.

pub mod export;
pub mod model;
pub mod net;
pub mod report;
pub mod store;
pub mod sync;
pub mod transfer;
pub mod ui;
