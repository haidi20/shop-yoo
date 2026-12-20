//! Size and peak-memory check for a big exchange file.
//!
//! A counting global allocator records the peak live bytes while a large
//! export is built and parsed, so a regression that starts buffering whole
//! rows twice shows up as a number, not a feeling.

use std::alloc::{GlobalAlloc, Layout, System};
use std::sync::atomic::{AtomicUsize, Ordering};

use shopyoo_desktop::transfer::{checksum, parse_export};

struct Counting;

static LIVE: AtomicUsize = AtomicUsize::new(0);
static PEAK: AtomicUsize = AtomicUsize::new(0);

unsafe impl GlobalAlloc for Counting {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        let pointer = unsafe { System.alloc(layout) };
        if !pointer.is_null() {
            let live = LIVE.fetch_add(layout.size(), Ordering::SeqCst) + layout.size();
            PEAK.fetch_max(live, Ordering::SeqCst);
        }
        pointer
    }

    unsafe fn dealloc(&self, pointer: *mut u8, layout: Layout) {
        LIVE.fetch_sub(layout.size(), Ordering::SeqCst);
        unsafe { System.dealloc(pointer, layout) }
    }
}

#[global_allocator]
static ALLOCATOR: Counting = Counting;

/// Builds an export with `count` orders.
fn build(count: usize) -> String {
    let meta = r#"{"type":"meta","format":"shop-yoo-data","version":1,"db_schema":17,"exported_at":"2026-12-19T08:00:00Z"}"#;
    let mut content = String::with_capacity(count * 160);
    content.push_str(meta);
    content.push('\n');
    for id in 0..count {
        content.push_str(&format!(
            r#"{{"type":"order","row":{{"id":{id},"created_at":{id},"updated_at":{id},"grand_total":90000,"customer_name":"Pelanggan {id}","payment_method":"Tunai"}}}}"#
        ));
        content.push('\n');
    }
    format!(
        "{content}{{\"type\":\"footer\",\"sha256\":\"{}\"}}\n",
        checksum(&content)
    )
}

#[test]
fn a_large_export_parses_within_a_memory_budget() {
    const COUNT: usize = 100_000;
    let text = build(COUNT);
    let file_bytes = text.len();

    PEAK.store(LIVE.load(Ordering::SeqCst), Ordering::SeqCst);
    let parsed = parse_export(&text).unwrap();
    let peak = PEAK.load(Ordering::SeqCst);

    assert_eq!(parsed.orders.len(), COUNT);
    // Budget: one copy of the file plus at most 400 bytes per parsed row
    // (OrderRow fields, two heap strings, and allocator overhead). A parser
    // that buffered the whole file a second time would add ~15 MB here.
    let budget = file_bytes + COUNT * 400;
    assert!(
        peak <= budget,
        "peak {peak} bytes for a {file_bytes}-byte file (budget {budget})"
    );
}
