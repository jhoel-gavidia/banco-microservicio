package com.banco.transfer_service.transfer.service;

/**
 * Clasifica el fallo de una llamada a account-service para decidir como avanza
 * la saga.
 *
 * <ul>
 *   <li>{@link #BUSINESS}: el servicio rechazo la operacion de forma definitiva
 *       (400/404/409/422). El dinero no se movio.</li>
 *   <li>{@link #TRANSIENT}: la llamada fue rechazada antes de ejecutarse
 *       (circuito abierto o bulkhead lleno). Es seguro reintentar y, si se
 *       agota, compensar.</li>
 *   <li>{@link #AMBIGUOUS}: no se puede saber si la operacion se aplico
 *       (5xx, timeout, conexion caida, 401/403/408/429). Nunca se compensa
 *       automaticamente: se reintenta y, si se agota, va a MANUAL_REVIEW.</li>
 * </ul>
 */
public enum FailureKind {
    BUSINESS,
    TRANSIENT,
    AMBIGUOUS
}
