package com.example.metabridge.catalogsync.model;
import java.util.*;
/** Complete and verified two-hop view; missing data must never be represented as an empty snapshot. */
public record CatalogSnapshot(String datasetIri, String namespace,
                              Long lastSuccessfullyAppliedRevision, boolean complete,
                              List<ExistingEntity> entities) {
    public CatalogSnapshot { entities = List.copyOf(entities); }
    public record ExistingEntity(String key, String iri, boolean managedByIntegration,
                                 boolean linkedToDataset, Map<String,Object> properties,
                                 List<ExistingField> fields) {
        public ExistingEntity { properties = Map.copyOf(properties); fields = List.copyOf(fields); }
    }
    public record ExistingField(String key, String iri, boolean managedByIntegration,
                                boolean linkedToEntity, Map<String,Object> properties) {
        public ExistingField { properties = Map.copyOf(properties); }
    }
}
