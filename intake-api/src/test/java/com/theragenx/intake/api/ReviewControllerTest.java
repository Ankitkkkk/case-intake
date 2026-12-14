package com.theragenx.intake.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ReviewControllerTest {
    @TempDir Path root;
    private Path documents, output, catalog;
    private MockMvc mvc;
    private static final String TEXT = "From: desk\r\nSubject: A synthetic report 🧪\r\n\r\nExact  spaces.\r\n";
    private static final String RESULT = """
            {"document_id":"A","catalog_version":"v2","cases":[
              {"case_index":0,"fields":{"custom":{"status":"unknown"}}},
              {"case_index":1,"fields":{"custom":{"status":"conflict"}}}]}
            """;

    @BeforeEach void setUp() throws Exception {
        documents = Files.createDirectory(root.resolve("documents"));
        output = root.resolve("out");
        catalog = Files.writeString(root.resolve("catalog.json"), """
                {"catalog_version":"v2","sections":[{"id":"s","label":"Other"}],
                 "fields":[{"id":"custom","type":"string","section":"s","guidance":"Keep the original"}]}
                """);
        Files.writeString(documents.resolve("A.txt"), TEXT);
        Files.createFile(Files.createDirectory(documents.resolve("nested")).resolve("B.pdf"));
        Files.writeString(documents.resolve("C.txt"), "\n  First heading  \nBody");
        var controller = new ReviewController(new ObjectMapper(), catalog, documents, output, root.resolve("reviews"));
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private void publish() throws Exception {
        Files.createDirectory(output);
        Files.writeString(output.resolve("A.json"), RESULT);
        Files.writeString(output.resolve("B.json"), """
                {"document_id":"B","catalog_version":"v2","cases":[],"flags":["unsupported_format"]}
                """);
        Files.writeString(output.resolve("C.json"), """
                {"document_id":"C","catalog_version":"v2","cases":[],"flags":["no_adverse_event"]}
                """);
        Files.writeString(output.resolve("duplicates.json"), """
                {"groups":[{"document_ids":["A","C"],"confidence":"medium","reason":"Shared details"}]}
                """);
        Files.writeString(output.resolve("other.json"), "{}");
    }

    @Test void catalogIsUnmodifiedAndAnUnrecordedCollectionIsEmpty() throws Exception {
        mvc.perform(get("/api/catalog")).andExpect(status().isOk())
                .andExpect(content().json(Files.readString(catalog), true));
        mvc.perform(get("/api/documents")).andExpect(status().isOk()).andExpect(content().json("[]"));
        mvc.perform(get("/api/documents/A")).andExpect(status().isNotFound());
    }

    @Test void summariesAreSortedAndOnlyIncludeKnownDocumentsWithOutputs() throws Exception {
        publish();
        mvc.perform(get("/api/documents")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].id").value("A"))
                .andExpect(jsonPath("$[0].title").value("A synthetic report 🧪"))
                .andExpect(jsonPath("$[0].caseCount").value(2))
                .andExpect(jsonPath("$[0].flags").isEmpty())
                .andExpect(jsonPath("$[0].totalFields").value(2))
                .andExpect(jsonPath("$[0].reviewedFields").value(0))
                .andExpect(jsonPath("$[0].duplicateIds[0]").value("C"))
                .andExpect(jsonPath("$[1].title").value("B"))
                .andExpect(jsonPath("$[1].flags[0]").value("unsupported_format"))
                .andExpect(jsonPath("$[2].title").value("First heading"));
    }

    @Test void exactTextAndExtractionAreSeparateFromReviewAndComparisonData() throws Exception {
        publish();
        mvc.perform(get("/api/documents/A")).andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value(TEXT))
                .andExpect(jsonPath("$.hasText").value(true))
                .andExpect(jsonPath("$.extraction.cases[1].fields.custom.status").value("conflict"))
                .andExpect(jsonPath("$.decisions").isEmpty())
                .andExpect(jsonPath("$.duplicates[0].reason").value("Shared details"));
        mvc.perform(get("/api/documents/B")).andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.hasText").value(false))
                .andExpect(jsonPath("$.extraction.cases").isEmpty());
        for (var id : java.util.List.of("unknown", "other", "duplicates", "A.json")) {
            mvc.perform(get("/api/documents/{id}", id)).andExpect(status().isNotFound());
        }
    }

    @Test void rejectsAnOutputForTheWrongSource() throws Exception {
        publish();
        Files.writeString(output.resolve("B.json"), RESULT);
        mvc.perform(get("/api/documents/B")).andExpect(status().isInternalServerError());
    }

    private static final String FIELD = "/api/documents/A/cases/0/fields/custom";

    private org.springframework.test.web.servlet.ResultActions decide(String path, String body) throws Exception {
        return mvc.perform(patch(path).contentType("application/json").content(body));
    }

    @Test void aBrokenDecisionFileOnlyBlocksItsOwnReportAndCannotBeOverwritten() throws Exception {
        publish();
        Path file = Files.createDirectory(root.resolve("reviews")).resolve("A.json");
        for (String bad : java.util.List.of("{", "[]", "{} trailing", "{\"0\":{},\"0\":{}}",
                "{\"0\":{\"custom\":{\"binding\":\"bogus\",\"action\":\"bogus\"}}}")) {
            Files.writeString(file, bad);
            mvc.perform(get("/api/documents")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(3))
                    .andExpect(jsonPath("$[0].reviewError").value(org.hamcrest.Matchers.containsString("A.json")))
                    .andExpect(jsonPath("$[1].reviewError").doesNotExist());
            mvc.perform(get("/api/documents/C")).andExpect(status().isOk());
            mvc.perform(get("/api/documents/A")).andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("A.json")));
            decide(FIELD, "{\"action\":\"accept\"}").andExpect(status().isInternalServerError());
            assertEquals(bad, Files.readString(file));
        }
        Files.writeString(file, "{}");
        mvc.perform(get("/api/documents/A")).andExpect(status().isOk());
        decide(FIELD, "{\"action\":\"accept\"}").andExpect(status().isOk());
    }

    @Test void reviewStorageCannotReplaceAnExtractionWhenTheDirectoriesOverlap() throws Exception {
        publish();
        mvc = MockMvcBuilders.standaloneSetup(new ReviewController(new ObjectMapper(), catalog, documents, output,
                output)).build();
        decide(FIELD, "{\"action\":\"accept\"}").andExpect(status().isInternalServerError());
        assertEquals(RESULT, Files.readString(output.resolve("A.json")));
    }

    @Test void anOpenReviewCannotApproveAReplacementReportOrChangedCatalog() throws Exception {
        publish();
        var response = mvc.perform(get("/api/documents/A")).andReturn().getResponse().getContentAsByteArray();
        var revision = new ObjectMapper().readTree(response).path("reviewRevision").asText();
        var request = patch(FIELD).contentType("application/json")
                .header("X-Review-Revision", revision).content("{\"action\":\"accept\"}");
        mvc.perform(request).andExpect(status().isOk());
        mvc.perform(request).andExpect(status().isOk());
        Path review = root.resolve("reviews/A.json");
        String previous = Files.readString(review);
        Files.writeString(output.resolve("A.json"), RESULT.replace("unknown", "conflict"));
        mvc.perform(request).andExpect(status().isConflict()).andExpect(jsonPath("$.error").isNotEmpty());
        Files.writeString(output.resolve("A.json"), RESULT);
        Files.writeString(documents.resolve("A.txt"), "A different report");
        mvc.perform(request).andExpect(status().isConflict());
        Files.writeString(documents.resolve("A.txt"), TEXT);
        Files.writeString(catalog, Files.readString(catalog).replace("Keep the original", "New guidance"));
        mvc.perform(request).andExpect(status().isConflict());
        assertEquals(previous, Files.readString(review));
    }

    @Test void replacesDecisionsWithoutDoubleCountingOrChangingTheExtraction() throws Exception {
        publish();
        for (String action : java.util.List.of("accept", "reject", "reject")) {
            decide(FIELD, "{\"action\":\"" + action + "\"}").andExpect(status().isOk())
                    .andExpect(jsonPath("$.decision.action").value(action))
                    .andExpect(jsonPath("$.reviewedFields").value(1))
                    .andExpect(jsonPath("$.totalFields").value(2));
        }
        decide(FIELD.replace("/0/", "/1/"), "{\"action\":\"edit\",\"value\":\"Changed\"}").andExpect(status().isOk());
        mvc = MockMvcBuilders.standaloneSetup(new ReviewController(new ObjectMapper(), catalog, documents, output,
                root.resolve("reviews"))).build();
        mvc.perform(get("/api/documents")).andExpect(jsonPath("$[0].reviewedFields").value(2));
        mvc.perform(get("/api/documents/A"))
                .andExpect(jsonPath("$.decisions['0'].custom.action").value("reject"))
                .andExpect(jsonPath("$.decisions['1'].custom.value").value("Changed"));
        assertEquals(RESULT, Files.readString(output.resolve("A.json")));
        Files.writeString(documents.resolve("A.txt"), "New source");
        mvc.perform(get("/api/documents/A")).andExpect(jsonPath("$.decisions").isEmpty());
    }

    @Test void clearingRemovesJustOneDecisionAndIsIdempotent() throws Exception {
        publish();
        for (var path : java.util.List.of(FIELD, FIELD.replace("/0/", "/1/"))) {
            decide(path, "{\"action\":\"accept\"}").andExpect(status().isOk());
        }
        for (int i = 0; i < 2; i++) {
            decide(FIELD, "{\"action\":\"clear\"}").andExpect(status().isOk())
                    .andExpect(jsonPath("$.reviewedFields").value(1))
                    .andExpect(jsonPath("$.decision").value(org.hamcrest.Matchers.nullValue()));
        }
        mvc.perform(get("/api/documents/A")).andExpect(jsonPath("$.decisions['0']").doesNotExist())
                .andExpect(jsonPath("$.decisions['1'].custom.action").value("accept"));
    }

    @Test void aStorageFailureIsReportedWithoutChangingTheExtraction() throws Exception {
        publish();
        Files.createFile(root.resolve("reviews"));
        decide(FIELD, "{\"action\":\"accept\"}").andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Could not save the review file"));
        assertEquals(RESULT, Files.readString(output.resolve("A.json")));
    }

    @Test void malformedJsonCannotReplaceAnExistingDecision() throws Exception {
        publish();
        decide(FIELD, "{\"action\":\"edit\",\"value\":\"keep\"}").andExpect(status().isOk());
        var file = root.resolve("reviews/A.json");
        var before = Files.readString(file);
        for (var body : java.util.List.of("{\"action\":\"accept\"} trailing",
                "{\"action\":\"reject\"}{\"action\":\"accept\"}",
                "{\"action\":\"accept\",\"action\":\"reject\"}",
                "{\"action\":\"edit\",\"value\":\"one\",\"value\":\"two\"}",
                "{\"action\":\"accept\"", "null", "  ")) {
            decide(FIELD, body).andExpect(status().isBadRequest());
            assertEquals(before, Files.readString(file));
        }
        mvc.perform(get("/api/documents/A")).andExpect(jsonPath("$.decisions['0'].custom.value").value("keep"));
    }

    @Test void validatesEditsAndOnlyKeepsDecisionsValidForThisField() throws Exception {
        publish();
        for (String body : java.util.List.of("{}", "{\"action\":\"edit\"}", "{\"action\":\"edit\",\"value\":32}",
                "{\"action\":\"accept\",\"value\":\"abc\"}", "{\"action\":\"maybe\"}")) {
            decide(FIELD, body).andExpect(status().isBadRequest());
        }
        for (String path : java.util.List.of(FIELD.replace("/A/", "/other/"), FIELD.replace("/0/", "/2/"),
                FIELD.replace("custom", "absent"))) {
            decide(path, "{\"action\":\"accept\"}").andExpect(status().isNotFound());
        }
        decide(FIELD, "{\"action\":\"edit\",\"value\":\"good\"}").andExpect(status().isOk());
        Files.writeString(catalog, """
                {"catalog_version":"v3","fields":[{"id":"custom","type":"string"},{"id":"new","type":"number"}]}
                """);
        mvc.perform(get("/api/documents/A")).andExpect(jsonPath("$.decisions['0'].custom.value").value("good"));
        Files.writeString(catalog, """
                {"catalog_version":"v3","fields":[{"id":"custom","type":"string","validation":{"pattern":"^[A-Z]+$"}}]}
                """);
        mvc.perform(get("/api/documents/A")).andExpect(jsonPath("$.decisions").isEmpty());
        decide(FIELD, "{\"action\":\"edit\",\"value\":\"bad\"}").andExpect(status().isBadRequest());
        decide(FIELD, "{\"action\":\"accept\"}").andExpect(status().isOk());
        Files.writeString(output.resolve("A.json"), RESULT.replace("unknown", "conflict"));
        mvc.perform(get("/api/documents/A")).andExpect(jsonPath("$.decisions").isEmpty());
    }
}
