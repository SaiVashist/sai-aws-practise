package com.example.metabridge.catalogsync.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.example.metabridge.catalogsync.catalog.*;
import com.example.metabridge.catalogsync.mapper.ResourceIds;
import com.example.metabridge.catalogsync.model.SyncPlan;
import com.example.metabridge.catalogsync.model.SyncPlan.*;
import com.example.metabridge.catalogsync.support.SyncConfig;

/** Safe deletion: removes integration-owned relationships only; NEVER deletes resource IRIs. */
public final class DeleteExecutor {
    private final DataWorldClient client;
    private final SyncConfig config;
    public DeleteExecutor(DataWorldClient client,SyncConfig config){this.client=client;this.config=config;}
    public void execute(SyncPlan plan) throws Exception {
        if(plan.toDelete().isEmpty())return;
        if(!config.allowUnlink()) throw new IllegalStateException("Unlink is disabled: ALLOW_UNLINK=false");
        if(!config.fullSnapshot()) throw new IllegalStateException("Deletion requires complete dictionary snapshot");
        ResourceIds ids=new ResourceIds(config,plan.datasetIri(),plan.namespace());
        for(DeleteAction action:plan.toDelete()) {
            if(!ids.managed(action.resourceIri()))throw new IllegalStateException("Refusing to unlink unmanaged resource");
            switch(action.step()) {
                case UNLINK_FIELD_FROM_LOGICAL_DATA -> removeLinkIfPresent(
                    action.parentIri(),action.resourceIri(),config.fieldToDataRelation(),
                    action.resourceIri(),config.logicalDataElementType(),action.parentIri());
                case UNLINK_DATASET_FROM_LOGICAL_DATA -> removeLinkIfPresent(
                    plan.datasetIri(),action.resourceIri(),config.datasetToDataRelation(),
                    plan.datasetIri(),config.fabricDatasetType(),action.resourceIri());
            }
        }
    }
    private void removeLinkIfPresent(String lookup,String other,String rel,String actualSource,
                                     String sourceType,String actualTarget) throws Exception {
        for(JsonNode r:client.related(lookup,rel)) {
            if(other.equals(CatalogStateReader.str(r,"iri"))) {
                client.relationship(rel,actualSource,sourceType,actualTarget,false);
                return;
            }
        }
    }
}
