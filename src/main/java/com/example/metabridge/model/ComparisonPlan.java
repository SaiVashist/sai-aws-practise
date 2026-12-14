package someother.other.atlas.model;

import java.util.*;

/** Pure action plan. Carries ORIGINAL parser objects; never mutates source models. */
public record ComparisonPlan(
        List<LogicalData> logicalDataToCreate,
        List<FieldCreate> logicalFieldsToCreate,
        List<ResourceUpdate> resourcesToUpdate,
        List<LinkCreate> relationshipsToCreate,
        List<UnlinkCandidate> relationshipsToUnlink,
        List<String> warnings) {

    public enum ResourceKind { LOGICAL_DATA, LOGICAL_FIELD }

    /** Only for missing fields under EXISTING Logical Data; parent IRI is known. */
    public record FieldCreate(String parentName, String existingParentIri, LogicalField field) {}

    /** Existing old value may be null if the catalog resource lacks the property. */
    public record PropertyChange(
            String field, String propertyIri, Object oldValue, Object desiredValue) {}

    /** Exactly one of desiredData and desiredField is non-null. */
    public record ResourceUpdate(
            ResourceKind kind, String existingIri, String parentName,
            LogicalData desiredData, LogicalField desiredField,
            List<PropertyChange> changes) {
        public ResourceUpdate {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(existingIri, "existingIri");
            if ((desiredData == null) == (desiredField == null)) {
                throw new IllegalArgumentException("Exactly one desired source model is required");
            }
            changes = List.copyOf(changes);
            if (changes.isEmpty()) throw new IllegalArgumentException("Update requires a change");
        }
    }

    /** Semantic endpoints: resolve IRIs after creating missing resources. */
    public record LinkCreate(
            CatalogSnapshot.Kind kind, String parentName,
            String childName, String relationshipIri,
            String existingParentIri, String existingChildIri) {}

    /** NEVER EXECUTE from this plan: ownership and edge direction are unverified. */
    public record UnlinkCandidate(CatalogSnapshot.Link existingLink, String reason) {}

    public ComparisonPlan {
        logicalDataToCreate = List.copyOf(logicalDataToCreate);
        logicalFieldsToCreate = List.copyOf(logicalFieldsToCreate);
        resourcesToUpdate = List.copyOf(resourcesToUpdate);
        relationshipsToCreate = List.copyOf(relationshipsToCreate);
        relationshipsToUnlink = List.copyOf(relationshipsToUnlink);
        warnings = List.copyOf(warnings);
    }

    /** Missing fields under existing Logical Data only; not fields of newly-created data. */
    public Map<String, List<LogicalField>> fieldsToCreateByParent() {
        Map<String, List<LogicalField>> grouped = new LinkedHashMap<>();
        for (FieldCreate action : logicalFieldsToCreate) {
            grouped.computeIfAbsent(action.parentName(), unused -> new ArrayList<>())
                   .add(action.field());
        }
        Map<String, List<LogicalField>> immutable = new LinkedHashMap<>();
        grouped.forEach((parent, fields) -> immutable.put(parent, List.copyOf(fields)));
        return Collections.unmodifiableMap(immutable);
    }

    public boolean hasNoChanges() {
        return logicalDataToCreate.isEmpty() && logicalFieldsToCreate.isEmpty()
                && resourcesToUpdate.isEmpty() && relationshipsToCreate.isEmpty()
                && relationshipsToUnlink.isEmpty();
    }
}
