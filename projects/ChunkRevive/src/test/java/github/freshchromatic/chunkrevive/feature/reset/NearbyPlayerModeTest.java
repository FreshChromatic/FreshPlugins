package github.freshchromatic.chunkrevive.feature.reset;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NearbyPlayerModeTest {

    @Test
    void parsesCaseInsensitivelyAndTrimsWhitespace() {
        assertEquals(NearbyPlayerMode.SUSPEND, NearbyPlayerMode.parse(" suspend ", NearbyPlayerMode.WAIT));
        assertEquals(NearbyPlayerMode.WAIT, NearbyPlayerMode.parse("Wait", NearbyPlayerMode.SUSPEND));
    }

    @Test
    void unknownOrMissingValuesUseTheFallback() {
        assertEquals(NearbyPlayerMode.WAIT, NearbyPlayerMode.parse("teleport", NearbyPlayerMode.WAIT));
        assertEquals(NearbyPlayerMode.WAIT, NearbyPlayerMode.parse(null, NearbyPlayerMode.WAIT));
        assertEquals(NearbyPlayerMode.WAIT, NearbyPlayerMode.parse("  ", NearbyPlayerMode.WAIT));
    }
}
