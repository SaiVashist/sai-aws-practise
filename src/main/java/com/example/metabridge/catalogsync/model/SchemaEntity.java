package com.example.metabridge.catalogsync.model;
import java.util.*;
public record SchemaEntity(String key, Map<String,Object> properties, List<SchemaField> fields) {
    public SchemaEntity {
        if(key == null || key.isBlank()) throw new IllegalArgumentException("Entity key missing");
        properties = Map.copyOf(properties); fields = List.copyOf(fields);
    }
}
