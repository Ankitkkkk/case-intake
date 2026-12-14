package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;

import java.io.IOException;
import java.nio.file.Path;

@FunctionalInterface
public interface ModelProvider {
    final class InvalidResponseException extends IOException {
        public InvalidResponseException(String message) { super(message); }
    }

    record RecordedDraft(JsonNode draft, Path attempt, InvalidResponseException failure) {}

    /** Provider/model recorded in the output, absent for an anonymous synthetic provider. */
    default String modelId() { return null; }

    default RecordedDraft stage(SourceDocument source, Catalog catalog) throws IOException {
        try {
            return new RecordedDraft(extract(source, catalog), null, null);
        } catch (InvalidResponseException e) {
            return new RecordedDraft(null, null, e);
        }
    }

    JsonNode extract(SourceDocument source, Catalog catalog) throws IOException;
}
