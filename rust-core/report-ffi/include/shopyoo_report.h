/* Plain C ABI for the Kotlin/Native report and purchase readers.
 *
 * Android calls `report-engine` through UniFFI records. Kotlin/Native cannot
 * decode those `RustBuffer`s, so the same engine is exposed here two ways:
 * small fixed-layout requests/results for a period window, and JSON for the
 * aggregate rows. Every rule (window bounds, range cap, grouping, price
 * history) stays in `report-engine`; the database is opened read-only.
 */
#ifndef SHOPYOO_REPORT_H
#define SHOPYOO_REPORT_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Status codes. `SHOPYOO_OK` is 0, every failure is positive. Codes 1..16
 * share their meaning with `shopyoo_import.h`. */
#define SHOPYOO_OK 0
#define SHOPYOO_DB_UNAVAILABLE 1
#define SHOPYOO_DB_BUSY 2
#define SHOPYOO_SCHEMA_UNSUPPORTED 3
#define SHOPYOO_MALFORMED_ROW 4
#define SHOPYOO_OUTPUT_UNAVAILABLE 5
#define SHOPYOO_RANGE_TOO_LONG 6
#define SHOPYOO_INVALID_RANGE 7
#define SHOPYOO_INTERNAL 8
#define SHOPYOO_INVALID_ZONE 17
#define SHOPYOO_CANCELLED 18
#define SHOPYOO_OVERFLOW 19
#define SHOPYOO_PAGE_LIMIT 20

/* `preset` values, matching `report_engine::ReportPreset`. */
#define SHOPYOO_PRESET_TODAY 0
#define SHOPYOO_PRESET_WEEK 1
#define SHOPYOO_PRESET_MONTH 2
#define SHOPYOO_PRESET_RANGE 3
#define SHOPYOO_PRESET_ALL 4

/* One period request, judged in the store's zone. */
typedef struct ShopYooReportPeriod {
    /* One of SHOPYOO_PRESET_*. */
    int32_t preset;
    /* Whether start_epoch_day/end_epoch_day are meaningful. */
    int32_t has_start;
    int32_t has_end;
    /* First/last day of PRESET_RANGE, in epoch days (inclusive). */
    int64_t start_epoch_day;
    int64_t end_epoch_day;
    /* Wall clock in UTC millis; the result never reads the device clock. */
    int64_t now_millis;
    /* IANA zone of the store, e.g. Asia/Makassar. */
    const char *zone_id;
} ShopYooReportPeriod;

/* Half-open UTC window of a period. */
typedef struct ShopYooReportBounds {
    /* One of SHOPYOO_*; the millis are zero unless this is OK. */
    int32_t code;
    int64_t start_millis;
    int64_t end_millis;
} ShopYooReportBounds;

/* Resolves the window of `period` without touching the database.
 * Returns the same code stored in `out->code`. */
int32_t shop_yoo_report_bounds(const ShopYooReportPeriod *period, ShopYooReportBounds *out);

/* Creates a cancel handle for one read; the caller frees it afterwards. */
int64_t shop_yoo_report_cancel_new(void);

/* Asks a read using `handle` to stop at the next page boundary. */
int32_t shop_yoo_report_cancel_fire(int64_t handle);

/* Drops the handle. Unknown handles report SHOPYOO_INTERNAL. */
int32_t shop_yoo_report_cancel_free(int64_t handle);

/* Reads both report tabs for the window Kotlin already decided.
 *
 * `hidden_ids_json` is a JSON array of product ids hidden from the Products
 * tab (empty string or `[]` for none). `cancel_handle` is 0 for "never
 * cancel". On success `out_json` receives a JSON object the caller frees with
 * shop_yoo_report_free. */
int32_t shop_yoo_report_summarize(const char *db_path, int64_t start_millis, int64_t end_millis,
                                  const char *zone_id, const char *hidden_ids_json,
                                  int64_t cancel_handle, char **out_json);

/* Summarizes supplier purchases for `period` as JSON. */
int32_t shop_yoo_purchase_summary(const char *db_path, const ShopYooReportPeriod *period,
                                  char **out_json);

/* Newest paid price per lookup as a JSON array aligned with `lookups_json`
 * (`[{"productId":"p1","unit":"kg"}]`); `null` entries mean no history. */
int32_t shop_yoo_purchase_suggest(const char *db_path, const char *lookups_json,
                                  const char *supplier_key, char **out_json);

/* Frees a JSON string returned by this header. */
void shop_yoo_report_free(char *json);

#ifdef __cplusplus
}
#endif

#endif
