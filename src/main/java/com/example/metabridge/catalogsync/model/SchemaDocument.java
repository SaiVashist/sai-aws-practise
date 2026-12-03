package com.example.metabridge.catalogsync.model;
import java.util.*;
/** Complete schema state from one inbound JSON document. */
public record SchemaDocument(String datasetIri, String namespace, long revision,
                         boolean fullSnapshot, List<SchemaEntity> entities) {
    public SchemaDocument {
        if(datasetIri == null || datasetIri.isBlank() || namespace == null || namespace.isBlank())
            throw new IllegalArgumentException("Missing dataset IRI or namespace");
        if(revision < 0) throw new IllegalArgumentException("Negative revision");
        entities = List.copyOf(entities);
    }
}
