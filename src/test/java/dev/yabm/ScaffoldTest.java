package dev.yabm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScaffoldTest {
    @Test
    void modIdIsYabm() {
        assertEquals("yabm", FabricModMetadataHelper.getModId());
    }
}
