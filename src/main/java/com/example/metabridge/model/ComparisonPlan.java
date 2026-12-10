package someother.other.atlas.model;

import java.util.List;

/** Decision output ONLY. No API mutations happen here. */
public record ComparisonPlan(
        List<CatalogResource> logicalDataToCreate,
        List<FieldCreate> logicalFieldsToCreate,
        List<LinkCreate> relationshipsToCreate,
        List<UnlinkCandidate> relationshipsToUnlink,
        List<String> warnings) {

    public record FieldCreate(String parentName, LogicalField field) {}

    /** Parent/child identities rather than generated IRIs: newly-created IRIs are not known yet. */
    public record LinkCreate(
            CatalogSnapshot.Kind kind,
            String parentName,  // null means Fabric Dataset
            String childName,
            String relationshipIri) {}

    /** NEVER run directly; review full-snapshot and relationship ownership first. */
    public record UnlinkCandidate(CatalogSnapshot.Link existingLink, String reason) {}

    public ComparisonPlan {
        logicalDataToCreate = List.copyOf(logicalDataToCreate);
        logicalFieldsToCreate = List.copyOf(logicalFieldsToCreate);
        relationshipsToCreate = List.copyOf(relationshipsToCreate);
        relationshipsToUnlink = List.copyOf(relationshipsToUnlink);
        warnings = List.copyOf(warnings);
    }
}
