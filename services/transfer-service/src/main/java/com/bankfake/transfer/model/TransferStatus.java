package com.bankfake.transfer.model;

public enum TransferStatus {
    /** Gravado antes do débito; fica assim se o débito terminar de forma ambígua (timeout/5xx). */
    PENDING, COMPLETED, DENIED, FAILED
}
