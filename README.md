# Metadata Bridge — Java 17 Lambda

**Reference integration for parsing an incoming schema and reconciling catalog resources using data.world Edit Layer APIs.**

This source package uses the `handler / catalogsync / parser / model / catalog / planner / executor / mapper / support` layout requested by the team. The implementation separates Create, Update, and Delete executors.

> **Validation boundary:** The project passes 11 dependency-free reconciliation tests. Maven and a live data.world/AWS environment were not available here. Do **not** interpret those checks as an AWS deployment or end-to-end catalog integration test. Build and test using real Maven dependencies in your office environment and begin with `DRY_RUN=true`.


## Public-repository safety

This is a **generic reference implementation**, not an approval to publish employer code or details. Before using a personal public repository, obtain any required employer authorization. Do not commit internal source code, real catalog URLs or IRIs, account IDs, tokens, customer data, proprietary JSON samples, or internal architecture documents. All example identifiers in this package are synthetic. The parser retains the upstream JSON keys `dictionary` and `atlasMetadata` for wire-format compatibility only.

Use `.gitignore` to exclude build outputs, local configuration, and secrets. Review `git diff` and the full repository history before pushing; deleting a secret in a later commit does not erase it from history.

## 1. Folder structure

```text
src/main/java/com/example/metabridge/
├── handler/
│   └── LambdaHandler.java       Example S3/EventBridge adapter; don't overwrite your real handler
└── catalogsync/
    ├── CatalogSyncService.java       Coordinates one JSON file, from parse to verify/checkpoint
    ├── parser/
    │   └── SchemaParser.java        Extracts dictionary.types[].fields[] and target FabricDataset IRI
    ├── model/
    │   ├── SchemaDocument.java              Complete source snapshot metadata
    │   ├── SchemaEntity.java        JSON Entity -> Logical Data
    │   ├── SchemaField.java         JSON Field -> Logical Field
    │   ├── CatalogSnapshot.java         Catalog's current Logical Data / Field relationships and metadata
    │   └── SyncPlan.java                CreateAction / UpdateAction / DeleteAction contracts
    ├── catalog/
    │   ├── DataWorldClient.java         Only class sending HTTP requests to data.world
    │   └── CatalogStateReader.java      Two-hop GET relationship traversal + complete pagination
    ├── planner/
    │   └── SchemaReconciler.java        Pure incoming-vs-existing comparison (no writes)
    ├── executor/
    │   ├── CreateExecutor.java          POST resources; create directed relationships
    │   ├── UpdateExecutor.java          PATCH changed metadata; optional Fabric Dataset properties
    │   └── DeleteExecutor.java          UNLINK removed, owned relationships only; NO hard resource deletes
    ├── mapper/
    │   ├── PropertyMapper.java          Logical property name -> configured data.world property IRI
    │   └── ResourceIds.java            Deterministic, dataset-scoped, integration-owned resource IRIs
    └── support/
        ├── SyncConfig.java              Validates environment settings; conservative defaults
        └── SyncLeaseStore.java          DynamoDB lease + last successfully synced revision
```

`src/test/java/...` includes the 11 reconciliation scenarios and parser/config tests.

## 2. Runtime flow

```text
S3 schema JSON
  -> existing Lambda handler reads S3 bytes
  -> CatalogSyncService.sync(bytes)
     -> SchemaParser:  expected entities/fields and existing dataset IRI
     -> CatalogStateReader: GET dataset, 1st hop Logical Data, 2nd hop Logical Fields
     -> SchemaReconciler:  SyncPlan { toCreate, toUpdate, toDelete }
     -> CreateExecutor:      create new logical resources + required links
     -> UpdateExecutor:      patch changed property values
     -> DeleteExecutor:      unlink obsolete integration-owned links, if allowed
     -> CatalogStateReader: fetch/verify everything again
     -> SyncLeaseStore:      mark revision successful only after verification
```

**The intended relationship direction is not guessed from the UI wording:**

- Existing `FabricDataset` (source) → configured *Is a part of* relationship → `LogicalData` (target).
- `LogicalDataElement` (inherited type on Logical Field; source) → configured relationship → `LogicalData` (target).

The second arrow is **field → entity**, even though the user-facing related-tab labels can appear inverted. Use the exact relationship IRIs copied from Technical Reference; the examples have no production IRIs.

