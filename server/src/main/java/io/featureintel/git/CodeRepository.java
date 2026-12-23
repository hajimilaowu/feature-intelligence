package io.featureintel.git;

import java.time.Instant;
import java.util.List;

public record CodeRepository(long id, long projectId, String name, String location, String localPath,
                             String referenceBranch, List<String> integrationBranches, Instant lastScannedAt,
                             String lastScanError) {
}
