# `ValueSet` Pre-Expansion

A `ValueSet` defines its membership through `compose.include` / `compose.exclude` rules rather than an
explicit list of codes. *Expansion* is the act of resolving those rules against the referenced
CodeSystems to produce the concrete set of codes the `ValueSet` contains. The JPA server supports two
expansion strategies, and chooses between them automatically depending on what is available:

- **Persisted pre-expansion** — the expanded concept list is computed ahead of time by a background
  job and stored in the database (`TRM_VALUESET_CONCEPT`), keyed to the `ValueSet` entity in
  `TRM_VALUESET`. Subsequent `$expand` and `$validate-code` calls read directly from these tables,
  avoiding the cost of resolving the compose rules on every request. This scales to very large
  ValueSets.
- **In-memory expansion** — when a persisted pre-expansion is not available (or not yet complete),
  the server falls back to expanding the `ValueSet` on the fly, in memory, for that single request. The
  result is not persisted.

The two strategies are complementary: pre-expansion is an optimization, and in-memory expansion is
the always-available fallback that guarantees correctness even before (or without) pre-expansion.

<a id="how-expansion-is-chosen"></a>

## How Expansion Is Chosen

For both `$expand` and `$validate-code`, the server looks up the `ValueSet` in the terminology
tables and inspects its [expansion status](#expansion-statuses):

- If the `ValueSet` **is not present** in the terminology tables, the server performs an **in-memory**
  expansion.
- If the `ValueSet` **is present but its status is not `EXPANDED`** (e.g. still queued, in progress, or
  failed), the server also falls back to **in-memory** expansion for that request.
- If the `ValueSet` **is present and `EXPANDED`**, the server serves the request from the **persisted**
  pre-expanded concepts.

In-memory expansion is provided by `InMemoryTerminologyServerValidationSupport`, which expands
ValueSets and validates codes entirely in memory. Because it does not touch the terminology tables,
it works the same whether or not pre-expansion is enabled — it is simply slower for large ValueSets,
which is the problem pre-expansion exists to solve.


<a id="background-pre-expansion-job"></a>

## The Background Pre-Expansion Job

Pre-expansion runs as an asynchronous job rather than something requested directly. What queues that
job depends on which resource changed:

- **Creating or updating a `ValueSet`** queues a pre-expansion job for that `ValueSet` in the same
  transaction that stores it. The job starts after that transaction commits, and the `ValueSet` is not
  stored if its job cannot be created.
- **Creating, updating or uploading a `CodeSystem`** resets the pre-expansion of the ValueSets that include it to
  `NOT_EXPANDED`:
  - `EXPANDED` (or in-progress) ones, including one expanded while the `CodeSystem` was a `content=not-present`
    placeholder. Their stored expansion is cleared.
  - `FAILED_TO_EXPAND` ones, whatever the failure was. They keep their error until a pre-expansion job starts
    for them.

  This does not queue a pre-expansion job itself. The [scheduled pre-expansion](#scheduled-pre-expansion) queues
  one for each of these ValueSets. Until their job has run, they are expanded in memory on each
  request. To find them, call [`$hapi.fhir.expansion-status`](#expansion-status) with
  `expansionStatus=NOT_EXPANDED`. A terminology upload
  (`$hapi.fhir.upload-terminology.create-job`) resets them when it finishes; an `ADD` or `REMOVE` upload also
  resets them as each part of it is stored. A pre-expansion job that had already started when the `CodeSystem` was
  stored is discarded when it finishes, so it cannot store the old codes. A job that starts while the `CodeSystem`
  is being stored is not discarded and can still store them: if a `ValueSet`'s expansion lacks the new codes,
  invoke `$invalidate-expansion` on it.

  A `ValueSet` that uses the `CodeSystem` only through an included `ValueSet` keeps its status and expansion,
  unless its expansion already holds codes from the `CodeSystem`: invoke `$invalidate-expansion` on it after
  loading the `CodeSystem`. While the `ValueSet` `reference` search parameter is disabled, the same applies to
  failed and expanded ValueSets that hold none of the `CodeSystem`'s codes.
- **Calling [`$invalidate-expansion`](#invalidate-expansion)** on a `ValueSet` explicitly queues a
  pre-expansion job for it, regardless of its current status.
- <a id="scheduled-pre-expansion"></a>**The scheduled pre-expansion** runs every 10 seconds, on one server of a cluster
  at a time. It queues a pre-expansion job for each `NOT_EXPANDED` `ValueSet` that has none queued or running, such
  as one whose pre-expansion a `CodeSystem` change reset or one stored while pre-expansion was disabled, oldest
  first. It queues jobs only while fewer than 50 pre-expansion jobs are queued or running, however they were
  started. It does not retry a `FAILED_TO_EXPAND` `ValueSet`. Storing a `CodeSystem` it includes resets it to
  `NOT_EXPANDED`, so a later pass queues it; updating the `ValueSet` or calling `$invalidate-expansion` on it queues
  a job directly.

  It queues nothing while a terminology upload job or an asynchronous package install job is queued or running, so
  that it does not queue jobs for ValueSets the upload or install is still resetting.

  It does not wait for other bulk loads, such as a synchronous package install, a bulk `$import` or a script
  storing `CodeSystem`s. A job it queues during such a load can be reset by a later `CodeSystem` in the same load and
  run again. The expansions are still correct, but the load runs more pre-expansion jobs than it needs. For a long load of
  `CodeSystem`s used by many or large ValueSets, disable the pre-expansion task
  (`JpaStorageSettings#setEnableTaskPreExpandValueSets(false)`, on every server of a cluster) for the duration of
  the load. When it is enabled again, the scheduled pre-expansion queues a job for each `ValueSet` left
  `NOT_EXPANDED`.

Whichever way it is queued, the job performs the same steps:

1. Sets the ValueSet's status to `EXPANSION_IN_PROGRESS`.
2. Resolves the `compose` rules and writes the resulting concepts to `TRM_VALUESET_CONCEPT` (with
   designations in `TRM_VALUESET_C_DESIGNATION`).
3. On success, sets the status to `EXPANDED` and records the completion time.
4. On failure, sets the status to `FAILED_TO_EXPAND` and persists the failure reason in the
   `EXPANSION_ERROR` column of `TRM_VALUESET`.

A job that fails unexpectedly or is cancelled before its last step also ends with the status
`FAILED_TO_EXPAND`, and `EXPANSION_ERROR` then holds the error message of the batch job. The concepts
the job had written so far are removed by a separate batch job, `PRE_EXPAND_VALUESET_CLEANUP`. A job
that was superseded, for example because the `ValueSet` was updated while it ran, does not change the
status set by the job that replaced it. If a `CodeSystem` the `ValueSet` includes is stored while the job
runs and the job then fails, the job leaves the `ValueSet` `NOT_EXPANDED`, so that the scheduled
pre-expansion queues it again.

While a terminology reindex is running, the job waits and retries until the reindex has finished.

The expanded data lives in the database and is reused across server restarts.

<a id="expansion-statuses"></a>

## Expansion Statuses

Each `ValueSet` has an expansion status stored in the `TRM_VALUESET` table:

| Status | Meaning |
|---|---|
| `NOT_EXPANDED` | Not expanded yet, or its pre-calculated expansion was invalidated |
| `EXPANSION_IN_PROGRESS` | Currently being expanded |
| `EXPANDED` | Successfully expanded; served from the persisted concept tables |
| `FAILED_TO_EXPAND` | Expansion failed; see `EXPANSION_ERROR` for reason |
| `NOT_ACTIVE` | `ValueSet` is inactive and will not be expanded |

<a id="operations"></a>

## Operations

ValueSet expansion is exercised through a mix of FHIR-standard and HAPI-specific operations:

| Operation | Source | Purpose |
|---|---|---|
| [`$expand`](#expand) | [FHIR standard](http://hl7.org/fhir/valueset-operation-expand.html) | Expand a `ValueSet` and return its concepts. Served from the persisted pre-expansion when available. |
| `$validate-code` | [FHIR standard](http://hl7.org/fhir/valueset-operation-validate-code.html) | Validate that a code is a member of a `ValueSet`. Uses the persisted pre-expansion when the `ValueSet` is `EXPANDED` (see [How Expansion Is Chosen](#how-expansion-is-chosen)). |
| [`$hapi.fhir.expansion-status`](#expansion-status) | HAPI-specific | Report the pre-expansion status of all ValueSets. |
| [`$invalidate-expansion`](#invalidate-expansion) | HAPI-specific | Reset a ValueSet's status and queue it for re-expansion. |

<a id="expand"></a>

### Expanding a ValueSet: `$expand`

`$expand` is the standard FHIR ValueSet expansion operation — its general behavior and full parameter
list are defined in the [FHIR specification](http://hl7.org/fhir/valueset-operation-expand.html). Only
the JPA-server-specific aspects are described here.

**Pre-expansion serving.** When the target `ValueSet` has been pre-expanded (status `EXPANDED`), the
JPA server returns the concepts directly from the persisted terminology tables; otherwise it falls
back to an in-memory expansion for that request (see [How Expansion Is Chosen](#how-expansion-is-chosen)).

**Supported parameters.** The JPA server implements a subset of the standard parameters: `url`,
`valueSet`, `valueSetVersion`, `filter`, `context`, `contextDirection`, `offset`, `count`, and
`displayLanguage`. In addition it accepts one HAPI-specific extension parameter:

| Parameter | Type | Description                                                                                                                                                                                                 |
|---|---|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `includeHierarchy` | boolean | HAPI-specific. When `true`, concepts are nested under their parent's `contains` (a tree) instead of a flat list. This affects the structure of the output only — the same concepts are returned either way. |

<a id="expansion-status"></a>

### Checking Expansion Status: `$hapi.fhir.expansion-status`

The `ValueSet/$hapi.fhir.expansion-status` operation returns the expansion status of all ValueSets
in the repository as a `Parameters` resource. It is the primary way to find which ValueSets failed
to expand and why, without requiring database access or log searching.

#### Request

```
GET [base]/ValueSet/$hapi.fhir.expansion-status
```

#### Parameters

| Parameter | Type | Description |
|---|---|---|
| `expansionStatus` | code (repeatable) | Filter by [status](#expansion-statuses). Multiple values use OR logic. If omitted, all statuses are returned. |
| `url` | uri | Filter by `ValueSet` URL. Default: starts-with match (case-insensitive). Supports `:contains` and `:exact` modifiers. |
| `name` | string | Filter by `ValueSet` name. Same modifier support as `url`. |
| `_count` | integer | Page size (default 10, min 1, max 50). See `DatabaseBackedPagingProvider` in [Paging](/docs/server_plain/paging.html).|
| `_offset` | integer | Pagination offset (default 0) |

#### Response

```json
{
  "resourceType": "Parameters",
  "parameter": [
    {
      "name": "summary",
      "part": [
        { "name": "total", "valueInteger": 1250 },
        { "name": "hasMore", "valueBoolean": false },
        { "name": "expanded", "valueInteger": 1100 },
        { "name": "notExpanded", "valueInteger": 80 },
        { "name": "expansionInProgress", "valueInteger": 5 },
        { "name": "failedToExpand", "valueInteger": 60 },
        { "name": "notActive", "valueInteger": 5 }
      ]
    },
    {
      "name": "valueSet",
      "part": [
        { "name": "url", "valueUri": "http://loinc.org/vs/LL1000-0" },
        { "name": "name", "valueString": "My ValueSet" },
        { "name": "version", "valueString": "2.77" },
        { "name": "resourceId", "valueString": "ValueSet/12345" },
        { "name": "expansionStatus", "valueCode": "FAILED_TO_EXPAND" },
        { "name": "expansionTimestamp", "valueDateTime": "2026-06-01T10:30:00Z" },
        { "name": "errorMessage", "valueString": "HAPI-0702: Unable to expand ValueSet because CodeSystem could not be found: http://hl7.org/fhir/sid/icd-10-cm" }
      ]
    }
  ]
}
```

The `summary` part always reflects the entire repository regardless of filters. `hasMore` is `true`
when additional pages of results exist. `errorMessage` is only present on `FAILED_TO_EXPAND`
entries (or `NOT_EXPANDED` entries where a prior attempt failed and the `ValueSet` was subsequently
invalidated).

<a id="invalidate-expansion"></a>

### Invalidating Expansion: `$invalidate-expansion`

`$invalidate-expansion` is a HAPI-specific operation (it is not part of the FHIR standard). It
queues a new pre-expansion job for a ValueSet. The ValueSet keeps its status, and the reason for any
earlier failure, until the job starts; the job then sets it to `EXPANSION_IN_PROGRESS`.

```http request
POST [base]/ValueSet/[id]/$invalidate-expansion
```

<a id="invalidate-expansion-polling"></a>

#### Polling for completion

The operation answers `202 Accepted`, with the URL to poll for the job in its `Content-Location` header.
Send it with `Prefer: respond-async`; without that header, the response carries a warning.

```http request
GET [base]/ValueSet/$hapi.fhir.invalidate-expansion.poll-for-status?jobInstanceId=[job ID]
```

The poll answers `202` while the job is queued or running, `200` once it has completed or was cancelled,
and `500` if it failed. A `200` does not mean the ValueSet was expanded: check its status with
[`$hapi.fhir.expansion-status`](#expansion-status).

<a id="troubleshooting-expansion-failures"></a>

## Troubleshooting Expansion Failures

<a id="finding-failed-valuesets"></a>

### Finding failed ValueSets

```http request
GET [base]/ValueSet/$hapi.fhir.expansion-status?expansionStatus=FAILED_TO_EXPAND
```

Each returned `ValueSet` entry includes an `errorMessage` field with the failure reason, for
example: `Unable to expand ValueSet because CodeSystem could not be found: http://...`.

<a id="common-failure-reasons"></a>

### Common failure reasons

- **CodeSystem not loaded** — The `ValueSet` references a CodeSystem, or a CodeSystem version (shown as
  `url|version`), that has not been uploaded to the server. Upload it. The failed pre-expansions of the ValueSets
  that include it directly are then reset, and the [scheduled pre-expansion](#scheduled-pre-expansion) runs them
  again. Invalidate the others to trigger re-expansion. For an unknown version, you can instead
  [use the current version](/hapi-fhir/docs/validation/validation_support_modules.html#use-current-codesystem-version).
- **Unsupported filter** — The `ValueSet` uses a filter operator not supported by the server for that
  CodeSystem type.
- **Circular reference** — The CodeSystem contains circular concept hierarchies.

<a id="triggering-re-expansion"></a>

### Triggering re-expansion

After resolving the root cause, use [`$invalidate-expansion`](#invalidate-expansion)
on each affected `ValueSet` to queue a new pre-expansion job.

<a id="valuesets-left-at-expansion-in-progress"></a>

### ValueSets left at `EXPANSION_IN_PROGRESS`

A `ValueSet` can stay at `EXPANSION_IN_PROGRESS` although no pre-expansion job is running for it. This
happens in these cases:

- The job failed or was cancelled on a HAPI FHIR version before 9.2.0.
- The job started on a HAPI FHIR version before 9.2.0, and failed or was cancelled after the upgrade.
- In rare cases, the server stopped at the moment a job ended.

```http request
GET [base]/ValueSet/$hapi.fhir.expansion-status?expansionStatus=EXPANSION_IN_PROGRESS
```

Invoke [`$invalidate-expansion`](#invalidate-expansion) on each such `ValueSet`. The new job expands it
again and removes what the earlier job left behind.
