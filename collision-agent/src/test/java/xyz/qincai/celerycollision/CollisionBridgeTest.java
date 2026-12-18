package xyz.qincai.celerycollision;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CollisionBridgeTest {
    public static class Animal {
        boolean named, leashed, passenger, vehicle, inLove;
        public boolean hasCustomName() { return named; }
        public boolean isLeashed() { return leashed; }
        public boolean isPassenger() { return passenger; }
        public boolean isVehicle() { return vehicle; }
        public boolean isInLove() { return inLove; }
    }
    @BeforeEach void setUp() { CollisionBridge.active = true; CollisionBridge.clear(); }
    @AfterEach void tearDown() { CollisionBridge.active = false; CollisionBridge.clear(); }

    @Test void bothAnimalsMustBeMarkedAndEligible() {
        Animal a = new Animal(), b = new Animal();
        CollisionBridge.mark(a, true);
        assertFalse(CollisionBridge.skip(a, b));
        CollisionBridge.mark(b, true);
        long before = CollisionBridge.skipped();
        assertTrue(CollisionBridge.skip(a, b));
        assertEquals(before + 1, CollisionBridge.skipped());
        a.named = true; assertFalse(CollisionBridge.skip(a, b)); a.named = false;
        b.leashed = true; assertFalse(CollisionBridge.skip(a, b)); b.leashed = false;
        a.passenger = true; assertFalse(CollisionBridge.skip(a, b)); a.passenger = false;
        b.vehicle = true; assertFalse(CollisionBridge.skip(a, b)); b.vehicle = false;
        a.inLove = true; assertFalse(CollisionBridge.skip(a, b)); a.inLove = false;
        CollisionBridge.mark(b, false);
        assertFalse(CollisionBridge.skip(a, b));
        CollisionBridge.mark(b, true);
        CollisionBridge.clear();
        assertFalse(CollisionBridge.skip(a, b));
    }

    @Test void unknownMarkedObjectsFailClosed() {
        Object a = new Object(), b = new Object();
        CollisionBridge.mark(a, true); CollisionBridge.mark(b, true);
        assertFalse(CollisionBridge.skip(a, b));
        assertFalse(CollisionBridge.isActive());
    }

    @Test void refusesAnUnrecognizedServerClass() {
        assertThrows(IllegalStateException.class, () -> CollisionAgent.patchSupported(new byte[] {0, 1, 2}));
    }
}
