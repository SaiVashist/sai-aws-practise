package com.example.metabridge.catalogsync;

import java.util.*;
import com.example.metabridge.catalogsync.model.*;
import com.example.metabridge.catalogsync.model.SchemaDocument;
import com.example.metabridge.catalogsync.model.CatalogSnapshot.*;
import com.example.metabridge.catalogsync.model.SyncPlan.*;
import com.example.metabridge.catalogsync.planner.SchemaReconciler;

/** Dependency-free automated checks; run with java -cp out com.example.catalogsync.SchemaReconcilerTest */
public class SchemaReconcilerTest {
    private static final String D = "urn:example:dataset";
    private static final String N = "test_dictionary";
    private static final SchemaReconciler engine = new SchemaReconciler();

    public static void main(String[] args) {
        completelyReplacedEntity();
        fieldUpdateCreateAndDelete();
        incompleteCatalogFailsClosed();
        partialSnapshotDoesNotDelete();
        manualEntityIsProtected();
        noOpForSameState();
        relinkExistingUnlinkedResource();
        olderRevisionRejected();
        duplicateInputRejected();
        noFieldsNewEntity();
        duplicateFieldsRejected();
        System.out.println("All 11 SchemaReconciler tests passed.");
    }

    private static ExistingEntity oldEntity() {
        return new ExistingEntity("ExampleEntityA", "urn:e3", true, true, Map.of(),
            List.of(new ExistingField("col1", "urn:col1", true, true,
                            Map.of("dataType", "boolean")),
                    new ExistingField("id", "urn:id", true, true,
                            Map.of("dataType", "string", "maxLength", 100))));
    }

    private static void completelyReplacedEntity() {
        var incoming = new SchemaDocument(D, N, 6, true, List.of(
            new SchemaEntity("ExampleEntityB", Map.of(), List.of(
                new SchemaField("fieldA", Map.of("dataType", "string")),
                new SchemaField("fieldB", Map.of("dataType", "integer"))))));
        var snapshot = new CatalogSnapshot(D, N, 5L, true, List.of(oldEntity()));
        var plan = engine.reconcile(incoming, snapshot);
        is(plan.toCreate().size() == 6, "6 create/link actions");
        is(plan.toUpdate().isEmpty(), "no updates");
        is(plan.toDelete().size() == 3, "2 field unlinks + 1 entity unlink");
        is(plan.toDelete().get(2).step() == DeleteStep.UNLINK_DATASET_FROM_LOGICAL_DATA,
           "unlink parent last");
    }

    private static void fieldUpdateCreateAndDelete() {
        var incoming = new SchemaDocument(D, N, 6, true, List.of(
            new SchemaEntity("ExampleEntityA", Map.of(), List.of(
                new SchemaField("id", Map.of("dataType", "string", "maxLength", 200)),
                new SchemaField("col2", Map.of("dataType", "integer"))))));
        var plan = engine.reconcile(incoming, new CatalogSnapshot(D, N, 5L, true, List.of(oldEntity())));
        is(plan.toCreate().size() == 2, "create col2 + link");
        is(plan.toUpdate().size() == 1, "one field update");
        is(plan.toUpdate().get(0).changedProperties().equals(Map.of("maxLength", 200)),
           "update only changed property");
        is(plan.toDelete().size() == 1, "unlink col1");
    }

    private static void incompleteCatalogFailsClosed() {
        var incoming = new SchemaDocument(D, N, 6, true, List.of());
        expectThrow(() -> engine.reconcile(incoming,
            new CatalogSnapshot(D, N, 5L, false, List.of())), "incomplete catalog");
    }

    private static void partialSnapshotDoesNotDelete() {
        var incoming = new SchemaDocument(D, N, 6, false, List.of());
        var plan = engine.reconcile(incoming,
            new CatalogSnapshot(D, N, 5L, true, List.of(oldEntity())));
        is(plan.toDelete().isEmpty(), "partial event cannot delete");
    }

    private static void manualEntityIsProtected() {
        var manual = new ExistingEntity("ExampleEntityA", "urn:e3", false, true, Map.of(),
            List.of(new ExistingField("id", "urn:id", false, true, Map.of())));
        var incoming = new SchemaDocument(D, N, 6, true, List.of());
        var plan = engine.reconcile(incoming,
            new CatalogSnapshot(D, N, 5L, true, List.of(manual)));
        is(plan.toDelete().isEmpty(), "unowned entity untouched");
        is(!plan.warnings().isEmpty(), "warning generated");
    }

    private static void noOpForSameState() {
        var incoming = new SchemaDocument(D, N, 5, true, List.of(
            new SchemaEntity("ExampleEntityA", Map.of(), List.of(
                new SchemaField("col1", Map.of("dataType", "boolean")),
                new SchemaField("id", Map.of("dataType", "string", "maxLength", 100))))));
        var plan = engine.reconcile(incoming,
            new CatalogSnapshot(D, N, 5L, true, List.of(oldEntity())));
        is(plan.isNoOp(), "repeated matching snapshot must not generate writes");
    }

    private static void relinkExistingUnlinkedResource() {
        var existing = new ExistingEntity("ExampleEntityA", "urn:e3", true, false, Map.of(),
            List.of(new ExistingField("id", "urn:id", true, false,
                Map.of("dataType", "string"))));
        var incoming = new SchemaDocument(D, N, 6, true, List.of(
            new SchemaEntity("ExampleEntityA", Map.of(), List.of(
                new SchemaField("id", Map.of("dataType", "string"))))));
        var plan = engine.reconcile(incoming,
            new CatalogSnapshot(D, N, 5L, true, List.of(existing)));
        is(plan.toCreate().size() == 2, "two links but no resource creations");
        is(plan.toCreate().stream().noneMatch(a -> a.step() == CreateStep.CREATE_LOGICAL_DATA),
            "must reuse existing unlinked entity");
    }

    private static void olderRevisionRejected() {
        var incoming = new SchemaDocument(D, N, 4, true, List.of());
        expectThrow(() -> engine.reconcile(incoming,
            new CatalogSnapshot(D, N, 5L, true, List.of())), "old revision");
    }

    private static void duplicateInputRejected() {
        var e = new SchemaEntity("A", Map.of(), List.of());
        var incoming = new SchemaDocument(D, N, 6, true, List.of(e, e));
        expectThrow(() -> engine.reconcile(incoming,
            new CatalogSnapshot(D, N, 5L, true, List.of())), "duplicate entities");
    }

    private static void noFieldsNewEntity() {
        var incoming = new SchemaDocument(D, N, 6, true, List.of(
            new SchemaEntity("ExampleEntityB", Map.of(), List.of())));
        var plan = engine.reconcile(incoming,
            new CatalogSnapshot(D, N, 5L, true, List.of(oldEntity())));
        is(plan.toCreate().size() == 2, "zero fields: create entity and link");
        is(plan.toDelete().size() == 3, "unlink old entity and fields");
    }

    private static void duplicateFieldsRejected() {
        var a = new SchemaField("id", Map.of());
        var incoming = new SchemaDocument(D,N,6,true,List.of(
            new SchemaEntity("ExampleEntityB",Map.of(),List.of(a,a))));
        expectThrow(()->engine.reconcile(incoming,
            new CatalogSnapshot(D,N,5L,true,List.of())),"duplicate fields");
    }

    private static void is(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void expectThrow(Runnable fn, String message) {
        try { fn.run(); } catch (IllegalArgumentException | IllegalStateException ok) { return; }
        throw new AssertionError("Expected rejection: " + message);
    }
}
