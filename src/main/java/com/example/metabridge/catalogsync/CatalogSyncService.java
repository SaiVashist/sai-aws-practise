package com.example.metabridge.catalogsync;

import com.fasterxml.jackson.databind.JsonNode;
import com.example.metabridge.catalogsync.catalog.*;
import com.example.metabridge.catalogsync.executor.*;
import com.example.metabridge.catalogsync.mapper.PropertyMapper;
import com.example.metabridge.catalogsync.model.*;
import com.example.metabridge.catalogsync.model.SchemaDocument;
import com.example.metabridge.catalogsync.parser.SchemaParser;
import com.example.metabridge.catalogsync.planner.SchemaReconciler;
import com.example.metabridge.catalogsync.support.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Reusable orchestrator. Your existing Lambda calls sync(jsonBytes). */
public final class CatalogSyncService {
    private final SyncConfig config;
    private final SchemaParser parser;
    private final CatalogStateReader reader;
    private final SchemaReconciler reconciler;
    private final CreateExecutor creates;
    private final UpdateExecutor updates;
    private final DeleteExecutor deletes;
    private final PropertyMapper propertyMapper;
    private final SyncLeaseStore checkpoints;

    public CatalogSyncService(SyncConfig config, SchemaParser parser, CatalogStateReader reader,
                                 SchemaReconciler reconciler, CreateExecutor creates,
                                 UpdateExecutor updates, DeleteExecutor deletes,
                                 PropertyMapper propertyMapper, SyncLeaseStore checkpoints) {
        this.config=config;this.parser=parser;this.reader=reader;this.reconciler=reconciler;
        this.creates=creates;this.updates=updates;this.deletes=deletes;
        this.propertyMapper=propertyMapper;this.checkpoints=checkpoints;
    }
    public Map<String,Object> sync(byte[] jsonBytes) throws Exception {
        SchemaParser.Input input=parser.parse(jsonBytes);
        SchemaDocument incoming=input.schema();
        // Fail before ANY write if required field/property IRIs have not been configured.
        if(!config.dryRun()) {
            for(SchemaEntity entity:incoming.entities()) {
                propertyMapper.toApi(entity.properties());
                for(SchemaField field:entity.fields()) propertyMapper.toApi(field.properties());
            }
            if(config.updateDataset()) propertyMapper.toApi(input.datasetProperties());
        }
        String digest=sha256(jsonBytes);
        String scope=sha256((incoming.datasetIri()+"|"+incoming.namespace()).getBytes(StandardCharsets.UTF_8));
        String lock=null;
        try {
            if(!config.dryRun())lock=checkpoints.acquire(scope);
            SyncLeaseStore.Checkpoint previous=checkpoints.checkpoint(scope);
            if(previous.revision()!=null&&incoming.revision()<previous.revision())
                throw new IllegalStateException("Refusing an older schema revision");
            if(previous.revision()!=null&&incoming.revision()==previous.revision()
                && previous.digest()!=null&&!previous.digest().equals(digest))
                throw new IllegalStateException("Same revision contains a different payload");
            CatalogSnapshot snapshot=reader.read(incoming,previous.revision());
            SyncPlan plan=reconciler.reconcile(incoming,snapshot);
            if(plan.warnings().stream().anyMatch(w->!w.startsWith("Partial incoming snapshot:")))
                throw new IllegalStateException("Unmanaged resource collision or unsafe plan: requires review");
            if(!config.allowUnlink()&&!plan.toDelete().isEmpty()&&!config.dryRun())
                throw new IllegalStateException("Removal proposed but ALLOW_UNLINK=false");
            Map<String,Object> datasetPatch=updates.datasetPatch(incoming.datasetIri(),input.datasetProperties());
            if(!config.dryRun()) {
                creates.execute(plan);
                updates.execute(plan);
                deletes.execute(plan);
                if(!datasetPatch.isEmpty())updates.applyDatasetPatch(incoming.datasetIri(),datasetPatch);
                // Read again after writes; a failed verification must not checkpoint the revision.
                CatalogSnapshot after=reader.read(incoming,previous.revision());
                SyncPlan remaining=reconciler.reconcile(incoming,after);
                if(!remaining.isNoOp())throw new IllegalStateException("Post-write catalog verification failed");
                if(!updates.datasetPatch(incoming.datasetIri(),input.datasetProperties()).isEmpty())
                    throw new IllegalStateException("Post-write Fabric Dataset property verification failed");
                checkpoints.complete(scope,lock,incoming.revision(),digest);
                lock=null;
            }
            Map<String,Object> response=new LinkedHashMap<>();
            response.put("mode",config.dryRun()?"DRY_RUN":"APPLIED");
            response.put("namespace",incoming.namespace());
            response.put("revision",incoming.revision());
            response.put("createActions",plan.toCreate().size());
            response.put("updateActions",plan.toUpdate().size());
            response.put("unlinkActions",plan.toDelete().size());
            response.put("datasetPropertyChanges",datasetPatch.size());
            response.put("warnings",plan.warnings());
            return response;
        } finally { if(lock!=null)checkpoints.release(scope,lock); }
    }
    private static String sha256(byte[] content) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
