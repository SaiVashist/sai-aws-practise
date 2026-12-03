package com.example.metabridge.catalogsync.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.example.metabridge.catalogsync.catalog.*;
import com.example.metabridge.catalogsync.mapper.*;
import com.example.metabridge.catalogsync.model.SyncPlan;
import com.example.metabridge.catalogsync.model.SyncPlan.*;
import com.example.metabridge.catalogsync.support.SyncConfig;
import java.util.*;

/** Responsible ONLY for creation and linking, not for diff decisions. */
public final class CreateExecutor {
    private final DataWorldClient client;
    private final SyncConfig config;
    private final PropertyMapper mapper;
    public CreateExecutor(DataWorldClient client, SyncConfig config, PropertyMapper mapper) {
        this.client=client;this.config=config;this.mapper=mapper;
    }
    public void execute(SyncPlan plan) throws Exception {
        ResourceIds ids=new ResourceIds(config,plan.datasetIri(),plan.namespace());
        for(CreateAction a:plan.toCreate()) {
            String parent=ids.entity(a.entityKey());
            switch(a.step()) {
                case CREATE_LOGICAL_DATA -> createIfMissing(parent,a.entityKey(),
                        config.logicalDataType(),config.logicalDataCollection(),a.properties());
                case CREATE_LOGICAL_FIELD -> createIfMissing(ids.field(a.entityKey(),a.fieldKey()),
                        a.fieldKey(),config.logicalFieldType(),config.logicalFieldCollection(),a.properties());
                case LINK_DATASET_TO_LOGICAL_DATA -> linkIfMissing(plan.datasetIri(),parent,
                        config.datasetToDataRelation(),config.fabricDatasetType(),plan.datasetIri(),parent);
                case LINK_FIELD_TO_LOGICAL_DATA -> {
                    String field=ids.field(a.entityKey(),a.fieldKey());
                    // Verified configured direction: LogicalDataElement(field) -> LogicalData(parent).
                    linkIfMissing(parent,field,config.fieldToDataRelation(),
                            config.logicalDataElementType(),field,parent);
                }
            }
        }
    }
    private void createIfMissing(String iri,String name,String type,String collection,Map<String,Object> logicalProperties)
            throws Exception {
        Optional<JsonNode> existing=client.resource(iri);
        if(existing.isPresent()) {
            CatalogStateReader.requireType(existing.get(),type,"existing create target");
            if(!name.equals(CatalogStateReader.str(existing.get(),"title")))
                throw new IllegalStateException("Stable IRI already belongs to a different resource");
            return;
        }
        client.createResource(iri,name,type,collection,mapper.toApi(logicalProperties));
        JsonNode created=client.resource(iri).orElseThrow(()->new IllegalStateException("Created resource not readable"));
        CatalogStateReader.requireType(created,type,"created resource");
    }
    private void linkIfMissing(String fromForLookup,String expectedOther,String relation,
                               String sourceType,String actualSource,String actualTarget) throws Exception {
        for(JsonNode linked:client.related(fromForLookup,relation)) {
            if(expectedOther.equals(CatalogStateReader.str(linked,"iri"))) return;
        }
        client.relationship(relation,actualSource,sourceType,actualTarget,true);
    }
}
