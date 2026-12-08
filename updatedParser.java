package com.example.metabridge.catalogsync.parser;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Converts separate Entity/Struct definitions into ONE FLAT list of catalog resources.
 * The JSON source does not need any parent/child names or dotted paths.
 *
 * Example output resources:
 *   Policy                    -> LogicalData, parentName=null
 *   policy.insurance          -> LogicalData, parentName=Policy
 *   policy.insurance.address  -> LogicalData, parentName=policy.insurance
 *
 * Direct primitive fields remain inside their immediate owning resource.
 * Does not make API calls or mutate data.world.
 */
public final class SchemaParser {

    /** A field that did not resolve to a Struct (Enum is deliberately pending). */
    public record LogicalField(
            String name,          // Original primitive field name: e.g. premium
            String sourceName,    // Original source field name: premium
            String dataType,
            String description,
            Boolean mandatory,
            Integer maxLength) {}

    /** One LogicalData at the same level as every other resource; no nested arrays. */
    public record CatalogResource(
            String name,          // Policy / policy.insurance / policy.insurance.address
            String resourceType,  // LogicalData (Entity or Struct instance)
            String parentName,    // null / Policy / policy.insurance
            String sourceTypeName,// Policy / Insurance / Address
            String description,
            List<LogicalField> fields) {}

    public record ParsedSchema(
            String datasetIri,
            String datasetName,
            String dictionaryName,
            String namespace,
            String version,
            long revision,
            List<CatalogResource> resources) {

        // Backward-compatible convenience for handler code using schema.logicalData().size().
        // The complete flat list is schema.resources().
        public List<CatalogResource> logicalData() {
            return resources.stream()
                    .filter(r -> "LogicalData".equals(r.resourceType()))
                    .toList();
        }
    }

    private record TypeDefinition(
            String name, String kind, String description, JsonNode fields) {}

    public ParsedSchema parse(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Expected a JSON object");
        }

        JsonNode atlas = requiredObject(root, "atlasMetadata");
        JsonNode dictionary = requiredObject(root, "dictionary");

        String datasetIri = requiredText(atlas, "atlasLogicalDatasetIri");
        String datasetName = optionalText(atlas, "atlasLogicalDatasetName");
        String dictionaryName = optionalText(dictionary, "name");
        String namespace = requiredText(dictionary, "namespace");
        String version = optionalScalar(dictionary, "version");
        JsonNode revisionNode = dictionary.get("revision");
        if (revisionNode == null || !revisionNode.isIntegralNumber()
                || !revisionNode.canConvertToLong() || revisionNode.longValue() < 0) {
            throw new IllegalArgumentException(
                    "dictionary.revision must be a non-negative integer");
        }
        long revision = revisionNode.longValue();

        // PASS 1: Index all definitions before expanding anything. Array order does not matter.
        Map<String, TypeDefinition> definitions = new LinkedHashMap<>();
        for (JsonNode type : requiredArray(dictionary, "types")) {
            if (!type.isObject()) {
                throw new IllegalArgumentException("Every types[] item must be an object");
            }
            String name = requiredText(type, "name");
            String kind = requiredText(type, "type");
            JsonNode fields = ("Entity".equalsIgnoreCase(kind)
                    || "Struct".equalsIgnoreCase(kind))
                    ? requiredArray(type, "fields") : type.get("fields");
            TypeDefinition definition = new TypeDefinition(
                    name, kind, optionalText(type, "description"), fields);
            String key = normalized(name);
            if (definitions.putIfAbsent(key, definition) != null) {
                throw new IllegalArgumentException("Duplicate type definition: " + name);
            }
        }

        // PASS 2: Start only from Entities. Expand referenced Structs recursively.
        List<CatalogResource> resources = new ArrayList<>();
        Set<String> generatedNames = new HashSet<>();
        for (TypeDefinition def : definitions.values()) {
            if (!"Entity".equalsIgnoreCase(def.kind())) continue;
            Deque<String> activeTypes = new ArrayDeque<>();
            activeTypes.addLast(normalized(def.name()));
            emitResource(def, def.name(), null, "LogicalData",
                    definitions, activeTypes, resources, generatedNames);
        }

