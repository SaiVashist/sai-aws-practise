package com.example.metabridge.catalogsync.model;
import java.util.*;
public record SchemaField(String key, Map<String,Object> properties) {
    public SchemaField {
        if(key == null || key.isBlank()) throw new IllegalArgumentException("Field key missing");
        properties = Map.copyOf(properties);
    }
}
