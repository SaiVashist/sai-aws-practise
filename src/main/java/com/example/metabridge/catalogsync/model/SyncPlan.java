package com.example.metabridge.catalogsync.model;
import java.util.*;
/** Pure decision output; write APIs are executed elsewhere. */
public record SyncPlan(String datasetIri, String namespace, long revision,
                       List<CreateAction> toCreate, List<UpdateAction> toUpdate,
                       List<DeleteAction> toDelete, List<String> warnings) {
    public SyncPlan {
        toCreate=List.copyOf(toCreate);toUpdate=List.copyOf(toUpdate);
        toDelete=List.copyOf(toDelete);warnings=List.copyOf(warnings);
    }
    public boolean isNoOp(){return toCreate.isEmpty()&&toUpdate.isEmpty()&&toDelete.isEmpty();}
    public enum ResourceKind {LOGICAL_DATA, LOGICAL_FIELD}
    public enum CreateStep {CREATE_LOGICAL_DATA, CREATE_LOGICAL_FIELD,
                            LINK_DATASET_TO_LOGICAL_DATA, LINK_FIELD_TO_LOGICAL_DATA}
    public enum DeleteStep {UNLINK_FIELD_FROM_LOGICAL_DATA, UNLINK_DATASET_FROM_LOGICAL_DATA}
    public record CreateAction(CreateStep step,String entityKey,String fieldKey,
                               String existingIri,String parentIri,Map<String,Object> properties) {
        public CreateAction { properties=Map.copyOf(properties); }
    }
    public record UpdateAction(ResourceKind kind,String entityKey,String fieldKey,
                               String resourceIri,Map<String,Object> changedProperties) {
        public UpdateAction { changedProperties=Map.copyOf(changedProperties); }
    }
    /** Intentionally unlink-only. Physical resource deletion is NOT performed. */
    public record DeleteAction(DeleteStep step,String entityKey,String fieldKey,
                               String resourceIri,String parentIri) {}
}
