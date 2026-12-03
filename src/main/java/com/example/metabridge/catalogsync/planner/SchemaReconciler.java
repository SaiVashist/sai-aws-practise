package com.example.metabridge.catalogsync.planner;

import com.example.metabridge.catalogsync.model.*;
import com.example.metabridge.catalogsync.model.SchemaDocument;
import com.example.metabridge.catalogsync.model.CatalogSnapshot.*;
import com.example.metabridge.catalogsync.model.SyncPlan.*;
import java.util.*;

/** Pure difference engine: no network calls or writes. */
public final class SchemaReconciler {
    public SyncPlan reconcile(SchemaDocument incoming, CatalogSnapshot existing) {
        Objects.requireNonNull(incoming, "incoming");
        Objects.requireNonNull(existing, "existing");

        // Unknown catalog state must NEVER be treated as an empty catalog.
        if (!existing.complete()) {
            throw new IllegalStateException(
                "Catalog read incomplete: finish every relationship page and GET before planning");
        }
        if (!incoming.datasetIri().equals(existing.datasetIri())) {
            throw new IllegalArgumentException("Dataset IRI mismatch");
        }
        if (!incoming.namespace().equals(existing.namespace())) {
            throw new IllegalArgumentException("SchemaDocument namespace mismatch");
        }
        if (existing.lastSuccessfullyAppliedRevision() != null
                && incoming.revision() < existing.lastSuccessfullyAppliedRevision()) {
            throw new IllegalStateException("Stale dictionary revision: " + incoming.revision());
        }

        Map<String, SchemaEntity> wanted = uniqueByKey(
            incoming.entities(), SchemaEntity::key, "incoming entities");
        Map<String, ExistingEntity> current = uniqueByKey(
            existing.entities(), ExistingEntity::key, "catalog entities");

        List<CreateAction> creates = new ArrayList<>();
        List<UpdateAction> updates = new ArrayList<>();
        List<DeleteAction> deletes = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        for (SchemaEntity target : wanted.values()) {
            Map<String, SchemaField> incomingFields = uniqueByKey(
                target.fields(), SchemaField::key, "incoming fields of " + target.key());
            ExistingEntity found = current.get(target.key());

            if (found == null) {
                creates.add(new CreateAction(CreateStep.CREATE_LOGICAL_DATA,
                    target.key(), null, null, null, target.properties()));
                creates.add(new CreateAction(CreateStep.LINK_DATASET_TO_LOGICAL_DATA,
                    target.key(), null, null, null, Map.of()));
                for (SchemaField field : incomingFields.values()) {
                    creates.add(new CreateAction(CreateStep.CREATE_LOGICAL_FIELD,
                        target.key(), field.key(), null, null, field.properties()));
                    creates.add(new CreateAction(CreateStep.LINK_FIELD_TO_LOGICAL_DATA,
                        target.key(), field.key(), null, null, Map.of()));
                }
                continue;
            }

            Map<String, ExistingField> existingFields = uniqueByKey(
                found.fields(), ExistingField::key, "catalog fields of " + found.key());

            if (!found.managedByIntegration()) {
                warnings.add("Entity " + target.key() + " exists but is not integration-owned; "
                    + "refusing to mutate or adopt it automatically");
                continue;
            }

            if (!found.linkedToDataset()) {
                creates.add(new CreateAction(CreateStep.LINK_DATASET_TO_LOGICAL_DATA,
                    target.key(), null, found.iri(), null, Map.of()));
            }

            Map<String, Object> entityDiff = changedProperties(target.properties(), found.properties());
            if (!entityDiff.isEmpty()) {
                updates.add(new UpdateAction(ResourceKind.LOGICAL_DATA,
                    target.key(), null, found.iri(), entityDiff));
            }

            for (SchemaField desiredField : incomingFields.values()) {
                ExistingField actualField = existingFields.get(desiredField.key());
                if (actualField == null) {
                    creates.add(new CreateAction(CreateStep.CREATE_LOGICAL_FIELD,
                        target.key(), desiredField.key(), null, found.iri(), desiredField.properties()));
                    creates.add(new CreateAction(CreateStep.LINK_FIELD_TO_LOGICAL_DATA,
                        target.key(), desiredField.key(), null, found.iri(), Map.of()));
                    continue;
                }
                if (!actualField.managedByIntegration()) {
                    warnings.add("Field " + target.key() + "." + desiredField.key()
                        + " is not integration-owned; skipping mutation");
                    continue;
                }
                if (!actualField.linkedToEntity()) {
                    creates.add(new CreateAction(CreateStep.LINK_FIELD_TO_LOGICAL_DATA,
                        target.key(), desiredField.key(), actualField.iri(), found.iri(), Map.of()));
                }
                Map<String, Object> fieldDiff = changedProperties(
                    desiredField.properties(), actualField.properties());
                if (!fieldDiff.isEmpty()) {
                    updates.add(new UpdateAction(ResourceKind.LOGICAL_FIELD,
                        target.key(), desiredField.key(), actualField.iri(), fieldDiff));
                }
            }

            if (incoming.fullSnapshot()) {
                for (ExistingField oldField : existingFields.values()) {
                    if (!incomingFields.containsKey(oldField.key()) && oldField.linkedToEntity()) {
                        if (oldField.managedByIntegration()) {
                            deletes.add(new DeleteAction(DeleteStep.UNLINK_FIELD_FROM_LOGICAL_DATA,
                                target.key(), oldField.key(), oldField.iri(), found.iri()));
                        } else {
                            warnings.add("Unmanaged missing field not unlinked: "
                                + target.key() + "." + oldField.key());
                        }
                    }
                }
            }
        }

        if (incoming.fullSnapshot()) {
            for (ExistingEntity oldEntity : current.values()) {
                if (wanted.containsKey(oldEntity.key()) || !oldEntity.linkedToDataset()) continue;
                if (!oldEntity.managedByIntegration()) {
                    warnings.add("Unmanaged missing entity not unlinked: " + oldEntity.key());
                    continue;
                }
                Map<String, ExistingField> existingFields = uniqueByKey(
                    oldEntity.fields(), ExistingField::key, "catalog fields of " + oldEntity.key());
                boolean hasForeignLinkedField = false;
                for (ExistingField oldField : existingFields.values()) {
                    if (!oldField.linkedToEntity()) continue;
                    if (oldField.managedByIntegration()) {
                        deletes.add(new DeleteAction(DeleteStep.UNLINK_FIELD_FROM_LOGICAL_DATA,
                            oldEntity.key(), oldField.key(), oldField.iri(), oldEntity.iri()));
                    } else {
                        hasForeignLinkedField = true;
                        warnings.add("Missing entity " + oldEntity.key()
                            + " has an unmanaged linked field " + oldField.key());
                    }
                }
                if (!hasForeignLinkedField) {
                    deletes.add(new DeleteAction(DeleteStep.UNLINK_DATASET_FROM_LOGICAL_DATA,
                        oldEntity.key(), null, oldEntity.iri(), incoming.datasetIri()));
                } else {
                    warnings.add("Skipped parent unlink for " + oldEntity.key()
                        + " pending review of unmanaged children");
                }
            }
        } else {
            warnings.add("Partial incoming snapshot: deletion planning intentionally disabled");
        }

        // Operations are dependency-ordered independently of the input JSON order.
        creates.sort(Comparator.comparingInt(a -> switch (a.step()) {
            case CREATE_LOGICAL_DATA -> 10;
            case CREATE_LOGICAL_FIELD -> 20;
            case LINK_DATASET_TO_LOGICAL_DATA -> 30;
            case LINK_FIELD_TO_LOGICAL_DATA -> 40;
        }));
        deletes.sort(Comparator.comparingInt(a -> switch (a.step()) {
            case UNLINK_FIELD_FROM_LOGICAL_DATA -> 10;
            case UNLINK_DATASET_FROM_LOGICAL_DATA -> 20;
        }));

        return new SyncPlan(incoming.datasetIri(), incoming.namespace(), incoming.revision(),
            creates, updates, deletes, warnings);
    }