## 3. How to merge into the existing Lambda

1. **Do not copy over your real existing handler.** Copy the `catalogsync/` folder under your project's real base package, and replace `com.example.metabridge` with your real package prefix.
2. Merge required dependencies from this project's `pom.xml` into your existing Maven POM; don't replace your existing dependencies, plugins, event routing, Terraform, or IAM blindly.
3. In the code path that already receives the schema JSON bytes from S3, build `CatalogSyncService` using the wiring in `handler/LambdaHandler.java` and call:

```java
Map<String,Object> result = catalogSyncService.sync(schemaJsonBytes);
```

4. Reuse SDK clients where you already have them. Store the data.world token in AWS Secrets Manager; do not hardcode it or log it.
5. Configure the exact type/collection/relationship/property IRIs from QA, and validate resource names, API response shape, and write permissions.
6. Run with `DRY_RUN=true` first; review the action counts and catalog snapshots. Then separately test create → link → update → unlink on disposable QA resources.

The `handler/LambdaHandler.java` file is a standalone **example adapter**, not a copy of your actual handler; it supports ordinary S3 events, EventBridge S3 events, and manual `{ "bucket": "...", "key": "..." }` invocation.

## 4. Environment variables

Required values (never paste an API token into an environment variable):

| Name | What it means |
|---|---|
| `DW_OWNER` | Metadata API owner/organization |
| `DW_TOKEN_SECRET_ARN` | AWS Secrets Manager secret ARN, raw token or JSON `{ "token": "..." }` |
| `SYNC_STATE_TABLE` | DynamoDB table with string partition key `pk` |
| `ALLOWED_S3_BUCKETS` | Comma-separated allowed input buckets |
| `DW_API_BASE` | Optional; default `https://api.data.world` |
| `DW_MANAGED_RESOURCE_IRI_PREFIX` | Platform-approved exclusive HTTPS IRI prefix **ending `/`** |
| `DW_FABRIC_DATASET_TYPE_IRI` | Full Type IRI ending `/FabricDataset` |
| `DW_LOGICAL_DATA_TYPE_IRI` | Full Type IRI ending `/LogicalData` |
| `DW_LOGICAL_FIELD_TYPE_IRI` | Full Type IRI for Logical Field |
| `DW_LOGICAL_DATA_ELEMENT_TYPE_IRI` | Inherited Type IRI ending `/LogicalDataElement` |
| `DW_LOGICAL_DATA_COLLECTION_IRI` | Approved QA collection for Logical Data |
| `DW_LOGICAL_FIELD_COLLECTION_IRI` | Approved QA collection for Logical Fields |
| `DW_DATASET_TO_LOGICAL_DATA_REL_IRI` | Exact validated FabricDataset → LogicalData relation |
| `DW_FIELD_TO_LOGICAL_DATA_REL_IRI` | Exact validated LogicalDataElement → LogicalData relation |

Metadata property IRIs:

- `DW_PROPERTY_DESCRIPTION_IRI` — default `http://purl.org/dc/terms/description`; verify in your catalog.
- `DW_PROPERTY_DATA_TYPE_IRI` — required if field `type` is supplied and strict mapping remains enabled.
- `DW_PROPERTY_MANDATORY_IRI` — required if `mandatory` is supplied.
- `DW_PROPERTY_MAX_LENGTH_IRI` — required if `maxLength` is supplied.
- `DW_PROPERTY_ABBREVIATED_NAME_IRI` — schema namespace → existing Fabric Dataset Abbreviated Name (opt-in below).
- `DW_PROPERTY_LATEST_VERSION_IRI`, `DW_PROPERTY_FM_URL_IRI` — optional, enable only after source and semantics are confirmed.

Feature flags and conservative defaults:

| Name | Default | Meaning |
|---|---|---|
| `DRY_RUN` | `true` | No data.world write calls |
| `FULL_SNAPSHOT` | `false` | When false, absence never generates unlink actions |
| `ALLOW_UNLINK` | `false` | Required before the DeleteExecutor can remove relationships |
| `STRICT_PROPERTY_MAPPING` | `true` | Missing property IRI is a validation error, not silently omitted |
| `UPDATE_DATASET_PROPERTIES` | `false` | Optional updates to existing Fabric Dataset; use only after approval |
| `VERSION_SOURCE` | `NONE` | `NONE`, `DICTIONARY_VERSION`, `DICTIONARY_REVISION` |
| `FM_URL_JSON_POINTER` | *(empty)* | JSON pointer to actual FM URL, only after upstream confirmation |

