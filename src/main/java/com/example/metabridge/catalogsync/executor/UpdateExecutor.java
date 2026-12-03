package com.example.metabridge.catalogsync.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.example.metabridge.catalogsync.catalog.*;
import com.example.metabridge.catalogsync.mapper.*;
import com.example.metabridge.catalogsync.model.SyncPlan;
import com.example.metabridge.catalogsync.model.SyncPlan.UpdateAction;
import com.example.metabridge.catalogsync.support.SyncConfig;
import java.util.*;

/** PATCH only changed properties; resource IRIs and relationships remain untouched. */
public final class UpdateExecutor {
    private final DataWorldClient client;
    private final SyncConfig config;
    private final PropertyMapper mapper;
    public UpdateExecutor(DataWorldClient client,SyncConfig config,PropertyMapper mapper){
        this.client=client;this.config=config;this.mapper=mapper;
    }
    public void execute(SyncPlan plan) throws Exception {
        ResourceIds ids=new ResourceIds(config,plan.datasetIri(),plan.namespace());
        for(UpdateAction update:plan.toUpdate()) {
            if(!ids.managed(update.resourceIri())) throw new IllegalStateException("Refusing to update unmanaged resource");
            client.updateResource(update.resourceIri(),mapper.toApi(update.changedProperties()));
        }
    }
    /** Separate opt-in for metadata on the existing Fabric Dataset. */
    public Map<String,Object> datasetPatch(String datasetIri,Map<String,Object> desired) throws Exception {
        if(!config.updateDataset())return Map.of();
        JsonNode current=client.resource(datasetIri).orElseThrow(()->new IllegalStateException("Dataset missing"));
        CatalogStateReader.requireType(current,config.fabricDatasetType(),"Dataset metadata update");
        Map<String,Object> previous=mapper.fromApi(current,desired.keySet());
        Map<String,Object> delta=new LinkedHashMap<>();
        for(var item:desired.entrySet())
            if(!Objects.equals(previous.get(item.getKey()),item.getValue())) delta.put(item.getKey(),item.getValue());
        return mapper.toApi(delta);
    }
    public void applyDatasetPatch(String datasetIri,Map<String,Object> apiPatch) throws Exception {
        if(!config.updateDataset()) throw new IllegalStateException("Dataset updates not approved");
        client.updateResource(datasetIri,apiPatch);
    }
}
