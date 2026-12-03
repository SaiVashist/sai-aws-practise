package com.example.metabridge.handler;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.fasterxml.jackson.databind.*;
import com.example.metabridge.catalogsync.*;
import com.example.metabridge.catalogsync.catalog.*;
import com.example.metabridge.catalogsync.executor.*;
import com.example.metabridge.catalogsync.mapper.*;
import com.example.metabridge.catalogsync.parser.*;
import com.example.metabridge.catalogsync.planner.*;
import com.example.metabridge.catalogsync.support.*;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * EXAMPLE ADAPTER, NOT YOUR EXISTING PRODUCTION HANDLER.
 * Transfer the service wiring and service.sync(bytes) call into your actual handler.
 */
public final class LambdaHandler implements RequestHandler<Map<String,Object>,Map<String,Object>> {
    private final ObjectMapper json=new ObjectMapper();
    private final SyncConfig config=SyncConfig.fromEnv();
    private final S3Client s3=S3Client.create();
    private final DynamoDbClient dynamo=DynamoDbClient.create();
    private final SecretsManagerClient secrets=SecretsManagerClient.create();

    @Override public Map<String,Object> handleRequest(Map<String,Object> event,Context context) {
        try {
            PropertyMapper pm=new PropertyMapper(config);
            DataWorldClient client=new DataWorldClient(config,json,apiToken());
            CatalogSyncService service=new CatalogSyncService(
                config,
                new SchemaParser(json,config),
                new CatalogStateReader(client,config,pm),
                new SchemaReconciler(),
                new CreateExecutor(client,config,pm),
                new UpdateExecutor(client,config,pm),
                new DeleteExecutor(client,config),
                pm,
                new SyncLeaseStore(dynamo,config.stateTable())
            );
            List<Map<String,Object>> results=new ArrayList<>();
            for(S3Ref ref:locateObjects(event)) {
                byte[] bytes=s3.getObjectAsBytes(GetObjectRequest.builder()
                    .bucket(ref.bucket()).key(ref.key()).build()).asByteArray();
                results.add(service.sync(bytes));
            }
            return Map.of("results",results);
        } catch(Exception e) {
            System.err.println("SchemaDocument synchronization failed ("+e.getClass().getSimpleName()+")");
            // Propagate so Lambda retry/dead-letter handling can work.
            throw new IllegalStateException("SchemaDocument synchronization failed",e);
        }
    }
    private String apiToken() throws Exception {
        String secret=secrets.getSecretValue(GetSecretValueRequest.builder()
            .secretId(config.secretArn()).build()).secretString();
        if(secret==null||secret.isBlank())throw new IllegalStateException("Empty data.world token secret");
        if(secret.trim().startsWith("{")) {
            JsonNode doc=json.readTree(secret);
            String token=doc.path("token").asText("");
            if(token.isBlank())throw new IllegalStateException("Expected token field in secret JSON");
            return token;
        }
        return secret;
    }
    private record S3Ref(String bucket,String key){}
    private List<S3Ref> locateObjects(Map<String,Object> event) {
        JsonNode root=json.valueToTree(event);
        List<S3Ref> refs=new ArrayList<>();
        JsonNode records=root.path("Records");
        if(records.isArray())for(JsonNode r:records) {
            if(!"aws:s3".equals(r.path("eventSource").asText()))continue;
            String bucket=r.at("/s3/bucket/name").asText("");
            String key=URLDecoder.decode(r.at("/s3/object/key").asText(""),StandardCharsets.UTF_8);
            refs.add(new S3Ref(bucket,key));
        }
        else if("aws.s3".equals(root.path("source").asText())) {
            refs.add(new S3Ref(root.at("/detail/bucket/name").asText(""),
                               root.at("/detail/object/key").asText("")));
        } else if(root.has("bucket")&&root.has("key")) {
            refs.add(new S3Ref(root.path("bucket").asText(""),root.path("key").asText("")));
        }
        if(refs.isEmpty())throw new IllegalArgumentException("No S3 object found in event");
        for(S3Ref ref:refs) {
            if(!config.allowedBuckets().contains(ref.bucket()))
                throw new IllegalArgumentException("S3 bucket not in allowlist");
            if(ref.key().isBlank()||!ref.key().toLowerCase(Locale.ROOT).endsWith(".json"))
                throw new IllegalArgumentException("Invalid JSON object key");
        }
        return refs;
    }
}
