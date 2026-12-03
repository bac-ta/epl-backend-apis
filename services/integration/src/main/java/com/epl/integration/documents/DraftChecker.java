package com.epl.integration.documents;

import com.epl.common.v1.Date;
import com.epl.common.v1.Decimal;
import com.epl.common.v1.Party;
import com.epl.common.v1.Quantity;
import com.epl.inbound.v1.Arrival;
import com.epl.inbound.v1.ArrivalLine;
import com.google.protobuf.Struct;
import com.google.protobuf.Value;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.epl.integration.documents.DocumentIssueCode.DUPLICATE_INVOICE;
import static com.epl.integration.documents.DocumentIssueCode.EXPIRY_DATE_INVALID;
import static com.epl.integration.documents.DocumentIssueCode.FIELD_TOO_LONG;
import static com.epl.integration.documents.DocumentIssueCode.NO_LINES;
import static com.epl.integration.documents.DocumentIssueCode.PRODUCT_MISSING;
import static com.epl.integration.documents.DocumentIssueCode.PRODUCT_REPEATED;
import static com.epl.integration.documents.DocumentIssueCode.PRODUCT_UNKNOWN;
import static com.epl.integration.documents.DocumentIssueCode.QUANTITY_INVALID;
import static com.epl.integration.documents.DocumentIssueCode.SCHEDULED_DATE_INVALID;
import static com.epl.integration.documents.DocumentIssueCode.SCHEDULED_DATE_MISSING;
import static com.epl.integration.documents.DocumentIssueCode.TOTAL_MISMATCH;
import static com.epl.integration.documents.DocumentIssueCode.TRANSACTION_KIND_MISSING;

/**
 * The checks of a draft, in code only (no LLM): what was read becomes a draft arrival, products are recognised
 * (alias, product code, barcode) through masterdata, and everything the arrival needs is verified, with the
 * limits of the inbound tables. It is the gate of the pipeline: an LLM reading is never trusted as it is.
 * <p>
 * The same checks run on the reviewer's edits and again at approval, with that user's access.
 */
public class DraftChecker {

    /** Intake data kept in the draft's {@code ext}: the declared total, and the document the arrival came from. */
    public static final String EXT_INTAKE = "intake";
    private static final String EXT_DECLARED_TOTAL = "declaredTotalPieces";
    private static final String EXT_DOCUMENT_ID = "documentId";

    private static final BigDecimal MAX_QUANTITY = new BigDecimal("999999999.999");  // numeric(12,3)

    private final String defaultTransactionKind;

    public DraftChecker(String defaultTransactionKind) {
        this.defaultTransactionKind = defaultTransactionKind == null ? "" : defaultTransactionKind.strip();
    }

    /** What one check needs: the masters and earlier arrivals as the user sees them, and the learnt aliases. */
    public record Lookups(IntakeBackends.Products products, IntakeBackends.Arrivals arrivals, ProductAliases aliases) {
    }

    public record Checked(Arrival draft, List<Issue> issues) {

        public boolean hasErrors() {
            return issues.stream().anyMatch(Issue::blocking);
        }

        public List<Issue> repairable() {
            return issues.stream().filter(Issue::repairable).toList();
        }
    }

