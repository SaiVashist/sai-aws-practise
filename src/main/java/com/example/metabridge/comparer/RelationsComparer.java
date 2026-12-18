package someother.other.atlas.getExistingAndCompare;

import someother.other.atlas.model.CatalogSnapshot;
import someother.other.atlas.model.ComparisonPlan;
import someother.other.atlas.model.LogicalData;
import someother.other.atlas.model.LogicalField;
import someother.other.atlas.model.ParsedSchema;

import java.util.*;

/** Pure reconciliation: no HTTP, no mutation, no data.world writes. */
public final class RelationsComparer {
    private final RelationConfig config;
    private final MetadataPropertyComparer propertyComparer;

    public RelationsComparer(RelationConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        this.propertyComparer = new MetadataPropertyComparer(config);
    }

    public ComparisonPlan compare(
            ParsedSchema parsed, CatalogSnapshot existing,
            boolean authoritativeFullSnapshot) {
        Objects.requireNonNull(parsed, "parsed");
        Objects.requireNonNull(existing, "existing");
        if (!parsed.datasetIri().equals(existing.datasetIri())) {
            throw new IllegalArgumentException("Parsed and catalog dataset IRIs differ");
        }

        List<LogicalData> newData = new ArrayList<>();
        List<ComparisonPlan.FieldCreate> newFields = new ArrayList<>();
        List<ComparisonPlan.ResourceUpdate> updates = new ArrayList<>();
        List<ComparisonPlan.LinkCreate> newLinks = new ArrayList<>();
        List<ComparisonPlan.UnlinkCandidate> unlink = new ArrayList<>();
        List<String> delete = new ArrayList<>();
        Set<String> retainedIris = new HashSet<>();
        Set<String> warnings = new LinkedHashSet<>();
        Set<LinkIdentity> wantedLinks = new HashSet<>();

        // The parser emits a flat, parent-first hierarchy. Reject incoherent input.
        Set<String> seenData = new HashSet<>();
        for (LogicalData data : parsed.resources()) {
            String name = CatalogSnapshot.key(data.name());
            if (seenData.contains(name)) {
                throw new IllegalArgumentException("Duplicate Logical Data: " + data.name());
            }
            if (data.parentName() != null &&
                    !seenData.contains(CatalogSnapshot.key(data.parentName()))) {
                throw new IllegalArgumentException("Missing or out-of-order parent for: " + data.name());
            }
            if (!"LogicalData".equals(data.resourceType())) {
                throw new IllegalArgumentException("Unexpected resourceType for " + data.name());
            }
            seenData.add(name);
        }

        for (LogicalData desiredData : parsed.resources()) {
            CatalogSnapshot.ResourceNode actualData = existing.data(desiredData.name());
            if (actualData == null) {
                newData.add(desiredData); // Same original parser instance.
            } else {
                retainedIris.add(actualData.iri());
                var differences = propertyComparer.dataChanges(desiredData, actualData, warnings);
                if (!differences.isEmpty()) {
                    updates.add(new ComparisonPlan.ResourceUpdate(
                            ComparisonPlan.ResourceKind.LOGICAL_DATA,
                            actualData.iri(), desiredData.parentName(),
                            desiredData, null, differences));
                }
            }

            // Flat data.world representation: EVERY Logical Data, even nested
            // Struct instances, is attached directly to Fabric Dataset.
            CatalogSnapshot.Kind dataKind = CatalogSnapshot.Kind.DATASET_TO_DATA;
            String dataRelationship = config.datasetToDataRelIri();
            wantedLinks.add(semanticKey(dataKind, null,
                    desiredData.name(), dataRelationship));
            // The teammate's createLogicalData batch already creates this link
            // for NEW resources. Only generate a LINK when BOTH endpoints exist.
            if (actualData != null && !existing.hasLink(dataKind, null,
                    desiredData.name(), dataRelationship)) {
                newLinks.add(new ComparisonPlan.LinkCreate(dataKind,
                        null, desiredData.name(), dataRelationship,
                        parsed.datasetIri(), actualData.iri()));
            }

            Set<String> seenFields = new HashSet<>();
            for (LogicalField desiredField : desiredData.fields()) {
                if (!seenFields.add(CatalogSnapshot.key(desiredField.name()))) {
                    throw new IllegalArgumentException("Duplicate field under " + desiredData.name());
                }
                // For NEW Logical Data, teammate's createLogicalData()
                // already creates its entire fields list and relationships.
                // Do not also add those to the separate field-creation batch.
                if (actualData == null) continue;

                CatalogSnapshot.ResourceNode actualField =
                        existing.field(desiredData.name(), desiredField.name());
                if (actualField == null) {
                    // Only fields under existing Logical Data are handed to
                    // the independent createLogicalFields method.
                    newFields.add(new ComparisonPlan.FieldCreate(
                            desiredData.name(), actualData.iri(), desiredField));
                } else {
                    retainedIris.add(actualField.iri());
                    var differences = propertyComparer.fieldChanges(desiredField, actualField, warnings);
                    if (!differences.isEmpty()) {
                        updates.add(new ComparisonPlan.ResourceUpdate(
                                ComparisonPlan.ResourceKind.LOGICAL_FIELD,
                                actualField.iri(), desiredData.name(),
                                null, desiredField, differences));
                    }
                }

                CatalogSnapshot.Kind kind = CatalogSnapshot.Kind.FIELD_TO_DATA;
                String relationship = config.fieldToDataRelIri();
                wantedLinks.add(semanticKey(kind, desiredData.name(),
                        desiredField.name(), relationship));
                // Newly created fields are linked by createLogicalFields().
                // A separately-known field with a missing link can generate
                // a link, but adjacency-only reading cannot discover orphans.
                if (actualField != null && !existing.hasLink(kind, desiredData.name(),
                        desiredField.name(), relationship)) {
                    newLinks.add(new ComparisonPlan.LinkCreate(
                            kind, desiredData.name(), desiredField.name(), relationship,
                            actualData.iri(), actualField.iri()));
                }
            }
        }

        if (authoritativeFullSnapshot) {
            Set<String> fieldDeletes = new LinkedHashSet<>();
            Set<String> dataDeletes = new LinkedHashSet<>();
            Set<String> blockedParents = new HashSet<>();
            // A resource may appear through more than one relationship. Never
            // select an IRI that is still required in the desired snapshot.
            for (CatalogSnapshot.Link link : existing.links()) {
                String expected = link.kind() == CatalogSnapshot.Kind.FIELD_TO_DATA
                        ? config.fieldToDataRelIri() : config.datasetToDataRelIri();
                if (!expected.equals(link.relationshipIri())) continue;
                if (wantedLinks.contains(semanticKey(link.kind(), link.parentName(),
                        link.childName(), link.relationshipIri()))) continue;
                // Preserve the original UNLINK output independently of DELETE eligibility.
                unlink.add(new ComparisonPlan.UnlinkCandidate(link,
                        "REVIEW ONLY: confirm integration-owned link, exact directed endpoints "
                        + "and safe unlink policy before execution."));
                if (retainedIris.contains(link.childIri()) ||
                        parsed.datasetIri().equals(link.childIri())) {
                    warnings.add("DELETE suppressed: obsolete relationship points to retained resource "
                            + link.childIri());
                    if (link.kind() == CatalogSnapshot.Kind.FIELD_TO_DATA) {
                        blockedParents.add(link.parentIri());
                    }
                    continue;
                }
                if (link.kind() == CatalogSnapshot.Kind.FIELD_TO_DATA) {
                    fieldDeletes.add(link.childIri());
                } else {
                    dataDeletes.add(link.childIri());
                }
            }
            for (String iri : blockedParents) {
                if (dataDeletes.remove(iri)) warnings.add(
                        "DELETE suppressed: obsolete Logical Data has a retained/shared field " + iri);
            }
            // Ambiguous resource classification is unsafe: fail instead of deleting.
            if (!Collections.disjoint(fieldDeletes, dataDeletes)) {
                throw new IllegalStateException("Resource IRI appears as both Logical Field and Logical Data");
            }
            // Stable order: fields first, then Logical Data. Each IRI appears once.
            delete.addAll(fieldDeletes);
            delete.addAll(dataDeletes);
            if (!unlink.isEmpty()) warnings.add(
                    "UNLINK entries are candidates only. Full source snapshot does NOT establish ownership. "
                    + "UNLINK and DELETE are alternative removal plans; do not execute both for the same removal.");
            if (!delete.isEmpty()) warnings.add(
                    "DELETE candidates only: verify integration ownership, all external references, "
                    + "snapshot freshness and child deletion success before execution.");
        } else {
            warnings.add("Partial/unknown source snapshot: UNLINK and DELETE candidates suppressed.");
        }

        if (!newData.isEmpty() || !newFields.isEmpty()) {
            warnings.add("CREATE candidates are absent from the dataset-linked graph, not proven absent globally. "
                    + "Use stable identity/IRI lookup before POST.");
        }
        if (!newLinks.isEmpty()) {
            warnings.add("LINK direction must be checked in Technical Reference before execution.");
        }
        warnings.add("Creating Logical Data via teammate batch already creates its fields and "
                + "Fabric Dataset / Logical Field relationships; do not duplicate them.");
        warnings.add("Absent source values (null/empty tags) do not clear existing properties. "
                + "Property removal needs an explicit, approved rule.");

        return new ComparisonPlan(newData, newFields, updates,
                newLinks, unlink, delete, new ArrayList<>(warnings));
    }

    private record LinkIdentity(CatalogSnapshot.Kind kind, String parentName,
                                String childName, String relationshipIri) {}

    private static LinkIdentity semanticKey(CatalogSnapshot.Kind kind, String parentName,
                                             String childName, String relationshipIri) {
        return new LinkIdentity(kind, parentName == null ? null : CatalogSnapshot.key(parentName),
                CatalogSnapshot.key(childName), relationshipIri);
    }
}
