package net.godlycow.org.essc.modules.rtp;

import java.util.function.BooleanSupplier;

/** Mimic the synchronous call site of the holderless EssentialsC menu. */
public final class RTPGuiManager {
    public static boolean openGUI(BooleanSupplier handler) {
        return handler.getAsBoolean();
    }
}