    /** A new reading of the document {@code documentId}. */
    public Checked fromExtraction(String documentId, ExtractedArrival extracted, Lookups lookups) {
        var issues = new ArrayList<Issue>();
        var draft = Arrival.newBuilder()
                .setTransactionKind(defaultTransactionKind)
                .setInvoiceNo(text(extracted.invoiceNo()))
                .setPoNo(text(extracted.poNo()))
                .setCustomerRef(text(extracted.customerRef()))
                .setBlNo(text(extracted.blNo()))
                .setContainerNo(text(extracted.containerNo()))
                .setSupplier(supplier(extracted));

        var scheduled = text(extracted.scheduledDate());
        if (scheduled.isEmpty()) {
            issues.add(Issue.error(SCHEDULED_DATE_MISSING, "scheduledDate", 0,
                    "The document has no arrival date: enter it"));
        } else {
            parseDate(scheduled).ifPresentOrElse(date -> draft.setScheduledDate(date),
                    () -> issues.add(Issue.error(SCHEDULED_DATE_INVALID, "scheduledDate", 0,
                            "Arrival date \"" + scheduled + "\" is not a date (yyyy-MM-dd)")));
        }

        var intake = new LinkedHashMap<String, Value>();
        intake.put(EXT_DOCUMENT_ID, string(documentId));
        if (!text(extracted.declaredTotalPieces()).isEmpty()) {
            intake.put(EXT_DECLARED_TOTAL, string(text(extracted.declaredTotalPieces())));
        }
        draft.setExt(Struct.newBuilder().putFields(EXT_INTAKE,
                Value.newBuilder().setStructValue(Struct.newBuilder().putAllFields(intake)).build()));

        var lineNo = 0;
        for (var line : extracted.lines()) {
            lineNo++;
            var builder = ArrivalLine.newBuilder()
                    .setLineNo(lineNo)
                    .setSupplierProductCode(text(line.supplierProductCode()))
                    .setProductCode(text(line.productCode()))
                    .setProductName(text(line.productName()));
            var quantity = text(line.quantityPieces());
            parseQuantity(quantity).ifPresentOrElse(
                    value -> builder.setPlanned(Quantity.newBuilder().setTotalPieces(decimal(value))),
                    () -> issues.add(Issue.error(QUANTITY_INVALID, "lines.planned.totalPieces", builder.getLineNo(),
                            "Quantity \"" + quantity + "\" is not a number of pieces > 0 (at most 3 decimals)")));
            var lineExt = Struct.newBuilder();
            if (!text(line.lotNo()).isEmpty()) {
                lineExt.putFields("lotNo", string(text(line.lotNo())));
            }
            var expiry = text(line.expiryDate());
            if (!expiry.isEmpty()) {
                if (parseDate(expiry).isEmpty()) {
                    issues.add(Issue.warning(EXPIRY_DATE_INVALID, "lines.ext.expiryDate", builder.getLineNo(),
                            "Expiry date \"" + expiry + "\" is not a date (yyyy-MM-dd)"));
                }
                lineExt.putFields("expiryDate", string(expiry));
            }
            if (lineExt.getFieldsCount() > 0) {
                builder.setExt(lineExt);
            }
            draft.addLines(builder);
        }
        var checked = check(draft.build(), lookups);
        // a problem already found while reading (e.g. an unreadable quantity) is not repeated by the check
        for (var issue : checked.issues()) {
            var known = issues.stream().anyMatch(found -> found.lineNo() == issue.lineNo()
                    && (found.code() == issue.code() || sameField(found, issue)));
            if (!known) {
                issues.add(issue);
            }
        }
        return new Checked(checked.draft(), List.copyOf(issues));
    }