## 5. Entity replacement example

**Catalog currently:** ExampleEntityA with fields `col1` and `id`.

**Incoming complete snapshot:** ExampleEntityB with `fieldA` and `fieldB`.

Planner output:

- `toCreate`: 1 Logical Data, 2 Logical Fields, plus 3 relationship links (6 actions).
- `toUpdate`: none.
- `toDelete`: unlink 2 old field relationships and 1 old entity relationship (3 actions), **only if** both `FULL_SNAPSHOT=true` and `ALLOW_UNLINK=true`.

No actual Logical Data/Logical Field resource is physically deleted. Hard deletion/retention must be designed and approved separately. An omitted `fields` property is invalid JSON; an explicitly empty `fields: []` is allowed by the parser, subject to the upstream data contract.

## 6. Stable identity and collision handling

Resource IRIs are deterministic, scoped by **Fabric Dataset SHA-256 hash + schema namespace + entity/field name**. This prevents duplicate creates on retries and prevents a shared namespace in two datasets from reusing the same catalog IRI.

**Important QA prerequisite:** The Create Resource API documentation allows an optional caller-supplied IRI, but your previous Postman tests used server-generated IRIs. Validate that the target account permits these deterministic IRIs. Otherwise switch to a durable resource-IRI registry before enabling writes. Merely relying on entity names is unsafe because duplicate names can exist in other collections.

The system does not silently adopt or modify manually maintained catalog resources. If a resource outside our managed IRI namespace conflicts with an incoming name, it stops for review.

## 7. Version, read completeness, and safe retries

- All catalog relationship pages must be fetched; errors or inconsistent responses abort the run rather than treating the catalog as empty.
- **Input contract compatibility:** The existing upstream payload uses `atlasMetadata.atlasLogicalDatasetIri` to identify the target. The sample parser retains this key solely for compatibility; it is not a package, class, or repository name. Adjust the parser adapter if your own input format differs.
- An older `dictionary.revision` is rejected based on the last successfully checkpointed revision.
- Same revision with different raw payload bytes is rejected. If the upstream JSON can reorder fields without a semantic change, use a canonical semantic payload digest instead of raw bytes.
- A DynamoDB conditional lease serializes updates for one dictionary; only a fully verified run checkpoints success.
- No blind retries for ambiguous POST create/relationship outcomes. On next Lambda invocation, the catalog is read again and the planner resumes from what actually exists.
- Missing entities or fields lead to unlink recommendations **only** with a complete authoritative snapshot and only for integration-owned resources. Never delete physical Fabric columns or existing manually created resources.

## 8. Build and local tests

```bash
mvn clean test package
# expected shaded JAR:
# target/metadata-bridge-1.0.0-SNAPSHOT-all.jar
```

To run only the dependency-free reconciler scenarios without Maven:

```bash
mkdir -p target/coreclasses
javac --release 17 -d target/coreclasses \
  src/main/java/com/example/metabridge/catalogsync/model/*.java \
  src/main/java/com/example/metabridge/catalogsync/planner/SchemaReconciler.java \
  src/test/java/com/example/metabridge/catalogsync/SchemaReconcilerTest.java
java -cp target/coreclasses com.example.metabridge.catalogsync.SchemaReconcilerTest
```

`template.yaml` is an optional SAM **example** for a standalone test deployment. For your production project, prefer your existing Terraform, IAM roles, and deployment pipeline.

**Not yet QA-verified by this ZIP:** supplied deterministic IRIs, data.world GET/related response normalization, property representations and PATCH payloads, API relationship deletion, actual AWS permissions/networking, and full Maven build. The REST API resource and relationship CRUD steps were independently proven earlier through the team's Postman QA work.

## 9. Official API documentation

- Create resource: https://developer.data.world/reference/create-1
- Get resource by IRI: https://developer.data.world/reference/getresourcebyiri-1
- Update resource: https://developer.data.world/reference/update-1
- Get related resources: https://developer.data.world/reference/getrelationshipsbyiri-1
- Create relationship by IRI: https://developer.data.world/reference/createrelationshipbyiri-1
- Delete relationship by IRI: https://developer.data.world/reference/deleterelationshipbyiri-1
