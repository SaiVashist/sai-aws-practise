package someother.other.atlas.getExistingAndCompare;

import someother.other.atlas.model.CatalogSnapshot;
import someother.other.atlas.model.ComparisonPlan;
import someother.other.atlas.model.ParsedSchema;

/** Read everything; compare only after a successful complete read. No writes. */
public final class GetExistingAndCompareService {
    private final ExistingRelationsReader reader;
    private final RelationsComparer comparer;

    public GetExistingAndCompareService(RelationConfig config) {
        this.reader = new ExistingRelationsReader(config);
        this.comparer = new RelationsComparer(config);
    }

    public ComparisonPlan readAndCompare(
            ParsedSchema parsed,
            String bearerToken,
            boolean authoritativeFullSnapshot) throws Exception {

        CatalogSnapshot existing = reader.readExisting(parsed.datasetIri(), bearerToken);
        return comparer.compare(parsed, existing, authoritativeFullSnapshot);
    }
}
