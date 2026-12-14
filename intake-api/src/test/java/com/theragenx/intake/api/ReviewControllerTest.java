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
        var controller = new ReviewController(new ObjectMapper(), catalog, documents, output);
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
}
