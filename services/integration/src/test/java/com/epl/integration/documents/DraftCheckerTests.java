package com.epl.integration.documents;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.epl.integration.documents.DocumentIssueCode.DUPLICATE_INVOICE;
import static com.epl.integration.documents.DocumentIssueCode.FIELD_TOO_LONG;
import static com.epl.integration.documents.DocumentIssueCode.NO_LINES;
import static com.epl.integration.documents.DocumentIssueCode.PRODUCT_REPEATED;
import static com.epl.integration.documents.DocumentIssueCode.PRODUCT_UNKNOWN;
import static com.epl.integration.documents.DocumentIssueCode.QUANTITY_INVALID;
import static com.epl.integration.documents.DocumentIssueCode.SCHEDULED_DATE_INVALID;
import static com.epl.integration.documents.DocumentIssueCode.SCHEDULED_DATE_MISSING;
import static com.epl.integration.documents.DocumentIssueCode.TOTAL_MISMATCH;
import static com.epl.integration.documents.DocumentIssueCode.TRANSACTION_KIND_MISSING;
import static com.epl.integration.documents.FakeLookups.arrival;
import static com.epl.integration.documents.FakeLookups.line;
import static org.assertj.core.api.Assertions.assertThat;

class DraftCheckerTests {

    private final DraftChecker checker = new DraftChecker("010");
    private final FakeLookups masters = new FakeLookups().product("P001", "Bolt M6").product("P002", "Nut M6");

    @Test
    void cleanReadingBecomesADraftWithoutIssues() {
        var checked = checker.fromExtraction("doc-1",
                arrival("2026-12-10", "150", line("A-1", "P001", "100"), line("A-2", "P002", "50")), masters.lookups());

        assertThat(checked.issues()).isEmpty();
        var draft = checked.draft();
        assertThat(draft.getTransactionKind()).isEqualTo("010");
        assertThat(draft.getScheduledDate().getDay()).isEqualTo(10);
        assertThat(draft.getSupplier().getCode()).isEqualTo("SUP1");
        assertThat(draft.getLinesList()).extracting("lineNo").containsExactly(1, 2);
        assertThat(draft.getLines(0).getProductName()).isEqualTo("Bolt M6");
        assertThat(draft.getLines(0).getSupplierProductCode()).isEqualTo("A-1");
        assertThat(draft.getLines(1).getPlanned().getTotalPieces().getValue()).isEqualTo("50");
        assertThat(DraftChecker.forRegistration(draft, "doc-1").getExt().getFieldsOrThrow(DraftChecker.EXT_INTAKE)
                .getStructValue().getFieldsMap()).containsOnlyKeys("documentId");
    }

    @Test
    void productsAreRecognisedByAliasCodeOrBarcode() {
        masters.aliases.put("SUP1|A-1", "P001");
        masters.barcodes.put("4901234567894", "P002");
        var checked = checker.fromExtraction("doc", arrival("2026-12-10", "",
                line("A-1", "", "1"),                    // learnt alias
                line("", "4901234567894", "1"),          // barcode in the code field
                line("P002", "", "1"),                   // supplier uses our code
                line("ZZ-9", "", "1")), masters.lookups());

        assertThat(checked.draft().getLinesList()).extracting("productCode").containsExactly("P001", "P002", "P002", "");
        assertThat(checked.issues()).extracting(Issue::code, Issue::lineNo)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple(PRODUCT_UNKNOWN, 4),
                        org.assertj.core.groups.Tuple.tuple(PRODUCT_REPEATED, 3));
        assertThat(checked.issues()).filteredOn(Issue::blocking).extracting(Issue::repairable).containsOnly(false);
    }

    @Test
    void totalsAndQuantitiesAreRepairable() {
        var checked = checker.fromExtraction("doc", arrival("2026-12-10", "200",
                line("A-1", "P001", "100"), line("A-2", "P002", "50")), masters.lookups());
        assertThat(checked.repairable()).extracting(Issue::code).containsExactly(TOTAL_MISMATCH);
        assertThat(checked.repairable().getFirst().message()).contains("150").contains("200");

        var bad = checker.fromExtraction("doc", arrival("2026-12-10", "",
                line("A-1", "P001", "1,000"), line("A-2", "P002", "-3"), line("A-3", "P001", "1.2345")), masters.lookups());
        assertThat(bad.issues()).filteredOn(issue -> issue.code() == QUANTITY_INVALID)
                .extracting(Issue::lineNo).containsExactly(1, 2, 3);
        assertThat(bad.issues()).filteredOn(issue -> issue.code() == QUANTITY_INVALID).allMatch(Issue::repairable);
    }

    @Test
    void headerProblems() {
        var noLines = checker.fromExtraction("doc", arrival("", ""), masters.lookups());
        assertThat(noLines.issues()).extracting(Issue::code).containsExactlyInAnyOrder(SCHEDULED_DATE_MISSING, NO_LINES);

        var badDate = checker.fromExtraction("doc", arrival("10/12/2026", "", line("A-1", "P001", "1")), masters.lookups());
        assertThat(badDate.issues()).extracting(Issue::code).containsExactly(SCHEDULED_DATE_INVALID);

        masters.invoices.put("INV-1", List.of("AR00000007"));
        var noKind = new DraftChecker("").fromExtraction("doc", arrival("2026-12-10", "", line("A-1", "P001", "1")), masters.lookups());
        assertThat(noKind.issues()).extracting(Issue::code, Issue::severity).containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple(TRANSACTION_KIND_MISSING, Issue.Severity.ERROR),
                org.assertj.core.groups.Tuple.tuple(DUPLICATE_INVOICE, Issue.Severity.WARNING));
    }

    @Test
    void reviewerEditsAreCheckedTheSameWay() {
        var first = checker.fromExtraction("doc", arrival("2026-12-10", "", line("ZZ-9", "", "5")), masters.lookups());
        assertThat(first.hasErrors()).isTrue();

        var edited = first.draft().toBuilder()
                .setLines(0, first.draft().getLines(0).toBuilder().setProductCode("P002"))
                .setInvoiceNo("X".repeat(31))
                .build();
        var checked = checker.check(edited, masters.lookups());
        assertThat(checked.issues()).extracting(Issue::code).containsExactly(FIELD_TOO_LONG);
        assertThat(checked.draft().getLines(0).getProductName()).isEqualTo("Nut M6");
    }

    @Test
    void eachCodeIsLookedUpOnce() {
        checker.fromExtraction("doc", arrival("2026-12-10", "",
                line("ZZ-9", "", "1"), line("ZZ-9", "", "2"), line("ZZ-9", "", "3")), masters.lookups());
        assertThat(masters.productLookups).isEqualTo(2); // ZZ-9 as code, then as barcode
    }
}
