package io.github.vedmider.sestacon.domain.port.in;

import java.util.List;

/** Task context query: documents bound to target symbols/paths plus intent hits, within a token budget (S4.6). */
public interface ResolveContextUseCase {

    Response resolve(Request request, List<String> roles);

    record Request(String repoId, String revision, List<String> targetSymbols, List<String> targetPaths,
                   String taskIntent, Integer tokenBudget, Boolean includeWorkingDrafts) {
    }

    record Section(String docId, String docVersion, String approvalStatus, String docType, String stalenessStatus,
                   String staleReason, String matchedBy, String source, String sectionPath, String text,
                   double score, boolean truncated) {
    }

    record Response(String repoId, String revision, List<Section> sections, int omittedCount,
                    String stalenessStatus) {
    }
}
