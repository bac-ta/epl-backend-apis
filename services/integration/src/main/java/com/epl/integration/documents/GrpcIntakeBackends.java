package com.epl.integration.documents;

import com.epl.common.v1.PageRequest;
import com.epl.inbound.v1.Arrival;
import com.epl.inbound.v1.ArrivalServiceGrpc;
import com.epl.inbound.v1.CreateArrivalRequest;
import com.epl.inbound.v1.SearchArrivalsRequest;
import com.epl.masterdata.v1.GetProductRequest;
import com.epl.masterdata.v1.Product;
import com.epl.masterdata.v1.ProductServiceGrpc;
import com.epl.masterdata.v1.ResolveBarcodeRequest;
import com.epl.service.core.CallLoggingServerInterceptor;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.AbstractStub;
import io.grpc.stub.MetadataUtils;
import jakarta.annotation.PreDestroy;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * {@link IntakeBackends} over gRPC, every call with the user's token and tenant metadata: masterdata and inbound
 * check the user's grants and roles themselves, exactly as for a call from the gateway.
 */
public class GrpcIntakeBackends implements IntakeBackends {

    private static final Metadata.Key<String> AUTHORIZATION = key("authorization");
    private static final Metadata.Key<String> COMPANY = key("x-company");
    private static final Metadata.Key<String> WAREHOUSE = key("x-warehouse");
    private static final Metadata.Key<String> CUSTOMER = key("x-customer");
    /** Arrivals still counting as registered (a cancelled one does not make an invoice a duplicate). */
    private static final List<String> LIVE_STATUSES = List.of("PLANNED", "INSPECTING", "INSPECTED", "CONFIRMED");

    private final ManagedChannel masterdata;
    private final ManagedChannel inbound;
    private final Duration deadline;

    public GrpcIntakeBackends(String masterdataTarget, String inboundTarget, Duration deadline) {
        this.masterdata = NettyChannelBuilder.forTarget(masterdataTarget).usePlaintext().build();
        this.inbound = NettyChannelBuilder.forTarget(inboundTarget).usePlaintext().build();
        this.deadline = deadline;
    }

    @Override
    public Products products(CallerCredentials caller) {
        var stub = as(caller, ProductServiceGrpc.newBlockingStub(masterdata));
        return new Products() {
            @Override
            public Optional<ProductRef> byCode(String code) {
                return notFoundAsEmpty(() -> ref(stub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS)
                        .getProduct(GetProductRequest.newBuilder().setCode(code).build())));
            }

            @Override
            public Optional<ProductRef> byBarcode(String barcode) {
                return notFoundAsEmpty(() -> ref(stub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS)
                        .resolveBarcode(ResolveBarcodeRequest.newBuilder().setBarcode(barcode).build())
                        .getProduct()));
            }
        };
    }

    @Override
    public Arrivals arrivals(CallerCredentials caller) {
        var stub = as(caller, ArrivalServiceGrpc.newBlockingStub(inbound));
        return new Arrivals() {
            @Override
            public List<String> withInvoice(String invoiceNo) {
                return stub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS)
                        .searchArrivals(SearchArrivalsRequest.newBuilder()
                                .setInvoiceNo(invoiceNo)
                                .addAllStatuses(LIVE_STATUSES)
                                .setPage(PageRequest.newBuilder().setPageSize(10))
                                .build())
                        .getArrivalsList().stream().map(Arrival::getArrivalNo).toList();
            }

            @Override
            public String create(Arrival arrival) {
                return stub.withDeadlineAfter(deadline.toMillis(), TimeUnit.MILLISECONDS)
                        .createArrival(CreateArrivalRequest.newBuilder().setArrival(arrival).build())
                        .getArrivalNo();
            }
        };
    }

    @PreDestroy
    public void shutdown() throws InterruptedException {
        for (var channel : List.of(masterdata, inbound)) {
            channel.shutdown();
            if (!channel.awaitTermination(5, TimeUnit.SECONDS)) {
                channel.shutdownNow();
            }
        }
    }

    private static <S extends AbstractStub<S>> S as(CallerCredentials caller, S stub) {
        var headers = new Metadata();
        headers.put(AUTHORIZATION, "Bearer " + caller.accessToken());
        put(headers, COMPANY, caller.companyCode());
        put(headers, WAREHOUSE, caller.warehouseCode());
        put(headers, CUSTOMER, caller.customerCode());
        put(headers, CallLoggingServerInterceptor.REQUEST_ID, caller.requestId());
        return stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    private static Optional<ProductRef> notFoundAsEmpty(java.util.function.Supplier<ProductRef> call) {
        try {
            return Optional.of(call.get());
        } catch (StatusRuntimeException e) {
            if (e.getStatus().getCode() == Status.Code.NOT_FOUND) {
                return Optional.empty();
            }
            throw e;
        }
    }

    private static ProductRef ref(Product product) {
        return new ProductRef(product.getCode(), product.getNamesCount() == 0 ? null : product.getNames(0));
    }

    private static void put(Metadata headers, Metadata.Key<String> key, String value) {
        if (value != null && !value.isBlank()) {
            headers.put(key, value);
        }
    }

    private static Metadata.Key<String> key(String name) {
        return Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER);
    }
}
