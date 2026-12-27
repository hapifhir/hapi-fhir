# Review instructions

Rules for reviewing HAPI FHIR changes. They add to `CLAUDE.md`, whose rules apply to reviews as well.

## What Important means here

Reserve Important for findings that break behaviour at runtime, break downstream projects or a published contract, weaken security, or lose data.

HAPI FHIR is a published library: downstream projects compile against it and run against later releases without recompiling.

Public API here means code downstream projects are meant to use: anything the HAPI docs or examples tell users to use, configure or extend, and the interfaces and classes users implement or register, such as interceptors, resource providers and settings classes. Other public code, such as a service implementation that HAPI wires itself, is not public API. When it isn't clear which one a change touches, ask instead of reporting it as Important.

- A removed or renamed public API method, class or field is Important. So is reduced visibility, or a changed parameter list, parameter type or return type. Deprecate the old signature first and remove it in a later release.
- A change to the default behaviour of a public API without a configuration flag or deprecation path is Important.
- A removed or renamed JSON field, or an optional operation parameter made mandatory, is Important.
- Any change to restricted security or database-migration production code (the "Restricted Code" section of `CLAUDE.md`) is Important, whatever it changes.
- Style, naming and refactoring suggestions are Nit at most.

## Cap the nits

Report at most five Nits per review, and roll the rest into one line.

## Do not report

- Anything checkstyle enforces (`hapi-fhir-checkstyle`): `Msg.code()` on `throw new` (`HapiErrorCodeCheck`), `javax` and `org.jetbrains` nullability annotations, Hamcrest, `System.out.println`, `javax.transaction`.
- Formatting that spotless applies, and license headers; the build adds them.
- The `// Created by <model>` marker on a new file.
- Defensive null or bounds checks in test code; `list.get(0)` in a test is fine.
- Problems in lines the change did not touch.

## Always check

- A thrown exception that checkstyle does not see, such as a rethrow or an exception built outside a `throw new` statement, starts its message with `Msg.code(...)`.
- Each new `Msg.code(n)` in the change is listed for this branch on the [Bumping-Error-Code](https://github.com/hapifhir/hapi-fhir/wiki/Bumping-Error-Code) wiki page (raw: `https://raw.githubusercontent.com/wiki/hapifhir/hapi-fhir/Bumping-Error-Code.md`), so no two errors share a code.
- The change has a changelog entry under `hapi-fhir-docs/src/main/resources/ca/uhn/hapi/fhir/changelog/`, with a `type` and `issue` that match the change and a `title` that describes the user-visible effect.
- A change to behaviour users can see updates the docs under `hapi-fhir-docs/src/main/resources/ca/uhn/hapi/fhir/docs/`. It corrects any page that describes the old behaviour, and adds a page or section for a new feature, setting or operation.
- A change users must act on when upgrading has a note in the release's `changelog/<version>/upgrade.md`: what changed and what to do.
- A removed or changed public signature outside public API either keeps the old one deprecated or comes with the snapshot patch bump that the "Versions" section of `CLAUDE.md` describes.
- Public methods and constructors annotate reference-type parameters and return values with `@Nullable` or `@Nonnull` from `jakarta.annotation`. A `Nullable` or `Nonnull` imported from anywhere else must become `jakarta.annotation`.
- A changed test assertion is at least as strong as the one it replaces, and a new test would fail without the production change.
- A new or changed test sends HTTP requests through `HttpTestRequest`, not new raw `HttpGet`/`HttpPost` requests, even where neighbouring tests still use them, except in the cases `hapi-fhir-docs/src/main/resources/ca/uhn/hapi/fhir/docs/server_plain/testing.md` lists under "What Stays on Raw Apache HttpClient".
- `@Transactional` on a private method, or called from the same class, starts no transaction. An exception caught inside a transactional method and not rethrown suppresses the rollback the caller expects.
- A `SystemRequestDetails` built for work started by a request carries that request's `RequestPartitionId`.
- Mutable instance state on a singleton (interceptor, resource provider, Spring bean) is shared by concurrent requests.
