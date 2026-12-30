# Upgrade Notes

## Code System Name After a SNAPSHOT Terminology Upload

From HAPI FHIR 8.12.0, a SNAPSHOT terminology upload (for example a custom terminology upload) that replaced a
code system URL and version that was already stored could store the code system URL as the name of the new
version, so `CodeSystem/$lookup` returned the URL as `name`. This release stores the `CodeSystem.name` from the
upload instead.

Versions that were loaded this way keep the URL as their name after the upgrade. If `CodeSystem/$lookup` returns
the code system URL as `name`, upload that code system again as a SNAPSHOT after upgrading. An ADD or REMOVE delta
upload does not change the name of the version it updates.

`ITermCodeSystemStorageSvc` has a new method, `startStagingCodeSystemVersion(String, String, String)`, which takes
the display name of the staging version as a third parameter; `null` keeps the name already stored for the code system
URL. Its default implementation calls `startStagingCodeSystemVersion(String, String)` and ignores the name, so an
implementation that overrides only the two-argument method keeps working. Override the new method to store the uploaded
`CodeSystem.name`.

## Conditional References Outside a Transaction

This release updates org.hl7.fhir.core to 6.10.4. The validator now reports a conditional reference, such as
`Patient?identifier=http://example.org|123`, as an error (`REFERENCE_REF_QUERY_NOT_TRANSACTION`) unless the
resource is inside a transaction Bundle, as the FHIR specification requires.

HAPI FHIR JPA servers also resolve conditional references on a plain create or update when inline match URL
references are allowed (`StorageSettings#setAllowInlineMatchUrlReferences`, enabled by default). If such a server
validates requests, for example with the `RequestValidatingInterceptor`, those requests are now rejected. To accept
them again, register the new `ValidationMessageConditionalReferencePostProcessingInterceptor`, which reports these
references as warnings. See
[Modifying Validation Message Severity Via Interceptor](/hapi-fhir/docs/validation/instance_validator.html#validation-message-post-processing-interceptor).

## Large CodeSystems Are Now Stored Within the Request

Creating or updating a `CodeSystem` with a concept hierarchy now stores all of its concepts before the request returns.
Previously, concepts after the first 100 were stored later by a scheduled task. `$reindex` works the same way.

Check the following when upgrading:

* **Custom terminology storage code.** HAPI FHIR no longer calls the following methods, so any code that overrides or
  wraps them will not run. They are deprecated and will be removed in a later release:
  * `ITermDeferredStorageSvc.addConceptToStorageQueue(TermConcept)`
  * `ITermDeferredStorageSvc.addConceptLinkToStorageQueue(TermConceptParentChildLink)`
  * `ITermDeferredStorageSvc.addValueSetsToStorageQueue(List)`
  * `ITermDeferredStorageSvc.addConceptMapsToStorageQueue(List)`
  * `ITermCodeSystemStorageSvc.storeNewCodeSystemVersion(CodeSystem, TermCodeSystemVersion, RequestDetails, List, List)`
* **Timeouts and memory.** Creating, updating or reindexing a large CodeSystem now takes longer and uses more memory
  in a single request or transaction. If you load large CodeSystems through the FHIR API, check your client, proxy and
  transaction timeouts and your heap size.
* **`JpaStorageSettings.setDeferIndexingForCodesystemsOfSize(int)`** is deprecated and its value is ignored. You can
  remove calls to it.

A CodeSystem is complete as soon as the request that stores it returns, so you no longer need to wait or poll for
concepts to finish storing.

## ValueSet Pre-Expansions to Check After Upgrading

Earlier releases could leave a ValueSet pre-expansion incomplete. After upgrading, check for ValueSets in these
states:

| Status | Affected if | What to do |
|---|---|---|
| `EXPANSION_IN_PROGRESS` | Its pre-expansion job failed or was cancelled before the upgrade, or started before the upgrade and failed or was cancelled after it | Follow [ValueSets left at EXPANSION_IN_PROGRESS](/hapi-fhir/docs/server_jpa/valueset_expansion.html#valuesets-left-at-expansion-in-progress) |
| `EXPANDED`, but missing codes from a CodeSystem | A CodeSystem was created, updated or uploaded on 8.12.0 or later while the ValueSet was being pre-expanded | Re-expand every `EXPANDED` ValueSet (steps below) |
| `EXPANDED`, but missing codes from an included ValueSet | It includes another ValueSet (`compose.include.valueSet`) with more codes than the maximum expansion size (`JpaStorageSettings#setMaximumExpansionSize`, 1000 by default), and was pre-expanded after that ValueSet | Re-expand it (steps below). Re-expanding every `EXPANDED` ValueSet also fixes it |
| `EXPANDED`, but holding codes from an excluded ValueSet | It excludes another ValueSet (`compose.exclude.valueSet`) with more codes than the maximum expansion size, and was pre-expanded after that ValueSet | Re-expand it (steps below). Re-expanding every `EXPANDED` ValueSet also fixes it |
| `NOT_EXPANDED` | Its pre-expansion was reset, for example by a CodeSystem change since 8.12.0 | Nothing: the [scheduled pre-expansion](/hapi-fhir/docs/server_jpa/valueset_expansion.html#scheduled-pre-expansion) pre-expands it |

From this release, a pre-expansion job that fails or is cancelled sets the ValueSet to `FAILED_TO_EXPAND` and removes
the partial expansion, so it no longer stays at `EXPANSION_IN_PROGRESS`.

To re-expand `EXPANDED` ValueSets:

1. List them with
   [`$hapi.fhir.expansion-status`](/hapi-fhir/docs/server_jpa/valueset_expansion.html#expansion-status) and
   `expansionStatus=EXPANDED`.
2. Invoke `$invalidate-expansion` on a few of them at a time, waiting for each batch's
   [jobs to finish](/hapi-fhir/docs/server_jpa/valueset_expansion.html#invalidate-expansion-polling) before starting
   the next. Invalidating them all at once slows other background jobs, and code validation against these ValueSets,
   until every pre-expansion has finished.

## Scheduled Pre-Expansion of `NOT_EXPANDED` ValueSets

A new scheduled task queues a pre-expansion job for each `NOT_EXPANDED` ValueSet that has none, while fewer than
50 pre-expansion jobs are queued or running. See [the scheduled pre-expansion](/hapi-fhir/docs/server_jpa/valueset_expansion.html#scheduled-pre-expansion).

After the upgrade it also pre-expands the ValueSets already `NOT_EXPANDED`, such as those whose pre-expansion
`CodeSystem` changes reset since HAPI FHIR 8.12.0, so a server with many of them runs pre-expansion jobs for a while.
The task runs every 10 seconds. It waits while a terminology upload or asynchronous package install job is queued
or running.

## Transactions Reject Unsupported Resource Types

If your server limits which resource types it supports, transaction and batch Bundles can no longer create, update,
delete or patch resources of other types. Those entries now fail with HAPI-0544. HAPI FHIR 8.12.0 and later releases
accepted them.

A server limits its resource types with `DaoRegistry#setSupportedResourceTypes`, or in the JPA server starter with the
`hapi.fhir.supported_resource_types` setting. By default, a server supports all resource types and is not affected.

Resources of unsupported types that were stored before the upgrade stay in the database.
