package com.example.metabridge.catalogsync.parser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import com.example.metabridge.catalogsync.model.*;
import com.example.metabridge.catalogsync.model.SchemaDocument;
import com.example.metabridge.catalogsync.support.SyncConfig;

/** JSON schema parser; rejects missing fields arrays rather than treating them as deletion. */
public final class SchemaParser {
    private final ObjectMapper mapper;
    private final SyncConfig config;
    public record Input(SchemaDocument schema, Map<String,Object> datasetProperties) { }
    public SchemaParser(ObjectMapper mapper,SyncConfig config){this.mapper=mapper;this.config=config;}
    public Input parse(byte[] json) throws java.io.IOException {
        JsonNode root=mapper.readTree(json);
        if(root==null||!root.isObject()) throw new IllegalArgumentException("Root must be an object");
        JsonNode dictionary=required(root,"dictionary");
        JsonNode atlas=required(root,"atlasMetadata");
        String datasetIri=nonBlank(atlas,"atlasLogicalDatasetIri");
        String namespace=nonBlank(dictionary,"namespace");
        long revision=required(dictionary,"revision").asLong(-1);
        if (revision<0) throw new IllegalArgumentException("dictionary.revision must be nonnegative integer");
        List<SchemaEntity> entities=new ArrayList<>();
        JsonNode types=requiredArray(dictionary,"types");
        for (JsonNode type:types) {
            if (!"Entity".equals(nonBlank(type,"type")))
                throw new IllegalArgumentException("Unsupported dictionary type; refusing partial schema mapping: "+type.path("type").asText());
            String name=nonBlank(type,"name");
            List<SchemaField> fields=new ArrayList<>();
            for(JsonNode field:requiredArray(type,"fields")) {
                String fieldName=nonBlank(field,"name");
                Map<String,Object> p=new LinkedHashMap<>();
                putString(p,"description",field,"description");
                putString(p,"dataType",field,"type");
                if(field.hasNonNull("mandatory")) {
                    if (!field.get("mandatory").isBoolean()) throw new IllegalArgumentException("mandatory must be boolean: "+fieldName);
                    p.put("mandatory",field.get("mandatory").booleanValue());
                }
                if(field.hasNonNull("maxLength")) {
                    if(!field.get("maxLength").canConvertToInt()) throw new IllegalArgumentException("maxLength must be integer");
                    p.put("maxLength",field.get("maxLength").intValue());
                }
                fields.add(new SchemaField(fieldName,p));
            }
            Map<String,Object> ep=new LinkedHashMap<>();putString(ep,"description",type,"description");
            entities.add(new SchemaEntity(name,ep,fields));
        }
        Map<String,Object> datasetProperties=new LinkedHashMap<>();
        datasetProperties.put("abbreviatedName",namespace);
        switch (config.versionSource()) {
            case "DICTIONARY_VERSION" -> datasetProperties.put("latestVersion",nonBlank(dictionary,"version"));
            case "DICTIONARY_REVISION" -> datasetProperties.put("latestVersion",String.valueOf(revision));
            default -> { }
        }
        if (!config.fmUrlPointer().isBlank()) {
            JsonNode url=root.at(config.fmUrlPointer());
            if (!url.isMissingNode()&&!url.isNull()&&!url.asText().isBlank()) datasetProperties.put("fmUrl",url.asText());
        }
        return new Input(new SchemaDocument(datasetIri,namespace,revision,config.fullSnapshot(),entities),datasetProperties);
    }
    private static JsonNode required(JsonNode node,String name) {
        JsonNode v=node.get(name);if(v==null||v.isNull()) throw new IllegalArgumentException("Missing "+name);return v;
    }
    private static JsonNode requiredArray(JsonNode node,String name){JsonNode x=required(node,name);if(!x.isArray())throw new IllegalArgumentException(name+" must be array");return x;}
    private static String nonBlank(JsonNode node,String name){JsonNode n=required(node,name);String s=n.asText();if(s.isBlank())throw new IllegalArgumentException("Missing "+name);return s;}
    private static void putString(Map<String,Object> p,String key,JsonNode node,String prop){JsonNode n=node.get(prop);if(n!=null&&!n.isNull())p.put(key,n.asText());}
}
