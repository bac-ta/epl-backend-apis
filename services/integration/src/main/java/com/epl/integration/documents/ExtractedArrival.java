package com.epl.integration.documents;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.io.Serializable;
import java.util.List;

/**
 * What the LLM reads from a document: the fields as printed, all text, "" when absent. Deliberately simpler than
 * epl.inbound.v1.Arrival: {@link DraftChecker} turns it into the draft arrival and checks it with code.
 * The JSON schema of the extraction is derived from this record (structured outputs).
 */
public record ExtractedArrival(
        @JsonPropertyDescription("Expected arrival / delivery date as yyyy-MM-dd; \"\" if the document has none")
        String scheduledDate,
        @JsonPropertyDescription("Invoice number; \"\" if none")
        String invoiceNo,
        @JsonPropertyDescription("Purchase order number; \"\" if none")
        String poNo,
        @JsonPropertyDescription("The sender's own reference for this shipment (ASN / delivery note number); \"\" if none")
        String customerRef,
        @JsonPropertyDescription("Supplier code as printed; \"\" if none")
        String supplierCode,
        @JsonPropertyDescription("Supplier name as printed; \"\" if none")
        String supplierName,
        @JsonPropertyDescription("Bill of lading number; \"\" if none")
        String blNo,
        @JsonPropertyDescription("Container number; \"\" if none")
        String containerNo,
        @JsonPropertyDescription("Total quantity in pieces printed on the document (a grand total), digits and '.' only; \"\" if none is printed")
        String declaredTotalPieces,
        @JsonPropertyDescription("Every item line of the document, in document order")
        List<Line> lines) implements Serializable {

    public ExtractedArrival {
        lines = lines == null ? List.of() : List.copyOf(lines);
    }

    public record Line(
            @JsonPropertyDescription("The sender's item / article code as printed; \"\" if none")
            String supplierProductCode,
            @JsonPropertyDescription("Our product code or the barcode (JAN / EAN / GTIN) if printed; \"\" if none")
            String productCode,
            @JsonPropertyDescription("Item description as printed; \"\" if none")
            String productName,
            @JsonPropertyDescription("Quantity of this line converted to pieces (cases x units per case when packed), digits and '.' only")
            String quantityPieces,
            @JsonPropertyDescription("Lot / batch number; \"\" if none")
            String lotNo,
            @JsonPropertyDescription("Expiry / best-before date as yyyy-MM-dd; \"\" if none")
            String expiryDate) implements Serializable {
    }
}