    private static Map<String, Object> changedProperties(
            Map<String, Object> desired, Map<String, Object> actual) {
        Map<String, Object> changes = new LinkedHashMap<>();
        for (Map.Entry<String, Object> property : desired.entrySet()) {
            if (!Objects.equals(property.getValue(), actual.get(property.getKey()))) {
                changes.put(property.getKey(), property.getValue());
            }
        }
        // An omitted incoming property is NOT automatically deleted.
        return Collections.unmodifiableMap(changes);
    }

    private static <T> Map<String, T> uniqueByKey(
            List<T> values, java.util.function.Function<T, String> keyFn, String label) {
        Map<String, T> indexed = new LinkedHashMap<>();
        for (T value : values) {
            String key = keyFn.apply(value);
            if (indexed.putIfAbsent(key, value) != null) {
                throw new IllegalArgumentException("Duplicate key '" + key + "' in " + label);
            }
        }
        return indexed;
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException(label + " must be provided");
        return value.trim();
    }

    private static Map<String, Object> properties(Map<String, Object> value) {
        if (value == null) throw new IllegalArgumentException("Property map must not be null");
        for (var entry : value.entrySet()) {
            required(entry.getKey(), "property key");
            if (entry.getValue() == null) {
                throw new IllegalArgumentException("Null property changes require a separate deletion policy: "
                    + entry.getKey());
            }
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(value));
    }

    private static <T> List<T> immutable(List<T> value) {
        if (value == null) throw new IllegalArgumentException("List must not be null");
        return List.copyOf(value);
    }
}
