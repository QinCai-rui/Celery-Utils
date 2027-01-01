package xyz.qincai.celeryutils.modules;

import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class FarmAnimalsModuleTest {
    @Test void thresholdsIncludeTheBoundary() {
        assertEquals(0, FarmAnimalsModule.tier(12, 13, 25, 49));
        assertEquals(1, FarmAnimalsModule.tier(13, 13, 25, 49));
        assertEquals(1, FarmAnimalsModule.tier(24, 13, 25, 49));
        assertEquals(2, FarmAnimalsModule.tier(25, 13, 25, 49));
        assertEquals(2, FarmAnimalsModule.tier(48, 13, 25, 49));
        assertEquals(3, FarmAnimalsModule.tier(49, 13, 25, 49));
    }

    @Test void wanderReductionLeavesSomeAnimalsMovingAtEveryTier() {
        for (int bucket = 0; bucket < 8; bucket++) {
            assertFalse(FarmAnimalsModule.stopWandering(0, bucket));
            assertEquals(bucket < 4, FarmAnimalsModule.stopWandering(1, bucket));
            assertEquals(bucket < 6, FarmAnimalsModule.stopWandering(2, bucket));
            assertEquals(bucket < 7, FarmAnimalsModule.stopWandering(3, bucket));
        }
        assertFalse(FarmAnimalsModule.stopWandering(3, 7));
    }

    @Test void indexCountsOnlySameSpeciesAndWorldWithinSphericalRadius() {
        UUID world = UUID.randomUUID(), otherWorld = UUID.randomUUID();
        var center = new FarmAnimalsModule.Snapshot(null, world, EntityType.COW, -0.1, 20, 0);
        var edge = new FarmAnimalsModule.Snapshot(null, world, EntityType.COW, -4.1, 20, 0);
        var diagonal = new FarmAnimalsModule.Snapshot(null, world, EntityType.COW, 3, 23, 0);
        var pig = new FarmAnimalsModule.Snapshot(null, world, EntityType.PIG, 0, 20, 0);
        var foreign = new FarmAnimalsModule.Snapshot(null, otherWorld, EntityType.COW, 0, 20, 0);
        Map<FarmAnimalsModule.Cell, List<FarmAnimalsModule.Snapshot>> index = new HashMap<>();
        for (var p : List.of(center, edge, diagonal, pig, foreign))
            index.computeIfAbsent(FarmAnimalsModule.cell(p, 4), k -> new ArrayList<>()).add(p);
        assertEquals(2, FarmAnimalsModule.countNearby(center, index, 4, 49));
        assertEquals(1, FarmAnimalsModule.countNearby(center, index, 4, 1));
    }
}
