package com.example.metabridge.catalogsync.support;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;

/** Revision checkpoint and dictionary-scoped lease; no checkpoint is written on failure. */
public final class SyncLeaseStore {
    public record Checkpoint(Long revision,String digest) { }
    private final DynamoDbClient db;private final String table;
    public SyncLeaseStore(DynamoDbClient db,String table){this.db=db;this.table=table;}
    private Map<String,AttributeValue> key(String scope) {
        return Map.of("pk",AttributeValue.builder().s(scope).build());
    }
    private static AttributeValue s(String x){return AttributeValue.builder().s(x).build();}
    private static AttributeValue n(long x){return AttributeValue.builder().n(Long.toString(x)).build();}
    public Checkpoint checkpoint(String scope) {
        Map<String,AttributeValue> row=db.getItem(GetItemRequest.builder().tableName(table).key(key(scope)).consistentRead(true).build()).item();
        if(row==null||!row.containsKey("lastRevision"))return new Checkpoint(null,null);
        return new Checkpoint(Long.parseLong(row.get("lastRevision").n()),row.containsKey("lastDigest")?row.get("lastDigest").s():null);
    }
    public String acquire(String scope) {
        String owner=UUID.randomUUID().toString();long now=System.currentTimeMillis()/1000;
        db.updateItem(UpdateItemRequest.builder().tableName(table).key(key(scope))
            .updateExpression("SET lockId = :id, leaseUntil = :expiry")
            .conditionExpression("attribute_not_exists(leaseUntil) OR leaseUntil < :now")
            .expressionAttributeValues(Map.of(":id",s(owner),":expiry",n(now+1200),":now",n(now))).build());
        return owner;
    }
    public void complete(String scope,String owner,long revision,String digest) {
        db.updateItem(UpdateItemRequest.builder().tableName(table).key(key(scope))
            .conditionExpression("lockId = :id")
            .updateExpression("SET lastRevision = :revision, lastDigest = :digest REMOVE lockId, leaseUntil")
            .expressionAttributeValues(Map.of(":id",s(owner),":revision",n(revision),":digest",s(digest))).build());
    }
    public void release(String scope,String owner) {
        try {
            db.updateItem(UpdateItemRequest.builder().tableName(table).key(key(scope))
                .conditionExpression("lockId = :id")
                .updateExpression("REMOVE lockId, leaseUntil")
                .expressionAttributeValues(Map.of(":id",s(owner))).build());
        } catch(ConditionalCheckFailedException ignored) { /* Another lease took over. */ }
    }
}
