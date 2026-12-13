package com.bankfake.ops.fault;

import com.fasterxml.jackson.annotation.JsonProperty;

public record FaultParam(String name, String label, @JsonProperty("default") String defaultValue) {
}
