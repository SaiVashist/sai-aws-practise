package com.example.metabridge.catalogsync;
import com.example.metabridge.catalogsync.support.SyncConfig;
import com.example.metabridge.catalogsync.mapper.ResourceIds;
import com.example.metabridge.catalogsync.mapper.PropertyMapper;
import com.example.metabridge.catalogsync.parser.SchemaParser;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SchemaParserTest {
    static SyncConfig config(boolean full) {
        Map<String,String> e=new HashMap<>();
        e.put("DW_OWNER","qa-owner");e.put("DW_TOKEN_SECRET_ARN","arn:aws:secretsmanager:us-east-1:111111111111:secret:qa");
        e.put("SYNC_STATE_TABLE","testtable");e.put("ALLOWED_S3_BUCKETS","qa-input");
        e.put("DW_MANAGED_RESOURCE_IRI_PREFIX","https://example.org/sync/");
        e.put("DW_LOGICAL_DATA_TYPE_IRI","https://example.org/types/LogicalData");
        e.put("DW_LOGICAL_FIELD_TYPE_IRI","https://example.org/types/LogicalField");
        e.put("DW_LOGICAL_DATA_ELEMENT_TYPE_IRI","https://example.org/types/LogicalDataElement");
        e.put("DW_FABRIC_DATASET_TYPE_IRI","https://example.org/types/FabricDataset");
        e.put("DW_LOGICAL_DATA_COLLECTION_IRI","https://example.org/collection/data");
        e.put("DW_LOGICAL_FIELD_COLLECTION_IRI","https://example.org/collection/fields");
        e.put("DW_DATASET_TO_LOGICAL_DATA_REL_IRI","https://example.org/rel/ispartof");
        e.put("DW_FIELD_TO_LOGICAL_DATA_REL_IRI","https://example.org/rel/fieldtodata");
        e.put("DW_PROPERTY_DATA_TYPE_IRI","https://example.org/property/type");
        e.put("DW_PROPERTY_MANDATORY_IRI","https://example.org/property/mandatory");
        e.put("DW_PROPERTY_MAX_LENGTH_IRI","https://example.org/property/maxLength");
        e.put("FULL_SNAPSHOT",Boolean.toString(full));
        return SyncConfig.from(e);
    }
    private static final String JSON="""
        {"dictionary":{"namespace":"qa","revision":5,"version":1,"types":[
         {"type":"Entity","name":"ExampleEntityA","description":"description","fields":[
         {"name":"col1","type":"boolean"},
         {"name":"id","type":"string","mandatory":true,"maxLength":100}]}
        ]},"atlasMetadata":{"atlasLogicalDatasetIri":"https://example.org/fabric/2"}}
        """;
    @Test void parsesAndPreservesTypedProperties() throws Exception {
        var parsed=new SchemaParser(new ObjectMapper(),config(true)).parse(JSON.getBytes(StandardCharsets.UTF_8));
        assertEquals("https://example.org/fabric/2",parsed.schema().datasetIri());
        assertEquals("ExampleEntityA",parsed.schema().entities().get(0).key());
        assertEquals("boolean",parsed.schema().entities().get(0).fields().get(0).properties().get("dataType"));
        var id=parsed.schema().entities().get(0).fields().get(1);
        assertEquals(true,id.properties().get("mandatory"));assertEquals(100,id.properties().get("maxLength"));
    }
    @Test void noMissingFieldsInterpretedAsDeletes() {
        String missing=JSON.replace("\"fields\":[", "\"missingFields\":[");
        assertThrows(IllegalArgumentException.class,()->new SchemaParser(new ObjectMapper(),config(true)).parse(missing.getBytes(StandardCharsets.UTF_8)));
    }
    @Test void stableIdsAreScopedToEntity() {
        ResourceIds ids=new ResourceIds(config(false),"https://example.org/fabric/2","qa");
        assertNotEquals(ids.field("A","id"),ids.field("B","id"));
        var other=new ResourceIds(config(false),"https://example.org/fabric/3","qa");
        assertNotEquals(ids.entity("A"),other.entity("A"));
        assertEquals("A",ids.entityKey(ids.entity("A")));
        assertEquals("id",ids.fieldKey("A",ids.field("A","id")));
    }
    @Test void customMetadataOnlyUsesConfiguredIris() {
        PropertyMapper m=new PropertyMapper(config(false));
        Map<String,Object> properties=m.toApi(Map.of("dataType","boolean","maxLength",100));
        assertEquals("boolean",properties.get("https://example.org/property/type"));
        assertEquals(100,properties.get("https://example.org/property/maxLength"));
    }
}
