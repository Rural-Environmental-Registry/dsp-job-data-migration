package br.car.dsp_batch.batch.partitioner;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourcePrimaryKeyCatalogTest {

    @Test
    void isIntegerLikePkUdt_RecognizesPostgresIntegerTypes() {
        assertTrue(SourcePrimaryKeyCatalog.isIntegerLikePkUdt("int4"));
        assertTrue(SourcePrimaryKeyCatalog.isIntegerLikePkUdt("INT8"));
        assertTrue(SourcePrimaryKeyCatalog.isIntegerLikePkUdt("bigserial"));
        assertFalse(SourcePrimaryKeyCatalog.isIntegerLikePkUdt("text"));
        assertFalse(SourcePrimaryKeyCatalog.isIntegerLikePkUdt("varchar"));
    }
}