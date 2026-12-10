package someother.other.atlas.getExistingAndCompare;

import someother.other.atlas.model.CatalogResource;
import someother.other.atlas.model.CatalogSnapshot;
import someother.other.atlas.model.ComparisonPlan;
import someother.other.atlas.model.LogicalField;
import someother.other.atlas.model.ParsedSchema;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * PURE comparison logic. No HTTP, no writes.
 * Compares only resource + relationship presence, not description/tags/properties.
 */
public final class RelationsComparer {

    private final RelationConfig config;

    public RelationsComparer(RelationConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public ComparisonPlan compare(
            ParsedSchema parsed,
            CatalogSnapshot existing,
            boolean authoritativeFullSnapshot) {

        Objects.requireNonNull(parsed, "parsed");
        Objects.requireNonNull(existing, "existing");
        if (!parsed.datasetIri().equals(existing.datasetIri())) {
            throw new IllegalArgumentException("Source and catalog dataset IRIs differ");
        }

        List<CatalogResource> newData = new ArrayList<>();
        List<ComparisonPlan.FieldCreate> newFields = new ArrayList<>();
        List<ComparisonPlan.LinkCreate> createLinks = new ArrayList<>();
        List<ComparisonPlan.UnlinkCandidate> unlinkCandidates = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        Set<String> requiredSemanticLinks = new HashSet<>();
        Set<String> resourceNames = new HashSet<>();

        // Ensure our own desired graph is coherent before trusting it.
        for (CatalogResource resource : parsed.resources()) {
            if (!resourceNames.add(CatalogSnapshot.key(resource.name()))) {
                throw new IllegalArgumentException("Duplicate parsed Logical Data name: " + resource.name());
            }
        }
        for (CatalogResource resource : parsed.resources()) {
            if (resource.parentName() != null &&
                    !resourceNames.contains(CatalogSnapshot.key(resource.parentName()))) {
                throw new IllegalArgumentException("Missing parent Logical Data in parser output: "
                        + resource.parentName());
            }
        }

        // Desired Logical Data and direct primitive Logical Fields.
        for (CatalogResource resource : parsed.resources()) {
            CatalogSnapshot.LogicalDataNode found = existing.data(resource.name());

            if (found == null) {
                newData.add(resource);
            }

            CatalogSnapshot.Kind dataKind = resource.parentName() == null
                    ? CatalogSnapshot.Kind.DATASET_TO_DATA
                    : CatalogSnapshot.Kind.DATA_TO_DATA;
            String dataRelIri = resource.parentName() == null
                    ? config.datasetToDataRelIri() : config.dataToDataRelIri();
            requiredSemanticLinks.add(semanticKey(
                    dataKind, resource.parentName(), resource.name(), dataRelIri));

            if (!existing.hasLink(dataKind, resource.parentName(), resource.name(), dataRelIri)) {
                createLinks.add(new ComparisonPlan.LinkCreate(
                        dataKind, resource.parentName(), resource.name(), dataRelIri));
            }

            Set<String> localFieldNames = new HashSet<>();
            for (LogicalField field : resource.fields()) {
                if (!localFieldNames.add(CatalogSnapshot.key(field.name()))) {
                    throw new IllegalArgumentException("Duplicate fields under " + resource.name());
                }
                if (existing.field(resource.name(), field.name()) == null) {
                    newFields.add(new ComparisonPlan.FieldCreate(resource.name(), field));
                }
                requiredSemanticLinks.add(semanticKey(
                        CatalogSnapshot.Kind.FIELD_TO_DATA,
                        resource.name(), field.name(), config.fieldToDataRelIri()));

                if (!existing.hasLink(CatalogSnapshot.Kind.FIELD_TO_DATA,
                        resource.name(), field.name(), config.fieldToDataRelIri())) {
                    createLinks.add(new ComparisonPlan.LinkCreate(
                            CatalogSnapshot.Kind.FIELD_TO_DATA,
                            resource.name(), field.name(), config.fieldToDataRelIri()));
                }
            }
        }

        // Full authoritative snapshots permit us to *propose* obsolete links.
        // They still must not be deleted until relationship ownership is proven.
        if (authoritativeFullSnapshot) {
            for (CatalogSnapshot.Link actual : existing.links()) {
                String key = semanticKey(actual.kind(), actual.parentName(),
                        actual.childName(), actual.relationshipIri());
                if (!requiredSemanticLinks.contains(key)) {
                    unlinkCandidates.add(new ComparisonPlan.UnlinkCandidate(
                            actual,
                            "Absent from authoritative JSON; verify integration ownership and direction before unlink"));
                }
            }
            if (!unlinkCandidates.isEmpty()) {
                warnings.add("UNLINK entries are review-only. Do not unlink unrelated/manual relationships.");
            }
        } else {
            warnings.add("Full-snapshot status not confirmed: no UNLINK candidates generated.");
        }

        if (!newData.isEmpty() || !newFields.isEmpty()) {
            warnings.add("CREATE means missing from the reachable dataset graph, not proven absent globally. "
                    + "Resolve integration-owned identity/IRI before POST to avoid duplicates.");
        }
        warnings.add("Property UPDATE comparisons (description, type, tags, mandatory) "
                + "are not implemented in this relationship-only step.");

        return new ComparisonPlan(newData, newFields, createLinks,
                unlinkCandidates, warnings);
    }

    private static String semanticKey(CatalogSnapshot.Kind kind,
                                      String parentName,
                                      String childName,
                                      String relationIri) {
        return kind + "|"
                + (parentName == null ? "<DATASET>" : parentName.toLowerCase(Locale.ROOT))
                + "|" + CatalogSnapshot.key(childName)
                + "|" + relationIri;
    }
}