        return new ParsedSchema(datasetIri, datasetName, dictionaryName,
                namespace, version, revision, List.copyOf(resources));
    }

    private static void emitResource(
            TypeDefinition definition,
            String resourceName,
            String parentName,
            String resourceType,
            Map<String, TypeDefinition> definitions,
            Deque<String> activeTypes,
            List<CatalogResource> resources,
            Set<String> generatedNames) {

        if (!generatedNames.add(normalized(resourceName))) {
            throw new IllegalArgumentException(
                    "Duplicate generated resource name: " + resourceName);
        }

        List<LogicalField> primitives = new ArrayList<>();
        List<ComplexField> complexFields = new ArrayList<>();
        Set<String> fieldNames = new HashSet<>();

        for (JsonNode field : definition.fields()) {
            if (!field.isObject()) {
                throw new IllegalArgumentException(
                        "Each field of " + definition.name() + " must be an object");
            }
            String localName = requiredText(field, "name");
            String fieldType = requiredText(field, "type");
            if (localName.contains(".")) {
                throw new IllegalArgumentException(
                        "Field name must not contain dots: " + localName);
            }
            if (!fieldNames.add(normalized(localName))) {
                throw new IllegalArgumentException(
                        "Duplicate field " + localName + " in " + definition.name());
            }
            // Use field.TYPE to resolve its definition from types[].
            // Do not infer structure from a similar field name.
            TypeDefinition resolvedType = definitions.get(normalized(fieldType));

            if (resolvedType != null && "Enum".equalsIgnoreCase(resolvedType.kind())) {
                // Enum handling has not been agreed with the source team.
                throw new IllegalStateException(
                        "Enum mapping is pending for field '" + localName
                        + "' with type '" + fieldType + "'");

            } else if (resolvedType != null
                    && "Struct".equalsIgnoreCase(resolvedType.kind())) {
                // Struct -> a separate LogicalData resource. Parent-first path.
                String generatedName = resourceName.toLowerCase(Locale.ROOT)
                        + "." + localName.toLowerCase(Locale.ROOT);
                complexFields.add(new ComplexField(resolvedType, generatedName,
                        optionalText(field, "description")));

            } else {
                // No matching Struct -> LogicalField. Keep the original name.
                // Includes primitive types and other non-Struct types (not Enum).
                primitives.add(new LogicalField(
                        localName, localName, fieldType,
                        optionalText(field, "description"),
                        optionalBoolean(field, "mandatory"),
                        optionalInt(field, "maxLength")));
            }
        }

        // Emit current resource before child Struct resources (preorder), all in one list.
        resources.add(new CatalogResource(
                resourceName, resourceType, parentName, definition.name(),
                definition.description(), List.copyOf(primitives)));

        for (ComplexField complex : complexFields) {
            TypeDefinition struct = complex.definition();
            String key = normalized(struct.name());
            if (activeTypes.contains(key)) {
                throw new IllegalArgumentException(
                        "Recursive Struct cycle at " + complex.generatedName()
                        + " involving " + struct.name());
            }
            activeTypes.addLast(key);
            try {
                // Prefer a description from the referencing field, if supplied.
                TypeDefinition instanceDefinition = new TypeDefinition(
                        struct.name(), struct.kind(),
                        complex.description() == null ? struct.description() : complex.description(),
                        struct.fields());
                emitResource(instanceDefinition, complex.generatedName(), resourceName,
                        "LogicalData", definitions, activeTypes, resources, generatedNames);
            } finally {
                activeTypes.removeLast();
            }
        }
    }

    private record ComplexField(
            TypeDefinition definition, String generatedName, String description) {}

    private static String normalized(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    private static JsonNode requiredObject(JsonNode node, String key) {
        JsonNode value = node.get(key);
        if (value == null || !value.isObject()) {
            throw new IllegalArgumentException(key + " must be an object");
        }
        return value;
    }

    private static JsonNode requiredArray(JsonNode node, String key) {
        JsonNode value = node.get(key);
        if (value == null || !value.isArray()) {
            throw new IllegalArgumentException(key + " must be an array");
        }
        return value;
    }

    private static String requiredText(JsonNode node, String key) {
        String s = optionalText(node, key);
        if (s == null || s.isBlank()) {
            throw new IllegalArgumentException("Missing required text: " + key);
        }
        return s;
    }

    private static String optionalText(JsonNode node, String key) {
        JsonNode value = node.get(key);
        if (value == null || value.isNull()) return null;
        if (!value.isTextual()) {
            throw new IllegalArgumentException(key + " must be text");
        }
        return value.asText();
    }

    private static String optionalScalar(JsonNode node, String key) {
        JsonNode value = node.get(key);
        if (value == null || value.isNull()) return null;
        if (!value.isTextual() && !value.isNumber()) {
            throw new IllegalArgumentException(key + " must be text or number");
        }
        return value.asText();
    }

    private static Boolean optionalBoolean(JsonNode node, String key) {
        JsonNode value = node.get(key);
        if (value == null || value.isNull()) return null;
        if (!value.isBoolean()) {
            throw new IllegalArgumentException(key + " must be boolean");
        }
        return value.booleanValue();
    }

    private static Integer optionalInt(JsonNode node, String key) {
        JsonNode value = node.get(key);
        if (value == null || value.isNull()) return null;
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new IllegalArgumentException(key + " must be an integer");
        }
        return value.intValue();
    }
}
