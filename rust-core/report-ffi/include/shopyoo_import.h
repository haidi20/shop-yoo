/* Plain C ABI for the Kotlin/Native LAN receiver.
 *
 * The sender prints JSONL; the receiver needs the rows Rust decided. UniFFI
 * records travel as `RustBuffer`s only its generatedSwift/Kotlin-JVM bindings
 * decode, and twelve hand-written C structs (one per Room table) would drift
 * the moment a column moves. Rows therefore travel as JSON, while the session
 * itself is a handle into a Rust registry.
 *
 * Nothing here writes to the database: `report-engine` validates and decides,
 * Room writes the approved batches.
 */
#ifndef SHOPYOO_IMPORT_H
#define SHOPYOO_IMPORT_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Status codes. `SHOPYOO_OK` is 0, every failure is positive. */
#define SHOPYOO_OK 0
#define SHOPYOO_DB_UNAVAILABLE 1
#define SHOPYOO_DB_BUSY 2
#define SHOPYOO_SCHEMA_UNSUPPORTED 3
#define SHOPYOO_MALFORMED_ROW 4
#define SHOPYOO_OUTPUT_UNAVAILABLE 5
#define SHOPYOO_RANGE_TOO_LONG 6
#define SHOPYOO_INVALID_RANGE 7
#define SHOPYOO_INTERNAL 8
#define SHOPYOO_FILE_UNREADABLE 9
#define SHOPYOO_FORMAT_UNSUPPORTED 10
#define SHOPYOO_VERSION_NEWER 11
#define SHOPYOO_CHECKSUM_MISMATCH 12
#define SHOPYOO_INCOMPLETE 13
#define SHOPYOO_INVALID_ROWS 14
#define SHOPYOO_INVALID_STATE 15
#define SHOPYOO_UNKNOWN_HANDLE 16

/* `policy` values, matching `ConflictPolicy`. */
#define SHOPYOO_POLICY_SKIP_EXISTING 0
#define SHOPYOO_POLICY_UPDATE_IF_NEWER 1
#define SHOPYOO_POLICY_REPLACE_ALL 2

/* JSON strings returned through `char **`. Free each with
 * `shop_yoo_import_free` exactly once; the pointer is null on failure. The
 * string is NUL-terminated and JSON never contains a NUL byte, so the caller
 * does not need a separate length. */

/* Opens a backup file and stores the session under a new handle.
 * Nothing is written to the database; the footer checksum is verified here. */
int32_t shop_yoo_import_open(const char *path, int64_t *handle_out);

/* Validates every line against the database. Returns the preview as JSON. */
int32_t shop_yoo_import_preview(int64_t handle,
                                const char *db_path,
                                int32_t policy,
                                char **out_json);

/* Next batch as JSON. `has_batch == 0` means the file is finished, not an
 * error. A batch must be acknowledged before the next one is asked for. */
int32_t shop_yoo_import_next_batch(int64_t handle,
                                   uint32_t max_rows,
                                   int32_t *has_batch,
                                   char **out_json);

/* Confirms the caller committed the last batch of `rows` rows. */
int32_t shop_yoo_import_acknowledge(int64_t handle, uint32_t rows);

/* Tally of the acknowledged batches, as JSON. */
int32_t shop_yoo_import_summary(int64_t handle, char **out_json);

/* Releases the session; a second close reports SHOPYOO_UNKNOWN_HANDLE. */
int32_t shop_yoo_import_close(int64_t handle);

/* Frees a JSON string returned by this module. */
void shop_yoo_import_free(char *json);

#ifdef __cplusplus
}
#endif

#endif /* SHOPYOO_IMPORT_H */
