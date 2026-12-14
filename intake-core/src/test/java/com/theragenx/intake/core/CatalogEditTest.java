package com.theragenx.intake.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class CatalogEditTest {
    @Test void editsRequireTypedJsonAndTheSameCatalogRulesAsExtraction() throws Exception {
        var mapper = new ObjectMapper();
        var catalog = Catalog.parse(mapper.readTree(Path.of("../catalog/field_catalog.json").toFile()));
        for (var pair : List.of(
                List.of("patient_age_years", "0", "-1", "5.1", "\"5\""),
                List.of("suspect_drug_dose_value", "2.5", "-2", "false"),
                List.of("country", "\"GB\"", "\"gb\"", "5"),
                List.of("event_onset_date", "\"2024-02-29\"", "\"2023-02-29\""),
                List.of("patient_sex", "\"female\"", "\"invalid\""),
                List.of("seriousness_criteria", "[\"none\"]", "[]", "[\"none\",\"death\"]"),
                List.of("concomitant_drugs", "[]", "[1]", "[\"\"]"))) {
            String id = pair.getFirst();
            var valid = mapper.readTree(pair.get(1));
            assertEquals(valid.toString(), catalog.validateEdit(id, valid).toString());
            for (String bad : pair.subList(2, pair.size())) {
                assertThrows(IllegalArgumentException.class, () -> catalog.validateEdit(id, mapper.readTree(bad)));
            }
        }
    }
}
