/* Plain C ABI for the Kotlin/Native LAN sender.
 *
 * UniFFI hands records back as `RustBuffer`s that only its generated
 * Swift/Kotlin-JVM bindings decode, so this hand-written boundary keeps to
 * fixed-layout structs and UTF-8 strings that cinterop can check.
 *
 * Every rule (which rows travel, what is valid, conflict resolution) still
 * lives in `report-engine`; the file is written by Rust and the Room database
 * is only ever opened read-only.
 */
#ifndef SHOPYOO_EXPORT_H
#define SHOPYOO_EXPORT_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* `ShopYooExportResult.code` values. */
#define SHOPYOO_OK 0
#define SHOPYOO_DB_UNAVAILABLE 1
#define SHOPYOO_DB_BUSY 2
#define SHOPYOO_SCHEMA_UNSUPPORTED 3
#define SHOPYOO_MALFORMED_ROW 4
#define SHOPYOO_OUTPUT_UNAVAILABLE 5
#define SHOPYOO_RANGE_TOO_LONG 6
#define SHOPYOO_INVALID_RANGE 7
#define SHOPYOO_INTERNAL 8

/* `preset` values, matching `report_engine::ReportPreset`. */
#define SHOPYOO_PRESET_TODAY 0
#define SHOPYOO_PRESET_WEEK 1
#define SHOPYOO_PRESET_MONTH 2
#define SHOPYOO_PRESET_RANGE 3
#define SHOPYOO_PRESET_ALL 4

/* Whole-database snapshot (`since_millis == 0`) or one device's changes. */
#define SHOPYOO_KIND_SNAPSHOT 0
/* Report export of one period, the "hanya periode ini" option. */
#define SHOPYOO_KIND_PERIOD 1

/* Canonical JSONL, the format a backup can be imported back. */
#define SHOPYOO_FORMAT_JSONL 0
/* Human-readable CSV for a spreadsheet; cannot be imported back. */
#define SHOPYOO_FORMAT_CSV 1

typedef struct ShopYooExportRequest {
    /* Room database file, opened read-only. */
    const char *db_path;
    /* File to create or truncate. */
    const char *out_path;
    /* Device written in the meta line; also the change filter. */
    const char *device_id;
    /* App version written in the meta line. */
    const char *app_version;
    /* IANA zone of the store; only read for KIND_PERIOD. */
    const char *zone_id;
    /* Clock of the meta line, UTC epoch millis. */
    int64_t now_millis;
    /* Snapshot filter; 0 means every device's rows. */
    int64_t since_millis;
    /* First/last day of PRESET_RANGE, in epoch days. */
    int64_t start_epoch_day;
    int64_t end_epoch_day;
    /* One of SHOPYOO_KIND_*. */
    int32_t kind;
    /* One of SHOPYOO_PRESET_*, only read for KIND_PERIOD. */
    int32_t preset;
    /* One of SHOPYOO_FORMAT_*; a snapshot is always JSONL. */
    int32_t format;
    /* Whether start_epoch_day/end_epoch_day are meaningful. */
    int32_t has_start;
    int32_t has_end;
    int32_t include_logo;
    int32_t include_device_settings;
    int32_t include_camera_config;
} ShopYooExportRequest;

typedef struct ShopYooExportResult {
    /* One of SHOPYOO_*; every other field is zero unless this is OK. */
    int32_t code;
    /* Lines written, including meta and footer. */
    uint32_t lines;
    /* Orders carried by the file. */
    uint32_t orders;
    /* Bytes written, including the footer. */
    uint64_t bytes;
    /* Lowercase SHA-256 of the payload; empty for CSV. */
    char sha256[65];
} ShopYooExportResult;

/* Counts of a would-be export. Mirrors `ShopYooPreviewResult` in Rust. */
typedef struct ShopYooPreviewResult {
    /* One of SHOPYOO_*; every other field is zero unless this is OK. */
    int32_t code;
    /* Orders inside the requested period. */
    uint32_t orders;
    /* Order lines inside the requested period. */
    uint32_t items;
    /* Distinct catalog products sold in the period. */
    uint32_t products;
    /* Supplier purchases in the backup. */
    uint32_t purchases;
    /* Rough JSONL size, for the "perkiraan" line. */
    uint64_t estimated_bytes;
} ShopYooPreviewResult;

/* Writes the requested export and fills `out`.
 *
 * Returns the same code as `out->code`, so a caller that only checks the
 * return value cannot miss a failure. Never panics across the boundary. */
int32_t shop_yoo_export(const ShopYooExportRequest *request, ShopYooExportResult *out);

/* Counts what a period export would carry, without writing anything.
 *
 * Only `KIND_PERIOD` is meaningful: a snapshot has no period to preview.
 * Returns the same code stored in `out->code`. */
int32_t shop_yoo_export_preview(const ShopYooExportRequest *request, ShopYooPreviewResult *out);

#ifdef __cplusplus
}
#endif

#endif /* SHOPYOO_EXPORT_H */
