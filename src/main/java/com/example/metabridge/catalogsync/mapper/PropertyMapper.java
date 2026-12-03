package com.example.metabridge.catalogsync.mapper;

import com.fasterxml.jackson.databind.JsonNode;
import com.example.metabridge.catalogsync.support.SyncConfig;
import java.util.*;

/** Converts logical planner property keys into configured real metadata property IRIs. */
public final class PropertyMapper {
    private final SyncConfig config;
    public PropertyMapper(SyncConfig config){this.config=config;}
    public Map<String,Object> toApi(Map<String,Object> logical) {
        Map<String,Object> result=new LinkedHashMap<>();
        for(var item:logical.entrySet()) {
            String key=config.propertyIris().get(item.getKey());
            if(key==null) {
                if(config.strictProperties())throw new IllegalStateException("No data.world property IRI configured for: "+item.getKey());
                System.out.println("Skipping unconfigured metadata property: "+item.getKey());
                continue;
            }
            result.put(key,item.getValue());
        }
        return result;
    }
    public Map<String,Object> fromApi(JsonNode resource,Set<String> logicalKeys) {
        JsonNode properties=resource.path("properties");
        if(!properties.isMissingNode()&&!properties.isObject())throw new IllegalStateException("Unexpected catalog properties shape");
        Map<String,Object> extracted=new LinkedHashMap<>();
        for(String name:logicalKeys) {
            String iri=config.propertyIris().get(name);
            if(iri==null)continue;
            JsonNode n=properties.path(iri);
            if(!n.isMissingNode()&&!n.isNull()) extracted.put(name,coerce(n,name));
        }
        return extracted;
    }
    private static Object coerce(JsonNode n,String key) {
        if(n.isArray()) {
            if(n.size()!=1) throw new IllegalStateException("Multi-valued metadata unsupported for "+key);
            return coerce(n.get(0),key);
        }
        if(key.equals("mandatory")) {
            if(n.isBoolean()||"true".equalsIgnoreCase(n.asText())||"false".equalsIgnoreCase(n.asText()))return Boolean.parseBoolean(n.asText());
            throw new IllegalStateException("Malformed mandatory value");
        }
        if(key.equals("maxLength")) {try{return Integer.parseInt(n.asText());}catch(NumberFormatException e){throw new IllegalStateException("Malformed maxLength value",e);}}
        return n.asText();
    }
}
