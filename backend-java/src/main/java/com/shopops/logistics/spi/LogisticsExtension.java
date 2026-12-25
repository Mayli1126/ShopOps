package com.shopops.logistics.spi;

/**
 * T12 extension point for return logistics / reshipment providers. T10 only creates ORIGINAL
 * shipments and registers no extension implementations.
 */
public interface LogisticsExtension {
    boolean supports(String commandType);
}
