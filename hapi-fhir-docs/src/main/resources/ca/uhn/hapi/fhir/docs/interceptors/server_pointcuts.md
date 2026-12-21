# Plain Server Pointcuts

The following diagram shows the request processing pipeline for processing a server request. You may click on the diagram to enlarge it.

{{snippet:classpath:/ca/uhn/hapi/fhir/docs/_snippets/diagrams/pointcuts/server.md}}

# Storage / JPA Server Pointcuts

The following diagram shows the request processing pipeline for processing a server request. You may click on the diagram to enlarge it.

{{snippet:classpath:/ca/uhn/hapi/fhir/docs/_snippets/diagrams/pointcuts/persistence.md}}

# Transaction Bundle Pointcuts

The following diagram shows the pointcut order while a FHIR `transaction` Bundle is processed. Hooks at
`STORAGE_TRANSACTION_PROCESSING` may reshape the request Bundle (for example to add placeholder Patient entries in
Patient ID partition mode). `STORAGE_TRANSACTION_WRITE_AFTER_PREFETCH` runs after conditional URLs and reference
targets have been resolved, and before any entry is written.
`STORAGE_TRANSACTION_RESPONSE_ASSEMBLED` fires once per sub-transaction (for example each partition slice);
`STORAGE_TRANSACTION_RESPONSE_FINALIZED` fires once for the top-level response before empty consolidated-conditional
slots are removed. You may click on the diagram to enlarge it.

{{snippet:classpath:/ca/uhn/hapi/fhir/docs/_snippets/diagrams/pointcuts/transaction.md}}

