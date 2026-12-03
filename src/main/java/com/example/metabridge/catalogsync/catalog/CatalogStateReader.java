package com.example.metabridge.catalogsync.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import com.example.metabridge.catalogsync.model.*;
import com.example.metabridge.catalogsync.model.SchemaDocument;
import com.example.metabridge.catalogsync.model.CatalogSnapshot.*;
import com.example.metabridge.catalogsync.mapper.*;
import com.example.metabridge.catalogsync.support.SyncConfig;

/** Reads complete two-hop, dictionary-scoped catalog state; fetches stable unlinked IRIs too. */
public final class CatalogStateReader {
    private final DataWorldClient dw;private final SyncConfig c;private final PropertyMapper properties;
    public CatalogStateReader(DataWorldClient dw,SyncConfig config,PropertyMapper properties){this.dw=dw;this.c=config;this.properties=properties;}
    public CatalogSnapshot read(SchemaDocument incoming,Long lastRevision) throws Exception {
        JsonNode dataset=dw.resource(incoming.datasetIri()).orElseThrow(()->new IllegalStateException("Fabric Dataset not found"));
        requireType(dataset,c.fabricDatasetType(),"Fabric Dataset");
        ResourceIds ids=new ResourceIds(c,incoming.datasetIri(),incoming.namespace());
        Map<String,JsonNode> linkedEntities=new LinkedHashMap<>();
        Map<String,JsonNode> all=new LinkedHashMap<>();
        Set<String> wanted=new HashSet<>();
        for(SchemaEntity e:incoming.entities())wanted.add(e.key());
        for(JsonNode relationship:dw.related(incoming.datasetIri(),c.datasetToDataRelation())) {
            String iri=str(relationship,"iri");
            JsonNode resource=dw.resource(iri).orElseThrow(()->new IllegalStateException("Dangling linked resource"));
            requireType(resource,c.logicalDataType(),"Linked Logical Data");
            if(ids.managed(iri)) {
                String key=ids.entityKey(iri);
                if(!key.equals(str(resource,"title"))) throw new IllegalStateException("Managed entity IRI/title mismatch");
                if(linkedEntities.putIfAbsent(iri,resource)!=null)throw new IllegalStateException("Duplicate relationship record");
                all.put(iri,resource);
            } else if(wanted.contains(str(resource,"title"))) {
                throw new IllegalStateException("Unmanaged linked Logical Data has same name as incoming entity; manual reconciliation required");
            }
        }
        for(SchemaEntity e:incoming.entities()) {
            String iri=ids.entity(e.key());
            if(!all.containsKey(iri)) {
                Optional<JsonNode> obj=dw.resource(iri);
                if(obj.isPresent()) {
                    requireType(obj.get(),c.logicalDataType(),"Existing managed Logical Data");
                    if(!e.key().equals(str(obj.get(),"title")))throw new IllegalStateException("Stable entity IRI reused with different title");
                    all.put(iri,obj.get());
                }
            }
        }
        List<ExistingEntity> result=new ArrayList<>();
        for(var pair:all.entrySet()) {
            String entityIri=pair.getKey(), entityKey=ids.entityKey(entityIri);
            boolean linked=linkedEntities.containsKey(entityIri);
            Map<String,JsonNode> linkedFields=new LinkedHashMap<>();
            Map<String,JsonNode> foundFields=new LinkedHashMap<>();
            List<ExistingField> unmanagedLinkedFields=new ArrayList<>();
            Set<String> wantedFields=new HashSet<>();
            for(SchemaEntity e:incoming.entities()) if(e.key().equals(entityKey))
                for(SchemaField f:e.fields())wantedFields.add(f.key());
            for(JsonNode relation:dw.related(entityIri,c.fieldToDataRelation())) {
                String fieldIri=str(relation,"iri");
                JsonNode resource=dw.resource(fieldIri).orElseThrow(()->new IllegalStateException("Dangling field relationship"));
                requireType(resource,c.logicalFieldType(),"Linked Logical Field");
                if(fieldIri.startsWith(ids.entity(entityKey)+"/logical-field/")) {
                    String name=ids.fieldKey(entityKey,fieldIri);
                    if(!name.equals(str(resource,"title")))throw new IllegalStateException("Managed field IRI/title mismatch");
                    if(linkedFields.putIfAbsent(fieldIri,resource)!=null)throw new IllegalStateException("Duplicate field relationship");
                    foundFields.put(fieldIri,resource);
                } else {
                    String foreignTitle=str(resource,"title");
                    if(wantedFields.contains(foreignTitle))
                        throw new IllegalStateException("Unmanaged Logical Field conflicts with incoming field");
                    // Do not drop foreign children from the catalog snapshot. When an entire
                    // managed entity is missing from the JSON, these links must block its unlink.
                    unmanagedLinkedFields.add(new ExistingField(foreignTitle,fieldIri,false,true,
                        properties.fromApi(resource,Set.of("description","dataType","mandatory","maxLength"))));
                }
            }
            for(String name:wantedFields) {
                String fieldIri=ids.field(entityKey,name);
                if(!foundFields.containsKey(fieldIri)) {
                    Optional<JsonNode> known=dw.resource(fieldIri);
                    if(known.isPresent()) {
                        requireType(known.get(),c.logicalFieldType(),"Unlinked Logical Field");
                        if(!name.equals(str(known.get(),"title")))throw new IllegalStateException("Stable field IRI title mismatch");
                        foundFields.put(fieldIri,known.get());
                    }
                }
            }
            List<ExistingField> fields=new ArrayList<>();
            for(var f:foundFields.entrySet()) {
                String name=ids.fieldKey(entityKey,f.getKey());
                fields.add(new ExistingField(name,f.getKey(),true,linkedFields.containsKey(f.getKey()),
                    properties.fromApi(f.getValue(),Set.of("description","dataType","mandatory","maxLength"))));
            }
            fields.addAll(unmanagedLinkedFields);
            result.add(new ExistingEntity(entityKey,entityIri,true,linked,
                properties.fromApi(pair.getValue(),Set.of("description")),fields));
        }
        return new CatalogSnapshot(incoming.datasetIri(),incoming.namespace(),lastRevision,true,result);
    }
    public static void requireType(JsonNode value,String expected,String context) {
        JsonNode types=value.path("types");
        if(!types.isArray()) throw new IllegalStateException("Missing resource types for "+context);
        for(JsonNode t:types) if(expected.equals(t.asText()))return;
        throw new IllegalStateException("Unexpected catalog type for "+context);
    }
    public static String str(JsonNode value,String name) {
        JsonNode n=value.path(name);
        if(n.isMissingNode()||n.isNull()||n.asText().isBlank())throw new IllegalStateException("Missing catalog response field "+name);
        return n.asText();
    }
}