    /**
     * Checks a draft (a reading or the reviewer's version): recognises the products and returns the draft with
     * their codes and names filled in, and its problems.
     */
    public Checked check(Arrival input, Lookups lookups) {
        var issues = new ArrayList<Issue>();
        var draft = input.toBuilder();

        if (draft.getTransactionKind().isBlank()) {
            issues.add(Issue.error(TRANSACTION_KIND_MISSING, "transactionKind", 0, "Choose the transaction kind"));
        }
        if (!draft.hasScheduledDate() || draft.getScheduledDate().getYear() == 0) {
            issues.add(Issue.error(SCHEDULED_DATE_MISSING, "scheduledDate", 0, "Enter the arrival date"));
        } else if (!isDate(draft.getScheduledDate())) {
            issues.add(Issue.error(SCHEDULED_DATE_INVALID, "scheduledDate", 0, "The arrival date does not exist"));
        }
        length(issues, "transactionKind", 0, draft.getTransactionKind(), 3);
        length(issues, "invoiceNo", 0, draft.getInvoiceNo(), 30);
        length(issues, "poNo", 0, draft.getPoNo(), 30);
        length(issues, "customerRef", 0, draft.getCustomerRef(), 30);
        length(issues, "supplier.code", 0, draft.getSupplier().getCode(), 20);
        length(issues, "blNo", 0, draft.getBlNo(), 30);
        length(issues, "containerNo", 0, draft.getContainerNo(), 20);
        length(issues, "remarks", 0, draft.getRemarks(), 500);

        if (draft.getLinesCount() == 0) {
            issues.add(Issue.error(NO_LINES, "lines", 0, "No item line was found in the document"));
        }

        var resolver = new ProductResolver(lookups, draft.getSupplier().getCode());
        var linesByProduct = new LinkedHashMap<String, List<Integer>>();
        var sum = BigDecimal.ZERO;
        var allQuantitiesValid = true;
        for (int i = 0; i < draft.getLinesCount(); i++) {
            var line = draft.getLines(i).toBuilder();
            var lineNo = line.getLineNo();

            var resolved = resolver.resolve(line.getProductCode(), line.getSupplierProductCode());
            if (resolved.isPresent()) {
                line.setProductCode(resolved.get().code());
                if (line.getProductName().isBlank() && resolved.get().name() != null) {
                    line.setProductName(resolved.get().name());
                }
                linesByProduct.computeIfAbsent(resolved.get().code(), code -> new ArrayList<>()).add(lineNo);
            } else if (line.getProductCode().isBlank() && line.getSupplierProductCode().isBlank()) {
                issues.add(Issue.error(PRODUCT_MISSING, "lines.productCode", lineNo, "The line has no product code"));
            } else {
                var shown = line.getProductCode().isBlank() ? line.getSupplierProductCode() : line.getProductCode();
                issues.add(Issue.error(PRODUCT_UNKNOWN, "lines.productCode", lineNo,
                        "Product \"" + shown + "\" is not in the product master (code, barcode or earlier mapping): choose the product"));
            }
            length(issues, "lines.productCode", lineNo, line.getProductCode(), 50);
            length(issues, "lines.supplierProductCode", lineNo, line.getSupplierProductCode(), 50);
            length(issues, "lines.productName", lineNo, line.getProductName(), 200);

            var quantity = quantityOf(line);
            if (quantity.isPresent()) {
                sum = sum.add(quantity.get());
            } else {
                allQuantitiesValid = false;
                var entered = line.hasPlanned() && !line.getPlanned().getTotalPieces().getValue().isEmpty();
                issues.add(Issue.error(QUANTITY_INVALID, "lines.planned.totalPieces", lineNo, entered
                        ? "Quantity must be a number of pieces > 0 with at most 3 decimals"
                        : "Enter the quantity"));
            }
            draft.setLines(i, line);
        }

        linesByProduct.forEach((code, lines) -> {
            if (lines.size() > 1) {
                issues.add(Issue.warning(PRODUCT_REPEATED, "lines.productCode", lines.get(1),
                        "Product " + code + " is on lines " + lines + ": check it is not read twice"));
            }
        });

        var declared = declaredTotal(draft.getExt());
        if (declared.isPresent() && allQuantitiesValid && draft.getLinesCount() > 0
                && declared.get().compareTo(sum) != 0) {
            issues.add(Issue.error(TOTAL_MISMATCH, "lines.planned.totalPieces", 0,
                    "The lines add up to " + sum.stripTrailingZeros().toPlainString()
                            + " pieces but the document states a total of " + declared.get().stripTrailingZeros().toPlainString()));
        }

        if (!draft.getInvoiceNo().isBlank()) {
            var existing = lookups.arrivals().withInvoice(draft.getInvoiceNo());
            if (!existing.isEmpty()) {
                issues.add(Issue.warning(DUPLICATE_INVOICE, "invoiceNo", 0,
                        "Invoice " + draft.getInvoiceNo() + " is already on arrival " + String.join(", ", existing)
                                + ": check this document was not registered before"));
            }
        }
        return new Checked(draft.build(), List.copyOf(issues));
    }

    /** The draft as it is registered: the intake helper data is replaced by the document id only. */
    public static Arrival forRegistration(Arrival draft, String documentId) {
        var ext = draft.getExt().toBuilder()
                .putFields(EXT_INTAKE, Value.newBuilder().setStructValue(Struct.newBuilder()
                        .putFields(EXT_DOCUMENT_ID, string(documentId))).build());
        return draft.toBuilder().clearArrivalNo().clearStatus().clearAudit().setExt(ext).build();
    }

    // -------------------------------------------------------------------------

