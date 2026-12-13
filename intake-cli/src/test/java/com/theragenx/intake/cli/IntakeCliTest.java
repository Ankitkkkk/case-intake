package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class IntakeCliTest {
    @Test void runsTheSyntheticTrialWithTheRealCatalogOffline(@TempDir Path output) throws Exception {
        Path trial = Path.of("src/test/resources/trial");
        Path catalog = Path.of("../catalog/field_catalog.json");
        IntakeCli.main(new String[] {
                "--documents=" + trial, "--catalog=" + catalog, "--id=demo",
                "--draft=" + trial.resolve("draft.json"), "--out=" + output
        });
        var json = new ObjectMapper();
        var result = json.readTree(output.resolve("demo.json").toFile());
        var fields = result.at("/cases/0/fields");
        assertEquals(json.readTree(catalog.toFile()).get("fields").size(), fields.size());
        assertEquals(42, fields.at("/patient_age_years/value").intValue());
        assertEquals("unknown", fields.at("/country/status").textValue());
        var text = Files.readString(trial.resolve("demo.txt"));
        var span = fields.at("/patient_age_years/provenance/0");
        assertEquals("42-year-old patient", text.substring(
                text.offsetByCodePoints(0, span.get("start").intValue()),
                text.offsetByCodePoints(0, span.get("end").intValue())));
    }
}
