package com.example.metabridge.catalogsync.model;

import java.util.List;

public record ParsedSchema(
        String datasetIri,
        String datasetName,
        String dictionaryName,
        String namespace,
        String version,
        long revision,
        List<LogicalData> logicalData) {}
