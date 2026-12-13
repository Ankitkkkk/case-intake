package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;

import java.io.IOException;

@FunctionalInterface
public interface ModelProvider {
    final class InvalidResponseException extends IOException {
        public InvalidResponseException(String message) { super(message); }
    }

    JsonNode extract(SourceDocument source, Catalog catalog) throws IOException;
}
