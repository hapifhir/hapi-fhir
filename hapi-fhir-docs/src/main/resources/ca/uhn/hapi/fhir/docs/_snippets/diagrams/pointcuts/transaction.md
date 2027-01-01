```mermaid
flowchart TB
    Client(["HTTP<br/>Client"]):::app

    Receive["Server receives<br/>transaction Bundle<br/>POST /"]:::step
    DecidePartition{"STORAGE_TRANSACTION_<br/>PRE_PARTITION<br/>registered?"}

    Processing["Java Hook:<br/>STORAGE_TRANSACTION_PROCESSING"]:::javahook
    PrePartition["Java Hook:<br/>STORAGE_TRANSACTION_PRE_PARTITION"]:::javahook
    Slice["Slice Bundle into<br/>sub-transactions<br/>(e.g. by partition)"]:::step

    Prefetch["Pre-fetch conditional URLs<br/>and reference targets"]:::step
    AfterPrefetch["Java Hook:<br/>STORAGE_TRANSACTION_WRITE_AFTER_PREFETCH"]:::javahook
    WritePre["Java Hook:<br/>STORAGE_TRANSACTION_WRITE_OPERATIONS_PRE"]:::javahook
    Writes["Execute write entries<br/>inside DB transaction"]:::step
    WritePost["Java Hook:<br/>STORAGE_TRANSACTION_WRITE_OPERATIONS_POST"]:::javahook
    Reads["Execute read / search<br/>entries on final state"]:::step
    Processed["Java Hook:<br/>STORAGE_TRANSACTION_PROCESSED"]:::javahook
    Assembled["Java Hook:<br/>STORAGE_TRANSACTION_RESPONSE_ASSEMBLED"]:::javahook
    Aggregate["Aggregate sub-transaction<br/>responses if partitioned"]:::step
    Finalized["Java Hook:<br/>STORAGE_TRANSACTION_RESPONSE_FINALIZED"]:::javahook
    DropEmpty["Drop empty response slots<br/>from consolidated conditionals"]:::step
    Response["Response Bundle<br/>returned"]:::step

    Client -- "POST /<br/>Bundle.type=transaction" --> Receive
    Receive --> Processing
    Processing --> DecidePartition

    DecidePartition -- "yes" --> PrePartition
    PrePartition --> Slice
    Slice --> Prefetch

    DecidePartition -- "no" --> Prefetch

    Prefetch --> AfterPrefetch
    AfterPrefetch --> WritePre
    WritePre --> Writes
    Writes --> WritePost
    WritePost --> Reads
    Reads --> Processed
    Processed --> Assembled
    Assembled --> Aggregate
    Aggregate --> Finalized
    Finalized --> DropEmpty
    DropEmpty --> Response
    Response --> Client

    click Processing "/apidocs/hapi-fhir-base/ca/uhn/fhir/interceptor/api/Pointcut.html#STORAGE_TRANSACTION_PROCESSING" "Open STORAGE_TRANSACTION_PROCESSING pointcut docs"
    click PrePartition "/apidocs/hapi-fhir-base/ca/uhn/fhir/interceptor/api/Pointcut.html#STORAGE_TRANSACTION_PRE_PARTITION" "Open STORAGE_TRANSACTION_PRE_PARTITION pointcut docs"
    click AfterPrefetch "/apidocs/hapi-fhir-base/ca/uhn/fhir/interceptor/api/Pointcut.html#STORAGE_TRANSACTION_WRITE_AFTER_PREFETCH" "Open STORAGE_TRANSACTION_WRITE_AFTER_PREFETCH pointcut docs"
    click WritePre "/apidocs/hapi-fhir-base/ca/uhn/fhir/interceptor/api/Pointcut.html#STORAGE_TRANSACTION_WRITE_OPERATIONS_PRE" "Open STORAGE_TRANSACTION_WRITE_OPERATIONS_PRE pointcut docs"
    click WritePost "/apidocs/hapi-fhir-base/ca/uhn/fhir/interceptor/api/Pointcut.html#STORAGE_TRANSACTION_WRITE_OPERATIONS_POST" "Open STORAGE_TRANSACTION_WRITE_OPERATIONS_POST pointcut docs"
    click Processed "/apidocs/hapi-fhir-base/ca/uhn/fhir/interceptor/api/Pointcut.html#STORAGE_TRANSACTION_PROCESSED" "Open STORAGE_TRANSACTION_PROCESSED pointcut docs"
    click Assembled "/apidocs/hapi-fhir-base/ca/uhn/fhir/interceptor/api/Pointcut.html#STORAGE_TRANSACTION_RESPONSE_ASSEMBLED" "Open STORAGE_TRANSACTION_RESPONSE_ASSEMBLED pointcut docs"
    click Finalized "/apidocs/hapi-fhir-base/ca/uhn/fhir/interceptor/api/Pointcut.html#STORAGE_TRANSACTION_RESPONSE_FINALIZED" "Open STORAGE_TRANSACTION_RESPONSE_FINALIZED pointcut docs"
```