    /** Lookups of one check, each code asked once. */
    private static final class ProductResolver {

        private final Lookups lookups;
        private final String supplierCode;
        private final Map<String, Optional<IntakeBackends.ProductRef>> byCode = new HashMap<>();
        private final Map<String, Optional<IntakeBackends.ProductRef>> byBarcode = new HashMap<>();

        ProductResolver(Lookups lookups, String supplierCode) {
            this.lookups = lookups;
            this.supplierCode = supplierCode == null ? "" : supplierCode;
        }

        /** Own code, a barcode in the code field, the learnt alias, then the supplier code as code or barcode. */
        Optional<IntakeBackends.ProductRef> resolve(String productCode, String supplierProductCode) {
            if (!productCode.isBlank()) {
                var found = code(productCode).or(() -> barcode(productCode));
                if (found.isPresent()) {
                    return found;
                }
            }
            if (!supplierProductCode.isBlank()) {
                return lookups.aliases().find(supplierCode, supplierProductCode).flatMap(this::code)
                        .or(() -> code(supplierProductCode))
                        .or(() -> barcode(supplierProductCode));
            }
            return Optional.empty();
        }

        private Optional<IntakeBackends.ProductRef> code(String code) {
            return byCode.computeIfAbsent(code, key -> lookups.products().byCode(key));
        }

        private Optional<IntakeBackends.ProductRef> barcode(String barcode) {
            return byBarcode.computeIfAbsent(barcode, key -> lookups.products().byBarcode(key));
        }
    }

    private static Party.Builder supplier(ExtractedArrival extracted) {
        var party = Party.newBuilder().setCode(text(extracted.supplierCode()));
        if (!text(extracted.supplierName()).isEmpty()) {
            party.addNames(text(extracted.supplierName()));
        }
        return party;
    }

    private static Optional<BigDecimal> quantityOf(ArrivalLine.Builder line) {
        if (!line.hasPlanned()) {
            return Optional.empty();
        }
        return parseQuantity(line.getPlanned().getTotalPieces().getValue());
    }

    /** Digits and '.' only: a ',' is refused rather than guessed (thousands separator or decimal comma). */
    static Optional<BigDecimal> parseQuantity(String text) {
        try {
            var value = new BigDecimal(text.strip());
            if (value.signum() <= 0 || value.stripTrailingZeros().scale() > 3 || value.compareTo(MAX_QUANTITY) > 0) {
                return Optional.empty();
            }
            return Optional.of(value);
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static Optional<BigDecimal> declaredTotal(Struct ext) {
        var intake = ext.getFieldsOrDefault(EXT_INTAKE, Value.getDefaultInstance()).getStructValue();
        var declared = intake.getFieldsOrDefault(EXT_DECLARED_TOTAL, Value.getDefaultInstance()).getStringValue();
        return declared.isBlank() ? Optional.empty() : parseQuantity(declared);
    }

    private static Optional<Date> parseDate(String text) {
        try {
            var date = LocalDate.parse(text.strip());
            return Optional.of(Date.newBuilder().setYear(date.getYear()).setMonth(date.getMonthValue())
                    .setDay(date.getDayOfMonth()).build());
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    private static void length(List<Issue> issues, String field, int lineNo, String value, int max) {
        if (value != null && value.length() > max) {
            issues.add(Issue.error(FIELD_TOO_LONG, field, lineNo, field + " has " + value.length()
                    + " characters, at most " + max + " fit"));
        }
    }

    /** Both about the arrival date, e.g. "invalid" while reading and "missing" in the check. */
    private static boolean sameField(Issue a, Issue b) {
        return a.field().equals(b.field()) && a.field().equals("scheduledDate");
    }

    private static boolean isDate(Date date) {
        try {
            LocalDate.of(date.getYear(), date.getMonth(), date.getDay());
            return true;
        } catch (java.time.DateTimeException e) {
            return false;
        }
    }

    private static Decimal decimal(BigDecimal value) {
        return Decimal.newBuilder().setValue(value.stripTrailingZeros().toPlainString()).build();
    }

    private static Value string(String value) {
        return Value.newBuilder().setStringValue(value).build();
    }

    private static String text(String value) {
        return value == null ? "" : value.strip();
    }
}
