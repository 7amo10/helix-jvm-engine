package com.helix.core.batch;

import jdk.incubator.vector.DoubleVector;
import jdk.incubator.vector.VectorSpecies;

/**
 * Build-time safe probe for Panama Vector API SIMD capabilities.
 * When running under the GraalVM native execution profile, SIMD is disabled at build time
 * so Panama Vector and FFM symbols are pruned from the AOT binary.
 */
final class SimdCapabilityProbe {

    static final VectorSpecies<Double> PREFERRED_SPECIES;
    static final boolean SIMD_CAPABLE;
    static final int SIMD_LANE_COUNT;

    static {
        VectorSpecies<Double> species = null;
        boolean capable = false;
        int laneCount = 1;
        if (!isNativeProfileActive()) {
            try {
                species = DoubleVector.SPECIES_PREFERRED;
                laneCount = (species != null) ? species.length() : 1;
                capable = laneCount > 1;
            } catch (Throwable t) {
                species = null;
                laneCount = 1;
                capable = false;
            }
        }
        PREFERRED_SPECIES = species;
        SIMD_CAPABLE = capable;
        SIMD_LANE_COUNT = laneCount;
    }

    private static boolean isNativeProfileActive() {
        String profile = System.getProperty("helix.execution.profile");
        if ("native".equalsIgnoreCase(profile)) {
            return true;
        }
        String imageCode = System.getProperty("org.graalvm.nativeimage.imagecode");
        return imageCode != null && !imageCode.isBlank();
    }

    private SimdCapabilityProbe() {
    }
}
